#!/bin/sh
# Cleanly disable libaudiogateway_nav_mono.so on VW ICAS3 AGL Linux.
# Remember to also remove the boot-start.sh line from /data/lge/wlan/hook.sh if added,
# and reboot Android VM (adb reboot) to re-handshake /dev/vbpipe* after restarting audiogateway.

rm -f /run/systemd/system/audiogateway.service.d/zz-nav-mono.conf
rmdir /run/systemd/system/audiogateway.service.d 2>/dev/null || true
systemctl daemon-reload >/dev/null 2>&1 || true
systemctl restart audiogateway.service >/dev/null 2>&1 || true
