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
# 這次建置沒有發版（例如分支沒包含最新 fongmi 而被略過）：沒有東西可複製，不算失敗
if ! gh api "repos/$REPO/releases/tags/b${CODE}-leanback" >/dev/null 2>&1; then
  echo "::warning::release b${CODE}-leanback not found, nothing to copy"; exit 0
fi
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

# 內容核對（b102，複審）：大小相同不代表內容相同。用 NAS 的 FileStation.MD5 算檔案摘要，和本機比對；
# 不一致就失敗、不清舊版。NAS 不支援這個 API 時只警告（仍有上面的大小核對）。
md5_remote() {
  local path="$1" task out
  task=$(curl -fsS -m 30 -G "$B/entry.cgi" -d api=SYNO.FileStation.MD5 -d version=2 -d method=start     --data-urlencode "file_path=$path" --data-urlencode "_sid=$SID"     | python3 -c 'import sys,json;d=json.load(sys.stdin);print(d["data"]["taskid"]) if d.get("success") else sys.exit(1)') || return 1
  for _ in $(seq 1 360); do
    out=$(curl -fsS -m 30 -G "$B/entry.cgi" -d api=SYNO.FileStation.MD5 -d version=2 -d method=status       --data-urlencode "taskid=$task" --data-urlencode "_sid=$SID"       | python3 -c 'import sys,json;d=json.load(sys.stdin);x=d.get("data") or {};print(x.get("md5","") if d.get("success") and x.get("finished") else ("" if d.get("success") else "ERR"))') || return 1
    [ "$out" = "ERR" ] && return 1
    [ -n "$out" ] && { echo "$out"; return 0; }
    sleep 5
  done
  return 1
}
# b104（issue 13 P2）：拿不到 MD5 的檔案先記下來，一分鐘後補驗一次。仍拿不到就標記「部分驗證」：
#   不在這版放 verified.txt，清舊版時一定保留最後一個完整驗證過的版本。
check_md5() {
  local sub="$1" f="$2" name local_md5 remote_md5=""
  name=$(basename "$f")
  local_md5=$(md5sum "$f" | cut -d' ' -f1)
  for try in 1 2 3; do
    remote_md5=$(md5_remote "$DEST/$sub/$name") && break
    remote_md5=""; sleep 5
  done
  if [ -z "$remote_md5" ]; then return 2; fi
  [ "$remote_md5" = "$local_md5" ] || { echo "::error::content mismatch $name: nas=$remote_md5 local=$local_md5"; exit 1; }
  echo "md5 ok $name $local_md5"
  echo "$local_md5  $sub/$name" >> "$work/verified.txt"
}
: > "$work/verified.txt"
pending=()
for sub in "TV-小米盒子5" "手機"; do
  for f in "$work/up/$sub"/*; do
    rc=0; check_md5 "$sub" "$f" || rc=$?
    [ "$rc" = 2 ] && pending+=("$sub|$f")
  done
done
if [ "${#pending[@]}" -gt 0 ]; then
  echo "MD5 unavailable for ${#pending[@]} file(s), re-checking in 60s"
  sleep 60
  still=()
  for item in "${pending[@]}"; do
    rc=0; check_md5 "${item%%|*}" "${item#*|}" || rc=$?
    [ "$rc" = 2 ] && still+=("$item")
  done
  pending=("${still[@]+"${still[@]}"}")
fi
if [ "${#pending[@]}" -gt 0 ]; then
  for item in "${pending[@]}"; do echo "::warning::NAS MD5 check unavailable for $(basename "${item#*|}") (size check passed) — build marked partially verified"; done
  VERIFIED=0
else
  VERIFIED=1
  curl -fsS -m 120 -X POST "$B/entry.cgi?api=SYNO.FileStation.Upload&version=2&method=upload&_sid=$SID" \
    --form-string "path=$DEST" --form-string create_parents=true --form-string overwrite=true \
    -F "file=@$work/verified.txt" | grep -q '"success":true' || { echo "::warning::could not write verified.txt"; VERIFIED=0; }
fi
echo "verification: $([ "$VERIFIED" = 1 ] && echo complete || echo partial)"

# 只留最新 $KEEP 版；另外永遠保留「最新一個完整驗證過（有 verified.txt）」的版本
dirs=$(curl -fsS -m 30 -G "$B/entry.cgi" -d api=SYNO.FileStation.List -d version=2 -d method=list \
  --data-urlencode "folder_path=$ROOT" -d filetype=dir --data-urlencode "_sid=$SID" \
  | python3 -c '
import sys,json,re
fs=json.load(sys.stdin)["data"]["files"]
b=[(int(m.group(1)),f["path"]) for f in fs if (m:=re.match(r"b(\d+)-",f["name"]))]
b.sort(reverse=True)
print("\n".join(p for _,p in b))')
has_marker() {
  curl -fsS -m 30 -G "$B/entry.cgi" -d api=SYNO.FileStation.List -d version=2 -d method=list \
    --data-urlencode "folder_path=$1" -d filetype=file --data-urlencode "_sid=$SID" \
    | python3 -c 'import sys,json;d=json.load(sys.stdin);sys.exit(0 if any(f["name"]=="verified.txt" for f in (d.get("data") or {}).get("files",[])) else 1)'
}
last_verified=""
while IFS= read -r dir; do
  [ -z "$dir" ] && continue
  if has_marker "$dir"; then last_verified="$dir"; break; fi
done <<< "$dirs"
echo "last fully verified build: ${last_verified:-none}"
old=$(printf '%s\n' "$dirs" | sed '/^$/d' | tail -n +$((KEEP + 1)) | python3 -c '
import sys,json
keep=sys.argv[1]
print(json.dumps([l.strip() for l in sys.stdin if l.strip() and l.strip()!=keep],ensure_ascii=False))' "$last_verified")
if [ "$old" != "[]" ]; then
  echo "remove old builds: $old"
  curl -fsS -m 60 -X POST "$B/entry.cgi" -d api=SYNO.FileStation.Delete -d version=2 -d method=start \
    --data-urlencode "path=$old" -d recursive=true --data-urlencode "_sid=$SID" >/dev/null || true
fi
echo "done: $DEST"
