#!/bin/sh
# 本机（PC）逻辑测试：用桩命令模拟设备，验证定时/幂等/跨午夜/失败节流等
set -u
ROOT=$(cd "$(dirname "$0")/.." && pwd)
SCRIPT="$ROOT/hotspot_schedule.sh"
STUB="$ROOT/test/stub"
T=$(mktemp -d)
PATH="$STUB:$PATH"
export PATH HOTSPOT_HOME="$T" HOTSPOT_CONF="$T/hotspot.conf" HOTSPOT_QUIET=1
PASS=0
FAIL=0

check() { # 描述 期望 实际
    if [ "$2" = "$3" ]; then
        PASS=$((PASS + 1))
        printf 'ok   %s\n' "$1"
    else
        FAIL=$((FAIL + 1))
        printf 'FAIL %s (期望 %s, 实际 %s)\n' "$1" "$2" "$3"
    fi
}

reset() {
    rm -f "$T/stub_state" "$T/calls" "$T/last_action" "$T/retry_after" \
          "$T/fail_start" "$T/daemon.pid" "$T/status_mode"
    printf '%s\n' "$1" > "$T/hotspot.conf"
}

tick_at() {
    HOTSPOT_FAKE_NOW="$1" sh "$SCRIPT" tick
}

state() { cat "$T/stub_state" 2>/dev/null || echo off; }

count() { # 统计 calls 中含指定关键字的次数
    if [ -f "$T/calls" ]; then
        awk -v k="$1" 'index($0, k) { n++ } END { print n + 0 }' "$T/calls"
    else
        echo 0
    fi
}

C="SSID=MyAP
PASS=12345678
SLOTS=08:00-12:00"

echo "=== 0. 语法检查 ==="
sh -n "$SCRIPT" 2>&1 && check "POSIX sh 语法" "ok" "ok"

echo "=== 1. 时段内开关 08:00-12:00 ==="
reset "$C"
tick_at 07:59
check "07:59 不开" "off" "$(state)"
tick_at 08:00
check "08:00 开启" "on" "$(state)"
check "输出含 failure reason: 0 仍判成功(last_action=on)" "on" "$(awk '{print $2}' "$T/last_action" 2>/dev/null)"
check "成功后无 retry_after" "no" "$( [ -f "$T/retry_after" ] && echo yes || echo no )"
tick_at 08:01
check "08:01 保持且不重复调用" "1" "$(count start-softap)"
tick_at 11:59
check "11:59 仍开" "on" "$(state)"
tick_at 12:00
check "12:00 关闭" "off" "$(state)"
check "stop 被调用" "1" "$(count stop-softap)"
tick_at 12:01
check "12:01 关闭状态不重复 stop" "1" "$(count stop-softap)"

echo "=== 2. 跨午夜 22:30-07:00 ==="
reset "SSID=MyAP
PASS=12345678
SLOTS=22:30-07:00"
tick_at 22:29
check "22:29 关" "off" "$(state)"
tick_at 22:30
check "22:30 开" "on" "$(state)"
tick_at 00:00
check "00:00 仍开" "on" "$(state)"
tick_at 06:59
check "06:59 仍开" "on" "$(state)"
tick_at 07:00
check "07:00 关" "off" "$(state)"

echo "=== 3. 只开不关 08:00 ==="
reset "SSID=MyAP
PASS=12345678
SLOTS=08:00"
tick_at 07:59
check "07:59 关" "off" "$(state)"
tick_at 08:00
check "08:00 开" "on" "$(state)"
tick_at 23:59
check "23:59 保持开" "on" "$(state)"

echo "=== 4. 多时间段 ==="
reset "SSID=MyAP
PASS=12345678
SLOTS=08:00-09:00, 19:00-20:00"
tick_at 08:30
check "08:30 开" "on" "$(state)"
tick_at 12:00
check "12:00 关" "off" "$(state)"
tick_at 19:00
check "19:00 开" "on" "$(state)"

echo "=== 5. 开启失败重试节流 ==="
reset "$C"
: > "$T/fail_start"
tick_at 08:00
check "失败后仍为关" "off" "$(state)"
c1=$(count start-softap)
check "尝试 3 次" "3" "$c1"
check "写入 retry_after" "yes" "$( [ -f "$T/retry_after" ] && echo yes || echo no )"
tick_at 08:01
check "节流期内不重试" "$c1" "$(count start-softap)"

echo "=== 6. 手动开启的热点不被误关 ==="
reset "$C"
echo on > "$T/stub_state"
tick_at 13:00
check "FORCE_OFF=0 不关手动热点" "on" "$(state)"
reset "SSID=MyAP
PASS=12345678
SLOTS=08:00-12:00
FORCE_OFF=1"
echo on > "$T/stub_state"
tick_at 13:00
check "FORCE_OFF=1 强制关" "off" "$(state)"

echo "=== 7. 状态检测未知时仍能按上下文开关 ==="
reset "$C"
echo unknown > "$T/status_mode"
tick_at 08:00
check "未知状态下首次开启" "1" "$(count start-softap)"
tick_at 08:01
check "未知状态不重复开启" "1" "$(count start-softap)"
tick_at 12:00
check "未知状态按上次动作关闭" "1" "$(count stop-softap)"

echo "=== 8. 配置热更新 ==="
reset "$C"
tick_at 13:00
check "旧配置 13:00 关" "off" "$(state)"
printf '%s\n' "SSID=MyAP" "PASS=12345678" "SLOTS=13:00-14:00" > "$T/hotspot.conf"
tick_at 13:01
check "新配置 13:01 开" "on" "$(state)"

echo "=== 9. 命令参数 ==="
reset "$C"
tick_at 08:00
check "start 传参正确" 'cmd wifi start-softap MyAP wpa2 12345678' "$(grep start-softap "$T/calls" | head -n1)"
check "svc data enable 被调用" "1" "$(count 'svc data enable')"
check "svc wifi disable 被调用" "1" "$(count 'svc wifi disable')"
reset "SSID=MyAP
PASS=12345678
BAND=5
SLOTS=08:00-12:00"
tick_at 08:00
check "BAND=5 追加 -b 5" 'cmd wifi start-softap MyAP wpa2 12345678 -b 5' "$(grep start-softap "$T/calls" | head -n1)"
reset "SSID=MyAP
SLOTS=08:00-12:00"
tick_at 08:00
check "无密码走 open" 'cmd wifi start-softap MyAP open' "$(grep start-softap "$T/calls" | head -n1)"

echo "=== 10. 缺 SSID 不崩 ==="
reset "SLOTS=08:00-12:00"
tick_at 08:00
check "缺 SSID 跳过开启" "off" "$(state)"

echo "=== 11. 状态输出冒烟 ==="
reset "$C"
out=$(HOTSPOT_FAKE_NOW=09:00 sh "$SCRIPT" status 2>&1)
case "$out" in
  *"期望状态 : ON"*) check "status 显示期望 ON" "1" "1" ;;
  *) check "status 显示期望 ON" "1" "0" ;;
esac
out=$(HOTSPOT_FAKE_NOW=09:00 sh "$SCRIPT" test 2>&1)
case "$out" in
  *"detect_state -> "*) check "test 子命令可运行" "1" "1" ;;
  *) check "test 子命令可运行" "1" "0" ;;
esac

echo "=== 12. 守护进程启停 ==="
reset "SSID=MyAP
PASS=12345678
SLOTS=03:00-03:01"
rm -f "$T/daemon.pid"
( PATH=/usr/bin:/bin HOTSPOT_HOME="$T" HOTSPOT_CONF="$T/hotspot.conf" HOTSPOT_FAKE_NOW=20:00 \
  HOTSPOT_INTERVAL=60 HOTSPOT_QUIET=1 sh "$SCRIPT" run >/dev/null 2>&1 & )
i=0
while [ $i -lt 20 ] && [ ! -f "$T/daemon.pid" ]; do
    /bin/sleep 0.1 2>/dev/null || sleep 1
    i=$((i + 1))
done
check "pid 文件已生成" "yes" "$( [ -f "$T/daemon.pid" ] && echo yes || echo no )"
if [ -f "$T/daemon.pid" ]; then
    pid=$(cat "$T/daemon.pid")
    HOTSPOT_QUIET=1 PATH=/usr/bin:/bin sh "$SCRIPT" stop >/dev/null 2>&1
    /bin/sleep 0.3
    if kill -0 "$pid" 2>/dev/null; then check "stop 后进程退出" "no" "yes"; else check "stop 后进程退出" "no" "no"; fi
    check "stop 后 pid 文件移除" "no" "$( [ -f "$T/daemon.pid" ] && echo yes || echo no )"
fi

echo "=== 13. detect 子命令（实测状态探测） ==="
reset "$C"
echo on > "$T/stub_state"
check "detect 状态 on -> on" "on" "$(sh "$SCRIPT" detect)"
echo off > "$T/stub_state"
check "detect 状态 off -> off" "off" "$(sh "$SCRIPT" detect)"
echo unknown > "$T/status_mode"
check "detect 无有效信息 -> unknown" "unknown" "$(sh "$SCRIPT" detect)"
check "detect 不依赖配置文件" "unknown" "$(HOTSPOT_CONF="$T/nope.conf" sh "$SCRIPT" detect)"

rm -rf "$T"
echo
echo "结果: PASS=$PASS FAIL=$FAIL"
[ "$FAIL" = "0" ]
