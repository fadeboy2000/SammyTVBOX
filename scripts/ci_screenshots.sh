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
# 電視版接在手機版後面跑（同一個套件名）：先移除，讓兩邊資料互不影響（-g 會重新給權限）
adb uninstall "$PKG" >/dev/null 2>&1 || true
adb install -r -g "$APK" || exit 1
# 整段 logcat 存起來，最後挑出閃退／程序結束的段落（App 自己的閃退畫面會吃掉 crash 緩衝區）
adb logcat -v threadtime > "$OUT/.full-logcat.txt" 2>/dev/null &
LOGCAT_PID=$!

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

# 依畫面文字找到元件中心點並點擊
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

# 模擬器記憶體很緊：關掉用不到的 Google App，免得系統把我們的 App 一起收掉；
# 電視版接在手機版後面跑（同一個套件名），先清掉手機版留下的資料，讓兩邊測試互不影響
for p in com.google.android.apps.maps com.google.android.youtube com.google.android.apps.photos com.google.android.gm com.google.android.calendar com.android.chrome com.google.android.apps.messaging com.google.android.apps.docs com.google.android.apps.youtube.music com.google.android.videos; do
  adb shell pm disable-user --user 0 "$p" >/dev/null 2>&1 || true
done
# 電視版畫面測試只用固定的假倉口：真實倉口裡有些站點程式偵測到模擬器會直接結束 App（logcat: VM exiting with result code 0）
if [ "$FLAVOR" = "leanback" ]; then adb shell setprop debug.sammytv.noauto 1; else adb shell setprop debug.sammytv.noauto 0; fi
# 預先允許「所有檔案存取」，避免手機版開啟時被權限頁擋住
adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow || true
# 跟使用者一樣從桌面圖示（launcher alias）啟動，才能測到切換風格時換圖示的行為
if [ "$FLAVOR" = "leanback" ]; then
  adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$PKG/.LauncherJapan"
else
  adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$PKG/.ui.activity.HomeActivity"
fi
shot 01-home 12
# 開啟順暢度：冷啟動時間 + 前 30 秒的卡頓畫格（盒子比模擬器慢，只看相對變化）
{
  adb shell dumpsys gfxinfo "$PKG" | grep -E "Total frames|Janky frames|50th|90th|99th|Number Slow" | head -8
  adb shell am force-stop "$PKG"; sleep 2; adb logcat -c
  adb shell dumpsys gfxinfo "$PKG" reset >/dev/null 2>&1
  if [ "$FLAVOR" = "leanback" ]; then
    adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$PKG/.LauncherJapan" | grep -E "TotalTime|WaitTime"
  else
    adb shell am start -W -n "$PKG/.ui.activity.HomeActivity" | grep -E "TotalTime|WaitTime"
  fi
  sleep 30
  echo "--- after 30s"
  adb shell dumpsys gfxinfo "$PKG" | grep -E "Total frames|Janky frames|50th|90th|99th|Number Slow" | head -8
  echo "skipped-frame warnings: $(adb logcat -d | grep -c 'Choreographer.*Skipped')"
  adb logcat -d | grep 'Choreographer.*Skipped' | head -5
} 2>&1 | tee "$OUT/startup.txt"
# 不給任何設定，等自動倉口自己找到並載入可用倉口
shot 02-home-auto 90
# App 若在自動載入時消失：記下原因（閃退／被系統收掉／站點程式自己結束），再重新打開讓後面的測試繼續
ensure_running() {
  if ! adb shell pidof "$PKG" >/dev/null; then
    {
      echo "=== app not running at $1"
      adb logcat -d -b crash | tail -40
      adb logcat -d | grep -E "lowmemorykiller|VM exiting|Fatal signal|has died|$PKG" | grep -v "D EventBus" | tail -80
    } >> "$OUT/died.txt" 2>&1
    if [ "$FLAVOR" = "leanback" ]; then
      adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$PKG/.LauncherJapan" >/dev/null 2>&1
    else
      adb shell am start -W -n "$PKG/.ui.activity.HomeActivity" >/dev/null 2>&1
    fi
    sleep 15
  fi
}
ensure_running after-auto
# App 不在畫面最上層（被系統收到背景或程序被重開）就記下來，再從桌面圖示打開
ensure_front() {
  if ! adb shell dumpsys activity activities | grep -m1 -E "mResumedActivity|ResumedActivity:" | grep -q "$PKG"; then
    {
      echo "=== app not in front at $1"
      adb shell dumpsys activity activities | grep -m1 -E "mResumedActivity|ResumedActivity:"
      adb shell cat /proc/meminfo | head -3
      adb logcat -d | grep -E "lowmemorykiller|VM exiting|Fatal signal|has died|Start proc|$PKG" | grep -v "D EventBus" | tail -60
    } >> "$OUT/died.txt" 2>&1
    if [ "$FLAVOR" = "leanback" ]; then
      adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$PKG/.LauncherJapan" >/dev/null 2>&1
    else
      adb shell am start -W -n "$PKG/.ui.activity.HomeActivity" >/dev/null 2>&1
    fi
    sleep 10
  fi
}
ensure_front after-auto

# 首頁「換倉口」按鍵
if [ "$FLAVOR" = "leanback" ]; then
  tap_id switchSource home-switch && key KEYCODE_DPAD_CENTER && shot 02b-switch-source 3
else
  tap_id switchSource home-switch && shot 02b-switch-source 3
fi
key KEYCODE_BACK
sleep 2
# 首頁「換站點」按鍵
if [ "$FLAVOR" = "leanback" ]; then
  tap_id switchSite home-site && key KEYCODE_DPAD_CENTER && shot 02c-switch-site 3
else
  tap_id switchSite home-site && shot 02c-switch-site 3
fi
key KEYCODE_BACK
sleep 2

# 固定的假站點：有分類（含日剧／日本动画，應排最前）、篩選（年份 31 個值）與影片，讓下面的測試可重現
if [ "$FLAVOR" = "leanback" ]; then
  python3 scripts/ci_mock_api.py > "$OUT/mock.log" 2>&1 &
  sleep 2
  curl -s http://127.0.0.1:8765/config.json | head -c 200; echo
  adb forward tcp:9978 tcp:9978
  # 設定 → 點播源 → 打開輸入框，用遙控推送填入網址，再按確定
  ensure_front before-mock
  tap_text '\(Setting\|设置\|設定\)' mock-home && key KEYCODE_DPAD_CENTER
  sleep 3
  tap_id vod mock-setting && key KEYCODE_DPAD_CENTER
  sleep 2
  curl -s --max-time 10 -d "do=setting" --data-urlencode "text=http://10.0.2.2:8765/config.json" --data-urlencode "name=CI" http://127.0.0.1:9978/action || true
  sleep 2
  shot 06-mock-config 1
  tap_id positive mock-dialog
  sleep 2
  # 觸控點一下可能就已經按下「確定」；對話框還在才再按確定鍵
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml "$OUT/mock-dialog2.xml" >/dev/null 2>&1
  grep -q "id/positive" "$OUT/mock-dialog2.xml" && key KEYCODE_DPAD_CENTER
  sleep 15
  key KEYCODE_BACK
  sleep 3
  shot 06-mock-home 3
  # 換站點視窗：左邊類別、右邊站點（首頁不放類別按鈕，Mina 2026-12-30）
  open_site_dialog() {
    tap_id switchSite "$1" || return 1
    sleep 2
    adb shell uiautomator dump /sdcard/f.xml >/dev/null 2>&1
    adb shell cat /sdcard/f.xml | grep -q '兒童學習' || key KEYCODE_DPAD_CENTER
    sleep 2
  }
  focus_cat() { adb shell uiautomator dump /sdcard/f.xml >/dev/null 2>&1; adb shell cat /sdcard/f.xml | tr '>' '\n' | grep 'focused="true"' | grep -o 'text="[^"]*"\|resource-id="[^"]*"' | tr '\n' ' '; }
  adb shell uiautomator dump /sdcard/f.xml >/dev/null 2>&1
  echo "category chips on home (expect 0): $(adb shell cat /sdcard/f.xml | grep -c '兒童學習')" | tee "$OUT/cat-check.txt"
  if open_site_dialog cat-1; then
    shot 15-cat-3-dialog 1
    key KEYCODE_DPAD_LEFT; shot 15-cat-4-dialog-left 1
    key KEYCODE_DPAD_UP; shot 15-cat-5-dialog-up 1
    key KEYCODE_DPAD_RIGHT; shot 15-cat-6-dialog-right 1
    key KEYCODE_BACK; sleep 2
  fi
fi

# 篩選面板：找一個有篩選的分類，打開篩選後連按右鍵 20 次，焦點必須還在面板的同一列裡
if [ "$FLAVOR" = "leanback" ]; then
  for i in 1 2 3 4 5 6 7 8; do
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml "$OUT/chips.xml" >/dev/null 2>&1
    pos=$(python3 scripts/ci_chips.py "$OUT/chips.xml" "$i")
    [ -z "$pos" ] && break
    read -r cx cy ctext <<< "$pos"
    echo "try chip $i: $ctext" | tee -a "$OUT/filter-check.txt"
    adb shell input tap "$cx" "$cy"; sleep 6; key KEYCODE_DPAD_CENTER; sleep 3
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml "$OUT/chip-$i.xml" >/dev/null 2>&1
    # 在有 ▾ 的分類上按 OK 就會打開篩選面板（已沒有獨立的篩選按鈕）
    if grep -q "resource-id=\"$PKG:id/reset\"" "$OUT/chip-$i.xml"; then
      sleep 1
      shot 07-filter-open 1
      for k in $(seq 1 20); do adb shell input keyevent KEYCODE_DPAD_RIGHT; sleep 0.4; done
      sleep 1
      shot 07-filter-right20 1
      adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml "$OUT/filter-right.xml" >/dev/null 2>&1
      python3 scripts/ci_focus.py "$OUT/filter-right.xml" | tee -a "$OUT/filter-check.txt"
      key KEYCODE_BACK
      sleep 2
      break
    fi
  done
fi

# 首頁「純文字列表」切換：切過去拍一張，再切回海報
if [ "$FLAVOR" = "leanback" ]; then
  tap_id viewMode home-viewmode && key KEYCODE_DPAD_CENTER && shot 08-home-text 4
  tap_id viewMode home-viewmode2 && key KEYCODE_DPAD_CENTER && sleep 2
  # 返回鍵：首頁 → 詳情 → 重新搜索 → 返回要回到詳情，再返回回到首頁
  resumed() { adb shell dumpsys activity activities | grep -m1 -E "mResumedActivity|ResumedActivity:" | grep -o "ui.activity.[A-Za-z]*"; }
  if tap_text '\(推荐影片 1\|推薦影片 1\|分类[0-9]* 1\|分類[0-9]* 1\)' nav-home && key KEYCODE_DPAD_CENTER; then
    sleep 5
    echo "detail: $(resumed)" | tee "$OUT/nav-check.txt"
    shot 10-nav-detail 1
    # 影片會自動全螢幕播放：先暫停（播放中畫面一直變，uiautomator 讀不到），再按返回退出全螢幕，直到看得到「重新搜尋」
    key KEYCODE_DPAD_CENTER; sleep 6
    for i in 1 2 3; do
      adb shell rm -f /sdcard/f.xml; adb shell uiautomator dump /sdcard/f.xml >/dev/null 2>&1
      adb shell cat /sdcard/f.xml 2>/dev/null | grep -q 'id/research' && break
      resumed | grep -q VideoActivity || break
      key KEYCODE_BACK; sleep 2
    done
    shot 10-nav-window 1
    # 上鍵要能一列一列回到線路與換站點（Mina 2026-12-14）
    focus_now() { adb shell uiautomator dump /sdcard/f.xml >/dev/null 2>&1; adb shell cat /sdcard/f.xml | tr '>' '\n' | grep 'focused="true"' | grep -o 'text="[^"]*"\|resource-id="[^"]*"' | tr '\n' ' '; }
    for i in 1 2 3 4 5 6; do key KEYCODE_DPAD_DOWN; sleep 1; echo "down$i: $(focus_now)" | tee -a "$OUT/nav-check.txt"; done
    shot 10-nav-down 1
    for i in 1 2 3 4 5 6; do key KEYCODE_DPAD_UP; sleep 1; echo "up$i: $(focus_now)" | tee -a "$OUT/nav-check.txt"; done
    shot 10-nav-up 1
    # 焦點現在在海報上：往下到「簡介」再往右走到「重新搜尋」（觸控點擊只會對焦，不會按下）
    key KEYCODE_DPAD_DOWN KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT
    echo "before research: $(focus_now)" | tee -a "$OUT/nav-check.txt"
    if focus_now | grep -q 'id/research' && key KEYCODE_DPAD_CENTER; then
      sleep 5
      echo "research: $(resumed)" | tee -a "$OUT/nav-check.txt"
      shot 10-nav-research 1
      key KEYCODE_BACK
      sleep 3
      echo "back from research: $(resumed)" | tee -a "$OUT/nav-check.txt"
      shot 10-nav-back 1
      key KEYCODE_BACK
      sleep 3
      echo "back from detail: $(resumed)" | tee -a "$OUT/nav-check.txt"
    else
      echo "research button not found" | tee -a "$OUT/nav-check.txt"
    fi
  fi
fi

# 最愛站點＋線路：播放中按「加入最愛」→ 搜尋時這個站點（故意比較慢）要排最前面 → 再按一次移除
if [ "$FLAVOR" = "leanback" ]; then
  # 播放中 uiautomator 讀不到畫面，所以照固定順序按鍵、用截圖確認。
  # 按 ▼ 叫出控制列，焦點在「下集」，往右兩格（上集 → 加入最愛）
  # 首頁是從桌面圖示的別名（.LauncherJapan）啟動，resumed 讀到的是空字串；只有還在 App 的內頁才按返回，免得退到桌面
  go_home() { for i in 1 2 3 4 5; do resumed | grep -qE 'VideoActivity|CollectActivity|SearchActivity' || break; key KEYCODE_BACK; sleep 2; done; ensure_front fav-go-home; }
  go_home
  # 上一段看過的影片在「最近觀看」；沒有就點推薦
  if tap_text '\(推薦影片\|分類[0-9]*\) 1 第一季' fav-home || tap_text '推薦影片 2' fav-home; then
    # 點一下有時只移焦點：沒打開就再按確定，打開了才往下測
    for i in 1 2 3 4; do sleep 3; resumed | grep -q VideoActivity && break; key KEYCODE_DPAD_CENTER; done
    echo "opened: $(resumed)" | tee -a "$OUT/favorite-check.txt"
    sleep 12
    key KEYCODE_DPAD_DOWN KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT
    shot 12-fav-1-button 0
    key KEYCODE_DPAD_CENTER
    shot 12-fav-2-added 0
    curl -s --max-time 10 -d "do=search" --data-urlencode "word=测试" http://127.0.0.1:9978/action || true
    sleep 15
    shot 12-fav-3-search 1
    # CI測試站搜尋故意慢 2.5 秒，加入最愛後仍要排在 CI第二站 前面
    adb shell rm -f /sdcard/f.xml; adb shell uiautomator dump /sdcard/f.xml >/dev/null 2>&1; adb shell cat /sdcard/f.xml | grep -o 'text="CI[^"]*"' | head -4 | tee -a "$OUT/favorite-check.txt"
    # 其他類別（兒童、體育）按了才搜
    tap_id searchMore cat-search && { sleep 1; adb shell uiautomator dump /sdcard/f.xml >/dev/null 2>&1; adb shell cat /sdcard/f.xml | grep -q 'id/searchMore' && key KEYCODE_DPAD_CENTER; shot 15-cat-8-search-more 12; }
    echo "search page: $(resumed)" | tee -a "$OUT/favorite-check.txt"
    for i in 1 2 3; do key KEYCODE_BACK; sleep 3; resumed | grep -q VideoActivity && break; done
    echo "back: $(resumed)" | tee -a "$OUT/favorite-check.txt"
    if resumed | grep -q VideoActivity; then
      sleep 6
      key KEYCODE_DPAD_DOWN
      shot 12-fav-4-again 0
      key KEYCODE_DPAD_CENTER
      shot 12-fav-5-removed 0
      # 片頭／片尾按鈕：測試影片 5 分鐘，開頭 3 分鐘內按 ▲ 會直接選中「片頭」
      sleep 10
      key KEYCODE_DPAD_UP
      shot 13-skip-1-button 0
      key KEYCODE_DPAD_UP
      shot 13-skip-2-up-unset 0
      key KEYCODE_DPAD_CENTER
      shot 13-skip-3-set 0
      key KEYCODE_DPAD_CENTER
      shot 13-skip-4-cleared 0
      key KEYCODE_DPAD_RIGHT KEYCODE_DPAD_CENTER
      shot 13-skip-5-ending-denied 0
      key KEYCODE_DPAD_LEFT KEYCODE_DPAD_CENTER
      shot 13-skip-6-set-again 0
      # 換到下一集：要從剛才設定的片頭時間開始播
      sleep 10
      key KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER
      sleep 8
      key KEYCODE_DPAD_UP
      shot 13-skip-7-next-episode 0
    fi
  fi
  go_home
  # 播過之後：換站點清單要看得到 ★ 分數
  if open_site_dialog score-1; then
    shot 16-site-scores 1
    adb shell uiautomator dump /sdcard/f.xml >/dev/null 2>&1
    echo "scores in dialog: $(adb shell cat /sdcard/f.xml | grep -o 'text="[^"]*★[^"]*"' | head -3 | tr '\n' ' ')" | tee "$OUT/top-row-check.txt"
    key KEYCODE_BACK; sleep 2
  fi
  # 看過影片後重開 App：最上面一列是「最近觀看」，焦點直接停在上面；上下走一遍再按返回要回到最上面
  adb shell am force-stop "$PKG"; sleep 2
  adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$PKG/.LauncherJapan" >/dev/null 2>&1
  shot 17-top-1-relaunch 20
  echo "start: $(focus_cat)" | tee -a "$OUT/top-row-check.txt"
  for i in 1 2 3 4; do key KEYCODE_DPAD_DOWN; sleep 1; echo "down$i: $(focus_cat)" | tee -a "$OUT/top-row-check.txt"; done
  shot 17-top-2-down 1
  key KEYCODE_BACK; sleep 2
  echo "back: $(focus_cat)" | tee -a "$OUT/top-row-check.txt"
  shot 17-top-3-back 1
fi

if [ -n "${CONFIG_URL:-}" ]; then
  adb forward tcp:9978 tcp:9978
  curl -s --max-time 10 -d "do=setting" --data-urlencode "text=$CONFIG_URL" http://127.0.0.1:9978/action || true
  shot 02-home-config 25
fi

ensure_running before-settings
ensure_front before-settings
if [ "$FLAVOR" = "leanback" ]; then
  tap_text '\(Setting\|设置\|設定\)' home-ui || { key KEYCODE_DPAD_UP KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT; }
  # 電視上點一下只會移動焦點，要再按確定鍵
  key KEYCODE_DPAD_CENTER
  shot 03-setting 4
  tap_id source setting-ui && key KEYCODE_DPAD_CENTER && shot 04-auto-source 3
  key KEYCODE_BACK
  sleep 2
  # 使用說明：打開後按右鍵翻兩頁
  if tap_id guide setting-guide && key KEYCODE_DPAD_CENTER; then
    shot 09-guide-1 3
    key KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT KEYCODE_DPAD_RIGHT
    shot 09-guide-5 2
    key KEYCODE_BACK
    sleep 2
  fi
  # 雲盤帳號頁
  if tap_id cloudAccount setting-cloud && key KEYCODE_DPAD_CENTER; then
    shot 10-cloud-account 3
    key KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER
    shot 10-cloud-menu 2
    key KEYCODE_BACK
    sleep 1
    # 用手機傳送長 Cookie：夸克（第 3 個雲盤）→ 選單第 2 項 → 從畫面讀網址 → 送 9000 字 → 電視要顯示收到 9000 字
    key KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER
    sleep 1
    key KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER
    shot 14-cookie-1-qr 2
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml "$OUT/cookie-qr.xml" >/dev/null 2>&1
    CCODE=$(grep -o 'cookie?c=[0-9]\{6\}' "$OUT/cookie-qr.xml" | head -1 | cut -d= -f2)
    CPORT=$(grep -o ':[0-9]*/cookie?c=' "$OUT/cookie-qr.xml" | head -1 | tr -dc '0-9')
    adb forward "tcp:$CPORT" "tcp:$CPORT"
    # redir 走模擬器的網路卡（不是機器內部的 127.0.0.1），跟手機從 Wi-Fi 連進來一樣
    adb emu redir add "tcp:18866:$CPORT"
    CTEXT=$(python3 -c "print(('__pus=ab+/%3D&x; '*600)[:9000-1]+'z', end='')")
    {
      echo "code: $CCODE"
      echo "from network card: $(curl -s --max-time 10 -o /dev/null -w '%{http_code}' "http://127.0.0.1:18866/cookie?c=$CCODE")"
      adb exec-out screencap -p > "$OUT/14-cookie-1b-connected.png"
      # 手機先連上、隔 3 秒才送出要求也要能開（舊版 0.5 秒就斷線）
      echo "slow phone: $( (sleep 3; printf 'GET /cookie?c=%s HTTP/1.1\r\nHost: tv\r\nConnection: close\r\n\r\n' "$CCODE"; sleep 2) | timeout 12 nc 127.0.0.1 18866 | head -1)"
      echo "page: $(curl -s --max-time 10 "http://127.0.0.1:$CPORT/cookie?c=$CCODE" | grep -c '夸克網盤 Cookie')"
      echo "wrong code: $(curl -s --max-time 10 -o /dev/null -w '%{http_code}' -d "c=x" -d "len=${#CTEXT}" --data-urlencode "text=$CTEXT" http://127.0.0.1:$CPORT/cookie)"
      echo "truncated: $(curl -s --max-time 10 -o /dev/null -w '%{http_code}' -d "c=$CCODE" -d "len=9001" --data-urlencode "text=$CTEXT" http://127.0.0.1:$CPORT/cookie)"
      echo "saved (expect 9000): $(curl -s --max-time 10 -d "c=$CCODE" -d "len=${#CTEXT}" --data-urlencode "text=$CTEXT" http://127.0.0.1:$CPORT/cookie)"
    } | tee "$OUT/cookie-check.txt"
    shot 14-cookie-2-done 2
    key KEYCODE_BACK
    sleep 1
    echo "after close: $(curl -s --max-time 10 -o /dev/null -w '%{http_code}' -d "c=$CCODE" -d "len=1" -d "text=a" http://127.0.0.1:$CPORT/cookie)" | tee -a "$OUT/cookie-check.txt"
    shot 14-cookie-3-list 1
    # 最後一列 B 站：選單只有 Cookie、沒有帳號密碼，第一項就是用手機傳送
    key KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN
    shot 14-cookie-4-bili-row 1
    key KEYCODE_DPAD_CENTER
    shot 14-cookie-5-bili-menu 1
    key KEYCODE_DPAD_CENTER
    shot 14-cookie-6-bili-qr 2
    # 送一串假的 B 站 Cookie：要寫進 B 站站點會讀的三個檔案，電視要說這串不能登入；清除後三個檔案要消失
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml "$OUT/cookie-qr.xml" >/dev/null 2>&1
    CCODE=$(grep -o 'cookie?c=[0-9]\{6\}' "$OUT/cookie-qr.xml" | head -1 | cut -d= -f2)
    CPORT=$(grep -o ':[0-9]*/cookie?c=' "$OUT/cookie-qr.xml" | head -1 | tr -dc '0-9')
    adb forward "tcp:$CPORT" "tcp:$CPORT"
    CTEXT="SESSDATA=ci-fake%2C1%2Cfake; bili_jct=ci-fake; DedeUserID=1"
    bili_files() {
      echo "$1: cache=$(adb shell run-as com.fongmi.android.tv cat cache/bilibili_user 2>/dev/null | grep -c SESSDATA) TV=$(adb shell cat /sdcard/TV/.bilibili 2>/dev/null | grep -c SESSDATA) TVData=$(adb shell cat /sdcard/TVData/cookie/.bilibili 2>/dev/null | grep -c SESSDATA)"
    }
    {
      echo "bili saved (expect ${#CTEXT}): $(curl -s --max-time 10 -d "c=$CCODE" -d "len=${#CTEXT}" --data-urlencode "text=$CTEXT" http://127.0.0.1:$CPORT/cookie)"
      sleep 12
      bili_files "bili files after save (expect 1 1 1)"
    } | tee -a "$OUT/cookie-check.txt"
    shot 14-cookie-7-bili-done 1
    key KEYCODE_BACK
    shot 14-cookie-8-bili-status 1
    key KEYCODE_DPAD_CENTER KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER
    sleep 3
    bili_files "bili files after clear (expect 0 0 0)" | tee -a "$OUT/cookie-check.txt"
    shot 14-cookie-9-bili-clear 1
    key KEYCODE_BACK
    sleep 2
  fi
  # 一鍵清除觀看紀錄：只拍確認視窗，按返回取消
  if tap_id clearHistory setting-clear; then
    sleep 2
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    adb shell cat /sdcard/ui.xml | grep -q '要清除全部觀看紀錄' || key KEYCODE_DPAD_CENTER
    shot 10-clear-history 2
    key KEYCODE_BACK
    sleep 1
  fi
  # 自主測試報告：拍報告視窗，按返回關掉
  if tap_id selfTestReport setting-report; then
    sleep 2
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    adb shell cat /sdcard/ui.xml | grep -q '自主測試' | grep -q '確定' ; adb shell cat /sdcard/ui.xml | grep -q 'text="確定"' || key KEYCODE_DPAD_CENTER
    shot 10-selftest-report 2
    key KEYCODE_BACK
    sleep 1
  fi
  # 介面風格：依序切到台灣夜市、大陸宮廷、復古電視、電影院、繪本森林、學習教室、魔法學院、愛情信箱、極簡，各拍設定頁與首頁
  in_setting() { adb shell dumpsys activity activities | grep -m1 -E "mResumedActivity|ResumedActivity:" | grep -q "\.SettingActivity"; }
  for n in 1 2 3 4 5 6 7 8 9; do
    if ! in_setting; then
      ensure_front "style-$n"
      tap_text '\(Setting\|设置\|設定\)' "style-reopen-$n" && { sleep 2; in_setting || key KEYCODE_DPAD_CENTER; }
      sleep 3
    fi
    # 介面風格是清單：打開後焦點在目前的風格上，往下一格就是下一種
    tap_id uiStyle "style-$n" && key KEYCODE_DPAD_CENTER
    sleep 2
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    adb shell cat /sdcard/ui.xml | grep -q 'text="取消"' || { key KEYCODE_DPAD_CENTER; sleep 2; }
    [ "$n" = 1 ] && shot "05-style-list" 1
    [ "$n" = 9 ] && shot "05-style-list-end" 1
    [ "$n" = 5 ] && shot "05-style-list-dark" 1
    key KEYCODE_DPAD_DOWN KEYCODE_DPAD_CENTER
    shot "05-style$n-setting" 4
    # 切換後 App 必須還在前台（之前從桌面啟動時切換會整個關掉）
    adb shell dumpsys activity activities | grep -E "mResumedActivity|ResumedActivity:" | head -2 | tee -a "$OUT/style-check.txt"
    adb shell pidof "$PKG" | tee -a "$OUT/style-check.txt" || echo "APP NOT RUNNING" | tee -a "$OUT/style-check.txt"
    key KEYCODE_BACK
    sleep 3
    # 截圖用海報模式（按鈕寫「海報模式」代表現在是純文字列表）
    adb exec-out screencap -p > "$OUT/05-style$n-return.png"
    if tap_text '海報模式' "poster-$n"; then
      sleep 2
      adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
      adb shell cat /sdcard/ui.xml | grep -q 'text="海報模式"' && key KEYCODE_DPAD_CENTER
    fi
    shot "05-style$n-home" 3
    # 每種風格的第一列都要是「最近觀看」：標題的位置要在分類列與功能按鈕列上面
    adb shell uiautomator dump /sdcard/f.xml >/dev/null 2>&1
    echo "style $n: $(adb shell cat /sdcard/f.xml | tr '>' '\n' | grep -E 'text="(最近觀看|推薦)"' | grep -o 'text="[^"]*"\|bounds="[^"]*"' | tr '\n' ' ')" | tee -a "$OUT/top-row-check.txt"
    # 換倉口對話框在每種風格下都要看得清楚（深色風格曾經白底淺字）
    if tap_text '換倉口' "depot-$n"; then
      sleep 2
      adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
      adb shell cat /sdcard/ui.xml | grep -q '選擇倉口' || { key KEYCODE_DPAD_CENTER; sleep 2; }
      shot "05-style$n-depot" 2
      key KEYCODE_BACK; sleep 2
    fi
    # 復古電視（按鈕在右）／電影院（按鈕在左）：返回→焦點到面板；往影片走→回影片；一路往面板走→進面板
    # 3=復古電視(右) 4=電影院(左) 7=魔法學院(左) 8=愛情信箱(右) 9=極簡(左)
    if [ "$n" = 3 ] || [ "$n" = 4 ] || [ "$n" = 7 ] || [ "$n" = 8 ] || [ "$n" = 9 ]; then
      if [ "$n" = 3 ] || [ "$n" = 8 ]; then AWAY=KEYCODE_DPAD_LEFT; TOWARD=KEYCODE_DPAD_RIGHT; else AWAY=KEYCODE_DPAD_RIGHT; TOWARD=KEYCODE_DPAD_LEFT; fi
      key KEYCODE_BACK; sleep 1
      shot "05-style$n-panel" 2
      key $AWAY KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN; sleep 1
      shot "05-style$n-content" 2
      key $TOWARD $TOWARD $TOWARD $TOWARD $TOWARD $TOWARD $TOWARD $TOWARD; sleep 1
      shot "05-style$n-edge" 2
      adb shell pidof "$PKG" >/dev/null || echo "APP NOT RUNNING after panel nav $n" | tee -a "$OUT/style-check.txt"
    fi
    # 點一下有時直接打開設定（面板按鈕），有時只移焦點：已在設定頁就不要再按確定（會誤開「簡易設定」）
    tap_text '\(Setting\|设置\|設定\)' "style-home-$n" && { sleep 2; in_setting || key KEYCODE_DPAD_CENTER; }
    sleep 3
  done
  # 回到首頁按返回離開 App（觸發換桌面圖示），再從新的「繪本森林」圖示啟動，確認能正常開啟
  key KEYCODE_BACK KEYCODE_BACK KEYCODE_BACK KEYCODE_BACK KEYCODE_BACK
  sleep 3
  adb shell pidof "$PKG" >/dev/null && echo "still running after back" | tee -a "$OUT/style-check.txt"
  adb shell pm dump "$PKG" 2>/dev/null | grep -A2 -E "enabledComponents|disabledComponents" | tee -a "$OUT/style-check.txt"
  adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$PKG/.LauncherJapan" | tee -a "$OUT/style-check.txt"
  shot "06-relaunch-fixed-icon" 8
else
  # 手機版：點底部導覽列的「設定」，再點「自動倉口」
  { tap_id setting home-ui || tap_text '\(Setting\|设置\|設定\)' home-ui2; } && shot 03-setting 4
  tap_id source setting-ui && shot 04-auto-source 3
  adb shell input keyevent KEYCODE_BACK; sleep 2
  tap_id cloudAccount setting-cloud && shot 10-cloud-account 3 && { adb shell input keyevent KEYCODE_BACK; sleep 2; }
  tap_id guide setting-guide && shot 09-guide-1 3 && adb shell input swipe 900 1200 200 1200 200 && shot 09-guide-2 2
fi

# 自主測試（伺服器模擬器測試同一套）：測 CI 倉口的三個站點，空白站與空分類站應該低分、測試站高分
if [ "$FLAVOR" = "leanback" ]; then
  SDIR=/sdcard/Android/data/$PKG/files
  adb shell rm -f "$SDIR/selftest.json" "$SDIR/selftest.done"
  adb shell am start -n "$PKG/.ui.activity.SelfTestActivity" --es ci_list http://10.0.2.2:8765/list.json --ei ci_from 0 --ei ci_count 1
  for i in $(seq 1 24); do
    sleep 10
    adb shell ls "$SDIR/selftest.done" >/dev/null 2>&1 && break
  done
  shot 11-selftest 1
  adb shell cat "$SDIR/selftest.json" > "$OUT/selftest.json" 2>/dev/null
  cat "$OUT/selftest.json"; echo
fi

adb logcat -d -t 400 > "$OUT/logcat.txt" 2>/dev/null || true
kill "$LOGCAT_PID" 2>/dev/null || true
grep -n -E -A25 "FATAL EXCEPTION|CustomActivityOnCrash|Fatal signal" "$OUT/.full-logcat.txt" | head -400 > "$OUT/errors.txt" 2>/dev/null || true
grep -E "VM exiting|Start proc [0-9]+:$PKG|Process $PKG .*died|lowmemorykiller: Kill|am_kill" "$OUT/.full-logcat.txt" | head -100 >> "$OUT/errors.txt" 2>/dev/null || true
rm -f "$OUT/.full-logcat.txt"
adb logcat -d -b crash > "$OUT/crash.txt" 2>/dev/null || true
adb logcat -d | grep -E "AndroidRuntime|ActivityTaskManager|ActivityManager|fongmi" | tail -300 > "$OUT/app-log.txt" 2>/dev/null || true
exit 0
