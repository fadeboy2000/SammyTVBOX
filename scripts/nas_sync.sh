#!/usr/bin/env bash
# 把某一版的安裝檔（GitHub Release）複製到家裡的 Synology NAS。
#
# 用法：scripts/nas_sync.sh <build 號碼，例如 98>   （空白 = 最新一版）
# 需要環境變數：NAS_USER、NAS_PASSWORD、NAS_QC_ID（QuickConnect ID）（GitHub secrets），GH_TOKEN（讀 Release）
# 選填：NAS_SHARE（預設 /AI-WorkingSpace）
#       NAS_KEEP（NAS 上保留幾版，預設 5）
#
# NAS 上的位置：
#   <share>/Claude/肥山米看電影/安裝檔/b<N>-<commit>/TV-小米盒子5/肥山米看電影-<commit>-TV-小米盒子5-armv7.apk|.zip
#   <share>/Claude/肥山米看電影/安裝檔/b<N>-<commit>/手機/肥山米看電影-<commit>-手機-arm64.apk|.zip
#
# 連線：先試 DDNS 直連，不通再走 QuickConnect 中繼（443）。
set -euo pipefail

: "${NAS_USER:?NAS_USER secret missing}"
: "${NAS_PASSWORD:?NAS_PASSWORD secret missing}"
QC_ID="${NAS_QC_ID:?NAS_QC_ID secret missing}"
echo "::add-mask::$QC_ID"
SHARE="${NAS_SHARE:-/AI-WorkingSpace}"
KEEP="${NAS_KEEP:-5}"
ROOT="$SHARE/Claude/肥山米看電影/安裝檔"
REPO="${GITHUB_REPOSITORY:?GITHUB_REPOSITORY missing}"

N="${1:-}"
if [ -z "$N" ]; then
  N=$(gh release list -R "$REPO" --limit 20 --json tagName --jq '.[].tagName' \
      | sed -nE 's/^b100*([0-9]+)-leanback$/\1/p' | sort -n | tail -1)
fi
CODE=$((10000 + N))
SHA=$(gh api "repos/$REPO/releases/tags/b${CODE}-leanback" --jq '.target_commitish' | cut -c1-7)
echo "build b$N commit $SHA"

work=$(mktemp -d)
gh release download "b${CODE}-leanback" -R "$REPO" -D "$work/tv" -p '*.apk' -p '*.zip'
gh release download "b${CODE}-mobile" -R "$REPO" -D "$work/phone" -p '*.apk' -p '*.zip'
mkdir -p "$work/up/TV-小米盒子5" "$work/up/手機"
for ext in apk zip; do
  mv "$work"/tv/*."$ext" "$work/up/TV-小米盒子5/肥山米看電影-$SHA-TV-小米盒子5-armv7.$ext"
  mv "$work"/phone/*."$ext" "$work/up/手機/肥山米看電影-$SHA-手機-arm64.$ext"
done

# 找一條連得到的路
pick_base() {
  local b="https://$QC_ID.synology.me:5001/webapi"
  if curl -fsS -m 15 "$b/query.cgi?api=SYNO.API.Info&version=1&method=query&query=SYNO.API.Auth" | grep -q '"success":true'; then
    echo "$b"; return
  fi
  local region
  region=$(curl -fsS -m 30 -X POST https://global.quickconnect.to/Serv.php -H 'Content-Type: application/json' \
    -d "[{\"version\":1,\"command\":\"request_tunnel\",\"stop_when_error\":false,\"stop_when_success\":true,\"id\":\"dsm_portal_https\",\"serverID\":\"$QC_ID\",\"is_gofile\":false}]" \
    | python3 -c 'import sys,json;print(json.load(sys.stdin)[0]["env"]["relay_region"])')
  echo "https://$QC_ID.$region.quickconnect.to/webapi"
}
B=$(pick_base)
case "$B" in *synology.me*) echo "NAS route: direct";; *) echo "NAS route: relay";; esac

pwfile="$work/.pw"; printf '%s' "$NAS_PASSWORD" > "$pwfile"
SID=$(curl -fsS -m 30 -X POST "$B/entry.cgi" --data-urlencode api=SYNO.API.Auth --data-urlencode version=6 \
  --data-urlencode method=login --data-urlencode "account=$NAS_USER" --data-urlencode "passwd@$pwfile" \
  --data-urlencode session=FileStation --data-urlencode format=sid \
  | python3 -c 'import sys,json;d=json.load(sys.stdin);print(d["data"]["sid"]) if d.get("success") else sys.exit("login failed: %s"%d)')
rm -f "$pwfile"
echo "::add-mask::$SID"
trap 'curl -sS -m 15 -G "$B/entry.cgi" -d api=SYNO.API.Auth -d version=6 -d method=logout -d session=FileStation --data-urlencode "_sid=$SID" >/dev/null || true; rm -rf "$work"' EXIT

DEST="$ROOT/b$N-$SHA"
for sub in "TV-小米盒子5" "手機"; do
  for f in "$work/up/$sub"/*; do
    for try in 1 2 3; do
      echo "upload $(basename "$f") -> $DEST/$sub (try $try)"
      if curl -fsS -m 3600 -X POST "$B/entry.cgi?api=SYNO.FileStation.Upload&version=2&method=upload&_sid=$SID" \
          --form-string "path=$DEST/$sub" --form-string create_parents=true --form-string overwrite=true \
          -F "file=@$f" | grep -q '"success":true'; then break; fi
      [ "$try" = 3 ] && { echo "::error::upload failed: $f"; exit 1; }
      sleep 10
    done
  done
done

# 確認大小一致
for sub in "TV-小米盒子5" "手機"; do
  for f in "$work/up/$sub"/*; do
    remote=$(curl -fsS -m 30 -G "$B/entry.cgi" -d api=SYNO.FileStation.List -d version=2 -d method=list \
      --data-urlencode "folder_path=$DEST/$sub" -d 'additional=["size"]' --data-urlencode "_sid=$SID" \
      | python3 -c 'import sys,json;n=sys.argv[1];print(next((x["additional"]["size"] for x in json.load(sys.stdin)["data"]["files"] if x["name"]==n),-1))' "$(basename "$f")")
    local_size=$(stat -c %s "$f")
    [ "$remote" = "$local_size" ] || { echo "::error::size mismatch $(basename "$f"): nas=$remote local=$local_size"; exit 1; }
    echo "ok $(basename "$f") $local_size bytes"
  done
done

# 只留最新 $KEEP 版
old=$(curl -fsS -m 30 -G "$B/entry.cgi" -d api=SYNO.FileStation.List -d version=2 -d method=list \
  --data-urlencode "folder_path=$ROOT" -d filetype=dir --data-urlencode "_sid=$SID" \
  | python3 -c '
import sys,json,re
keep=int(sys.argv[1]); fs=json.load(sys.stdin)["data"]["files"]
b=[(int(m.group(1)),f["path"]) for f in fs if (m:=re.match(r"b(\d+)-",f["name"]))]
b.sort(reverse=True)
print(json.dumps([p for _,p in b[keep:]],ensure_ascii=False))' "$KEEP")
if [ "$old" != "[]" ]; then
  echo "remove old builds: $old"
  curl -fsS -m 60 -X POST "$B/entry.cgi" -d api=SYNO.FileStation.Delete -d version=2 -d method=start \
    --data-urlencode "path=$old" -d recursive=true --data-urlencode "_sid=$SID" >/dev/null || true
fi
echo "done: $DEST"
