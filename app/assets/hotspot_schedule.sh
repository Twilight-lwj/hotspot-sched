#!/system/bin/sh
# hotspot_schedule.sh v1.1
# 定时开启/关闭 Android 热点（需 root，Android 11+）
# 用法: hotspot_schedule.sh {run|tick|on|off|status|test|stop}
#   run    - 守护进程模式（按配置时间段自动开关）
#   tick   - 执行一次调度判断
#   on/off - 立即开启/关闭热点
#   status - 查看配置、期望状态、实测状态
#   detect - 只输出实测状态（on/off/unknown）
#   test   - 诊断打印（命令输出原样输出，排错用）
# 环境变量:
#   HOTSPOT_HOME       数据目录，默认 /data/local/hotspot_sched
#   HOTSPOT_CONF       配置文件路径，默认 $HOTSPOT_HOME/hotspot.conf
#   HOTSPOT_FAKE_NOW   "HH:MM" 覆盖当前时间（仅测试用）

set -u

BASE="${HOTSPOT_HOME:-/data/local/hotspot_sched}"
CONF="${HOTSPOT_CONF:-$BASE/hotspot.conf}"
STATE="$BASE/state"
LAST="$BASE/last_action"
LOG="$BASE/hotspot.log"
PIDF="$BASE/daemon.pid"
INTERVAL="${HOTSPOT_INTERVAL:-20}"
LOG_MAX=262144

# ---------- 日志 ----------
log() {
    [ "${HOTSPOT_QUIET:-0}" = "1" ] && return 0
    _msg="[$(date '+%Y-%m-%d %H:%M:%S')] $*"
    printf '%s\n' "$_msg"
    if [ -d "$BASE" ] && [ -w "$BASE" ]; then
        printf '%s\n' "$_msg" >> "$LOG" 2>/dev/null || :
        _sz=$(wc -c < "$LOG" 2>/dev/null | tr -d ' \t\r\n')
        if [ "${_sz:-0}" -gt "$LOG_MAX" ] 2>/dev/null; then
            tail -n 500 "$LOG" > "$LOG.tmp" 2>/dev/null && mv "$LOG.tmp" "$LOG" 2>/dev/null || :
        fi
    fi
}

# 多行输出压成单行短文本，便于写日志
compact_out() {
    printf '%s\n' "$1" | tr -d '\r' | grep -v '^[[:space:]]*$' | tail -n 2 | tr '\n' ' ' | sed 's/  */ /g; s/^ //; s/ $//' | cut -c1-240
}

# 是否为明确的失败输出（注意: cmd wifi 成功时也会打印 "failure reason: 0"，不能匹配裸 fail）
out_is_error() {
    printf '%s\n' "$1" | grep -qiE 'failed to start|exception|unknown command|invalid (argument|command|option)|permission denial|not allowed|denied|error:'
}

# ---------- 配置 ----------
load_conf() {
    SSID=""
    PASS=""
    BAND=""
    SLOTS=""
    DATA_ENABLE="1"
    DISABLE_WIFI="1"
    FORCE_OFF="0"
    [ -f "$CONF" ] || return 1
    while IFS='=' read -r _k _v || [ -n "$_k" ]; do
        _k=$(printf '%s' "$_k" | tr -d ' \t\r')
        case "$_k" in ''|\#*) continue ;; esac
        _v=$(printf '%s' "$_v" | tr -d '\r')
        _v=$(printf '%s' "$_v" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')
        case "$_v" in
            \"*\") _v=${_v#\"}; _v=${_v%\"} ;;
        esac
        case "$_k" in
            SSID) SSID=$_v ;;
            PASS) PASS=$_v ;;
            BAND) BAND=$_v ;;
            SLOTS) SLOTS=$_v ;;
            DATA_ENABLE) DATA_ENABLE=$_v ;;
            DISABLE_WIFI) DISABLE_WIFI=$_v ;;
            FORCE_OFF) FORCE_OFF=$_v ;;
        esac
    done < "$CONF"
    return 0
}

# ---------- 时间工具 ----------
# to_min "HH:MM" -> 分钟数，非法返回 1
to_min() {
    _t=$1
    case "$_t" in
        [0-2][0-9]:[0-5][0-9]) ;;
        *) return 1 ;;
    esac
    _h=${_t%%:*}
    _m=${_t#*:}
    _h=$(printf '%s' "$_h" | sed 's/^0*//'); [ -n "$_h" ] || _h=0
    _m=$(printf '%s' "$_m" | sed 's/^0*//'); [ -n "$_m" ] || _m=0
    [ "$_h" -le 23 ] && [ "$_m" -le 59 ] || return 1
    echo $(( _h * 60 + _m ))
}

# 当前 "HH:MM"
now_hm() {
    if [ -n "${HOTSPOT_FAKE_NOW:-}" ]; then
        printf '%s\n' "$HOTSPOT_FAKE_NOW"
    else
        date +%H:%M
    fi
}

# slot_on "HH:MM-HH:MM"|"HH:MM"  now_min
# 区间左闭右开；起始>结束 视为跨午夜；无结束符表示「到点后保持开启」
slot_on() {
    _slot=$1
    _now=$2
    case "$_slot" in
        *-*)
            _s=${_slot%%-*}
            _e=${_slot#*-}
            ;;
        *)
            _s=$_slot
            _e=""
            ;;
    esac
    _sm=$(to_min "$_s") || return 1
    if [ -z "$_e" ]; then
        [ "$_now" -ge "$_sm" ]
        return $?
    fi
    _em=$(to_min "$_e") || return 1
    if [ "$_sm" -lt "$_em" ]; then
        [ "$_now" -ge "$_sm" ] && [ "$_now" -lt "$_em" ]
    elif [ "$_sm" -gt "$_em" ]; then
        [ "$_now" -ge "$_sm" ] || [ "$_now" -lt "$_em" ]
    else
        return 1
    fi
}

# 按 SLOTS 判断当前期望状态: 1=应开 0=应关
desired_state() {
    _now=$1
    _want=0
    _old_ifs=$IFS
    IFS=' ,'
    set -f
    # shellcheck disable=SC2086
    for _slot in $SLOTS; do
        [ -n "$_slot" ] || continue
        if slot_on "$_slot" "$_now"; then
            _want=1
            break
        fi
    done
    set +f
    IFS=$_old_ifs
    echo "$_want"
}

# ---------- 状态检测 ----------
# 输出: on | off | unknown
detect_state() {
    _s=$(cmd wifi status 2>/dev/null || true)
    case "$_s" in
        *"SoftAp is started"*|*"SoftAP is started"*|*"SoftAp is enabled"*|*"SoftAP is enabled"*|*"SoftAp state: ENABLED"*|*"SoftAp is started successfully"*|*"SoftAp is running"*|*"SoftAP is running"*)
            echo on; return 0 ;;
        *"SoftAp is stopped"*|*"SoftAP is stopped"*|*"SoftAp is not started"*|*"SoftAp is disabled"*|*"SoftAp state: DISABLED"*|*"SoftAp is not enabled"*|*"SoftAp is not running"*|*"SoftAP is not running"*)
            echo off; return 0 ;;
    esac
    # 现代 AOSP 的 cmd wifi status 不含热点信息，真实状态在 dumpsys wifi 的
    # "Dump of SoftApManager" 段（只在热点启动期间存在）
    _d=$(dumpsys wifi 2>/dev/null || true)
    case "$_d" in
        *"Dump of SoftApManager"*)
            _m=$(printf '%s\n' "$_d" | grep -E 'current StateMachine mode:' | head -n 1 | sed 's/.*: *//')
            case "$_m" in
                *Idle*|*Stopped*|*Stopping*|*Failed*|*Error*) echo off; return 0 ;;
                *Started*|*Enabled*|*Active*) echo on; return 0 ;;
            esac
            case "$_d" in
                *"mIfaceIsUp: true"*) echo on; return 0 ;;
                *"mIfaceIsUp: false"*) echo off; return 0 ;;
            esac
            echo on; return 0 ;;
    esac
    if [ -n "$_d" ]; then
        case "$_d" in
            *WifiService*|*WifiController*|*ClientModeImpl*|*WifiStateMachine*|*WifiInjector*|*WifiApConfigStore*|*WifiMetrics*|*WifiLockManager*)
                echo off; return 0 ;;
        esac
    fi
    echo unknown
}

# 失败重试节流，避免每 tick 刷日志
should_retry() {
    if [ -f "$BASE/retry_after" ]; then
        _ra=$(tr -d ' \n\r' < "$BASE/retry_after" 2>/dev/null)
        if [ -n "$_ra" ] && [ "$(date +%s)" -lt "$_ra" ] 2>/dev/null; then
            return 1
        fi
    fi
    return 0
}

set_retry() {
    mkdir -p "$BASE" 2>/dev/null
    echo $(( $(date +%s) + $1 )) > "$BASE/retry_after" 2>/dev/null || :
}

last_action() {
    if [ -f "$LAST" ]; then
        _v=$(tail -n 1 "$LAST" 2>/dev/null | awk '{print $2}')
        case "$_v" in on|off) echo "$_v"; return 0 ;; esac
    fi
    echo none
}

write_last() {
    mkdir -p "$BASE" 2>/dev/null
    echo "$(date +%s) $1" > "$LAST" 2>/dev/null || :
}

# ---------- 热点控制 ----------
do_on() {
    load_conf || { log "缺少配置文件: $CONF"; return 1; }
    if [ -z "$SSID" ]; then
        log "配置缺少 SSID，无法开启热点"
        return 1
    fi
    if [ "$(detect_state)" = "on" ]; then
        log "热点已处于开启状态"
        return 0
    fi
    # 频段只接受 2/5/any，其它值不下发 -b（避免逗号/中文等让参数非法）
    case "$BAND" in
        2|5|any) ;;
        *) BAND="" ;;
    esac
    if [ "$DATA_ENABLE" = "1" ]; then
        svc data enable >/dev/null 2>&1 || log "svc data enable 失败(忽略)"
    fi
    if [ "$DISABLE_WIFI" = "1" ]; then
        svc wifi disable >/dev/null 2>&1 || :
        sleep 1
    fi
    if ! command -v cmd >/dev/null 2>&1; then
        log "系统缺少 cmd 命令（需要 Android 11+）"
        return 1
    fi
    _i=1
    _ok=0
    while [ "$_i" -le 3 ]; do
        if [ -n "$PASS" ]; then
            if [ -n "$BAND" ]; then
                _out=$(cmd wifi start-softap "$SSID" wpa2 "$PASS" -b "$BAND" 2>&1); _rc=$?
            else
                _out=$(cmd wifi start-softap "$SSID" wpa2 "$PASS" 2>&1); _rc=$?
            fi
        else
            if [ -n "$BAND" ]; then
                _out=$(cmd wifi start-softap "$SSID" open -b "$BAND" 2>&1); _rc=$?
            else
                _out=$(cmd wifi start-softap "$SSID" open 2>&1); _rc=$?
            fi
        fi
        # 以退出码为准；输出只匹配明确错误（成功输出含 "failure reason: 0"）
        if [ "$_rc" = "0" ] && ! out_is_error "$_out"; then
            log "开启热点命令已执行: $(compact_out "$_out")"
            _ok=1
            break
        fi
        log "开启热点失败(第${_i}次 rc=${_rc}): $(compact_out "$_out")"
        # 部分 ROM 返回非 0 但热点已实际开启，以状态检测兜底
        sleep 1
        if [ "$(detect_state)" = "on" ]; then
            log "热点已开启（命令返回 rc=${_rc}，按状态检测判定成功）"
            _ok=1
            break
        fi
        _i=$((_i + 1))
        [ "$_i" -le 3 ] && sleep 2
    done
    if [ "$_ok" != "1" ]; then
        log "开启热点失败，已重试 3 次"
        return 1
    fi
    # 轮询等待热点就绪（部分 ROM 异步拉起 SoftAP）
    _st=$(detect_state)
    _n=0
    while [ "$_st" != "on" ] && [ "$_n" -lt 5 ]; do
        sleep 1
        _st=$(detect_state)
        _n=$((_n + 1))
    done
    case "$_st" in
        off) log "警告: 命令已发出但检测到热点仍为关闭，请检查系统限制" ;;
        on) log "热点已开启" ;;
        *) log "热点状态未知（以命令结果为准）" ;;
    esac
    return 0
}

do_off() {
    load_conf || { log "缺少配置文件: $CONF"; return 1; }
    if ! command -v cmd >/dev/null 2>&1; then
        log "系统缺少 cmd 命令（需要 Android 11+）"
        return 1
    fi
    _out=$(cmd wifi stop-softap 2>&1); _rc=$?
    if [ "$_rc" != "0" ] || out_is_error "$_out"; then
        log "关闭热点失败(rc=${_rc}): $(compact_out "$_out")"
        return 1
    fi
    log "关闭热点命令已执行: $(compact_out "$_out")"
    return 0
}

# ---------- 调度 ----------
tick() {
    if ! load_conf; then
        log "缺少配置文件: $CONF"
        return 1
    fi
    _hm=$(now_hm)
    _now=$(to_min "$_hm") || { log "时间格式异常: $_hm"; return 1; }
    _want=$(desired_state "$_now")
    _cur=$(detect_state)
    _last=$(last_action)

    if [ "$_want" = "1" ]; then
        if [ "$_cur" = "off" ] || { [ "$_cur" = "unknown" ] && [ "$_last" != "on" ]; }; then
            should_retry || return 0
            log "进入开启时段 $_hm (当前状态: $_cur)"
            if do_on; then
                write_last on
                rm -f "$BASE/retry_after" 2>/dev/null
            else
                set_retry 120
            fi
        elif [ "$_cur" = "on" ] && [ "$_last" != "on" ]; then
            write_last on
        fi
    else
        if [ "$_cur" = "on" ] && { [ "$_last" = "on" ] || [ "$FORCE_OFF" = "1" ]; }; then
            should_retry || return 0
            log "离开开启时段 $_hm (当前状态: $_cur)"
            if do_off; then
                write_last off
                rm -f "$BASE/retry_after" 2>/dev/null
            else
                set_retry 120
            fi
        elif [ "$_cur" = "unknown" ] && [ "$_last" = "on" ]; then
            should_retry || return 0
            log "离开开启时段 $_hm (状态未知，按上次动作关闭)"
            if do_off; then
                write_last off
                rm -f "$BASE/retry_after" 2>/dev/null
            else
                set_retry 120
            fi
        elif [ "$_cur" = "off" ] && [ "$_last" != "off" ]; then
            write_last off
        fi
    fi
    return 0
}

cmd_run() {
    mkdir -p "$BASE" 2>/dev/null
    if [ -f "$PIDF" ]; then
        _pid=$(cat "$PIDF" 2>/dev/null)
        if [ -n "$_pid" ] && kill -0 "$_pid" 2>/dev/null; then
            log "守护进程已在运行 (pid $_pid)"
            return 0
        fi
    fi
    echo $$ > "$PIDF"
    log "守护进程启动 pid=$$ 配置=$CONF"
    _stop=0
    trap '_stop=1' INT TERM HUP
    while [ "$_stop" = "0" ]; do
        tick
        [ "$_stop" = "0" ] || break
        # 后台 sleep + wait，保证收到信号立即响应（不用等整段 sleep 结束）
        sleep "$INTERVAL" &
        wait $!
    done
    log "守护进程退出"
    rm -f "$PIDF"
    exit 0
}

cmd_stop() {
    if [ -f "$PIDF" ]; then
        _pid=$(cat "$PIDF" 2>/dev/null)
        if [ -n "$_pid" ] && kill -0 "$_pid" 2>/dev/null; then
            kill "$_pid" 2>/dev/null
            _n=0
            while [ "$_n" -lt 15 ] && kill -0 "$_pid" 2>/dev/null; do
                sleep 0.2
                _n=$((_n + 1))
            done
            kill -9 "$_pid" 2>/dev/null || :
            rm -f "$PIDF"
            log "已停止守护进程 pid=$_pid"
        else
            rm -f "$PIDF"
            echo "守护进程未运行"
        fi
    else
        echo "守护进程未运行"
    fi
}

cmd_status() {
    load_conf || { echo "配置文件不存在: $CONF"; return 1; }
    _hm=$(now_hm)
    _now=$(to_min "$_hm") || _now=0
    echo "配置文件 : $CONF"
    echo "当前时间 : $_hm"
    echo "时间段   : ${SLOTS:-<空>}"
    echo "SSID     : ${SSID:-<空>}"
    echo "密码     : $( [ -n "$PASS" ] && echo '<已设置>' || echo '<无(开放热点)>' )"
    echo "BAND     : ${BAND:-<自动>}"
    echo "期望状态 : $( [ "$(desired_state "$_now")" = "1" ] && echo ON || echo OFF )"
    echo "实测状态 : $(detect_state)"
    echo "上次动作 : $(last_action)"
    if [ -f "$PIDF" ] && kill -0 "$(cat "$PIDF" 2>/dev/null)" 2>/dev/null; then
        echo "守护进程 : 运行中 (pid $(cat "$PIDF"))"
    else
        echo "守护进程 : 未运行"
    fi
}

cmd_test() {
    echo "== cmd wifi status =="
    cmd wifi status 2>&1 | head -n 20
    echo "== softap 相关 =="
    dumpsys wifi 2>/dev/null | grep -iE 'soft ?ap' | head -n 5
    echo "== 命令可用性 =="
    for _c in cmd svc dumpsys ip; do
        command -v "$_c" >/dev/null 2>&1 && echo "$_c: 可用" || echo "$_c: 缺失"
    done
    echo "== 当前检测结果 =="
    echo "detect_state -> $(detect_state)"
}

case "${1:-}" in
    run)    cmd_run ;;
    tick)   tick ;;
    on)     do_on ;;
    off)    do_off ;;
    status) cmd_status ;;
    detect) detect_state ;;
    test)   cmd_test ;;
    stop)   cmd_stop ;;
    *)
        echo "用法: $0 {run|tick|on|off|status|detect|test|stop}"
        exit 2
        ;;
esac
