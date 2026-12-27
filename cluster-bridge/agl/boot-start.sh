#!/bin/sh
mkdir -p /run/systemd/system 2>/dev/null
cp /data/amap-cluster-bridge/amap-cluster-bridge.service /run/systemd/system/amap-cluster-bridge.service
systemctl daemon-reload
systemctl restart amap-cluster-bridge.service
