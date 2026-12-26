#!/bin/bash
# 由 watch-ui.sh 传到构建服务器上执行，动作说明见 watch-ui.sh
A="/opt/android-sdk/platform-tools/adb -s emulator-5580"
dump(){ $A shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; $A shell cat /sdcard/u.xml; }
find(){ dump | python3 -I -c '
import sys,re,html
t=sys.argv[1]; s=sys.stdin.read(); best=None
for m in re.finditer(r"<node [^>]*>",s):
    n=m.group(0); g=lambda k:(re.search(" "+k+"=\"([^\"]*)\"",n) or [0,""])[1]
    x=html.unescape(g("text")); d=html.unescape(g("content-desc"))
    if t in (x,d) or (best is None and (t in x or t in d)):
        b=list(map(int,re.findall(r"-?\d+",g("bounds")))); best=((b[0]+b[2])//2,(b[1]+b[3])//2)
        if t in (x,d): break
print(*best) if best else sys.exit(1)' "$1"; }
while [ $# -gt 0 ]; do c=$1; shift; case $c in
 tap) p=$(find "$1") && { echo "tap $1 @ $p"; $A shell input tap $p; } || echo "NOTFOUND $1"; shift;;
 long) p=$(find "$1") && $A shell input swipe $p $p 900 || echo "NOTFOUND $1"; shift;;
 scrollto) for i in $(seq 14); do p=$(find "$1") && { y=${p#* }; [ $y -gt 90 ] && [ $y -lt 390 ] && break; }; $A shell input swipe 233 330 233 200 350; sleep .4; done; echo "scroll $1 -> $p"; shift;;
 xy) $A shell input tap $1 $2; shift 2;;
 sw) $A shell input swipe $1 $2 $3 $4 $5; shift 5;;
 down) $A shell input motionevent DOWN $1 $2; shift 2;;
 move) $A shell input motionevent MOVE $1 $2; shift 2;;
 up) $A shell input motionevent UP $1 $2; shift 2;;
 back) $A shell input keyevent 4;;
 s) sleep $1; shift;;
 texts) dump | grep -oP '(text|content-desc)="\K[^"]+' | tr '\n' '|'; echo;;
 top) $A shell dumpsys activity activities | grep -m1 mResumedActivity;;
 shot) $A exec-out screencap -p > /tmp/lwatch-shots/$1.png; shift;;
 sh) $A shell "$1"; shift;;
esac; done
