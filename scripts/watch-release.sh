#!/bin/sh
# 开发机上执行：把构建服务器上的正式包和 latest.json 发布到对象存储（rclone 凭据只在服务器上）。
# 用法：scripts/watch-release.sh "更新说明"    先用 scripts/watch-remote.sh 构建
set -e
cd "$(dirname "$0")/.."
VC=$(grep '^versionCode=' watch.properties | cut -d= -f2)
VN=$(grep '^versionName=' watch.properties | cut -d= -f2)
# 更新说明走标准输入，不拼进远程命令
printf '%s' "${1:-}" | ~/bsh "VC='$VC' VN='$VN' sh -c '$(cat <<'X'
set -e
cat > /tmp/legado-watch-notes.txt
APK=/root/legado-watch-build/app/build/outputs/apk/appWatch/release/legado_手表版_${VN}_appWatch_universal.apk
[ -f "$APK" ] || { echo "找不到 $VN 的安装包，先构建"; exit 1; }
# 发布前核对安装包：包名、版本号、签名、是否混淆过的正式包
BT=$(ls -d /opt/android-sdk/build-tools/* | sort -V | tail -1)
B=$("$BT/aapt2" dump badging "$APK" | head -1)
for want in "name=\"io.legado.app.watch.release\"" "versionCode=\"$VC\"" "versionName=\"$VN\""; do
  echo "$B" | tr "\047" "\042" | grep -Fq "$want" || { echo "安装包不符（$want）：$B"; exit 1; }
done
"$BT/apksigner" verify --print-certs "$APK" | grep -Fq "d3129869b4fbf18d8d4c5041c37cd0c5e997d32e6b67815541abe017145a0bc1" || { echo "签名不是正式密钥"; exit 1; }
SIZE=$(stat -c %s "$APK")
[ "$SIZE" -lt 60000000 ] || { echo "安装包过大，像是 -PwatchFast 的未混淆包"; exit 1; }
DEST=rains3b:mumu/legado-watch
NAME=wrist-reader-$VN.apk
SHA=$(sha256sum "$APK" | cut -d" " -f1)
python3 -c "
import json, sys
vc, vn, name, sha, size = sys.argv[1:]
print(json.dumps({\"versionCode\": int(vc), \"versionName\": vn, \"apk\": name, \"sha256\": sha,
                  \"size\": int(size), \"notes\": open(\"/tmp/legado-watch-notes.txt\").read()}, ensure_ascii=False))
" "$VC" "$VN" "$NAME" "$SHA" "$SIZE" > /tmp/legado-watch-latest.json
# 清单最后传，避免先看到新版本却还下载不到
rclone copyto "$APK" "$DEST/$NAME"
rclone copyto "$APK" "$DEST/latest.apk"
rclone copyto /tmp/legado-watch-latest.json "$DEST/latest.json"
echo "已发布 $VN ($VC)"
X
)'"
echo "https://mumu.cn-nb2.rains3.com/legado-watch/latest.apk"
