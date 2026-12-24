#!/bin/sh
# 在构建服务器上开圆屏模拟器（Wear OS 国行 API 30，466×466）验证界面。
# 用法：scripts/watch-emulator.sh start | stop | shot <文件.png> | adb <参数...>
# 服务器内存小：start 前会停掉本项目的 Gradle 守护进程，用完记得 stop。
set -e
SDK=/opt/android-sdk
ADB="$SDK/platform-tools/adb -s emulator-5580"
cmd=$1; shift || true
case $cmd in
start)
  ~/bsh "set -e
    if pgrep -f '[G]radleWrapperMain|[g]radle-wrapper.jar' >/dev/null; then echo 'Gradle 正在构建，先等它结束'; exit 1; fi
    cd /root/legado-watch-build && sh ./gradlew --stop >/dev/null 2>&1 || true
    A=\$HOME/.android/avd; mkdir -p \$A/lwatch.avd
    printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-30\n' \$A/lwatch.avd > \$A/lwatch.ini
    cat > \$A/lwatch.avd/config.ini <<X
AvdId=lwatch
abi.type=x86
avd.ini.displayname=lwatch
hw.cpu.arch=x86
hw.cpu.ncore=2
hw.ramSize=1024
hw.lcd.width=466
hw.lcd.height=466
hw.lcd.density=320
hw.lcd.circular=true
hw.keyboard=yes
hw.mainKeys=yes
hw.gpu.enabled=yes
hw.gpu.mode=swiftshader
hw.rotaryInput=yes
disk.dataPartition.size=2G
image.sysdir.1=system-images/android-30/android-wear-cn/x86/
tag.id=android-wear-cn
X
    export ANDROID_HOME=$SDK ANDROID_SDK_ROOT=$SDK
    # 服务器没装图形/声音库，单独解压在这个目录里，不动系统
    L=/root/legado-watch-emulibs/root/usr/lib/x86_64-linux-gnu
    LD_LIBRARY_PATH=\$L:\$L/pulseaudio nohup $SDK/emulator/emulator -avd lwatch -port 5580 -no-window -no-audio -no-boot-anim -no-snapshot -no-metrics -gpu swiftshader > /tmp/lw-emu.log 2>&1 < /dev/null &
    sleep 3
    timeout 60 $ADB wait-for-device || true
    for i in \$(seq 25); do [ \"\$($ADB shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')\" = 1 ] && echo 已启动 && exit 0; sleep 2; done
    echo 还没启动完; tail -5 /tmp/lw-emu.log; exit 1" ;;
stop) ~/bsh "$ADB emu kill; true" ;;
shot) ~/bsh "$ADB exec-out screencap -p" > "$1" ;;
adb) ~/bsh "$ADB $*" ;;
*) sed -n 2,4p "$0"; exit 2 ;;
esac
