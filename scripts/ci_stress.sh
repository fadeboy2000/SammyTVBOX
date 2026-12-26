#!/usr/bin/env bash
# 操作壓力測試（在模擬器上照使用者的操作真的打開每個倉口、站點、播放、搜尋、直播，最後亂按）。
# 用法：bash scripts/ci_stress.sh <part 0~19>
# 結果：stress/stress.jsonl（每一步）、stress/deaths.txt（程式被關掉時的系統記錄）、stress/monkey-*.txt
set -u
PART=$1
PKG=com.fongmi.android.tv
DIR=/sdcard/Android/data/$PKG/files
OUT=stress
MINUTES=${2:-75}
mkdir -p "$OUT"
FLAVOR=leanback
# 從第幾個倉口|幾個|每個倉口幾站|總倉口從第幾站|總倉口測幾站
VALUE="$((PART * 4))|4|6|$((PART * 16))|16"
SEEDS="$((PART + 1))"
EVENTS=2500
if [ "$PART" = 16 ] || [ "$PART" = 17 ]; then
  FLAVOR=mobile
  VALUE="$(((PART - 16) * 20 + 1))|3|5|$(((PART - 16) * 60))|15"
elif [ "$PART" -ge 18 ]; then
  VALUE="0|1|2|0|3"
  SEEDS="101$PART 202$PART 303$PART 404$PART 505$PART 606$PART"
  EVENTS=6000
fi
APK=$(ls apk/*"$FLAVOR"*arm64*.apk | head -1)
echo "part $PART: $APK"
adb install -r -g "$APK" || exit 1
for p in com.google.android.apps.maps com.google.android.youtube com.google.android.apps.photos com.google.android.gm com.google.android.calendar com.android.chrome com.google.android.apps.messaging com.google.android.apps.docs com.google.android.apps.youtube.music com.google.android.videos; do
  adb shell pm disable-user --user 0 "$p" >/dev/null 2>&1 || true
done
adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow || true
adb shell settings put global hide_error_dialogs 1
adb shell setprop debug.sammytv.noauto 1
adb shell "setprop debug.sammytv.stress '$VALUE'"
adb shell getprop debug.sammytv.stress
adb logcat -G 8M
adb logcat -v threadtime > "$OUT/full-logcat.txt" 2>/dev/null &
LOGCAT_PID=$!

launch() {
  if [ "$FLAVOR" = leanback ]; then
    adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$PKG/.LauncherJapan" >/dev/null 2>&1
  else
    adb shell am start -W -n "$PKG/.ui.activity.HomeActivity" >/dev/null 2>&1
  fi
}

death() {
  {
    echo "=== $(date -u +%H:%M:%S) died: $1"
    adb shell tail -3 "$DIR/stress.jsonl" 2>/dev/null
    adb logcat -d -t 3000 | grep -vE "ERROR  *\| Failed" | grep -E "AndroidRuntime|FATAL|F libc|F DEBUG|ANR in|VM exiting|lowmemorykiller|has died|Abort message|am_|ActivityManager: Kill" | tail -60
    adb shell run-as "$PKG" tail -c 2500 files/fatal.txt 2>/dev/null
    adb shell run-as "$PKG" rm -f files/fatal.txt
  } >> "$OUT/deaths.txt" 2>&1
}

launch
END=$(( $(date +%s) + MINUTES * 60 ))
LAST=""; SAME=0; AWAY=0
while [ "$(date +%s)" -lt "$END" ]; do
  sleep 10
  adb shell ls "$DIR/stress.done" >/dev/null 2>&1 && { echo "driver done"; break; }
  if [ -z "$(adb shell pidof $PKG | tr -d '\r')" ]; then
    death "process gone"; adb shell am force-stop "$PKG"; sleep 1; launch; continue
  fi
  # 程式還活著但不在畫面上（被關掉後系統只重開了背景服務，或按返回離開了）：連續兩次就重新打開
  if adb shell dumpsys activity activities | grep -E "ResumedActivity" | grep -q "$PKG"; then AWAY=0; else AWAY=$((AWAY + 1)); fi
  if [ "$AWAY" -ge 2 ]; then
    { echo "=== $(date -u +%H:%M:%S) not in front"; adb shell tail -2 "$DIR/stress.jsonl"; adb shell dumpsys activity activities | grep -E "ResumedActivity"; } >> "$OUT/away.txt" 2>&1
    launch; AWAY=0
  fi
  # 3 分鐘沒有任何新紀錄 = 整個卡死
  NOW=$(adb shell stat -c %s "$DIR/stress.jsonl" 2>/dev/null | tr -d '\r')
  if [ "$NOW" = "$LAST" ]; then SAME=$((SAME + 1)); else SAME=0; LAST=$NOW; fi
  if [ "$SAME" -ge 18 ]; then
    adb exec-out screencap -p > "$OUT/hang-$(date +%s).png"
    death "no progress for 3 minutes"; adb shell am force-stop "$PKG"; sleep 1; launch; SAME=0
  fi
done
adb pull "$DIR/stress.jsonl" "$OUT/stress.jsonl" >/dev/null 2>&1
adb exec-out screencap -p > "$OUT/end.png"
adb shell dumpsys meminfo "$PKG" | head -40 > "$OUT/meminfo.txt"

# 亂按：方向鍵、確定、返回、點擊；不碰系統鍵
adb shell "setprop debug.sammytv.stress ''"
for s in $SEEDS; do
  adb shell am force-stop "$PKG"; sleep 1; launch; sleep 15
  timeout 1500 adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER -s "$s" --throttle 180 --pct-touch 12 --pct-motion 3 --pct-nav 35 --pct-majornav 40 --pct-syskeys 0 --pct-appswitch 5 --pct-anyevent 5 --pct-trackball 0 --pct-rotation 0 --pct-flip 0 -v "$EVENTS" > "$OUT/monkey-$s.txt" 2>&1
  grep -E "CRASH|ANR|NOT RESPONDING|Monkey finished|aborted" "$OUT/monkey-$s.txt" | head -5
  grep -qE "CRASH|NOT RESPONDING|aborted" "$OUT/monkey-$s.txt" && death "monkey seed $s"
  adb exec-out screencap -p > "$OUT/monkey-$s.png"
done
adb shell run-as "$PKG" cat files/exit_log.txt > "$OUT/exit_log.txt" 2>/dev/null
adb shell run-as "$PKG" cat files/last_crash.txt > "$OUT/last_crash.txt" 2>/dev/null
kill "$LOGCAT_PID" 2>/dev/null
grep -E "AndroidRuntime|F libc|F DEBUG|ANR in|VM exiting|has died|System.err|StrictMode|lowmemorykiller|SpiderRemote|SpiderProcess" "$OUT/full-logcat.txt" | tail -20000 | gzip > "$OUT/logcat.gz"
rm -f "$OUT/full-logcat.txt"
wc -l "$OUT"/*.jsonl "$OUT"/deaths.txt 2>/dev/null
exit 0
