#!/data/idboss/py311/bin/python3
"""
amap-cluster-bridge — VW ID.3/ID.4/ID.6 (ICAS3 / SW 2995)
Bridges Android Gaode Map Auto 9.x TBT broadcasts -> AGL spi-service (/dev/css lge-kipc)
-> 5.3" Instrument Cluster (simplenavigation :49533) + smartlight-agl (ID.Light).
"""

import ctypes
import fcntl
import json
import logging
import os
import signal
import socket
import struct
import sys
import time
import urllib.request

ANDROID_HOST = os.environ.get("AMAP_BRIDGE_HOST", "fd53:7cb8:383:3::99")
ANDROID_PORT = int(os.environ.get("AMAP_BRIDGE_PORT", "39003"))
SIMPLENAV_URL = "http://[::1]:49533/simplenavigation/drivingContexts/"
KIPC_DEV = "/dev/css"

SRC_CARLIFE = 0x80000
DST_SPI = 0x10000000000

IF_NAVI_STATUS = 9
IF_TBT_UPDATE = 34      # udpateClManeuverElement (in-place update, keeps UUID)
IF_TBT_NEW = 36         # clearThenCreateClManeuverElement (new turn / new UUID)

STALE_TIMEOUT_SEC = 10.0

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [amap-bridge] %(levelname)s %(message)s",
    stream=sys.stdout,
)
log = logging.getLogger("amap-bridge")


# Gaode Auto ICON -> VW simplenavigation (mainType, directionType)
# Verified against CarLife (carlife::onNavNextTurnInfo) & smartlight-agl (S2995 rules):
#   mainType=13: 0=straight, 32=slight-left, 64=left, 96=sharp-left,
#                160=sharp-right, 192=right, 224=slight-right
#   mainType=25: 64=left U-turn, 192=right U-turn
#   mainType=19: 64=keep-left/ramp-left, 192=keep-right/ramp-right
#   mainType=20: 0=exit-straight, 64=exit-left, 192=exit-right
#   mainType=21: roundabout (0,32,64,96,128,160,192,224)
#   mainType=3:  destination / waypoint
#   mainType=44: tunnel / toll / ferry
GAODE_ICON_MAP = {
    2:  (13, 64),   # 左转 (Left)
    3:  (13, 192),  # 右转 (Right)
    4:  (13, 32),   # 左前方 (Slight Left)
    5:  (13, 224),  # 右前方 (Slight Right)
    6:  (13, 96),   # 左后方 (Sharp Left)
    7:  (13, 160),  # 右后方 (Sharp Right)
    8:  (25, 64),   # 左转掉头 (U-turn Left)
    9:  (13, 0),    # 直行 (Straight)
    10: (3, 0),     # 到达途经点 (Waypoint)
    11: (21, 64),   # 进入环岛 (Enter Roundabout)
    12: (21, 192),  # 驶出环岛 (Exit Roundabout)
    13: (13, 224),  # 到达服务区 (Service Area)
    14: (44, 255),  # 到达收费站 (Toll)
    15: (3, 0),     # 到达目的地 (Destination)
    16: (44, 255),  # 进入隧道 (Tunnel)
    17: (21, 64),   # 进入左环岛 / 靠左
    18: (21, 192),  # 驶出左环岛 / 靠右
    19: (25, 192),  # 右转掉头 (U-turn Right)
    20: (13, 0),    # 顺行 (Straight)
    21: (21, 32),   # 环岛左前
    22: (21, 64),   # 环岛左转
    23: (21, 96),   # 环岛左后
    24: (21, 128),  # 环岛掉头
    25: (21, 160),  # 环岛右后
    26: (21, 192),  # 环岛右转
    27: (21, 224),  # 环岛右前
    28: (21, 0),    # 环岛直行
    65: (13, 32),   # 靠左行驶
    66: (13, 224),  # 靠右行驶
}


def map_gaode_icon(icon: int, new_icon: int = 0, round_num: int = 0):
    if icon in GAODE_ICON_MAP:
        mt, dt = GAODE_ICON_MAP[icon]
        if icon == 11 and round_num > 0:
            # Map roundabout exit 1..4 -> right(192), straight(0), left(64), u-turn(128)
            dt = {1: 192, 2: 0, 3: 64, 4: 128}.get(round_num, 64)
        return mt, dt
    if new_icon in GAODE_ICON_MAP:
        return GAODE_ICON_MAP[new_icon]
    return (13, 0)  # Default straight


class KipPkt(ctypes.Structure):
    _fields_ = [
        ("src_id", ctypes.c_uint64),
        ("dst_id", ctypes.c_uint64),
        ("reserved", ctypes.c_uint64),
        ("data_len", ctypes.c_uint32),
        ("alloc_len", ctypes.c_uint32),
        ("data_ptr", ctypes.c_void_p),
    ]


class SpiKipcClient:
    def __init__(self, dev_path: str = KIPC_DEV):
        self.fd = os.open(dev_path, os.O_RDWR)

    def close(self):
        if self.fd >= 0:
            try:
                os.close(self.fd)
            except Exception:
                pass
            self.fd = -1

    def send_spi(self, interface_id: int, payload: bytes):
        msg = struct.pack("<I", interface_id) + payload
        dlen = len(msg)
        alen = ((dlen + 1 + 0x1FF) // 0x200) * 0x200
        buf = ctypes.create_string_buffer(alen)
        ctypes.memmove(buf, msg, dlen)
        pkt = KipPkt(SRC_CARLIFE, DST_SPI, 0, dlen, alen, ctypes.addressof(buf))
        rc = fcntl.ioctl(self.fd, 0, pkt)
        if rc != 0:
            log.warning("ioctl(id=%d) returned %d", interface_id, rc)

    def set_guidance_active(self, active: bool):
        val = struct.pack("<BB", 1, 1) if active else struct.pack("<BB", 0, 0)
        self.send_spi(IF_NAVI_STATUS, val)

    @staticmethod
    def build_maneuver(main_type: int, dir_type: int, dist_m: int, next_road: str, cur_road: str, pct: float) -> bytes:
        b = bytearray(348)
        b[0] = 1
        pct_clamped = max(0.0, min(100.0, float(pct)))
        struct.pack_into("<f", b, 0x04, pct_clamped)
        struct.pack_into("<I", b, 0x08, int(dir_type))
        if dist_m < 0:
            dist_m = 0
        if dist_m > 999:
            dist_val, unit = round(dist_m / 1000.0, 1), b"km"
        else:
            dist_val, unit = float(dist_m), b"m"
        struct.pack_into("<f", b, 0x0C, dist_val)
        struct.pack_into("<I", b, 0x10, int(main_type))
        struct.pack_into("<I", b, 0x14, 0)  # locationSide
        struct.pack_into("<H", b, 0x18, 0)

        street = (next_road or cur_road or "前方路口").encode("utf-8")[:127]
        b[0x1A : 0x1A + len(street)] = street
        b[0x9A : 0x9A + 9] = b"direction"
        croad = (cur_road or next_road or "").encode("utf-8")[:39]
        b[0xA6 : 0xA6 + len(croad)] = croad
        b[0xCE : 0xCE + len(unit)] = unit
        return bytes(b)

    def send_maneuver(self, is_new: bool, main_type: int, dir_type: int, dist_m: int, next_road: str, cur_road: str, pct: float):
        m = self.build_maneuver(main_type, dir_type, dist_m, next_road, cur_road, pct)
        if is_new:
            self.send_spi(IF_TBT_NEW, m)
        else:
            self.send_spi(IF_TBT_UPDATE, m)


def is_external_simplenav_active() -> bool:
    """Check if CarPlay/CarLife already owns simplenavigation so we don't fight it."""
    try:
        with urllib.request.urlopen(SIMPLENAV_URL, timeout=1.0) as resp:
            d = json.loads(resp.read().decode("utf-8", errors="replace"))
            for item in d.get("data", []):
                if item.get("isRouteGuidanceActive"):
                    return True
    except Exception:
        pass
    return False


class BridgeDaemon:
    def __init__(self):
        self.running = True
        self.kipc = SpiKipcClient()
        self.we_own_guidance = False
        self.last_tbt_ts = 0.0
        self.last_turn_key = None
        self.last_dist = -1
        self.turn_max_dist = 0

    def stop_guidance(self, reason: str):
        if self.we_own_guidance:
            log.info("Stopping cluster guidance (%s)", reason)
            try:
                self.kipc.set_guidance_active(False)
            except Exception as e:
                log.warning("Failed to clear guidance: %s", e)
            self.we_own_guidance = False
            self.last_turn_key = None
            self.last_dist = -1
            self.turn_max_dist = 0

    def handle_msg(self, msg: dict):
        ev = msg.get("event")
        now = time.monotonic()

        if ev == "state":
            active = bool(msg.get("active", False))
            state = msg.get("state")
            if state in (8, 9, 10, 12, 39):
                log.info("Gaode nav state: state=%s active=%s", state, active)
            if not active and state in (9, 12, 39):
                self.stop_guidance(f"gaode state={state}")
            return

        if ev == "tbt":
            icon = int(msg.get("icon", 0) or 0)
            new_icon = int(msg.get("newIcon", 0) or 0)
            dist_m = int(msg.get("segRemainDis", -1))
            if dist_m < 0:
                return
            cur_road = str(msg.get("curRoad", "") or "").strip()
            next_road = str(msg.get("nextRoad", "") or "").strip()
            progress = float(msg.get("progress", 0) or 0)
            round_num = int(msg.get("roundAboutNum", 0) or 0)

            mt, dt = map_gaode_icon(icon, new_icon, round_num)

            if not self.we_own_guidance:
                if is_external_simplenav_active():
                    log.debug("Another simplenavigation source (CarPlay/CarLife) is active; yielding")
                    return
                log.info("Activating cluster guidance (first TBT: icon=%d -> mt=%d dt=%d dist=%dm road=%s)", icon, mt, dt, dist_m, next_road)
                self.kipc.set_guidance_active(True)
                self.we_own_guidance = True
                self.last_turn_key = None

            turn_key = (mt, dt, next_road)
            # Treat a big jump upward in distance (> 100m) as a new turn even if same direction/road
            is_new = (self.last_turn_key != turn_key) or (self.last_dist >= 0 and dist_m > self.last_dist + 100)
            if is_new:
                self.turn_max_dist = max(dist_m, 1)
            else:
                if dist_m > self.turn_max_dist:
                    self.turn_max_dist = dist_m
            if progress <= 0.0 and self.turn_max_dist > 0:
                progress = max(0.0, min(100.0, 100.0 * (1.0 - dist_m / float(self.turn_max_dist))))

            self.kipc.send_maneuver(is_new, mt, dt, dist_m, next_road, cur_road, progress)
            if is_new:
                log.info("NEW maneuver: icon=%d -> (mt=%d, dt=%d) dist=%dm next='%s' cur='%s'", icon, mt, dt, dist_m, next_road, cur_road)
            self.last_turn_key = turn_key
            self.last_dist = dist_m
            self.last_tbt_ts = now

    def check_stale(self):
        if self.we_own_guidance and (time.monotonic() - self.last_tbt_ts) > STALE_TIMEOUT_SEC:
            self.stop_guidance("TBT stale timeout")

    def run(self):
        log.info("Starting amap-cluster-bridge -> [%s]:%d", ANDROID_HOST, ANDROID_PORT)
        while self.running:
            sock = None
            try:
                sock = socket.socket(socket.AF_INET6, socket.SOCK_STREAM)
                sock.settimeout(3.0)
                sock.connect((ANDROID_HOST, ANDROID_PORT))
                sock.settimeout(2.0)
                log.info("Connected to Android AmapClusterBridge [%s]:%d", ANDROID_HOST, ANDROID_PORT)
                buf = b""
                while self.running:
                    self.check_stale()
                    try:
                        chunk = sock.recv(4096)
                        if not chunk:
                            log.warning("Android bridge closed connection")
                            break
                        buf += chunk
                        while b"\n" in buf:
                            line, buf = buf.split(b"\n", 1)
                            line_str = line.decode("utf-8", errors="replace").strip()
                            if not line_str:
                                continue
                            try:
                                msg = json.loads(line_str)
                                self.handle_msg(msg)
                            except json.JSONDecodeError:
                                log.debug("Bad JSON: %s", line_str[:80])
                    except socket.timeout:
                        continue
            except Exception as e:
                log.debug("Connect/loop retry: %s", e)
            finally:
                if sock:
                    try:
                        sock.close()
                    except Exception:
                        pass
                self.check_stale()
            if self.running:
                time.sleep(2.0)

        self.stop_guidance("daemon shutdown")
        self.kipc.close()


def main():
    daemon = BridgeDaemon()

    def on_sig(signum, _frame):
        log.info("Signal %d received, shutting down", signum)
        daemon.running = False

    signal.signal(signal.SIGTERM, on_sig)
    signal.signal(signal.SIGINT, on_sig)
    daemon.run()


if __name__ == "__main__":
    main()
