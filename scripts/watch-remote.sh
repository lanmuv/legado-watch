#!/bin/sh
# 开发机 → 构建服务器：增量同步源码并执行 Gradle 任务。
# 用法：scripts/watch-remote.sh [gradle 参数...]   默认 :app:assembleAppWatchRelease
#       scripts/watch-remote.sh compile          只编译
#       scripts/watch-remote.sh sync             只同步源码
#       scripts/watch-remote.sh :app:assembleAppWatchRelease -PwatchFast   不混淆，验证界面用
# 签名密钥只在服务器 /root/legado-watch-signing，不进仓库。
set -e
cd "$(dirname "$0")/.."
R=/root/legado-watch-build
[ $# -gt 0 ] || set -- :app:assembleAppWatchRelease
# 只传内容变过的文件：先比对两边的校验清单
LIST=$(mktemp); trap 'rm -f "$LIST" "$LIST.r" "$LIST.c"' EXIT
git ls-files -co --exclude-standard | grep -vE '^(docs|Structure|modules/web|\.claude|\.github/ISSUE)' | while read -r f; do [ -f "$f" ] && printf '%s\n' "$f"; done | LC_ALL=C sort | tr '\n' '\0' | xargs -0 sha1sum > "$LIST"
~/bsh "cat $R/.manifest 2>/dev/null || true" > "$LIST.r"
LC_ALL=C grep -vxFf "$LIST.r" "$LIST" | cut -c43- > "$LIST.c" || true
echo "同步 $(wc -l < "$LIST.c") 个文件"
tar czf - -T "$LIST.c" | ~/bsh "mkdir -p $R && cd $R && tar xzf - && printf 'sdk.dir=/opt/android-sdk\n' > local.properties"
# 本地已删除的文件在服务器上也删掉（只删清单里记录过、由本脚本传上去的）
cut -c43- "$LIST" > "$LIST.c"
cut -c43- "$LIST.r" | LC_ALL=C grep -vxFf "$LIST.c" | ~/bsh "cd $R && while read -r f; do rm -f -- \"\$f\"; done" || true
~/bsh "cat > $R/.manifest" < "$LIST"
[ "$*" != sync ] || exit 0
# 服务器只有 3.7 GB 内存，KSP、Kotlin 编译、R8 放在同一个进程里会把堆撑满、一直做垃圾回收。
# 所以分三段执行，每段结束就停掉进程；做过的任务后一段直接复用。
~/bsh "cat > /root/legado-watch-stage.sh" <<'X'
#!/bin/sh
# 用法：legado-watch-stage.sh <Gradle 堆> <Kotlin 策略> <任务...>
cd /root/legado-watch-build || exit 1
export ANDROID_HOME=/opt/android-sdk; . /root/legado-watch-signing/env
heap=$1; strategy=$2; shift 2
L=/tmp/legado-watch-gradle.log
echo "=== $* $(date +%T)" >> $L
sh ./gradlew --console=plain --max-workers=2 \
  "-Dorg.gradle.jvmargs=-Xmx$heap -XX:MaxMetaspaceSize=700m -XX:+UseParallelGC -XX:GCTimeLimit=70 -XX:GCHeapFreeLimit=8 -XX:+ExitOnOutOfMemoryError -Dfile.encoding=UTF-8" \
  "-Pkotlin.daemon.jvmargs=-Xmx2950m -XX:MaxMetaspaceSize=500m -XX:+UseSerialGC" \
  -Pkotlin.compiler.execution.strategy=$strategy -Pkotlin.daemon.useFallbackStrategy=false "$@" >> $L 2>&1
rc=$?
sh ./gradlew --stop >/dev/null 2>&1
for p in $(pgrep -f '[K]otlinCompileDaemon'); do
  [ "$(readlink /proc/$p/cwd)" = "$(readlink -f /root/legado-watch-build)" ] && kill $p
done
exit $rc
X
S="sh /root/legado-watch-stage.sh"
HEAP=2700m
case "$*" in *watchFast* | *Test*) ;; *) HEAP=3100m ;; esac # R8 最吃内存
~/bsh ": > /tmp/legado-watch-gradle.log
  $S 2200m in-process :app:kspAppWatchReleaseKotlin && \
  $S 900m daemon :app:compileAppWatchReleaseKotlin && \
  { [ '$*' = compile ] || $S $HEAP daemon $*; }; rc=\$?
  grep -E '^===|^e: |error:|FAILED|What went wrong|BUILD|^\* |^> [^T]|Caused by|OutOfMemory|Test.*(FAILED|PASSED)' /tmp/legado-watch-gradle.log | head -90; exit \$rc"
