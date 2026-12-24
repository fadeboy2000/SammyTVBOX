#!/usr/bin/env bash
# 搜尋反覆測試：搜尋 → 等全部站點跑完 → 方向鍵來回瀏覽 → 打開一部確認能播。
# 用法：bash scripts/ci_search.sh <倉口序號，-1 = 總倉口> <從第幾個片名> <幾個片名> <每個片名幾輪> <最多幾分鐘> [busy|mix] [chaos]
# 結果：search/stress.jsonl（每輪一行，issues 為空 = 順利）、search/deaths.txt、search/hang-*.png
set -u
MINUTES=$5
PKG=com.fongmi.android.tv
DIR=/sdcard/Android/data/$PKG/files
OUT=search
mkdir -p "$OUT"
APK=$(ls apk/*leanback*arm64*.apk | head -1)
adb install -r -g "$APK" || exit 1
for p in com.google.android.apps.maps com.google.android.youtube com.google.android.apps.photos com.google.android.gm com.google.android.calendar com.android.chrome com.google.android.apps.messaging com.google.android.apps.docs com.google.android.apps.youtube.music com.google.android.videos com.google.android.googlequicksearchbox; do
  adb shell pm disable-user --user 0 "$p" >/dev/null 2>&1 || true
done
adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow || true
adb shell settings put global hide_error_dialogs 1
adb shell settings put secure immersive_mode_confirmations confirmed
adb shell mkdir -p "$DIR"
adb push scripts/ci_search.json "$DIR/search.json"
adb shell setprop debug.sammytv.noauto 1
adb shell "setprop debug.sammytv.stress 'S|$1|$2|$3|$4|${6:-}'"
adb logcat -G 8M
adb logcat -v threadtime 2>/dev/null | grep --line-buffered -E "AndroidRuntime|F libc|F DEBUG|ANR in|VM exiting|has died|ElasticPool|SpiderRemote|SpiderTrim|lowmemorykiller" > "$OUT/logcat.txt" &

launch() {
  adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$PKG/.LauncherJapan" >/dev/null 2>&1
}

death() {
  {
    echo "=== $(date -u +%H:%M:%S) $1"
    adb shell tail -2 "$DIR/stress.jsonl"
    tail -60 "$OUT/logcat.txt"
    adb shell run-as "$PKG" tail -c 2500 files/fatal.txt 2>/dev/null
    adb shell run-as "$PKG" rm -f files/fatal.txt
  } >> "$OUT/deaths.txt" 2>&1
}

# 干擾：每隔 40～100 秒隨機來一次平常會遇到的狀況。紀錄在 chaos.txt，方便和每輪結果對時間
chaos() {
  sleep 120
  while sleep $((40 + RANDOM % 60)); do
    case $((RANDOM % 6)) in
      0) WHAT="斷網 20 秒"; adb shell "svc wifi disable; svc data disable"; sleep 20; adb shell "svc wifi enable; svc data enable";;
      1) WHAT="待機 8 秒"; adb shell input keyevent 223; sleep 8; adb shell "input keyevent 224; wm dismiss-keyguard";;
      2) WHAT="按首頁鍵再打開"; adb shell input keyevent 3; sleep 6; launch;;
      3) WHAT="系統說記憶體不足"; adb shell am send-trim-memory "$PKG" RUNNING_CRITICAL;;
      4) WHAT="搜尋程序被關掉"; adb shell "run-as $PKG sh -c 'kill -9 \$(pidof $PKG:spider)'";;
      5) WHAT="網路很慢 30 秒"; adb emu network speed edge; sleep 30; adb emu network speed full;;
    esac >/dev/null 2>&1
    echo "$(date +%s) $WHAT" >> "$OUT/chaos.txt"
  done
}

launch
[ "${7:-}" = "chaos" ] && { chaos & }
END=$(( $(date +%s) + MINUTES * 60 ))
LAST=""; SAME=0; AWAY=0
while [ "$(date +%s)" -lt "$END" ]; do
  sleep 10
  adb shell ls "$DIR/stress.done" >/dev/null 2>&1 && { echo "driver done"; break; }
  if [ -z "$(adb shell pidof $PKG | tr -d '\r')" ] && sleep 8 && [ -z "$(adb shell pidof $PKG | tr -d '\r')" ]; then
    death "process gone"; adb shell am force-stop "$PKG"; sleep 1; launch; continue
  fi
  # 模擬器自己的桌面沒有回應時會跳出視窗搶走焦點：關掉它（和 App 無關）
  WINDOW=$(adb shell dumpsys window | grep -m1 mCurrentFocus)
  case "$WINDOW" in
    *"Not Responding"*) echo "$(date -u +%H:%M:%S) $WINDOW" >> "$OUT/away.txt"
      case "$WINDOW" in
        *fongmi*) adb exec-out screencap -p > "$OUT/anr-$(date +%s).png"; death "ANR"; adb shell am force-stop "$PKG"; sleep 1; launch;;
        *) adb shell am force-stop com.google.android.apps.nexuslauncher;;
      esac;;
  esac
  if adb shell dumpsys activity activities | grep -E "ResumedActivity" | grep -q "$PKG"; then AWAY=0; else AWAY=$((AWAY + 1)); fi
  if [ "$AWAY" -ge 2 ]; then echo "$(date -u +%H:%M:%S) not in front" >> "$OUT/away.txt"; launch; AWAY=0; fi
  # 13 分鐘以上沒有新紀錄（一輪最多搜 5 分鐘 + 放三部各 1.5 分鐘）= 整個卡死
  NOW=$(adb shell stat -c %s "$DIR/stress.jsonl" 2>/dev/null | tr -d '\r')
  if [ "$NOW" = "$LAST" ]; then SAME=$((SAME + 1)); else SAME=0; LAST=$NOW; fi
  if [ "$SAME" -ge 80 ]; then
    adb exec-out screencap -p > "$OUT/hang-$(date +%s).png"
    death "no progress"; adb shell am force-stop "$PKG"; sleep 1; launch; SAME=0
  fi
done
adb pull "$DIR/stress.jsonl" "$OUT/stress.jsonl" >/dev/null 2>&1
adb exec-out screencap -p > "$OUT/end.png"
adb shell run-as "$PKG" cat files/exit_log.txt > "$OUT/exit_log.txt" 2>/dev/null
adb shell run-as "$PKG" cat files/last_crash.txt > "$OUT/last_crash.txt" 2>/dev/null
kill %2 2>/dev/null
gzip -f "$OUT/logcat.txt"
grep -c '"kind":"round".*"ev":"end"\|"ev":"end".*"kind":"round"' "$OUT/stress.jsonl"
exit 0
