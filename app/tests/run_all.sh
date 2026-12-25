#!/bin/sh
# App 全量本机验证：Java 逻辑单测 + 面板 JS 逻辑测试 + 生成配置的 shell 集成测试
set -u
APP=$(cd "$(dirname "$0")/.." && pwd)
ROOT=$(cd "$APP/.." && pwd)
JDK=${JAVA_HOME:-$HOME/.workbuddy/binaries/android-tools/jdk-17.0.21+9}
JAVAC=$JDK/bin/javac
JAVA=$JDK/bin/java
T=$(mktemp -d)
FAILALL=0

echo "=== 1. Java 逻辑单测 ==="
mkdir -p "$APP/build/tests"
if ! "$JAVAC" -encoding UTF-8 -d "$APP/build/tests" \
        "$APP/java/com/hotspot/sched/Logic.java" "$APP/tests/LogicTest.java"; then
    echo "FAIL javac 编译 Logic/LogicTest"
    exit 1
fi
if ! "$JAVA" -cp "$APP/build/tests" com.hotspot.sched.LogicTest "$T/app.conf" "$T/app_keep.conf"; then
    FAILALL=$((FAILALL + 1))
fi

echo
echo "=== 1b. 运营商 App 页面解析单测 ==="
if ! "$JAVAC" -encoding UTF-8 -d "$APP/build/tests" \
        "$APP/java/com/hotspot/sched/CarrierPageParser.java" "$APP/tests/CarrierPageParserTest.java"; then
    echo "FAIL javac 编译 CarrierPageParser/CarrierPageParserTest"
    exit 1
fi
if ! "$JAVA" -cp "$APP/build/tests" com.hotspot.sched.CarrierPageParserTest; then
    FAILALL=$((FAILALL + 1))
fi

echo
echo "=== 1c. DoH 报文编解码单测 ==="
if ! "$JAVAC" -encoding UTF-8 -d "$APP/build/tests" \
        "$APP/java/com/hotspot/sched/Doh.java" \
        "$APP/java/com/hotspot/sched/TlsHttp.java" \
        "$APP/tests/DohTest.java"; then
    echo "FAIL javac 编译 Doh/TlsHttp/DohTest"
    exit 1
fi
if ! "$JAVA" -cp "$APP/build/tests" com.hotspot.sched.DohTest; then
    FAILALL=$((FAILALL + 1))
fi

echo
echo "=== 2. 面板 JS 逻辑测试 ==="
if ! node "$APP/tests/logic.test.js"; then
    FAILALL=$((FAILALL + 1))
fi

echo
echo "=== 3. App 生成的 conf 接入调度脚本（桩环境） ==="
STUB="$ROOT/test/stub"
SCHED="$ROOT/hotspot_schedule.sh"
export PATH="$STUB:$PATH"
export HOTSPOT_HOME="$T/home" HOTSPOT_CONF="$T/home/hotspot.conf" HOTSPOT_QUIET=1
mkdir -p "$HOTSPOT_HOME"
PASS=0
FAIL=0

check() {
    if [ "$2" = "$3" ]; then
        PASS=$((PASS + 1)); printf 'ok   %s\n' "$1"
    else
        FAIL=$((FAIL + 1)); printf 'FAIL %s (期望 %s, 实际 %s)\n' "$1" "$2" "$3"
    fi
}
tick_at() { HOTSPOT_FAKE_NOW="$1" sh "$SCHED" tick; }
state() { cat "$HOTSPOT_HOME/stub_state" 2>/dev/null || echo off; }
count() {
    if [ -f "$HOTSPOT_HOME/calls" ]; then
        awk -v k="$1" 'index($0, k) { n++ } END { print n + 0 }' "$HOTSPOT_HOME/calls"
    else
        echo 0
    fi
}
reset_with() {
    rm -f "$HOTSPOT_HOME/stub_state" "$HOTSPOT_HOME/calls" "$HOTSPOT_HOME/last_action" \
          "$HOTSPOT_HOME/retry_after" "$HOTSPOT_HOME/status_mode"
    cp "$1" "$HOTSPOT_CONF"
}

# conf1: SSID=IT-AP, PASS=12345678, SLOTS=08:00-12:00, 22:30-07:00
reset_with "$T/app.conf"
tick_at 07:00
check "07:00 关" "off" "$(state)"
tick_at 08:30
check "08:30 开" "on" "$(state)"
check "SSID/密码透传" "cmd wifi start-softap IT-AP wpa2 12345678" "$(grep start-softap "$HOTSPOT_HOME/calls" | head -n1)"
tick_at 12:30
check "12:30 关" "off" "$(state)"
tick_at 22:30
check "22:30 开(跨午夜)" "on" "$(state)"
tick_at 00:30
check "00:30 仍开" "on" "$(state)"
tick_at 07:00
check "次日 07:00 关" "off" "$(state)"

# conf2: SSID=My AP=1（空格与等号）, BAND=5, SLOTS=08:00-12:00, 20:00
reset_with "$T/app_keep.conf"
tick_at 19:59
check "19:59 关" "off" "$(state)"
tick_at 20:00
check "20:00 只开型开启" "on" "$(state)"
check "SSID 含空格等号透传" "cmd wifi start-softap My AP=1 wpa2 12345678 -b 5" "$(grep start-softap "$HOTSPOT_HOME/calls" | head -n1)"
tick_at 23:59
check "23:59 保持开" "on" "$(state)"
tick_at 07:59
check "只开型次日 07:59 关(未到点)" "off" "$(state)"

echo "集成: PASS=$PASS FAIL=$FAIL"
[ "$FAIL" = "0" ] || FAILALL=$((FAILALL + 1))
rm -rf "$T"

echo
if [ "$FAILALL" != "0" ]; then
    echo "总结果: 有失败项"
    exit 1
fi
echo "总结果: 全部通过"
