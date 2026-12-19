#!/system/bin/sh
# Auto Input - 公共函数库（被 daemon.sh / test_input.sh 引用）

CONF=/data/adb/auto_input
LOG="$CONF/daemon.log"

mkdir -p "$CONF" 2>/dev/null

log() {
    echo "[$(date '+%m-%d %H:%M:%S')] $*" >> "$LOG" 2>/dev/null
}

# 读取配置项：get_conf 文件名 默认值
get_conf() {
    local v=""
    [ -f "$CONF/$1" ] && v=$(cat "$CONF/$1" 2>/dev/null)
    [ -z "$v" ] && v="$2"
    printf '%s' "$v"
}

# 首次使用：把旧版模块目录里的配置迁移过来
migrate_conf() {
    local old="$1/config"
    [ -d "$old" ] || return 0
    [ -f "$CONF/pkg.txt" ] && return 0
    [ -f "$old/pkg.txt" ] && cp -f "$old/pkg.txt" "$CONF/pkg.txt" 2>/dev/null
    [ -f "$old/input.txt" ] && cp -f "$old/input.txt" "$CONF/input.txt" 2>/dev/null
    [ -f "$old/status" ] && cp -f "$old/status" "$CONF/status" 2>/dev/null
    log "config migrated from $old"
}

# 一次性迁移：把旧的默认顺序（先等待后脚本）改成新默认（先脚本后等待）
migrate_order() {
    local marker="$CONF/.order_v2" cur
    [ -f "$marker" ] && return 0

    cur=$(cat "$CONF/order.txt" 2>/dev/null | tr -d '\r\n')
    if [ -z "$cur" ] || [ "$cur" = "wait_first" ]; then
        echo "script_first" > "$CONF/order.txt" 2>/dev/null
        log "order migrated -> script_first"
    fi
    : > "$marker" 2>/dev/null
}

# 包名合法性校验
is_valid_pkg() {
    echo "$1" | grep -qE '^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$'
}

# 获取当前前台应用包名
#
# 这里原来第一顺位就是 dumpsys activity activities（全量输出）：前台是短视频/IM
# 这类重应用时，单次输出能到几 MB、耗时数秒，而 daemon 每 1~2 秒就要问一次。
# 反复 dump 会把 system_server 的 dump 锁占满，表现就是「一进目标应用整机卡死」。
# 现在改成：先问 window（输出小一个量级），拿不到才退回 activity 全量；
# 每条 dump 都套 timeout，单次卡住也不会把 daemon 挂在里面；结果缓存 2 秒，
# 触发灵敏度不变但 dump 频率再降一半。
FG_CACHE_PKG=""
FG_CACHE_TS=0

# 从一行 dumpsys 输出里抠出包名。
# 兼容几种写法：
#   mCurrentFocus=Window{8f2a1 u0 com.netease.cloudmusic/com.netease...MainActivity}
#   topResumedActivity=ActivityRecord{... u0 com.netease.cloudmusic/.MainActivity t123}
#   ACTIVITY com.netease.cloudmusic/.activity.MainActivity pid=1234
parse_pkg_line() {
    sed -nE \
        -e 's/.*[[:space:]]u[0-9]+[[:space:]]+([A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+)\/[^ ]*.*/\1/p' \
        -e 's/.*ACTIVITY[[:space:]]+([A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+)\/[^ ]*.*/\1/p' \
        | head -n 1
}

get_foreground_pkg() {
    local pkg="" now

    now=$(date +%s 2>/dev/null)
    [ -z "$now" ] && now=0
    if [ -n "$FG_CACHE_PKG" ] && [ $((now - FG_CACHE_TS)) -lt 2 ]; then
        printf '%s' "$FG_CACHE_PKG"
        return 0
    fi

    # 1) dumpsys window：输出最小，绝大多数 ROM 够用
    pkg=$(timeout 3 dumpsys window 2>/dev/null \
        | grep -m1 'mCurrentFocus' | parse_pkg_line)

    # 2) 兜底 1：activity activities（新旧字段名都试）
    if ! is_valid_pkg "$pkg"; then
        pkg=$(timeout 5 dumpsys activity activities 2>/dev/null \
            | grep -m1 -E 'topResumedActivity|mResumedActivity' | parse_pkg_line)
    fi

    # 3) 兜底 2：activity top（部分 ColorOS/realme 上前两种字段都取不到）
    if ! is_valid_pkg "$pkg"; then
        pkg=$(timeout 5 dumpsys activity top 2>/dev/null \
            | grep -m1 'ACTIVITY' | parse_pkg_line)
    fi

    # 4) 兜底 3：dumpsys activity recents 的顶部任务
    if ! is_valid_pkg "$pkg"; then
        pkg=$(timeout 5 dumpsys activity recents 2>/dev/null \
            | grep -m1 -E 'Recent #0|realActivity' \
            | sed -nE 's/.*realActivity=[A-Za-z0-9_]*\/([A-Za-z0-9_.]+)\/.*/\1/p' | head -n 1)
    fi

    if ! is_valid_pkg "$pkg"; then
        pkg=""
    fi

    FG_CACHE_PKG="$pkg"
    FG_CACHE_TS="$now"
    printf '%s' "$pkg"
}

# 判断包名是否在监听列表中
is_target() {
    local pkg="$1" t
    [ -f "$CONF/pkg.txt" ] || return 1
    while IFS= read -r t; do
        t=$(printf '%s' "$t" | tr -d '\r' | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')
        [ -z "$t" ] && continue
        [ "$t" = "$pkg" ] && return 0
    done < "$CONF/pkg.txt"
    return 1
}

# 前台包名“噪音”：输入法、系统 UI、权限弹窗等
# 出现它们并不代表用户离开了目标应用，不能因此重置触发状态
is_noise_pkg() {
    case "$1" in
        ''|android) return 0 ;;
        com.android.systemui|com.oplus.systemui|com.coloros.systemui) return 0 ;;
        *permissioncontroller*) return 0 ;;
        com.android.packageinstaller) return 0 ;;
        *inputmethod*|*InputMethod*) return 0 ;;
        com.android.adbkeyboard|*AdbKeyboard*) return 0 ;;
        com.oplus.notificationmanager|com.coloros.notification*) return 0 ;;
    esac
    return 1
}

# 进程是否真的活着（僵尸进程 / 已退出都算死）
proc_alive() {
    local p="$1" st
    [ -n "$p" ] || return 1
    [ -d "/proc/$p" ] || return 1
    st=$(sed -n 's/^.*) \(.\).*/\1/p' "/proc/$p/stat" 2>/dev/null)
    [ "$st" = "Z" ] && return 1
    return 0
}

# 读一个「路径类」配置（去空白/换行）
get_path_conf() {
    local v
    v=$(get_conf "$1" "")
    v=$(printf '%s' "$v" | tr -d '\r' | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')
    printf '%s' "$v"
}

# 读脚本路径配置（去空白/换行）
get_script_path() {
    get_path_conf script_path.txt
}

# ---------- 独立脚本触发（打开应用时执行） ----------
#
# 与「填内容」那条链完全解耦：不读 input.txt、不喂 stdin、不做屏幕输入，
# 只是把配置好的脚本在后台跑一遍。日志与脚本输出统一进 script.log，
# 方便用户在一个地方看「到底跑了没、报了什么错」。
#
# 同一时刻只允许同一个 tag 跑一份：上一次还没结束就跳过本次，
# 否则进入应用来回切几次就会堆起一堆同样的脚本把机器拖住。

trigger_alive() {
    local pidf="$1" sp="$2" p
    p=$(read_pid "$pidf")
    [ -n "$p" ] || return 1
    pid_matches "$p" "$sp"
}

run_detached_script() {
    local tag="$1" sp="$2"
    local slog="$CONF/script.log"
    local pidf="$CONF/run/trigger_$tag.pid"

    if [ -z "$sp" ]; then
        log "trigger[$tag]: 未配置脚本路径，跳过"
        return 0
    fi
    if [ ! -f "$sp" ]; then
        log "trigger[$tag]: 脚本不存在 $sp"
        return 0
    fi
    if trigger_alive "$pidf" "$sp"; then
        log "trigger[$tag]: 上一次还在跑（pid=$(read_pid "$pidf")），本次跳过"
        return 0
    fi

    mkdir -p "$CONF/run" 2>/dev/null
    # 日志超 256KB 先裁一刀，避免长期跑把 /data 撑满
    if [ -f "$slog" ]; then
        local sz
        sz=$(wc -c < "$slog" 2>/dev/null | tr -d ' ')
        if [ -n "$sz" ] && [ "$sz" -gt 262144 ]; then
            tail -n 300 "$slog" > "$slog.tmp" 2>/dev/null && mv -f "$slog.tmp" "$slog" 2>/dev/null
        fi
    fi
    echo "===== $(date '+%m-%d %H:%M:%S') trigger[$tag] 执行 $sp =====" >> "$slog" 2>/dev/null

    if command -v setsid >/dev/null 2>&1; then
        setsid sh "$sp" </dev/null >> "$slog" 2>&1 &
    else
        nohup sh "$sp" </dev/null >> "$slog" 2>&1 &
    fi
    echo "$!" > "$pidf" 2>/dev/null
    log "trigger[$tag]: 已启动 $sp（pid=$!，输出见 script.log）"
    return 0
}

# 执行用户指定的 sh 脚本（同步：等脚本整段跑完才返回）
run_user_script() {
    local sp
    sp=$(get_script_path)
    if [ -z "$sp" ]; then
        log "no script path configured, skip"
        return 0
    fi
    if [ -f "$sp" ]; then
        log "run script: $sp"
        sh "$sp" >> "$LOG" 2>&1
        log "script exit code: $?"
    else
        log "script not found: $sp"
    fi
}

# 执行用户脚本（异步 + 执行完保持存活）
# 脚本里的命令跑完后进程不退出，等预输入全部完成后由 release_user_script 放行
SCRIPT_HOLD_PID=""
run_user_script_hold() {
    local sp
    sp=$(get_script_path)
    SCRIPT_HOLD_PID=""

    if [ -z "$sp" ]; then
        log "no script path configured, skip"
        return 0
    fi
    if [ ! -f "$sp" ]; then
        log "script not found: $sp"
        return 0
    fi

    rm -f "$CONF/.script_release" "$CONF/.script_child" "$CONF/.script_hold_pid" 2>/dev/null
    log "run script（执行完不退出，等输入完成）: $sp"

    (
        holder="${DAEMON_PID:-0}"
        sh "$sp" >> "$LOG" 2>&1 &
        child=$!
        echo "$child" > "$CONF/.script_child" 2>/dev/null
        wait "$child"
        rc=$?
        log "script body exit=$rc | 脚本进程保持存活，等输入完成后再退出"

        n=0
        while [ ! -f "$CONF/.script_release" ]; do
            sleep 0.5
            n=$((n + 1))
            # 每 10 秒确认一次 daemon 还在，daemon 挂了就不必一直挂着
            if [ $((n % 20)) -eq 0 ] && [ "$holder" != "0" ]; then
                if ! proc_alive "$holder"; then
                    log "daemon 已退出，脚本进程随之退出"
                    break
                fi
            fi
            if [ "$n" -ge 1200 ]; then
                log "保持存活超过 600s，自动退出"
                break
            fi
        done
        log "脚本进程退出（输入已完成）"
        exit 0
    ) &

    SCRIPT_HOLD_PID=$!
    echo "$SCRIPT_HOLD_PID" > "$CONF/.script_hold_pid" 2>/dev/null
    log "script holder pid=$SCRIPT_HOLD_PID（脚本执行完会继续存活）"
    return 0
}

# 输入完成后放行脚本进程：先让它自然退出，超时再强制结束
release_user_script() {
    local p child n=0
    p="$SCRIPT_HOLD_PID"
    [ -z "$p" ] && p=$(cat "$CONF/.script_hold_pid" 2>/dev/null | tr -d '\r\n')
    if [ -z "$p" ]; then
        return 0
    fi

    log "输入已完成，释放脚本进程 pid=$p"
    : > "$CONF/.script_release" 2>/dev/null

    while [ "$n" -lt 10 ]; do
        proc_alive "$p" || break
        sleep 0.3
        n=$((n + 1))
    done

    if proc_alive "$p"; then
        # 脚本本体还在长跑：先收掉脚本本体，再收 holder
        child=$(cat "$CONF/.script_child" 2>/dev/null | tr -d '\r\n')
        if [ -n "$child" ] && proc_alive "$child"; then
            log "结束脚本本体 pid=$child"
            kill -TERM "$child" 2>/dev/null
            sleep 1
            proc_alive "$child" && kill -9 "$child" 2>/dev/null
        fi
        sleep 1
        if proc_alive "$p"; then
            kill -TERM "$p" 2>/dev/null
            sleep 0.5
            proc_alive "$p" && kill -9 "$p" 2>/dev/null
        fi
        log "脚本进程已强制结束"
    else
        log "脚本进程已正常退出"
    fi

    SCRIPT_HOLD_PID=""
    rm -f "$CONF/.script_release" "$CONF/.script_child" "$CONF/.script_hold_pid" 2>/dev/null
    return 0
}

# ---------- 输入相关 ----------

# 定位 input 命令（守护进程 PATH 可能不完整，必须兜底到绝对路径）
INPUT_BIN=""
resolve_input() {
    if [ -n "$INPUT_BIN" ] && { [ "$INPUT_BIN" = "input" ] || [ -x "$INPUT_BIN" ]; }; then
        printf '%s' "$INPUT_BIN"
        return 0
    fi
    if command -v input >/dev/null 2>&1; then
        INPUT_BIN="input"
    elif [ -x /system/bin/input ]; then
        INPUT_BIN="/system/bin/input"
    else
        INPUT_BIN=""
    fi
    printf '%s' "$INPUT_BIN"
}

# 是否安装了 ADBKeyboard（可输入中文）
ADBKB=""
has_adbkeyboard() {
    if [ -z "$ADBKB" ]; then
        if pm list packages 2>/dev/null | grep -q 'com.android.adbkeyboard'; then
            ADBKB=1
        else
            ADBKB=0
        fi
    fi
    [ "$ADBKB" = "1" ]
}

# 发送单行文本：优先 input text，失败则用 ADBKeyboard 广播
send_line() {
    local text="$1" idx="$2" bin rc out b64

    bin=$(resolve_input)
    if [ -z "$bin" ]; then
        log "input[$idx] FAIL: 找不到 input 命令"
        return 1
    fi

    # 策略 1：input text（引号整体传参，命令行内空格无需转义）
    # 套 timeout：input 在系统繁忙时可能长时间不返回，卡住就会把整个触发流程挂在
    # 那一条上（后面每条都发不出去，用户看起来就是"卡死了"）。
    out=$(timeout 10 "$bin" text "$text" </dev/null 2>&1)
    rc=$?
    if [ "$rc" -eq 0 ] && [ -z "$out" ]; then
        log "input[$idx] ok(text): $text"
        return 0
    fi
    log "input[$idx] text 返回 rc=$rc out=$out"

    # 策略 2：ADBKeyboard（支持中文/特殊字符，装了才用）
    if has_adbkeyboard; then
        b64=$(printf '%s' "$text" | base64 2>/dev/null | tr -d '\r\n')
        if [ -n "$b64" ]; then
            out=$(timeout 10 am broadcast -a ADB_INPUT_B64 --es msg "$b64" </dev/null 2>&1)
            rc=$?
            if [ "$rc" -eq 0 ] && ! printf '%s' "$out" | grep -qi 'error\|exception'; then
                log "input[$idx] ok(adbkeyboard): $text"
                return 0
            fi
            log "input[$idx] adbkeyboard 失败 rc=$rc out=$out"
        fi
    fi

    log "input[$idx] FAIL: 该行未能输入 -> $text"
    return 1
}

# 按一次回车
send_enter() {
    local bin
    bin=$(resolve_input)
    [ -z "$bin" ] && return 1
    timeout 10 "$bin" keyevent 66 </dev/null >>"$LOG" 2>&1
    return $?
}

# 逐条输入预置内容
# 时序：第 1 条立即输入 + 回车 -> 等待 N 秒 -> 第 2 条 + 回车 -> 等待 N 秒 -> … -> 最后一条回车后结束
do_input() {
    local f="$CONF/input.txt"
    if [ ! -f "$f" ]; then
        log "input: 没有 input.txt，跳过"
        return 1
    fi

    local bin
    bin=$(resolve_input)
    if [ -z "$bin" ]; then
        log "input: 找不到 input 命令，无法输入"
        return 1
    fi

    local total idx=0 line rc speed
    speed=$(get_conf speed.txt 3 | tr -dc '0-9')
    [ -z "$speed" ] && speed=3
    [ "$speed" -gt 60 ] && speed=60
    # 间隔下限 1 秒：0 会让每条输入之间只隔 0.2s，等于连续拉起 input 进程，
    # 重应用前台时足以把整机拖死。这里做最后一道夹取（UI 里也已经限制）。
    [ "$speed" -lt 1 ] && speed=1

    total=$(grep -c '[^[:space:]]' "$f" 2>/dev/null)
    [ -z "$total" ] && total=0
    log "input: 共 ${total} 条 | 第 1 条立即输入 | 之后每条间隔 ${speed}s | bin=$bin"

    # 用独立 fd 读文件，避免 input 命令读走 stdin 影响循环
    exec 9< "$f"
    while IFS= read -r line <&9 || [ -n "$line" ]; do
        line=$(printf '%s' "$line" | tr -d '\r')
        [ -z "$line" ] && continue

        idx=$((idx + 1))
        send_line "$line" "$idx"
        sleep 0.2
        send_enter
        rc=$?
        if [ "$rc" -ne 0 ]; then
            log "input[$idx] 回车返回码=$rc"
        fi

        # 最后一条不再多等
        if [ "$idx" -lt "$total" ]; then
            log "input[$idx] 已输入并回车，等待 ${speed}s 后输入第 $((idx + 1)) 条"
            sleep "$speed"
        else
            log "input[$idx] 已输入并回车（最后一条，本次结束）"
        fi
    done
    exec 9<&-

    log "input: 完成，已发送 $idx 条"
    [ "$idx" -gt 0 ]
}


# ---------- 脚本 stdin 喂入（互动式脚本，如「是否读取上次配置? [y/n]:」） ----------

SCRIPT_FEED_PID=""

# 进入应用后等待 delay 秒，执行脚本，并把预输入内容逐行写入脚本 stdin（每行=一次回车）
# 脚本在后台运行，喂完输入即结束，不做任何屏幕模拟输入
run_script_feed() {
    local sp delay speed total n=0 line

    sp=$(get_script_path)
    if [ -z "$sp" ]; then
        log "no script path configured, skip"
        return 0
    fi
    if [ ! -f "$sp" ]; then
        log "script not found: $sp"
        return 0
    fi

    delay=$(get_conf delay.txt 5 | tr -dc '0-9')
    [ -z "$delay" ] && delay=5
    speed=$(get_conf speed.txt 3 | tr -dc '0-9')
    [ -z "$speed" ] && speed=3
    [ "$speed" -gt 60 ] && speed=60
    # 间隔下限 1 秒：0 会让每条输入之间只隔 0.2s，等于连续拉起 input 进程，
    # 重应用前台时足以把整机拖死。这里做最后一道夹取（UI 里也已经限制）。
    [ "$speed" -lt 1 ] && speed=1

    total=$(grep -c '[^[:space:]]' "$CONF/input.txt" 2>/dev/null)
    [ -z "$total" ] && total=0

    log "run script（stdin 喂入）: $sp | 等待 ${delay}s | 共 ${total} 条 | 间隔 ${speed}s"

    # 脚本输出单独记一份，避免和 daemon 事件日志交错
    local slog="$CONF/script.log" sz
    if [ -f "$slog" ]; then
        sz=$(wc -c < "$slog" 2>/dev/null | tr -d ' ')
        if [ -n "$sz" ] && [ "$sz" -gt 262144 ]; then
            tail -n 300 "$slog" > "$slog.tmp" 2>/dev/null && mv -f "$slog.tmp" "$slog" 2>/dev/null
        fi
    fi
    echo "===== $(date '+%m-%d %H:%M:%S') 执行脚本 $sp =====" >> "$slog" 2>/dev/null

    if [ "$delay" -gt 0 ]; then
        log "-- 等待 ${delay}s 后执行脚本"
        sleep "$delay"
    fi

    log "-- 执行脚本，开始喂入输入"
    {
        if [ -f "$CONF/input.txt" ]; then
            while IFS= read -r line || [ -n "$line" ]; do
                line=$(printf '%s' "$line" | tr -d '\r')
                [ -z "$line" ] && continue
                n=$((n + 1))
                printf '%s\n' "$line"
                log "stdin[$n] -> $line"
                if [ "$n" -lt "$total" ] && [ "$speed" -gt 0 ]; then
                    sleep "$speed"
                fi
            done < "$CONF/input.txt"
        fi
        log "stdin: 输入完成，共 $n 条"
    } | sh "$sp" >> "$slog" 2>&1 &

    SCRIPT_FEED_PID=$!
    echo "$SCRIPT_FEED_PID" > "$CONF/run/script.pid" 2>/dev/null
    log "script feed pid=$SCRIPT_FEED_PID（脚本在后台运行，输出见 script.log）"
    return 0
}

# 结束仍在运行的喂入/脚本进程
kill_script_feed() {
    local p="$SCRIPT_FEED_PID"
    [ -z "$p" ] && p=$(cat "$CONF/run/script.pid" 2>/dev/null | tr -d '\r\n')
    [ -z "$p" ] && return 0
    proc_alive "$p" || { SCRIPT_FEED_PID=""; rm -f "$CONF/run/script.pid" 2>/dev/null; return 0; }
    log "结束脚本进程 pid=$p"
    kill -TERM "$p" 2>/dev/null
    sleep 0.5
    proc_alive "$p" && kill -9 "$p" 2>/dev/null
    SCRIPT_FEED_PID=""
    rm -f "$CONF/run/script.pid" 2>/dev/null
    return 0
}


# 判断某进程是否在运行（按命令行子串匹配，仅作为兜底清理用）
is_running() {
    if command -v pgrep >/dev/null 2>&1; then
        [ -n "$(pgrep -f "$1" 2>/dev/null)" ]
    else
        ps -A 2>/dev/null | grep -v grep | grep -qF "$1"
    fi
}

# pid 存活且命令行含指定关键字（防止 pid 复用误判）
pid_matches() {
    local p="$1" hint="$2"
    [ -n "$p" ] || return 1
    kill -0 "$p" 2>/dev/null || return 1
    if [ -r "/proc/$p/cmdline" ]; then
        tr '\0' ' ' < "/proc/$p/cmdline" 2>/dev/null | grep -q "$hint" || return 1
    fi
    return 0
}

# 按 pid 文件读取 pid
read_pid() {
    [ -f "$1" ] && cat "$1" 2>/dev/null | tr -d '\r\n' || echo ""
}

# 结束 daemon；参数为模块目录
kill_daemon() {
    local moddir="$1" pf="$1/run/daemon.pid" p
    p=$(read_pid "$pf")
    if pid_matches "$p" daemon.sh; then
        kill -9 "$p" 2>/dev/null
    fi
    # 兜底：清理残留
    for p in $(pgrep -f "$moddir/bin/daemon.sh" 2>/dev/null); do
        kill -9 "$p" 2>/dev/null
    done
    rm -f "$pf" 2>/dev/null
}

# 结束看门狗；参数为模块目录
kill_supervisor() {
    local moddir="$1" pf="$1/run/supervisor.pid" p
    p=$(read_pid "$pf")
    if pid_matches "$p" supervisor.sh; then
        kill -9 "$p" 2>/dev/null
    fi
    for p in $(pgrep -f "$moddir/bin/supervisor.sh" 2>/dev/null); do
        kill -9 "$p" 2>/dev/null
    done
    rm -f "$pf" 2>/dev/null
}

# 看门狗是否活着
supervisor_alive() {
    pid_matches "$(read_pid "$1/run/supervisor.pid")" supervisor.sh
}

# 把进程从 app 的 cgroup 里挪出来（真正决定「划掉后台会不会死」的一步）。
#
# setsid 只换会话/进程组，管不了 cgroup。用 chen 的 root shell 拉起的进程，
# 默认落在 app 的 cgroup 子树里（cgroup v2 形如 /uid_10xxx/pid_xxxx）：
#   * realme/ColorOS 这类 ROM 的「清理后台」会冻结 cgroup.freeze 整棵子树
#     —— 进程还在，但一动不动，表现为「监听没反应」；
#   * 部分 ROM 更进一步，直接清掉这棵子树。
# 所以启动后必须把自身挪到 uid_0（root 的 cgroup）或 init：那里永不冻结、
# 也不随任何一个 app 被清理。失败时返回 1，上层会写日志（便于真机定位）。
# cgroup 路径是否还在某个普通应用的 uid 子树里（uid 10000~99999）。
# 注意不能用 uid_10* 这种前缀匹配：uid_1000 是 system，uid_1001 是 radio，
# 被误判成 app 会导致「明明已经挪出去了，却当成失败」。
in_app_cgroup() {
    echo "$1" | grep -qE '/uid_[1-9][0-9]{4}(/|$)'
}

escape_app_cgroup() {
    local pid="$1" cur d after try
    [ -n "$pid" ] || pid=$$
    [ -r "/proc/$pid/cgroup" ] || return 1

    cur=$(cat "/proc/$pid/cgroup" 2>/dev/null)
    # 已经在 root / system / init 侧，不用动
    if ! in_app_cgroup "$cur"; then
        echo -1000 > "/proc/$pid/oom_score_adj" 2>/dev/null
        return 0
    fi

    # 部分 ROM 只在真正用到时才建 uid_0 / system 目录，先补齐
    mkdir -p /sys/fs/cgroup/uid_0 /sys/fs/cgroup/system 2>/dev/null

    # 写 cgroup.procs 可能因为 SELinux 或瞬时忙被拒，多试几轮
    for try in 1 2 3; do
        for d in /sys/fs/cgroup/uid_0 /sys/fs/cgroup/system /sys/fs/cgroup/init /sys/fs/cgroup; do
            [ -e "$d/cgroup.procs" ] || continue
            echo "$pid" > "$d/cgroup.procs" 2>/dev/null || continue
            after=$(cat "/proc/$pid/cgroup" 2>/dev/null)
            if ! in_app_cgroup "$after"; then
                # 顺手把 OOM 权重降到最低：内存回收时最后才轮到监听
                echo -1000 > "/proc/$pid/oom_score_adj" 2>/dev/null
                return 0
            fi
        done
        sleep 1
    done
    return 1
}

# 完全脱离调用者的会话/进程组后再启动脚本。
#
# 监听原先是用 chen 的 root shell 直接拉起来的，那个 shell 是 app 进程树上的子进程：
# 把 chen 从最近任务划掉时，ROM 连 shell 带子进程一起清掉，监听就没了。
# setsid 会让子进程进入新的会话（没有控制终端，也就不吃 SIGHUP、不在同一进程组里）。
detach_run() {
    local script="$1" bb
    if command -v setsid >/dev/null 2>&1; then
        setsid sh "$script" </dev/null >/dev/null 2>&1 &
        return 0
    fi
    # 部分 ROM 的 toybox 没编译 setsid，退回 KSU/Magisk 自带 busybox
    for bb in /data/adb/ksu/bin/busybox /data/adb/magisk/busybox /system/bin/busybox /system/xbin/busybox; do
        if [ -x "$bb" ]; then
            "$bb" setsid sh "$script" </dev/null >/dev/null 2>&1 &
            return 0
        fi
    done
    nohup sh "$script" </dev/null >/dev/null 2>&1 &
}

# 拉起看门狗（单例；detach，开机/父 shell 退出都不影响）
start_supervisor() {
    local moddir="$1" rundir="$1/run"
    mkdir -p "$rundir" 2>/dev/null

    if supervisor_alive "$moddir"; then
        return 0
    fi
    # 清掉失效的 pid 文件，避免阻塞新实例
    rm -f "$rundir/supervisor.pid" 2>/dev/null

    detach_run "$moddir/bin/supervisor.sh"
}

# 启动 daemon（detach，避免父 shell 退出时被带走）
start_daemon() {
    local moddir="$1" rundir="$1/run"
    mkdir -p "$rundir" 2>/dev/null
    detach_run "$moddir/bin/daemon.sh"
}

# keeper 是否活着（keeper = 开机侧常驻看护，与 chen 进程树无关）
keeper_alive() {
    pid_matches "$(read_pid "$1/run/keeper.pid")" keeper.sh
}

# 拉起 keeper（单例，detach）
start_keeper() {
    local moddir="$1" rundir="$1/run"
    mkdir -p "$rundir" 2>/dev/null

    if keeper_alive "$moddir"; then
        return 0
    fi
    rm -f "$rundir/keeper.pid" 2>/dev/null
    detach_run "$moddir/bin/keeper.sh"
}
