#!/usr/bin/env bash
# PreToolUse(Bash) hook: 命令像是 adb / 模拟器 / 真机调试动作时，
# 提醒 AI 先读无人调试手册索引，避免凭记忆重复踩已知坑。
# 去重：每个会话只提醒一次（靠 session_id 标记），避免每次 adb 都刷屏。
# 输入：stdin JSON，如 {"session_id":"...","tool_name":"Bash","tool_input":{"command":"adb shell ..."}}
input=$(cat)

# 只对调试类命令触发
if ! printf '%s' "$input" | grep -qiE '\badb\b|uiautomator|logcat|screenrecord|\bemulator\b|\bsvc wifi\b|input text|MEDIA_SCANNER|connectedAndroidTest|installDebug'; then
  exit 0
fi

# 取出 session_id（无 jq，用 grep/sed）；取不到就退化成"只提醒一次/进程"这种弱保障
sid=$(printf '%s' "$input" | grep -oE '"session_id"[[:space:]]*:[[:space:]]*"[^"]*"' | head -1 | sed -E 's/.*"([^"]*)"$/\1/')
[ -z "$sid" ] && sid="nosession"

flag="${TMPDIR:-/tmp}/yumobox-debug-hint-${sid}"
if [ -e "$flag" ]; then
  exit 0   # 本会话已提醒过，静默
fi
: > "$flag" 2>/dev/null || true

cat <<'JSON'
{"hookSpecificOutput":{"hookEventName":"PreToolUse","additionalContext":"⚠ 这看起来是 adb / 模拟器调试动作。动手前先读 docs/debug_md/INDEX.md（无人调试手册索引，按业务模块记了界面锚点、已知坑与无人调试 SOP），再打开对应 {模块}_debug.md；别凭记忆重复踩已知坑。（本会话只提醒这一次）"}}
JSON
