#!/usr/bin/env bash
# 测量 minifyReleaseWithR8 单任务耗时。
# 用法： scripts/perf/measure_r8.sh <标签> [额外 gradle 参数...]
# 机制：在 DebugEnv.kt 里临时追加一个带唯一字符串的字段（真实改字节码 → R8 必然重跑），
#       跑 assembleRelease --profile，从 profile HTML 解析 R8 耗时，然后还原源码。
set -u

LABEL="${1:?需要标签名}"
shift || true

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT" || exit 1

TARGET="app/src/main/java/com/example/yumoflatimagemanager/DebugEnv.kt"
SALT="r8bench$(date +%s%N)"

cp "$TARGET" /tmp/DebugEnv.kt.bak
trap 'cp /tmp/DebugEnv.kt.bak "$TARGET" 2>/dev/null' EXIT

# 追加到 object 内部：真实字段 + 常量字符串 → class 文件必然变化
# 用 perl 在最后一个 } 之前插入（DebugEnv.kt 末尾就是 object 的右括号）
perl -0777 -pi -e "s/\}\s*\z/    val ${SALT}: String = \"${SALT}\"\n}\n/" "$TARGET"
tail -4 "$TARGET"

./gradlew :app:assembleRelease --profile --console=plain "$@" > "/tmp/r8_${LABEL}.log" 2>&1
RC=$?

NEW=$(ls -t build/reports/profile/profile-*.html 2>/dev/null | head -1)
R8=$(grep -A2 ':app:minifyReleaseWithR8' "$NEW" 2>/dev/null | grep -oE '[0-9]+m[0-9.]+s|[0-9]+\.[0-9]+s' | head -1)
KOTLIN=$(grep -A2 ':app:compileReleaseKotlin' "$NEW" 2>/dev/null | grep -oE '[0-9]+m[0-9.]+s|[0-9]+\.[0-9]+s' | head -1)
TOTAL=$(grep -E 'BUILD SUCCESSFUL|BUILD FAILED' "/tmp/r8_${LABEL}.log" | tail -1)
R8RES=$(grep ':app:minifyReleaseWithR8' "/tmp/r8_${LABEL}.log" | head -1)

echo "LABEL=$LABEL RC=$RC R8=$R8 KOTLIN=$KOTLIN | $TOTAL | $R8RES"
echo "$LABEL,$RC,${R8:-NA},${KOTLIN:-NA}" >> /tmp/r8_results.csv