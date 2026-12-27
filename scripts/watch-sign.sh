#!/bin/sh
# 开发机上执行：把 GitHub 给当前提交（或指定的提交）打好的安装包放到服务器上，准备测试和发布。
# 用法：scripts/watch-sign.sh [提交]
# 主分支 watch 的包在 GitHub 上已经签好；别的分支拿不到密钥，在服务器上签（/root/legado-watch-signing）。
# 签好的放在服务器 /root/legado-watch-out/wrist-reader-<版本号>.apk。
set -e
cd "$(dirname "$0")/.."
[ -n "$1" ] || [ -z "$(git status --porcelain)" ] || { echo "有没提交的改动，GitHub 上的包里没有它们"; exit 1; }
SHA=$(git rev-parse "${1:-HEAD}")
VN=$(git show "$SHA:watch.properties" | grep '^versionName=' | cut -d= -f2)
REPO=lanmuv/legado-watch # 克隆里还有原项目的远程，不能让 gh 猜
RUN=$(gh run list -R $REPO --workflow watch.yml --commit "$SHA" --status success --limit 1 --json databaseId --jq '.[0].databaseId // empty')
[ -n "$RUN" ] || { echo "GitHub 上还没有 $SHA 的成功构建，用 gh run list -R $REPO 查看"; exit 1; }
DIR=$(mktemp -d)
trap 'rm -rf "$DIR"' EXIT
gh run download -R $REPO "$RUN" -n signed -D "$DIR" 2>/dev/null || gh run download -R $REPO "$RUN" -n apk -D "$DIR"
# 传完、签好再换掉旧的
~/bsh "set -e; mkdir -p /root/legado-watch-out; cd /root/legado-watch-out; trap 'rm -f new.apk new.apk.idsig' EXIT; cat > new.apk
  BT=\$(ls -d /opt/android-sdk/build-tools/* | sort -V | tail -1)
  if ! \"\$BT/apksigner\" verify --print-certs new.apk 2>/dev/null | grep -Fq d3129869b4fbf18d8d4c5041c37cd0c5e997d32e6b67815541abe017145a0bc1; then
    . /root/legado-watch-signing/env
    export P=\"\$ORG_GRADLE_PROJECT_RELEASE_STORE_PASSWORD\" K=\"\$ORG_GRADLE_PROJECT_RELEASE_KEY_PASSWORD\"
    \"\$BT/apksigner\" sign --ks \"\$ORG_GRADLE_PROJECT_RELEASE_STORE_FILE\" --ks-key-alias \"\$ORG_GRADLE_PROJECT_RELEASE_KEY_ALIAS\" --ks-pass env:P --key-pass env:K new.apk
    echo 在服务器上签名
  fi
  mv new.apk wrist-reader-$VN.apk; ls -l wrist-reader-$VN.apk" < "$(find "$DIR" -name '*.apk')"
