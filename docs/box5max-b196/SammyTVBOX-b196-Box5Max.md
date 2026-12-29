# 小米盒子 5 Max｜電視版壓力測試

正式 ARMv7 版 b196 已在兩台模擬器完成短時間採樣。優先修正外部網路影片未交給播放器的問題，並讓測試工具對未播放的回合報警。未完成全站、跨夜或實機硬解驗收。

依大陸版公開規格，目標為四核 Cortex-A55、4 GB RAM、64 GB 儲存與澎湃 OS。API 31 映像不支援本 APK 的 ARMv7，改用 Android 11 Google APIs x86_64 的 ARM 轉譯。API 30 為相容性選擇，尚未確認使用者韌體。

[大陸版規格報導](https://www.ithome.com/0/851/890.htm) · [b196 發行檔](https://github.com/fadeboy2000/SammyTVBOX/releases/tag/b10196-leanback) · [51a43d5 原始碼](https://github.com/fadeboy2000/SammyTVBOX/tree/51a43d505ee3fc0218b1ce540341dea3391e7bff)

### 正式版 APK，四個虛擬核心、1920 × 1080、Java 一般堆上限 192 MiB

| 雙機首輪，記憶體單位 MiB | 4 GB 主測 | 2 GB 對照 |
| --- | --- | --- |
| 系統可見總量／最低可用 | 3,929.3 ／ 2,473.8 | 1,980.6 ／ 726.3 |
| 測試腳本時間／主程序取樣數 | 204.5 秒 ／ 41 | 220.5 秒 ／ 39 |
| 主程序 PSS 峰值／合計峰值 | 168.3 ／ 235.3 | 181.0 ／ 252.6 |
| 主程序原生堆／Java 堆取樣峰值 | 33.6 ／ 45.6 | 33.4 ／ 45.4 |
| 主程序最高執行緒數 | 71 | 70 |
| 測試片請求及畫面變動 | 3 種，24 個 HLS 片段請求 | 3 種，24 個 HLS 片段請求 |

兩機的 logcat 關鍵字統計均未見 Java 致命例外、原生致命訊號、指定 App 的 ANR 或 OOM。合計值為同輪可取得的主程序與子程序 PSS 加總，抽樣不含所有瞬時高峰。2 GB 組沒有逼近可用量為零，不能宣稱已測出極限。

雙機工作列為失敗。前景辨識一律回報離開，導致解碼器控制被跳過，站點模式也沒有可核對的完整回合。直連色塊試片有畫面變化。外網短片只確認發出開啟指令，無法判定播畢。

**4 GB 補驗**　修正前景判讀後，H.264 在播放頁有連續畫面，熄屏喚醒、按首頁返回後也能觀察到變動，最後返回首頁。312.6 秒內主程序／合計 PSS 峰值為 186.5／240.2 MiB。未見上述四類錯誤。

載入 3 站，目錄與詳情請求各 21、25 次。player 和 mpv 各開始 1 輪，70 秒視窗內均未寫入結束事件。解碼按鈕未定位，MPV 也未確認選取。工作顯示成功只代表取得部分播放證據。

[安裝前檢查](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52488476162) · [雙機工作](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52489161476) · [4 GB 補驗](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52490323223) · [獨立測試工具](https://github.com/fadeboy2000/SammyTVBOX/tree/lab/box5max-b196/tools/box5max)

> 虛擬核心數、RAM 和螢幕可以設定。SwiftShader 繪圖、ARM 指令轉譯、主機 CPU、快閃儲存及背景服務都與真機不同。測量適合找流程缺陷，不能換算成小米實機首幀、幀率或崩潰率。

## 「開啟方式」收到網路網址卻未播放

b196 電視版宣告可以處理 HTTP 和 HTTPS 影音，但 ACTION_VIEW 將網路網址也送往檔案選擇器。該路徑會直接返回，沒有呼叫播放回呼。從其他 App 分享文字網址走另一條路徑。

### 同一試片，兩條入口

| 實驗 | 以文字分享 ACTION_SEND | 以影片開啟 ACTION_VIEW |
| --- | --- | --- |
| 4 GB　H.264 ／ HEVC ／ HLS | 三組畫面平均差值下限分別為 10.03、2.26、8.29。 | 三組畫面差值及色彩比例全部為 0。 |
| 2 GB　相同順序 | 下限分別為 4.44、6.36、9.13。 | 三組畫面差值及色彩比例全部為 0。 |
| 抽取方法，HTTP 與 HTTPS | 兩個網址各呼叫 1 次播放入口。 | 兩個網址各呼叫 0 次，即使檔案權限回報已授予。 |
| 實驗分流後，HTTP 與 HTTPS | 原行為保留。 | 兩個網址各呼叫 1 次。file 與 content 也各呼叫 1 次。 |

模擬器依序送出兩種意圖，測試頁前景辨識失效時才進入第二種。色彩為零也可能是灰階畫面，不能單憑像素宣稱黑屏。HTTP 請求是整輪加總，無法逐次歸屬。因此另以原始碼及獨立 Java 實驗核對。

### 原因與修改方向

**入口**　HomeActivity.checkAction 收到網路 ACTION_VIEW 後先要求檔案權限。checkType 接著呼叫 FileChooser.getUri。其內 getFileUri 只對 file 和 content 繼續處理，其他協定直接返回。

**修改**　依協定和 MIME 分流。一般 HTTP(S) 影音交給現有網路播放入口，僅本機檔案才請求相應權限。M3U 清單與 HLS 串流分開判斷。其他協定須有對應處理或明確錯誤，不能把任意輸入全部轉交。

**驗收**　各跑冷啟動和已開啟兩種狀態，分別從分享、開啟方式及本機檔案進入。驗證啟播一次、進度前進、回首頁正常，拒絕授權或不支援時有提示。

[AndroidManifest.xml 48–60](https://github.com/fadeboy2000/SammyTVBOX/blob/51a43d505ee3fc0218b1ce540341dea3391e7bff/app/src/leanback/AndroidManifest.xml#L48-L60) · [HomeActivity.java 811–825](https://github.com/fadeboy2000/SammyTVBOX/blob/51a43d505ee3fc0218b1ce540341dea3391e7bff/app/src/leanback/java/com/fongmi/android/tv/ui/activity/HomeActivity.java#L811-L825) · [FileChooser.java 88–95](https://github.com/fadeboy2000/SammyTVBOX/blob/51a43d505ee3fc0218b1ce540341dea3391e7bff/app/src/main/java/com/fongmi/android/tv/utils/FileChooser.java#L88-L95) · [FileChooser.java 222–226](https://github.com/fadeboy2000/SammyTVBOX/blob/51a43d505ee3fc0218b1ce540341dea3391e7bff/app/src/main/java/com/fongmi/android/tv/utils/FileChooser.java#L222-L226) · [VideoActivity.java 192–196](https://github.com/fadeboy2000/SammyTVBOX/blob/51a43d505ee3fc0218b1ce540341dea3391e7bff/app/src/leanback/java/com/fongmi/android/tv/ui/activity/VideoActivity.java#L192-L196)

> intent_probe.py 擷取 51a43d5 方法，使用替身計算分派次數。對照僅驗證單純 MP4 網址路由。沒有修改或重新打包 APK，也未在裝置上安裝修正。

## 先排除沒有播到影片的回合

從既有 GitHub Actions 取出四份原始測試封存，逐一核對 SHA-256。只統計事件與記憶體取樣，未轉存影片名稱、網址、畫面、堆積傾印或原始系統紀錄。

歷史工作 #51873284186 使用 feea0237 的 ARM64 測試包、Android 12 和 2 GB 設定。此提交與 b196 的檔案差異只有 PlaybackActivity 的離頁處理。這些歷史結果用來選擇風險案例，不能直接當成 b196 的通過率。

[歷史工作](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/51873284186) · [與正式版差異](https://github.com/fadeboy2000/SammyTVBOX/compare/feea0237122787c8fa87ae52cde8a380eb22a3ab...51a43d505ee3fc0218b1ce540341dea3391e7bff) · [PlaybackActivity.java 634–650](https://github.com/fadeboy2000/SammyTVBOX/blob/51a43d505ee3fc0218b1ce540341dea3391e7bff/app/src/main/java/com/fongmi/android/tv/ui/activity/PlaybackActivity.java#L634-L650)

### 原始資料逐列重算

| 模式／倉／種子 | 完成輪數 | 有播放進度 | 有警示的輪數 | 主程序／合計 PSS 峰值 |
| --- | --- | --- | --- | --- |
| player／4／9 | 18 | 18 | 4 | 232.9 ／ 784.3 MiB |
| player／17／6 | 15 | 15 | 5 | 608.6 ／ 800.3 MiB |
| mpv／17／6 | 13 | 13 | 4 | 445.6 ／ 646.9 MiB |
| player／8／10 | 100,000 | 0 | 0 | 126.3 ／ 283.4 MiB |

前三組 50 次選片嘗試，共 46 輪觀察到進度前進。其中 13 輪出現至少一項警示，5 輪共記 8 次「操作後一直播不動」。觸發條件是操作後長時間未觀察到進度前進，無法單憑此訊息判定是站點、網路或播放器故障。

PSS 是按比例分攤共享頁面的記憶體估算。歷史腳本每分鐘依次取樣，合計為同一輪已讀取的程序相加後取峰值，與主程序峰值可能出現在不同時間。不能據此推斷記憶體洩漏，或斷言 MPV 較省。

### P1　測試本身存在盲點

第 8 倉回報載入 88 站，但 10 萬輪的嘗試清單都為空，單輪耗時中位數 3 毫秒。選片回傳空值時，程序直接離開該輪，issues 仍可為空。無法由事件得知為何取不到影片。建議區分站點失敗、無內容、過濾後為空及取片逾時，連續空輪即停止並報未覆蓋。

[OperationStress.java 166–232](https://github.com/fadeboy2000/SammyTVBOX/blob/51a43d505ee3fc0218b1ce540341dea3391e7bff/app/src/main/java/com/fongmi/android/tv/api/source/OperationStress.java#L166-L232) · [OperationStress.java 308–326](https://github.com/fadeboy2000/SammyTVBOX/blob/51a43d505ee3fc0218b1ce540341dea3391e7bff/app/src/main/java/com/fongmi/android/tv/api/source/OperationStress.java#L308-L326) · [OperationStress.java 806–816](https://github.com/fadeboy2000/SammyTVBOX/blob/51a43d505ee3fc0218b1ce540341dea3391e7bff/app/src/main/java/com/fongmi/android/tv/api/source/OperationStress.java#L806-L816) · [ci_search.sh 119–126](https://github.com/fadeboy2000/SammyTVBOX/blob/51a43d505ee3fc0218b1ce540341dea3391e7bff/scripts/ci_search.sh#L119-L126)

> 同一模式的試驗選片與網路條件不完全相同。控制列軌跡只在有警示時記錄，無軌跡不能解讀為沒有切換。

## 影片能下載、畫面在動、解碼器已切換要分開驗證

測試站以 HTTP 回應 App 的首頁、分類、搜尋、詳情和播放解析請求。提供兩條路線、三種輸入和可重現的移動色塊。影片使用合成的靜音聲軌。

### 本機先確認測試站與判讀程式可用

| 驗證項目 | 結果 | 能證明的範圍 |
| --- | --- | --- |
| HTTP Range | 1,200／1,200 正確 | 四路並行，逐段與原檔對照，共 75 MiB。 |
| 跨格式定位 | 60／60 成功 | H.264 720p、HEVC 1080p、HLS 各 20 次，FFmpeg 共解出 1,440 幀。 |
| 畫面判讀 | 15／15 動態組判為移動 | 15 組定格、15 組黑畫面都沒有誤判為移動。只對合成樣本成立。 |
| 測試工具 | 9 項單元測試通過 | 含同名按鈕、零選片、重複解碼模式、未完成、歷史續播、直播及 PSS 加總。 |

這些數字來自 Linux 本機測試工具。Android 端另外確認 APK 安裝、前景頁面、影片請求及連續畫面變化。不能將 60 次解碼計入盒子成功播放次數。

### 如何判讀 Android 結果

**開播**　在播放頁連取三張畫面，只保留中央色彩比例和兩次平均像素差。兩次差值都大於 0.18 且色彩占比都大於 14% 才記為圖樣持續變動。轉場或覆蓋層仍會干擾，應搭配實際播放時間軸。

**換解碼**　解碼按鈕切換前後要讀到兩種不同模式，且切換後仍有動態畫面，才確認介面行為。即使滿足條件，也不能推定 Amlogic 硬解、Mali 繪圖或 HDR 已通過。

**換引擎**　選擇 MPV 與切換軟硬解為不同動作。應另記實際引擎、解碼器名稱、渲染首幀及連續進度。只看到按鈕、點擊成功或工作結束，都不能算完成。

[PlayerManager.java 321–345](https://github.com/fadeboy2000/SammyTVBOX/blob/51a43d505ee3fc0218b1ce540341dea3391e7bff/app/src/main/java/com/fongmi/android/tv/player/PlayerManager.java#L321-L345) · [PlayerManager.java 542–550](https://github.com/fadeboy2000/SammyTVBOX/blob/51a43d505ee3fc0218b1ce540341dea3391e7bff/app/src/main/java/com/fongmi/android/tv/player/PlayerManager.java#L542-L550) · [VideoActivity.java 1342–1354](https://github.com/fadeboy2000/SammyTVBOX/blob/51a43d505ee3fc0218b1ce540341dea3391e7bff/app/src/leanback/java/com/fongmi/android/tv/ui/activity/VideoActivity.java#L1342-L1354)

補驗發現畫面容器與引擎按鈕共用 player 識別碼。工具原先看見任一個就停止尋找，可能點到容器。新版補上元件類別與可點擊條件，已測兩種排列。雲端未再重跑，解碼器切換仍待驗證。

[activity_video.xml 45–50](https://github.com/fadeboy2000/SammyTVBOX/blob/51a43d505ee3fc0218b1ce540341dea3391e7bff/app/src/leanback/res/layout/activity_video.xml#L45-L50) · [view_control_vod_action.xml 60–74](https://github.com/fadeboy2000/SammyTVBOX/blob/51a43d505ee3fc0218b1ce540341dea3391e7bff/app/src/leanback/res/layout/view_control_vod_action.xml#L60-L74)

> 未把實際倉口當成大流量測試伺服器。對外只嘗試 Chromium 公開無音軌的短片。自建站點限模擬器宿主存取，未連私人問題紀錄倉庫讀取資料。

## 如何把短測擴充為可重複的長測

長測應先分清「來源不通」與「程式失效」，並保存能重現的動作順序。下列為下一階段設計，未執行多日或全站壓測。

### 建議依風險逐步擴大

| 情境 | 操作與條件 | 驗收方式 |
| --- | --- | --- |
| 快速導覽 | 冷啟動、快速捲動、按住方向鍵、 搜尋中改詞、切倉、切站、連按返回。 | 記錄按鍵到畫面回應 P50／P95、失焦、回錯頁、舊結果蓋掉新結果。 |
| 連播與切換 | 同片前後跳、暫停、倍速、換集、換線、字幕、音軌、引擎與軟硬解交叉。 | 核對片名與進度、首幀、解碼器實名、黑屏與有聲無影。中斷後能回復。 |
| 生命週期 | 播放時按首頁、返回、待機喚醒、重開、歷史續播、再回首頁重複 50 次。 | 檢查背景殘音、重複工作、主程序更換、返回後穩定 PSS、執行緒和畫面資源。 |
| 直播與故障 | 切群組、按數字、換線。另設限速、斷線、失效片段、空清單與超時。 | 錯誤可理解、重試有限、隨時可返回，來源復原後重新播放。 |
| 長時間壓力 | 先同種子跑 30 分鐘，再跑 2 小時及跨夜。將重複操作放在受控站。 | 固定回首頁後等待時間，分段比較 PSS 與原生堆趨勢，找持續增加且不回落的路徑。 |

### 實機校準優先於擴大並行數

使用唯讀 profile.py 分別取首頁閒置和播放中的 12 次樣本，比對系統可用量、實際 ABI、Java 堆上限、交換空間、主程序及子程序 PSS。記憶體同為 4 GB 不等於可用量相同。CPU 需用相同 APK、同一影片、相同操作，對照冷啟動、搜尋、首幀與跳轉分布。

把裝置、測試片、版本、亂數種子、站點代碼和最後操作放在同一筆紀錄。故障保留前後事件，避免只記流程結束。每次修正先重播最短失敗序列，再擴到其他版本。

> 硬體驗收留給大陸版小米盒子。優先實測 4K、HDR、HDMI 音訊、長時發熱降頻、休眠及 MPV 離頁時 Surface 的釋放時序。若只用模擬器，以上不得標示通過。
