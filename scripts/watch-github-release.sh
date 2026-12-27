#!/bin/sh
# 开发机上执行：把对象存储上刚发布的版本同样发到 GitHub Release。应用优先从 GitHub 更新，对象存储只作备用。
# 用法：scripts/watch-github-release.sh [说明.md]    不给说明文件时用更新说明
# watch-release.sh 最后会自动运行它；中途失败可以单独重跑。
set -e
cd "$(dirname "$0")/.."
REPO=lanmuv/legado-watch
VN=$(grep '^versionName=' watch.properties | cut -d= -f2)
SHA=$(git rev-parse HEAD)
DIR=$(mktemp -d)
trap 'rm -rf "$DIR"' EXIT
mkdir "$DIR/out"
curl -fsS "https://mumu.cn-nb2.rains3.com/legado-watch/latest.json?t=$(date +%s)" -o "$DIR/out/latest.json"
RUN=$(gh run list -R $REPO --workflow watch.yml --commit "$SHA" --status success --limit 1 --json databaseId --jq '.[0].databaseId // empty')
[ -n "$RUN" ] || { echo "GitHub 上还没有 $SHA 的成功构建"; exit 1; }
gh run download -R $REPO "$RUN" -n signed -D "$DIR/signed"
mv "$(find "$DIR/signed" -name '*.apk')" "$DIR/out/wrist-reader-$VN.apk"
# 必须和对象存储上的是同一个版本、同一个文件，这样下到一半换来源才能接着下
python3 -I - "$DIR/out" "$VN" "${1:-}" > "$DIR/notes.md" <<'P'
import hashlib, json, sys
out, vn, notes = sys.argv[1:]
m = json.load(open(f"{out}/latest.json"))
files = list(m["files"].values()) if "files" in m else [m]
if m["versionName"] != vn:
    sys.exit(f"对象存储上是 {m['versionName']}，不是 {vn}，先运行发布脚本")
for f in files:
    if hashlib.sha256(open(f"{out}/{f['apk']}", "rb").read()).hexdigest() != f["sha256"]:
        sys.exit(f"{f['apk']} 和对象存储上的不一样")
print(open(notes).read() if notes else m["notes"])
print("\nSHA-256：\n" + "\n".join(f"- {f['apk']}：`{f['sha256']}`" for f in files))
P
# 先建草稿，传完再公开，免得看到新版本却下载不到
gh release view "v$VN" -R $REPO >/dev/null 2>&1 ||
  gh release create "v$VN" -R $REPO --draft --target "$SHA" --title "腕上阅读 $VN" --notes-file "$DIR/notes.md"
gh release upload "v$VN" -R $REPO --clobber "$DIR"/out/*
gh release edit "v$VN" -R $REPO --draft=false --latest
for i in 1 2 3 4 5 6; do
  curl -fsSL "https://github.com/$REPO/releases/latest/download/latest.json" | cmp -s - "$DIR/out/latest.json" && { echo "GitHub 已发布 $VN"; exit; }
  sleep 5
done
echo "已发布，但 releases/latest 还没有指向 $VN，稍后再看一次"; exit 1
