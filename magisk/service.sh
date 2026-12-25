#!/system/bin/sh
# Magisk 模块开机自启脚本
MODDIR=${0%/*}

chmod 755 "$MODDIR"/*.sh 2>/dev/null

BASE=/data/local/hotspot_sched
mkdir -p "$BASE"
if [ ! -f "$BASE/hotspot.conf" ]; then
    cp "$MODDIR/hotspot.conf" "$BASE/hotspot.conf"
fi

# 已运行则跳过
if [ -f "$BASE/daemon.pid" ] && kill -0 "$(cat "$BASE/daemon.pid" 2>/dev/null)" 2>/dev/null; then
    exit 0
fi

export HOTSPOT_HOME="$BASE"
if command -v setsid >/dev/null 2>&1; then
    setsid "$MODDIR/hotspot_schedule.sh" run >/dev/null 2>&1 &
else
    "$MODDIR/hotspot_schedule.sh" run >/dev/null 2>&1 &
fi
