#!/usr/bin/env bash
# 在模擬器上安裝 APK 並截圖。用法：scripts/ci_screenshots.sh mobile|leanback
set -u
FLAVOR="$1"
PKG="com.fongmi.android.tv"
OUT="shots/$FLAVOR"
mkdir -p "$OUT"

APK=$(ls apk/*"$FLAVOR"*arm64*.apk 2>/dev/null | head -1)
[ -z "$APK" ] && APK=$(ls apk/*"$FLAVOR"*.apk | head -1)
echo "Installing $APK"
adb install -r -g "$APK" || exit 1

shot() {
  sleep "${2:-3}"
  adb exec-out screencap -p > "$OUT/$1.png"
  echo "captured $1"
}

# 依 resource-id 找到元件中心點並點擊
tap_id() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml "$OUT/$2.xml" >/dev/null 2>&1
  local b
  b=$(grep -o "resource-id=\"$PKG:id/$1\"[^>]*bounds=\"[^\"]*\"" "$OUT/$2.xml" | head -1 | grep -o '\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]')
  [ -z "$b" ] && { echo "id $1 not found"; return 1; }
  read -r x1 y1 x2 y2 <<< "$(echo "$b" | tr -c '0-9' ' ')"
  adb shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
}

key() {
  for k in "$@"; do adb shell input keyevent "$k"; sleep 0.6; done
}

adb shell am start -W -n "$PKG/.ui.activity.HomeActivity"
shot 01-home 12

if [ -n "${CONFIG_URL:-}" ]; then
  adb forward tcp:9978 tcp:9978
  curl -s --max-time 10 -d "do=setting" --data-urlencode "text=$CONFIG_URL" http://127.0.0.1:9978/action || true
  shot 02-home-config 25
fi

if [ "$FLAVOR" = "leanback" ]; then
  # 首頁功能列：點播、搜尋、收藏、推送、設定（無直播時）
  key KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT
  key KEYCODE_DPAD_CENTER
  shot 03-setting 4
  key KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER
  shot 04-auto-source 3
else
  # 手機版：點底部導覽列的「設定」，再點「自動倉口」
  tap_id setting home-ui && shot 03-setting 4
  tap_id source setting-ui && shot 04-auto-source 3
fi

adb logcat -d -t 400 > "$OUT/logcat.txt" 2>/dev/null || true
exit 0
