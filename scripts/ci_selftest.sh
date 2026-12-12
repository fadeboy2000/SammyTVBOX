#!/usr/bin/env bash
# 伺服器每晚的站點自主測試（在 Android 模擬器裡跑 App 的「自主測試」）。
# 用法：bash scripts/ci_selftest.sh <part> <每份倉口數> <最多分鐘>
# 結果：out/part-<part>.json（{"depots":{倉口網址:{"scores":{站點key:分數}}}}）
set -u
PART=${1:-0}
PER=${2:-6}
MINUTES=${3:-300}
FROM=$((PART * PER))
PKG=com.fongmi.android.tv
LIST=https://raw.githubusercontent.com/fadeboy2000/SammyTVBOX/sources/healthy.json
DIR=/sdcard/Android/data/$PKG/files
mkdir -p out
APK=$(ls apk/*.apk | head -1)
echo "install $APK, depots $FROM..$((FROM + PER - 1))"
adb install -r -g "$APK" || exit 1
adb shell rm -f "$DIR/selftest.json" "$DIR/selftest.done"
launch() {
  adb shell am start -n "$PKG/.ui.activity.SelfTestActivity" --es ci_list "$LIST" --ei ci_from "$1" --ei ci_count "$2"
}
launch "$FROM" "$PER"
END=$(( $(date +%s) + MINUTES * 60 ))
while [ "$(date +%s)" -lt "$END" ]; do
  sleep 30
  adb pull "$DIR/selftest.json" "out/part-$PART.json" >/dev/null 2>&1
  if adb shell ls "$DIR/selftest.done" >/dev/null 2>&1; then echo "done"; break; fi
  if [ -z "$(adb shell pidof $PKG | tr -d '\r')" ]; then echo "app exited"; adb logcat -d -b crash > "out/crash-$PART.txt"; break; fi
done
adb pull "$DIR/selftest.json" "out/part-$PART.json" >/dev/null 2>&1
python3 - "$PART" <<'PY'
import json, sys
try:
    d = json.load(open(f"out/part-{sys.argv[1]}.json"))["depots"]
    print(len(d), "depots,", sum(len(e.get("scores", {})) for e in d.values()), "sites scored")
except Exception as e:
    print("no result", e)
PY
exit 0
