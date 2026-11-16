#!/usr/bin/env bash
# PostCompact hook: 上下文压缩后清掉本会话的调试提醒标记。
# 原因：压缩是确定性遗忘，且不换 session_id；若不清标记，压缩后 AI 忘了提醒却再也不会被提醒。
# 清掉后，本会话下一次调试动作会无视 15 分钟节流，重新走「首次完整提醒」。
# 输入：stdin JSON（含 session_id）。
input=$(cat)
sid=$(printf '%s' "$input" | grep -oE '"session_id"[[:space:]]*:[[:space:]]*"[^"]*"' | head -1 | sed -E 's/.*"([^"]*)"$/\1/')
[ -z "$sid" ] && sid="nosession"
rm -f "${TMPDIR:-/tmp}/yumobox-debug-hint-${sid}" 2>/dev/null || true