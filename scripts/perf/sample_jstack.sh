#!/usr/bin/env bash
# 在 R8 执行期间对 Gradle daemon 做 jcmd Thread.print 采样，供事后统计热点。
set -u
JDK="$JAVA_HOME/bin"
OUT=/tmp/jstack
rm -rf "$OUT"; mkdir -p "$OUT"

SRC="app/src/main/java/com/example/yumoflatimagemanager/DebugEnv.kt"
SALT="r8probe$$"
perl -0777 -pi -e "s/\\}\\s*\\z/    val ${SALT}: String = \"x\"\\n}\\n/" "$SRC"
tail -2 "$SRC"

(./gradlew :app:assembleRelease --console=plain > /tmp/r8_jstack.log 2>&1 &)

for i in $(seq 1 150); do
  grep -q "Task :app:minifyReleaseWithR8" /tmp/r8_jstack.log 2>/dev/null && break
  sleep 2
done
echo "R8 started $(date +%H:%M:%S)"

PID=$(powershell -NoProfile -Command "(Get-Process java -ErrorAction SilentlyContinue | Where-Object {\$_.PrivateMemorySize64 -gt 2GB} | Sort-Object WorkingSet64 -Descending | Select-Object -First 1).Id" 2>/dev/null | tr -d '\r')
echo "daemon PID=$PID"

n=0
for i in $(seq 1 30); do
  "$JDK/jcmd.exe" "$PID" Thread.print > "$OUT/s$(printf %02d $i).txt" 2>/dev/null && n=$((n+1))
  grep -q "BUILD SUCCESSFUL\|BUILD FAILED" /tmp/r8_jstack.log 2>/dev/null && break
  sleep 2
done
echo "samples=$n"