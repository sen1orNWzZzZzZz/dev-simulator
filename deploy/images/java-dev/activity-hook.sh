# DevSim 操作采集 hook（ADR-002 D5 / P1）：仅交互式 bash 装载，可重复 source（幂等）。
#
# 机制：PROMPT_COMMAND 置 at-prompt 标志并补发上一条命令的 completed（带退出码）；
# DEBUG trap 在每次回车后的第一条简单命令触发一次（pipeline/循环体去重），
# 整行命令取 `history 1`（此时 $BASH_COMMAND 只是 pipeline 首段，不可靠）。
# 事件写 JSONL 到 /var/log/devsim-activity/events.jsonl，由平台采集器经 exec 轮询回收。
#
# trust=UNTRUSTED：学生在容器内是 root，可伪造/清除本文件——事件只供答疑，永不用于评分。
# 已知边界：HISTCONTROL=ignorespace 的前导空格命令、PS1 内命令替换不采集。

[ -n "${__DEVSIM_HOOK_LOADED:-}" ] && return 0
case $- in
    *i*) ;;
    *) return 0 ;;
esac
[ -n "${BASH_VERSION:-}" ] || return 0
__DEVSIM_HOOK_LOADED=1

__DEVSIM_LOG=/var/log/devsim-activity/events.jsonl
__DEVSIM_MAX_BYTES=1048576   # 采集器未收走时的缓冲上限（防粘贴灌入）

# $1=type $2=extra-json-fields（可空）。返回 0，永不影响用户命令。
__devsim_emit() {
    local id sz
    id=$(cat /proc/sys/kernel/random/uuid 2>/dev/null)
    [ -n "$id" ] || return 0
    sz=$(stat -c%s "$__DEVSIM_LOG" 2>/dev/null || echo 0)
    if [ "$sz" -ge "$__DEVSIM_MAX_BYTES" ]; then
        # 缓冲满：只发一次暂停标记（尺寸闸下重复标记天然写不进去）
        [ "$1" = "terminal.capture-suspended" ] || printf \
            '{"eventId":"%s","type":"terminal.capture-suspended","ts":%s}\n' \
            "$id" "$(date +%s%3N)" >> "$__DEVSIM_LOG" 2>/dev/null
        return 0
    fi
    printf '{"eventId":"%s","type":"%s","ts":%s%s}\n' \
        "$id" "$1" "$(date +%s%3N)" "$2" >> "$__DEVSIM_LOG" 2>/dev/null
    return 0
}

# 每个 prompt 前运行：先捕获上一条前台命令的退出码发 completed，再立 at-prompt 标志。
__devsim_prompt() {
    local ec=$?
    if [ -n "${__devsim_pending_cmd:-}" ]; then
        __devsim_emit "terminal.command.completed" \
            ",\"cmdId\":\"$__devsim_pending_cmd\",\"exitCode\":$ec"
        __devsim_pending_cmd=
    fi
    __devsim_at_prompt=1
    return 0
}

__devsim_debug() {
    [ -n "${COMP_LINE:-}" ] && return 0          # 可编程补全内部
    [ -z "${__devsim_at_prompt:-}" ] && return 0 # 只采 prompt 后第一条（每回车至多一条）
    __devsim_at_prompt=
    case "$BASH_COMMAND" in
        __devsim_*|*__devsim_emit*|*__devsim_prompt*) return 0 ;;
    esac
    [ -n "${__devsim_in_hook:-}" ] && return 0
    __devsim_in_hook=1
    local line b64 cwd
    line=$(HISTTIMEFORMAT= builtin history 1 2>/dev/null)
    line=$(printf '%s' "$line" | sed 's/^ *[0-9]*[* ] *//')
    if [ -n "$line" ]; then
        line=${line:0:2000}   # 单行 << PIPE_BUF(4096)，>> 追加原子
        __devsim_pending_cmd=$(cat /proc/sys/kernel/random/uuid 2>/dev/null)
        b64=$(printf '%s' "$line" | base64 -w0 2>/dev/null)
        cwd=$(printf '%s' "$PWD" | base64 -w0 2>/dev/null)
        if [ -n "$__devsim_pending_cmd" ] && [ -n "$b64" ]; then
            local sz
            sz=$(stat -c%s "$__DEVSIM_LOG" 2>/dev/null || echo 0)
            if [ "$sz" -ge "$__DEVSIM_MAX_BYTES" ]; then
                printf '{"eventId":"%s","type":"terminal.capture-suspended","ts":%s}\n' \
                    "$__devsim_pending_cmd" "$(date +%s%3N)" >> "$__DEVSIM_LOG" 2>/dev/null
                __devsim_pending_cmd=
            else
                printf '{"eventId":"%s","type":"terminal.command.started","ts":%s,"cwdB64":"%s","cmdB64":"%s"}\n' \
                    "$__devsim_pending_cmd" "$(date +%s%3N)" "$cwd" "$b64" >> "$__DEVSIM_LOG" 2>/dev/null
            fi
        fi
    fi
    unset __devsim_in_hook
    return 0
}

PROMPT_COMMAND="__devsim_prompt${PROMPT_COMMAND:+;$PROMPT_COMMAND}"
trap '__devsim_debug' DEBUG
mkdir -p /var/log/devsim-activity 2>/dev/null
return 0
