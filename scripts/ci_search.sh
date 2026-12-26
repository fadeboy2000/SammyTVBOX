#!/usr/bin/env bash
# 搜尋反覆測試：搜尋 → 等全部站點跑完 → 方向鍵來回瀏覽 → 打開一部確認能播。
# 用法：bash scripts/ci_search.sh <倉口序號，-1 = 總倉口> <從第幾個片名> <幾個片名> <每個片名幾輪> <最多幾分鐘> [busy|mix] [chaos|crash]
# 結果：search/stress.jsonl（每輪一行，issues 為空 = 順利）、search/deaths.txt、search/hang-*.png
# 操作測試：bash scripts/ci_search.sh ops <模式> <倉口序號> <亂數種子> <幾分鐘> [chaos|crash|forget]（模式見 OperationStress.java）
#   forget = 系統的「不保留活動」：每離開一頁就把它銷毀，回來時要能從存檔還原（記憶體小的盒子平常就會這樣）
set -u
FLAVOR=leanback
if [ "$1" = ops ]; then
  VALUE="O|$2|$3|$4"; MINUTES=$5; EXTRA="${6:-}"; IDLE=60
  [ "$2" = touch ] && FLAVOR=mobile
  [ "$2" = bad ] && { python3 scripts/ci_bad_api.py & }
else
  VALUE="S|$1|$2|$3|$4|${6:-}"; MINUTES=$5; EXTRA="${7:-}"; IDLE=80
fi
PKG=com.fongmi.android.tv
DIR=/sdcard/Android/data/$PKG/files
OUT=search
mkdir -p "$OUT"
restart_system() {
  adb shell setprop sys.boot_completed 0
  adb shell "stop; start"; sleep 5
  until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && adb shell pm path "$PKG" >/dev/null 2>&1; do sleep 3; done
  sleep 20
  # 剛裝好就重開系統，安裝時給的權限可能還沒存檔：再給一次，免得權限視窗蓋住畫面
  adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1
  adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow
}
APK=$(ls apk/*$FLAVOR*arm64*.apk | head -1)
adb install -r -g "$APK" || exit 1
for p in com.google.android.apps.maps com.google.android.youtube com.google.android.apps.photos com.google.android.gm com.google.android.calendar com.android.chrome com.google.android.apps.messaging com.google.android.apps.docs com.google.android.apps.youtube.music com.google.android.videos com.google.android.googlequicksearchbox; do
  adb shell pm disable-user --user 0 "$p" >/dev/null 2>&1 || true
done
adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow || true
adb shell settings put global hide_error_dialogs 1
adb shell settings put secure immersive_mode_confirmations confirmed
# Android 11 的 shell 讀不到 App 寫的檔案，要用 root 才看得到進度
[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 30 ] && { adb root; adb wait-for-device; sleep 3; }
adb shell mkdir -p "$DIR"
adb push scripts/ci_search.json "$DIR/search.json"
[ "$1" = ops ] && adb shell "run-as $PKG sh -c 'mkdir -p files; cat > files/search.json'" < scripts/ci_search.json
# Android 11 用 adb 建的資料夾，App 自己讀不到：交給 App
[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 30 ] && adb shell "chown -R \$(stat -c %u /data/data/$PKG) /data/media/0/Android/data/$PKG; chmod -R 777 /data/media/0/Android/data/$PKG"
# Android 14 的新返回機制收不到 App 自己送的返回鍵（遙控器與系統送鍵都正常，見 ops back）：測試改用舊機制
if [ "$1" = ops ] && [ "$2" != back ] && [ "$2" != remote ] && [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 34 ]; then
  adb root; adb wait-for-device; adb shell setprop persist.wm.debug.predictive_back 0
  [ "$EXTRA" = forget ] || restart_system
fi
adb shell setprop debug.sammytv.noauto 1
adb shell "setprop debug.sammytv.stress '$VALUE'"
[ "$EXTRA" = forget ] && { adb root; adb wait-for-device; adb shell settings put global always_finish_activities 1; restart_system; }
adb logcat -G 8M
adb logcat -v threadtime 2>/dev/null | grep --line-buffered -E "AndroidRuntime|F libc|F DEBUG|ANR in|VM exiting|has died|ElasticPool|SpiderRemote|SpiderService|SpiderScreen|SpiderProcess|SpiderTrim|lowmemorykiller" > "$OUT/logcat.txt" &

# 站點程序與播放器的完整記錄（查問題用）
adb logcat -v threadtime 2>/dev/null | grep --line-buffered -E "System.err|SpiderService|ExoPlayer|NanoHTTPD|PlayerManager" | gzip > "$OUT/site.txt.gz" &

launch() {
  [ "$FLAVOR" = mobile ] && { adb shell am start -W -n "$PKG/.ui.activity.HomeActivity" >/dev/null 2>&1; return; }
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

# 崩潰測試：一直讓站點程序以訊號 11 結束（電視盒上站點程式出錯就是這樣），主程式的程序編號從頭到尾不能變。
# 同時查主程式有沒有載入任何站點程式（/proc/<pid>/maps）。紀錄在 crash.txt、maps.txt
mainpid() { adb shell pidof "$PKG" | tr -d '\r'; }
crash() {
  sleep 60
  FIRST=$(mainpid); echo "$(date +%s) main=$FIRST" >> "$OUT/crash.txt"
  N=0
  while sleep $((10 + RANDOM % 20)); do
    N=$((N + 1))
    [ $((N % 3)) = 0 ] && WHO=spider || WHO=site
    PID=$(adb shell pidof "$PKG:$WHO" | tr -d '\r')
    [ -n "$PID" ] && adb shell "run-as $PKG kill -SEGV $PID" >/dev/null 2>&1
    sleep 3
    NOWPID=$(mainpid)
    echo "$(date +%s) $WHO $PID -> $(adb shell pidof "$PKG:$WHO" | tr -d '\r') retry=$(adb shell pidof "$PKG:retry" | tr -d '\r') main=$NOWPID $([ "$NOWPID" = "$FIRST" ] && echo same || echo CHANGED)" >> "$OUT/crash.txt"
    FIRST=$NOWPID
  done
}
# 每分鐘記一次：主程式、:site、:spider 各載入幾個站點的 jar / 原生程式
maps() {
  while sleep 60; do
    for WHO in "" :site :spider :retry :web; do
      PID=$(adb shell pidof "$PKG$WHO" | tr -d '\r')
      [ -n "$PID" ] && echo "$(date +%s) main$WHO $(adb shell "su 0 cat /proc/$PID/maps" | grep -oE '/data/(data|user/0)/[^ ]*' | grep -E '/cache/jar/|\.so$|/files/.*\.so' | grep -v -i chaquopy | sort -u | tr '\n' ' ' | cut -c1-600)" >> "$OUT/maps.txt"
    done
  done
}

# 每分鐘記一次各程序的記憶體（KB）與主程式目前有幾個頁面／畫面元件（只增不減 = 有東西沒放掉）、畫面流暢度。紀錄在 memory.txt
memory() {
  while sleep 60; do
    for WHO in "" :site :spider :retry :web; do
      PID=$(adb shell pidof "$PKG$WHO" | tr -d '\r')
      [ -n "$PID" ] && echo "$(date +%s) main$WHO $(adb shell dumpsys meminfo "$PID" | tr -d '\r' | awk '/^ *(Java Heap|Native Heap|Code|Stack|Graphics|Private Other|System):/{k=$1$2; sub(/:.*/,"",k); v=$0; sub(/^[^:]*: */,"",v); split(v,a," "); printf "%s=%s ",k,a[1]} /TOTAL PSS:/{printf "PSS=%s ",$3} /Activities:/{for(i=1;i<NF;i++) if($i=="Activities:") printf "Activities=%s ",$(i+1)} /Views:/{for(i=1;i<NF;i++) if($i=="Views:") printf "Views=%s ",$(i+1)}')" >> "$OUT/memory.txt"
    done
    echo "$(date +%s) jank $(adb shell dumpsys gfxinfo "$PKG" reset | tr -d '\r' | grep -E "Total frames rendered|Janky frames:|9[05]th percentile" | head -4 | tr '\n' ' ')" >> "$OUT/memory.txt"
  done
}

# 返回鍵檢查（ops back）：用系統的送鍵工具（和遙控器走同一條路）看返回鍵離不離得開頁面，新舊兩種返回機制各跑一次
back() {
  adb shell am force-stop "$PKG"; launch; sleep 30
  for PAGE in 1 2; do
    adb shell am start -n "$PKG/.ui.activity.LiveActivity" >/dev/null 2>&1; sleep 8
    for N in 0 1 2 3 4 5; do
      echo "$1 $PAGE back=$N $(adb shell dumpsys activity activities | grep -m1 -E 'ResumedActivity' | tr -d '\r')" >> "$OUT/back.txt"
      [ "$N" = 0 ] && adb shell dumpsys window windows | grep -iE "mCurrentFocus|OnBackInvoked" >> "$OUT/back.txt"
      adb shell input keyevent 4; sleep 2
    done
    adb exec-out screencap -p > "$OUT/back-$1-$PAGE.png"
  done
}
# 遙控器檢查（ops remote）：按鍵全部由系統送（和真的遙控器同一條路），看首頁與各頁亂按時焦點會不會不見、返回鍵回不回得到首頁。
# App 自己送鍵在 Android 14 不完整，那邊看到的「焦點不見」要用這個確認。紀錄在 remote.txt
focused() { adb shell dumpsys activity top | tr -d '\r' | grep -A400 "ACTIVITY $PKG/" | grep -cE '\{[0-9a-f]+ .{9} .F'; }
page() { adb shell dumpsys activity activities | grep -m1 ResumedActivity | grep -oE "$PKG/[^ ]+" | tr -d '\r' | sed 's/LauncherJapan/HomeActivity/'; }
remote() {
  adb shell am force-stop "$PKG"; launch; sleep 40
  END=$(( $(date +%s) + MINUTES * 60 )); N=0; LOST=0; STUCK=0
  while [ "$(date +%s)" -lt "$END" ]; do
    N=$((N + 1)); KEYS=""
    for _ in $(seq $((10 + RANDOM % 30))); do KEYS="$KEYS $(echo 20 20 20 22 22 21 19 19 23 82 | cut -d' ' -f$((1 + RANDOM % 10)))"; done
    adb shell input keyevent $KEYS; sleep 3
    WHERE=$(page); F=$(focused)
    # 還在載入時本來就沒有焦點：再等一下才算
    for _ in 1 2 3 4; do [ "$F" -gt 0 ] && break; sleep 3; F=$(focused); done
    [ "$F" = 0 ] && { LOST=$((LOST + 1)); adb shell dumpsys window | grep -m1 mCurrentFocus | sed "s/^/$N lost /" >> "$OUT/remote.txt"; [ "$LOST" -le 8 ] && adb exec-out screencap -p > "$OUT/lost-$N.png"; }
    B=0; while [ "$B" -lt 8 ] && ! page | grep -q HomeActivity; do adb shell input keyevent 4; sleep 2; B=$((B + 1)); done
    page | grep -q HomeActivity || { STUCK=$((STUCK + 1)); adb exec-out screencap -p > "$OUT/stuck-$N.png"; adb shell am force-stop "$PKG"; launch; sleep 20; }
    echo "$N page=$WHERE focus=$F back=$B lost=$LOST stuck=$STUCK keys=$KEYS" >> "$OUT/remote.txt"
  done
}
if [ "$1" = ops ] && [ "$2" = remote ]; then
  adb shell "setprop debug.sammytv.stress ''"
  maps & memory &
  remote
  tail -1 "$OUT/remote.txt"; kill $(jobs -p) 2>/dev/null; sleep 1; gzip -f "$OUT/logcat.txt"; exit 0
fi

if [ "$1" = ops ] && [ "$2" = back ]; then
  adb shell "setprop debug.sammytv.stress ''"
  back new
  adb root; adb wait-for-device; adb shell setprop persist.wm.debug.predictive_back 0
  adb shell "stop; start"; sleep 5
  until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && adb shell pm path "$PKG" >/dev/null 2>&1; do sleep 3; done; sleep 20
  adb shell setprop debug.sammytv.noauto 1
  back old
  cat "$OUT/back.txt"; kill $(jobs -p) 2>/dev/null; exit 0
fi

launch
[ "$EXTRA" = "crash" ] && { crash & }
maps &
memory &
[ "$EXTRA" = "chaos" ] && { chaos & }
END=$(( $(date +%s) + MINUTES * 60 ))
LAST=""; SAME=0; AWAY=0
while [ "$(date +%s)" -lt "$END" ]; do
  sleep 10
  if [ ! -f "$OUT/dialog.png" ] && adb shell grep -q '\"ev\":\"dialog\"' "$DIR/stress.jsonl" 2>/dev/null; then
    adb exec-out screencap -p > "$OUT/dialog.png"
    adb shell dumpsys window | grep -E "mCurrentFocus|mFocusedApp" > "$OUT/dialog.txt"
    # 有螢幕鍵盤時第一下返回只收鍵盤；視窗沒開成功就不按，免得影響後面的步驟
    adb shell grep '\"ev\":\"dialog\"' "$DIR/stress.jsonl" | grep -q '"covered":true' && {
      adb shell input keyevent 4; sleep 2
    adb shell dumpsys window | grep mCurrentFocus | grep -q ":site\|u0 com.fongmi.android.tv/com.fongmi" || adb shell input keyevent 4
    }
  fi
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
  # 13 分鐘（操作測試 10 分鐘）以上沒有新紀錄（一輪最多搜 5 分鐘 + 放三部各 1.5 分鐘）= 整個卡死
  NOW=$(adb shell stat -c %s "$DIR/stress.jsonl" 2>/dev/null | tr -d '\r')
  if [ "$NOW" = "$LAST" ]; then SAME=$((SAME + 1)); else SAME=0; LAST=$NOW; fi
  if [ "$SAME" -ge "$IDLE" ]; then
    adb exec-out screencap -p > "$OUT/hang-$(date +%s).png"
    death "no progress"; adb shell am force-stop "$PKG"; sleep 1; launch; SAME=0
  fi
done
# 最後一份記憶體內容（先要求回收），查是什麼東西沒放掉
if [ "$1" = ops ]; then
  PID=$(adb shell pidof "$PKG" | tr -d '\r')
  [ -n "$PID" ] && adb shell "am dumpheap -g $PID /data/local/tmp/main.hprof" && sleep 20 && adb pull /data/local/tmp/main.hprof "$OUT/main.hprof" >/dev/null 2>&1 && gzip -f "$OUT/main.hprof"
fi
adb pull "$DIR/stress.jsonl" "$OUT/stress.jsonl" >/dev/null 2>&1
adb exec-out screencap -p > "$OUT/end.png"
adb shell run-as "$PKG" cat files/exit_log.txt > "$OUT/exit_log.txt" 2>/dev/null
adb shell run-as "$PKG" cat files/last_crash.txt > "$OUT/last_crash.txt" 2>/dev/null
kill $(jobs -p) 2>/dev/null; sleep 1
gzip -f "$OUT/logcat.txt"
grep -c '"kind":"round".*"ev":"end"\|"ev":"end".*"kind":"round"' "$OUT/stress.jsonl"
exit 0
