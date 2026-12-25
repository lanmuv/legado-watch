#!/bin/sh
# 在构建服务器上构建网页内核配套包（watch-web 工程）。不能和主应用的构建同时跑，内存不够。
# 用法：scripts/watch-web.sh [Arm64|Arm32|X86 ...]   默认两种手表架构；X86 只给模拟器用
set -e
cd "$(dirname "$0")/.."
[ $# -gt 0 ] || set -- Arm64 Arm32
TASKS=""
for abi in "$@"; do TASKS="$TASKS assemble${abi}Release"; done
[ "$*" != X86 ] || TASKS="$TASKS -PwatchFast" # 模拟器用的不混淆，快一些
scripts/watch-remote.sh sync
~/bsh "cd /root/legado-watch-build && export ANDROID_HOME=/opt/android-sdk && . /root/legado-watch-signing/env && \
  cp local.properties watch-web/ && \
  sh ./gradlew -p watch-web --console=plain --max-workers=2 '-Dorg.gradle.jvmargs=-Xmx2200m -XX:MaxMetaspaceSize=500m' $TASKS > /tmp/legado-watch-web.log 2>&1; rc=\$?
  sh ./gradlew -p watch-web --stop >/dev/null 2>&1
  grep -E '^e: |^w: file|error:|FAILED|What went wrong|BUILD|^> [^T]|Caused by' /tmp/legado-watch-web.log | head -60
  ls -l watch-web/build/outputs/apk/*/release/*.apk; exit \$rc"
