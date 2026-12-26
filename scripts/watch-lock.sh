#!/bin/bash
# 构建服务器内存小，几个项目共用一把锁：Gradle 和模拟器同一时间只能有一个在跑。
# scripts/watch-lock.sh take | free | run <命令...>   run 是拿到锁执行，结束自动放
L=/root/build-lock
take() {
  for _ in $(seq 400); do
    ~/bsh "pgrep -f '[G]radleWrapperMain|[q]emu-system' >/dev/null && exit 1; mkdir $L 2>/dev/null && echo legado-watch > $L/owner" && return
    sleep 10
  done
  echo '等锁超时'; return 1
}
free() { ~/bsh "[ \"\$(cat $L/owner 2>/dev/null)\" = legado-watch ] && rm $L/owner && rmdir $L && echo 已放锁"; }
case $1 in
take) take && echo 拿到锁 ;;
free) free ;;
run) shift; take || exit 1; trap free EXIT; "$@" ;;
*) sed -n '2,3p' "$0"; exit 1 ;;
esac
