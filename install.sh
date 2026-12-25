#!/system/bin/sh
# 免 Magisk 刷包：在手机上以 root 运行本脚本安装并注册开机自启
# 用法: su -c "sh /sdcard/hotspot_sched/install.sh"
SRC=$(cd "$(dirname "$0")" && pwd)
BASE=/data/local/hotspot_sched

mkdir -p "$BASE" || exit 1
cp "$SRC/hotspot_schedule.sh" "$BASE/hotspot_schedule.sh" || exit 1
chmod 755 "$BASE/hotspot_schedule.sh"
if [ ! -f "$BASE/hotspot.conf" ]; then
    cp "$SRC/hotspot.conf" "$BASE/hotspot.conf"
fi
echo "脚本已安装到 $BASE"
echo "编辑配置: $BASE/hotspot.conf"

if [ -d /data/adb ]; then
    mkdir -p /data/adb/service.d
    cat > /data/adb/service.d/hotspot_sched.sh <<'EOF'
#!/system/bin/sh
BASE=/data/local/hotspot_sched
[ -x "$BASE/hotspot_schedule.sh" ] || exit 0
export HOTSPOT_HOME="$BASE"
if command -v setsid >/dev/null 2>&1; then
    setsid "$BASE/hotspot_schedule.sh" run >/dev/null 2>&1 &
else
    "$BASE/hotspot_schedule.sh" run >/dev/null 2>&1 &
fi
EOF
    chmod 755 /data/adb/service.d/hotspot_sched.sh
    echo "已注册开机自启: /data/adb/service.d/hotspot_sched.sh"
else
    echo "未发现 /data/adb（非 Magisk 环境），请手动加入开机自启"
fi

# 立即启动守护进程
"$BASE/hotspot_schedule.sh" stop >/dev/null 2>&1
export HOTSPOT_HOME="$BASE"
if command -v setsid >/dev/null 2>&1; then
    setsid "$BASE/hotspot_schedule.sh" run >/dev/null 2>&1 &
else
    "$BASE/hotspot_schedule.sh" run >/dev/null 2>&1 &
fi
sleep 1
"$BASE/hotspot_schedule.sh" status
