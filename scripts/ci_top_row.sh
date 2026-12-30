#!/usr/bin/env bash
# 首頁第一列測試（提交說明含 [首列測試] 才跑）：每種介面風格剛開 App、換風格後、按返回後，
# 「最近觀看」標題都要在分類與功能按鈕上面，而且影片沒有被切掉；沒有側邊面板的風格焦點要停在第一部。結果在 top-row-check.txt。
set -u
PKG="com.fongmi.android.tv"
OUT="shots/toprow"
mkdir -p "$OUT"
APK=$(ls apk/*leanback*arm64*.apk 2>/dev/null | head -1); [ -z "$APK" ] && APK=$(ls apk/*leanback*.apk | head -1)
adb install -r -g "$APK" || exit 1
adb logcat -v threadtime > "$OUT/logcat.txt" 2>/dev/null &
adb shell setprop debug.sammytv.noauto 1
adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow || true
shot() {
  sleep "${2:-3}"
  adb exec-out screencap -p > "$OUT/$1.png"
  echo "captured $1"
}
tap_id() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml "$OUT/$2.xml" >/dev/null 2>&1
  local b
  b=$(grep -o "resource-id=\"$PKG:id/$1\"[^>]*bounds=\"[^\"]*\"" "$OUT/$2.xml" | head -1 | grep -o '\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]')
  [ -z "$b" ] && { echo "id $1 not found"; return 1; }
  read -r x1 y1 x2 y2 <<< "$(echo "$b" | tr -c '0-9' ' ')"
  adb shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
}
tap_text() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml "$OUT/$2.xml" >/dev/null 2>&1
  local b
  b=$(grep -o "text=\"$1\"[^>]*bounds=\"[^\"]*\"" "$OUT/$2.xml" | head -1 | grep -o '\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]')
  [ -z "$b" ] && { echo "text $1 not found"; return 1; }
  read -r x1 y1 x2 y2 <<< "$(echo "$b" | tr -c '0-9' ' ')"
  adb shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
}
key() {
  for k in "$@"; do adb shell input keyevent "$k"; sleep 0.6; done
}
dump() { adb shell rm -f /sdcard/f.xml; adb shell uiautomator dump /sdcard/f.xml >/dev/null 2>&1; adb shell cat /sdcard/f.xml 2>/dev/null; }
launch() { adb shell am force-stop "$PKG"; sleep 1; adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$PKG/.LauncherJapan" >/dev/null 2>&1; }
resumed() { adb shell dumpsys activity activities | grep -m1 -E "mResumedActivity|ResumedActivity:"; }
# 檢查一次：標題的位置、第一張影片的位置、焦點
check() {
  shot "$1" "${2:-1}"
  dump > "$OUT/$1.xml"
  python3 - "$1" "$OUT/$1.xml" <<'PY' | tee -a "$OUT/top-row-check.txt"
import re, sys
name, path = sys.argv[1:]
text = open(path, encoding="utf8", errors="replace").read()
nodes = re.findall(r"<node [^>]*>", text)
def attr(n, k):
    m = re.search(k + r'="([^"]*)"', n)
    return m.group(1) if m else ""
def box(n): return [int(v) for v in re.findall(r"\d+", attr(n, "bounds"))]
def find(t):
    for n in nodes:
        if attr(n, "text") == t: return box(n)
head, chip, rec = find("最近觀看"), find("推薦"), None
for n in nodes:
    if attr(n, "resource-id").endswith("id/recycler"): rec = box(n); break
ok = bool(head and rec and 0 <= head[1] - rec[1] <= 60 and (not chip or head[1] < chip[1]))
focus = [(attr(n, "resource-id").split("/")[-1], attr(n, "text"), attr(n, "bounds")) for n in nodes if attr(n, "focused") == "true"]
# 沒有側邊面板的風格：焦點要停在「最近觀看」第一部影片上
style = re.search(r"\d+", name[2:])
if ok and (not style or style.group() not in "34789"):
    spots = [box(n) for n in nodes if attr(n, "focused") == "true"]
    ok = any(head[3] <= b[1] <= head[3] + 60 and abs(b[0] - head[0]) <= 40 for b in spots)
print("OK  " if ok else "FAIL", name, "header", head, "list", rec, "chip", chip, "focus", focus)
PY
}

python3 scripts/ci_mock_api.py > "$OUT/mock.log" 2>&1 &
launch; sleep 12
adb forward tcp:9978 tcp:9978
tap_text '設定' h1; sleep 2; resumed | grep -q SettingActivity || key KEYCODE_DPAD_CENTER; sleep 3
tap_id vod s1; sleep 2; dump | grep -q 'id/positive' || key KEYCODE_DPAD_CENTER; sleep 2
curl -s --max-time 10 -d "do=setting" --data-urlencode "text=http://10.0.2.2:8765/config.json" --data-urlencode "name=CI" http://127.0.0.1:9978/action || true
sleep 2
tap_id positive s2; sleep 2; dump | grep -q 'id/positive' && key KEYCODE_DPAD_CENTER
sleep 12; key KEYCODE_BACK; sleep 3
shot 00-home 1
# 第一次看片，看完回首頁
tap_text '推薦影片 2' h2
for i in 1 2 3; do sleep 3; resumed | grep -q VideoActivity && break; key KEYCODE_DPAD_CENTER; done
sleep 15
for i in 1 2 3 4 5; do resumed | grep -q VideoActivity || break; key KEYCODE_BACK; sleep 2; done
check 01-after-first-video 3
# 各風格剛開 App（直接改設定檔再開）
for n in 0 1 2 3 4 5 6 7 8 9; do
  adb shell am force-stop "$PKG"; sleep 1
  adb shell "run-as $PKG sh -c 'f=shared_prefs/${PKG}_preferences.xml; sed -i \"/name=.ui_style./d\" \$f; sed -i \"s#</map>#<int name=\\\"ui_style\\\" value=\\\"$n\\\" /></map>#\" \$f'"
  launch
  check "02-cold-$n" 9
  if [ "$n" = 0 ]; then
    for i in 1 2 3 4; do key KEYCODE_DPAD_DOWN; done; key KEYCODE_BACK; check 02-cold-0-back 2
  fi
done
# 從設定裡換風格（首頁會重建）：從日式開始一路換下去
adb shell am force-stop "$PKG"; sleep 1
adb shell "run-as $PKG sh -c 'sed -i \"/name=.ui_style./d\" shared_prefs/${PKG}_preferences.xml'"
launch; sleep 8
for n in 1 2 3 4 5 6 7 8 9; do
  adb shell am start -n "$PKG/.ui.activity.SettingActivity" >/dev/null 2>&1; resumed | grep -q SettingActivity || { tap_text '設定' "t$n"; sleep 2; resumed | grep -q SettingActivity || key KEYCODE_DPAD_CENTER; }
  sleep 2
  tap_id uiStyle "u$n"; sleep 1; dump | grep -q 'text="取消"' || { key KEYCODE_DPAD_CENTER; sleep 1; }
  key KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER; sleep 3
  key KEYCODE_BACK
  check "03-switch-$n" 4
done
grep -A12 "FATAL EXCEPTION" "$OUT/logcat.txt" | tee "$OUT/crash.txt"
