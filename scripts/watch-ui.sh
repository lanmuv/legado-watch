#!/bin/bash
# 在模拟器里操作和截图（先 scripts/watch-emulator.sh start）。
# scripts/watch-ui.sh setup            启动测试网站，装最新的包和腕上浏览器，导入三个测试源
# scripts/watch-ui.sh <动作...>        依次执行，例如：tap 设置 s 2 shot a texts
#   tap 文字 | long 文字 | scrollto 文字   点、长按、滚到
#   xy X Y | sw X1 Y1 X2 Y2 毫秒 | back | s 秒
#   shot 名字 | texts | top                截图、列出屏幕上的字、当前页面
#   sh "命令"                              在模拟器里执行命令
# 截图放在 build/watch-shots/，同一次的截图拼成 build/watch-shots/sheet.png
set -e
cd "$(dirname "$0")/.."
T=scripts/watch-test OUT=build/watch-shots
if [ "$1" = setup ]; then
  tar cf - -C $T server.py source.json source2.json rss.json |
    ~/bsh 'mkdir -p /root/legado-watch-gecko/site && tar xf - -C /root/legado-watch-gecko/site'
  ~/bsh 'bash -s' <<'S'
A="/opt/android-sdk/platform-tools/adb -s emulator-5580"; P=io.legado.app.watch.release
cd /root/legado-watch-gecko/site; [ -f pid ] && kill "$(cat pid)" 2>/dev/null; sleep .3
nohup python3 -I server.py . > server.log 2>&1 < /dev/null & echo $! > pid
APK=$(ls -t /root/legado-watch-build/app/build/outputs/apk/appWatch/release/*.apk | head -1); echo "$APK"
$A install -r "$APK" 2>&1 | tail -1
# 默认装浏览器项目最新的构建；要测旧版时自己 adb install -r -d
$A install -r /root/watch-web-out/wristweb-x86.apk 2>&1 | tail -1
# 有 root 才能直接打开没有对外开放的页面
$A root >/dev/null; sleep 2; $A wait-for-device
$A shell "dumpsys package $P | grep -m1 versionName; dumpsys package com.wristweb | grep -m1 versionName"
S
  # 已经导入过的默认不勾选，要先点全选；第一次导入时会提示找不到「全选」，不用管
  for f in bookSource:source bookSource:source2 rssSource:rss; do
    "$0" sh "am start -a android.intent.action.VIEW -d 'legado://import/${f%%:*}?src=http://10.0.2.2:8099/${f##*:}.json' io.legado.app.watch.release >/dev/null" s 5 tap '全选（0/1）' tap 确认 s 2
  done
  exit
fi
mkdir -p $OUT
q=$(printf '%q ' "$@")
~/bsh 'cat > /tmp/lwatch-device.sh' < $T/device.sh
~/bsh "rm -rf /tmp/lwatch-shots; mkdir -p /tmp/lwatch-shots; bash /tmp/lwatch-device.sh $q"
case " $* " in *" shot "*) ;; *) exit 0 ;; esac
~/bsh "cd /tmp/lwatch-shots && tar cf - ." | tar xf - -C $OUT
shots=(); while [ $# -gt 0 ]; do [ "$1" = shot ] && { shift; shots+=("$OUT/$1.png"); }; shift; done
python3 -I $T/sheet.py $OUT/sheet.png "${shots[@]}"
