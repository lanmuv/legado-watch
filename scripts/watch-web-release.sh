#!/bin/sh
# 开发机上执行：把构建服务器上的网页内核配套包和 web.json 发布到对象存储。
# 用法：scripts/watch-web-release.sh "更新说明"    先用 scripts/watch-web.sh 构建
set -e
cd "$(dirname "$0")/.."
VC=$(grep '^versionCode=' watch-web/web.properties | cut -d= -f2)
VN=$(grep '^versionName=' watch-web/web.properties | cut -d= -f2)
printf '%s' "${1:-}" | ~/bsh "VC='$VC' VN='$VN' sh -c '$(cat <<'S'
set -e
cat > /tmp/legado-watch-web-notes.txt
OUT=/root/legado-watch-build/watch-web/build/outputs/apk
BT=$(ls -d /opt/android-sdk/build-tools/* | sort -V | tail -1)
DEST=rains3b:mumu/legado-watch
for f in arm64 arm32; do
  APK=$OUT/$f/release/watch-web-$f-release.apk
  [ -f "$APK" ] || { echo "找不到 $APK，先构建"; exit 1; }
  B=$("$BT/aapt2" dump badging "$APK" | head -1 | tr "\047" "\042")
  for want in "name=\"io.legado.app.watch.web\"" "versionCode=\"$VC\"" "versionName=\"$VN\""; do
    echo "$B" | grep -Fq "$want" || { echo "安装包不符（$want）：$B"; exit 1; }
  done
  "$BT/apksigner" verify --print-certs "$APK" | grep -Fq "d3129869b4fbf18d8d4c5041c37cd0c5e997d32e6b67815541abe017145a0bc1" || { echo "签名不是正式密钥"; exit 1; }
done
python3 - "$VC" "$VN" "$OUT" > /tmp/legado-watch-web.json <<P
import hashlib, json, sys
vc, vn, out = sys.argv[1:]
files = {}
for flavor, abi in (("arm64", "arm64-v8a"), ("arm32", "armeabi-v7a")):
    data = open(f"{out}/{flavor}/release/watch-web-{flavor}-release.apk", "rb").read()
    files[abi] = {"apk": f"web-engine-{vn}-{flavor}.apk", "sha256": hashlib.sha256(data).hexdigest(), "size": len(data)}
print(json.dumps({"versionCode": int(vc), "versionName": vn, "files": files,
                  "notes": open("/tmp/legado-watch-web-notes.txt").read()}, ensure_ascii=False))
P
# 清单最后传
for f in arm64 arm32; do rclone copyto "$OUT/$f/release/watch-web-$f-release.apk" "$DEST/web-engine-$VN-$f.apk"; done
rclone copyto /tmp/legado-watch-web.json "$DEST/web.json"
cat /tmp/legado-watch-web.json
S
)'"
