#!/usr/bin/env bash
# 伺服器每晚的站點自主測試（在 Android 模擬器裡跑 App 的「自主測試」）。
# 用法：bash scripts/ci_selftest.sh <part> <每份倉口數> <最多分鐘>
# 結果：out/part-<part>.json（{"depots":{倉口網址:{"scores":{站點key:分數}}}}）
set -u
PART=${1:-0}
PER=${2:-auto}
MINUTES=${3:-300}
PKG=com.fongmi.android.tv
LIST=https://raw.githubusercontent.com/fadeboy2000/SammyTVBOX/sources/healthy.json
DIR=/sdcard/Android/data/$PKG/files
# auto：把目前全部倉口平均分給 10 台（以前固定每台 6 個，超過 60 個倉口時最後幾個永遠測不到）
if [ "$PER" = auto ]; then
  COUNT=$(curl -fsSL --retry 3 "$LIST" | python3 -c 'import json,sys; d=json.load(sys.stdin); print(len(d if isinstance(d, list) else d.get("urls") or d.get("depots") or []))' 2>/dev/null)
  PER=$(( (${COUNT:-70} + 9) / 10 ))
  [ "$PER" -lt 1 ] && PER=7
fi
FROM=$((PART * PER))
mkdir -p out
APK=$(ls apk/*.apk | head -1)
echo "install $APK, depots $FROM..$((FROM + PER - 1))"
adb install -r -g "$APK" || exit 1
END=$(( $(date +%s) + MINUTES * 60 ))
# 一次只測一個倉口（某個倉口讓 App 閃退時不影響其他倉口），結果逐個合併
for IDX in $(seq "$FROM" $((FROM + PER - 1))); do
  [ "$(date +%s)" -ge "$END" ] && { echo "time limit"; break; }
  adb shell am force-stop "$PKG"
  adb shell "pkill -f $PKG" >/dev/null 2>&1
  sleep 2
  adb logcat -c
  adb shell rm -f "$DIR/selftest.json" "$DIR/selftest.done"
  adb shell am start -S -W --activity-clear-task -n "$PKG/.ui.activity.SelfTestActivity" --es ci_list "$LIST" --ei ci_from "$IDX" --ei ci_count 1 >/dev/null
  START=$(date +%s)
  while [ "$(date +%s)" -lt "$END" ]; do
    sleep 15
    if adb shell ls "$DIR/selftest.done" >/dev/null 2>&1; then echo "depot $IDX done in $(( $(date +%s) - START ))s"; break; fi
    if [ -z "$(adb shell pidof $PKG | tr -d '\r')" ]; then
      echo "depot $IDX: app exited after $(( $(date +%s) - START ))s"
      adb logcat -d -b crash | tail -30
      adb logcat -d | grep -E "AndroidRuntime|FATAL|F DEBUG|SelfTest|lowmemorykiller|Process .*fongmi.* has died" | tail -40
      adb logcat -c -b crash
      break
    fi
  done
  adb pull "$DIR/selftest.json" "out/depot-$IDX.json" >/dev/null 2>&1
done
python3 - "$PART" <<'PY'
import glob, json, sys
merged = {}
for path in sorted(glob.glob("out/depot-*.json")):
    try:
        merged.update(json.load(open(path))["depots"])
    except Exception as e:
        print("skip", path, e)
json.dump({"depots": merged}, open(f"out/part-{sys.argv[1]}.json", "w"), ensure_ascii=False)
print(len(merged), "depots,", sum(len(e.get("scores", {})) for e in merged.values()), "sites scored")
PY
exit 0
