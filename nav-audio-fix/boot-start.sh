#!/bin/sh
# Idempotent runtime drop-in activator for audiogateway.service on VW ICAS3 AGL Linux.
# Safe to call from /data/lge/wlan/hook.sh at boot.
# NEVER touches audiomgnts.service (which has FailureAction=reboot-immediate).

SO_PATH="/lge/app_rw/audiogateway-nav-fix/libaudiogateway_nav_mono.so"
DROPIN_DIR="/run/systemd/system/audiogateway.service.d"
DROPIN_FILE="$DROPIN_DIR/zz-nav-mono.conf"

[ -f "$SO_PATH" ] || exit 0

mkdir -p "$DROPIN_DIR" 2>/dev/null
cat > "$DROPIN_FILE" <<EOF
[Service]
Environment=LD_PRELOAD=$SO_PATH
EOF

systemctl daemon-reload >/dev/null 2>&1 || true

PID="$(pidof audiogateway 2>/dev/null | awk '{print $1}')"
if [ -n "$PID" ] && grep -q "libaudiogateway_nav_mono.so" "/proc/$PID/maps" 2>/dev/null; then
    exit 0
fi

systemctl restart audiogateway.service >/dev/null 2>&1 || true
