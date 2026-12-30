#!/usr/bin/env bash
# 實機壓力測試在模擬器上先驗證一次（提交說明含 [實機測試]，工作流程 search-stress.yml）。
# 用法：bash scripts/ci_device.sh <leanback|mobile> <all|open>
#   all：完整跑一次縮小版 → 待機喚醒 → 測到一半把程式關掉再打開 → 用實體按鍵停止
#   open：別的程式連續送影片進來，播放頁不能越疊越多
# 結果：search/report-*.txt、search/check.txt（FAIL 就是有問題）、search/*.png
set -u
FLAVOR=$1; MODE=$2
PKG=com.fongmi.android.tv
DIR=/sdcard/Android/data/$PKG/files
OUT=search
mkdir -p "$OUT"
adb install -r -g "$(ls apk/*"$FLAVOR"*arm64*.apk | head -1)" || exit 1
adb root; adb wait-for-device; sleep 3
adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow
adb shell settings put secure immersive_mode_confirmations confirmed
adb shell settings put global hide_error_dialogs 1
adb shell setprop debug.sammytv.noauto 1
adb shell pm disable-user --user 0 com.google.android.apps.messaging >/dev/null 2>&1
adb logcat -G 8M
adb logcat -v threadtime 2>/dev/null | gzip > "$OUT/logcat.txt.gz" &
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
key() { for k in "$@"; do adb shell input keyevent "$k"; sleep 1; done; }
note() { echo "$*" | tee -a "$OUT/check.txt"; }
expect() { if eval "$2"; then note "OK   $1"; else note "FAIL $1"; fi; }
main() { adb shell pidof "$PKG" | tr -d '\r'; }
resumed() { adb shell dumpsys activity activities | grep -m1 -E "mResumedActivity|ResumedActivity:"; }
pages() { adb shell dumpsys activity activities | grep -cE "^ *\* Hist +#[0-9]+: ActivityRecord\{[^}]*VideoActivity"; }
prefs() { adb shell run-as "$PKG" cat "shared_prefs/${PKG}_preferences.xml" | grep -oE 'name="(player_engine|render)" value="[0-9]"' | sort | tr '\n' ' '; }
device() { adb shell am start -n "$PKG/.ui.activity.DeviceStressActivity" >/dev/null; }
report() { adb shell run-as "$PKG" cat "files/$1" 2>/dev/null; }
running() { adb shell run-as "$PKG" ls files/device_stress_state.json 2>/dev/null | grep -q state; }
wait_done() { for i in $(seq "$1"); do sleep 5; running || return 0; done; return 1; }
# 模擬實體遙控器：直接寫進鍵盤裝置（adb input 送的鍵沒有裝置，測試中會被忽略）
hard_key() {
  local dev
  dev=$(adb shell getevent -pl 2>/dev/null | awk '/add device/{d=$NF} /KEY_BACK|KEY_ENTER/{print d; exit}' | tr -d '\r')
  adb shell "sendevent $dev 1 $1 1; sendevent $dev 0 0 0; sleep 0.1; sendevent $dev 1 $1 0; sendevent $dev 0 0 0"
}
adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 || adb shell am start -W -n "$PKG/.ui.activity.HomeActivity"
sleep 60; shot 00-home; resumed

if [ "$MODE" = open ]; then
  python3 scripts/ci_mock_api.py > "$OUT/mock.log" 2>&1 &
  sleep 2; before=$(main)
  for i in $(seq 10); do
    if [ $((i % 2)) = 1 ]; then adb shell am start -a android.intent.action.VIEW -d "http://10.0.2.2:8765/v/a$i.mp4" -t video/mp4 -n "$(adb shell cmd package resolve-activity --brief -a android.intent.action.VIEW -t video/mp4 -d http://10.0.2.2:8765/v/a.mp4 "$PKG" | tail -1 | tr -d '\r')" 2>&1 | tail -1
    else adb shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "http://10.0.2.2:8765/v/a$i.mp4" "$PKG" 2>&1 | tail -1; fi
    sleep 7
    note "第 $i 次：$(resumed) 播放頁 $(pages)"
    [ "$i" -le 2 ] && shot "open-$i"
  done
  shot open-last
  expect "連開 10 次後只有一個播放頁" '[ "$(pages)" = 1 ]'
  expect "停在播放頁" 'resumed | grep -q VideoActivity'
  for i in 1 2 3; do adb shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "http://10.0.2.2:8765/v/fast$i.mp4" "$PKG" >/dev/null 2>&1; done
  sleep 10; shot open-fast
  expect "很快連送 3 次也只有一個播放頁" '[ "$(pages)" = 1 ]'
  key KEYCODE_BACK; sleep 2; key KEYCODE_BACK; sleep 3
  shot open-back; note "返回後：$(resumed)"
  expect "主程式沒有重開" '[ "$(main)" = "$before" ]'
  exit 0
fi

python3 scripts/ci_mock_api.py > "$OUT/mock.log" 2>&1 &
device; sleep 5; shot 01-menu; key KEYCODE_BACK
adb shell am start -n "$PKG/.ui.activity.SettingActivity" >/dev/null 2>&1; sleep 2; shot 02-setting
settings=$(prefs); before=$(main)
adb shell setprop debug.sammytv.depot http://10.0.2.2:8765/config.json
adb shell setprop debug.sammytv.device CI; device
sleep 40; shot 03-running
for i in $(seq 200); do
  sleep 8
  running || break
  [ $((i % 6)) = 0 ] && shot "run-$(printf %03d "$i")"
done
expect "縮小版有跑完" '! running'
sleep 4; shot 04-report; report device_stress_report.txt | tee "$OUT/report-ci.txt"
expect "主程式沒有重開" '[ "$(main)" = "$before" ]'
expect "播放器設定有還原（$settings）" '[ "$(prefs | sed "s/name=.player_engine. value=.0. *//")" = "$(echo "$settings" | sed "s/name=.player_engine. value=.0. *//")" ] || prefs'
adb shell setprop debug.sammytv.device '""'
key KEYCODE_BACK

# 待機喚醒
device; sleep 4
if [ "$FLAVOR" = leanback ]; then
  key KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN; shot 05-menu-standby; key KEYCODE_DPAD_CENTER
  for n in 1 2; do
    sleep 22; shot "06-standby-$n"; adb shell input keyevent 223; sleep 15; adb shell input keyevent 224; sleep 3; adb shell wm dismiss-keyguard; sleep 25
  done
  expect "待機測試有結束" 'wait_done 30'
  sleep 3; shot 07-standby-report; report device_stress_standby.txt | tee "$OUT/report-standby.txt"
  key KEYCODE_BACK
  device; sleep 4; key KEYCODE_DPAD_CENTER; sleep 45; shot 08-short
  hard_key 158; sleep 3; shot 09-stopping
  expect "按實體按鍵會停" 'wait_done 20'
  sleep 3; shot 10-stopped; report device_stress_report.txt | tee "$OUT/report-stopped.txt"
  expect "報告寫了停止原因" 'grep -q "遙控器按鍵（BACK" "$OUT/report-stopped.txt"'
fi

# 測到一半程式被關掉
adb shell setprop debug.sammytv.device CI; key KEYCODE_BACK; device; sleep 60
adb shell kill -9 "$(main)"; sleep 3
adb shell setprop debug.sammytv.device '""'
adb shell am force-stop "$PKG"; sleep 1
adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
expect "重開後狀態檔有清掉" 'wait_done 24'
sleep 5; shot 11-recovered; report device_stress_report.txt | tee "$OUT/report-killed.txt"
expect "報告寫了程式被關掉" 'grep -q 程式被關掉 "$OUT/report-killed.txt"'
note "播放器設定：$(prefs)"
adb logcat -d -b crash > "$OUT/crash.txt"; cat "$OUT/crash.txt" | head -60
