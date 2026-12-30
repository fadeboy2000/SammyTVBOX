# b201 電視版穩定性壓測

第一層雲端模擬測試　／　2026-12-30 14:00 UTC 證據截點　／　長測第一段完成

### 建議先處理的三個問題

**1　主程序輸入逾時**　在 4 GB 和 2 GB 的獨立工作，切到 MPV 後均捕捉到主程序輸入逾時。五份系統事件有對應的主執行緒堆疊，其中三份在讀取音訊輸出格式，兩份在停止播放前讀取狀態。優先處理原生同步查詢。

**2　網路已恢復，畫面未恢復**　片段在開啟時斷線或回傳 HTTP 503。18 次實際命中故障的試驗中，恢復供應後第二個取樣點只有 1 次驗證到連續動態。應將初次播放失敗與播放中斷流分別處理。

**3　反覆開片後的資源使用**　2 GB 組在最後 11 輪觀察不到測試圖持續變動，主程序仍在。4 GB 組出現合計 PSS 973.5 MiB 的短暫尖峰。另一次重複開片試驗發現 24 個播放頁同時留在堆疊，應優先檢查退場流程。

### 版本與證據範圍

電視版 SammyTV-TV-armv7-b201.apk，versionCode 10201。固定提交 55a480c5261ce45c04f26ab185da04501ad7b48f，APK 大小 101,175,747 位元組。下載後核對 SHA-256 與 ZIP CRC。

APK SHA-256　8e32d544a22f68b6f210f99622798ab68baeede17ae98d06c42d975756f3dc53

本版報告涵蓋 42 份已驗證的工作統計。證據包附工作編號、原始下載檔雜湊、去識別化取樣、測試工具與主機端校驗結果。

> 這是進度報告。首段 4 小時長測的 241 次取樣都有動態畫面。第二段在新模擬器執行中。換站與新啟動參數仍在查證，未覆蓋項目不計通過。

[進度與結案報告](https://github.com/fadeboy2000/SammyTVBOX/issues/13) · [b201 程式碼](https://github.com/fadeboy2000/SammyTVBOX/tree/55a480c5261ce45c04f26ab185da04501ad7b48f) · [長測工作](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52717197448)

## 只按一次返回，舊播放頁仍在堆疊中

4 GB 模擬器從相同的自建 HLS 站點接收多筆外部 SEND。播放時按一次返回，下一筆請求就可能再建立一組首頁和播放頁。這是可重現的頁面累積。

### 每一輪開啟後約 7 秒的快照

| 序號 | 播放頁數 | Activity 數 | View 數 | 主程序 PSS | 有畫面變化 |
| --- | --- | --- | --- | --- | --- |
| 第 1 次 | 1 | 2 | 198 | 123 MiB | 有 |
| 第 11 次 | 11 | 22 | 2,432 | 214 MiB | 有 |
| 第 21 次 | 21 | 42 | 4,644 | 317 MiB | 有 |
| 第 24 次 | 24 | 48 | 5,299 | 392 MiB | 未確認 |
| 第 28 次 | 24 | 48 | 5,304 | 372 MiB | 未確認 |

### 主程序 PSS 隨開片次數的變化，單位 MiB

橘線只按一次返回，連續 5 輪未確認動態後提早結束。綠線多次返回並在需要時重開入口，36 輪都收到新片段且觀察到動態，播放頁最多 1 個，Activity 最多 3 個。兩組主程序 PSS 取樣峰值分別為 427.8 與 153.1 MiB。

> 綠線的前景分類器只識別到 App，無法確認每輪都回到首頁，故不能算首頁驗收通過。兩組的等待與返回次數不同，結果支持檢查堆疊，不足以認定所有停畫均由此造成。

[重複開片對照](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52728543368) · [VideoActivity.java 1828–1850](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/leanback/java/com/fongmi/android/tv/ui/activity/VideoActivity.java#L1828-L1850) · [AndroidManifest.xml 22–27](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/leanback/AndroidManifest.xml#L22-L27) · [AndroidManifest.xml 256–262](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/leanback/AndroidManifest.xml#L256-L262)

## MPV 切換期間出現輸入逾時

4 GB 模擬器有三個獨立工作在第一輪診斷中，同時取得系統 am_anr 事件與 App 主執行緒堆疊。兩次停在音訊輸出格式查詢，另一次停在換源前的狀態查詢。

測試版本為電視版 b201，提交 55a480c。API 30、4 vCPU、4 GB、x86_64 轉譯 ARMv7、1080p、SwiftShader。資料來自獨立分支上的正式 APK。

| 情境 | 輸入已等待 | 主程序／合計峰值 | 最低可用 | 主執行緒當時位置 |
| --- | --- | --- | --- | --- |
| 混合格式操作 | 5,005 ms | 272.6／337.8 | 2,478.6 | getPropertyString |
| H.264 切換 MPV | 5,005 ms | 248.2／312.4 | 2,410.6 | getPropertyString |
| 全站僅 H.264 | 5,002 ms | 262.5／327.8 | 2,454.8 | getPropertyBoolean |

容量單位為 MiB。等待時間取自系統輸入事件，不等於原生方法耗時。三次均未見 OOM 訊號。堆疊含 ARM 轉譯模組，不能據此判定實體晶片的驅動也會阻塞。

### 重現與判讀

**播放器切換**　以 SEND 開啟 720p H.264，先確認 EXO 硬解有連續畫面，切 MPV 後取樣。首批三次取樣實際於操作回傳後 18.24、23.93、38.37 秒才完成，均未達連續動態門檻，讀回標籤也逾時。

**混合格式**　以種子 201 啟動 MPV 操作，三站分別提供 H.264、HEVC 與 HLS。第 73 秒有影格變化，後續輪次無進展。系統記錄與上一例同一條音訊回呼路徑。

**只保留 H.264**　播放清單三個位置均改送 H.264，同種子。第一輪 4 次嘗試均未通過位置前進檢查。自動換源時進入 stop，系統記錄另一路阻塞。

2 GB 獨立補驗在 H.264 切換 MPV 時亦出現主程序輸入逾時，系統已等待 5,002 ms。堆疊同樣停在 applyAudioEffect 讀取音訊格式，主程序／合計峰值 250.2／317.8 MiB。

> 移除 HEVC 和 HLS 後仍可發生輸入逾時。上述各組是針對失敗案例做的診斷，無法據此估算一般使用者的發生率。

[混合格式與 H.264](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52720416299) · [引擎切換](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52721072321) · [診斷資料擷取](https://github.com/fadeboy2000/SammyTVBOX/blob/9fc8deddb8efb8ca36b1062938d58c3f4ecc9f87/tools/box5max/anr.py)

## 讓音訊查詢與停止播放保有回應

依 b201 程式碼、發行庫方法與主程序堆疊排序。以下是設計與回歸標準，尚未修改正式 App。

### 優先處理音訊回呼

MpvPlayerEngine 第 27 行把音訊輸出事件接到 applyAudioEffect。MpvPlayerEffect 第 83 行在回呼中查詢 getAudioEffectsSupport。隨附的 lib-mpvplayer-release.aar 先執行 verifyApplicationThread，再同步讀取 audio-out-params/format。

**調整介面**　在 MPV 原生事件或命令執行緒產生音訊格式、聲道及有效性快照。播放器所屬執行緒只接收最新快照，合併相同事件，將過期的播放器回呼丟棄。未取得格式時先保留未確定狀態。

直接把現有播放器方法丟進任意背景執行緒會違反執行緒檢查。在主執行緒已阻塞時，排在相同訊息佇列的逾時計時也無法準時執行。

[MpvPlayerEngine.java 23–29](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/main/java/com/fongmi/android/tv/player/mpv/MpvPlayerEngine.java#L23-L29) · [MpvPlayerEffect.java 62–89](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/main/java/com/fongmi/android/tv/player/mpv/MpvPlayerEffect.java#L62-L89) · [隨附 MPV 程式庫](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/libs/lib-mpvplayer-release.aar)

### 隔離自動換源的停止等待

fallbackSource → switchSource → prepareSource → PlayerManager.stop → MpvPlayerEngine.stop。隨附播放器在發出停止命令前會先查 idle-active。這次停在查詢時，後面的 stopParse 及 requestDetail 都還沒有執行。

**修改舊來源退場流程**　切換時先讓舊請求失效，分開處理解析取消與原生停止。由播放器橋接層依序處理停止與釋放並回報結果。限制重複停止命令，舊的停止回覆不可清掉新來源。使用者等待期間仍可返回。

**驗收條件**　同一 APK 測試條件重新切換、換源與返回，核對每次的實際畫面、聲音狀態、重新取得焦點及退出原因。另在實機涵蓋無音軌、AAC、音效開關及音訊直通。

[VodPlaybackController.java 453–467](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/main/java/com/fongmi/android/tv/playback/vod/VodPlaybackController.java#L453-L467) · [VideoActivity.java 585–603](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/leanback/java/com/fongmi/android/tv/ui/activity/VideoActivity.java#L585-L603) · [PlayerManager.java 469–473](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/main/java/com/fongmi/android/tv/player/PlayerManager.java#L469-L473) · [MpvPlayerEngine.java 104–106](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/main/java/com/fongmi/android/tv/player/mpv/MpvPlayerEngine.java#L104-L106)

## 去掉 AAC 音軌後，仍未證實持續播放

同一 H.264 影像串流在兩個乾淨的 4 GB 模擬器上各測一次。兩組以 EXO 硬解開始，畫面取樣均有進展，再透過控制列選取 MPV。

### 固定影像內容，改變音軌

以 FFmpeg 複製影像資料，不重新編碼。一份保留 48 kHz 雙聲道靜音 AAC，另一份移除音軌。兩個工作獨立計算 H.264 串流 SHA-256，均為 ebf1c0d9…5b0752cd。

| 預定觀察點 | 靜音 AAC 的實際取樣區間 | 無音軌的實際取樣區間 |
| --- | --- | --- |
| 6 秒 | 6.00–16.97 秒，未確認 | 6.00–21.55 秒，達變動門檻 |
| 18 秒 | 18.00–22.54 秒，未確認 | 21.55–27.88 秒，未確認 |
| 36 秒 | 36.00–39.92 秒，未確認 | 36.00–42.46 秒，未確認 |
| 55 秒 | 55.00–58.35 秒，未確認 | 55.00–59.48 秒，未確認 |
| 最後讀回 | 引擎標籤未辨識 | MPV 硬解 |

以切換操作回傳為起點計時。每次包含擷取三幀和確認前景。讀取本身可能阻塞，因此表內數字不能當成首幀延遲。兩組最後兩次取樣，在中央區域達到高色差門檻的像素比例均為零。

### 如何使用這組證據

**可以確認**　無音軌組最後仍顯示 MPV 硬解，卻沒有持續觀察到測試圖。兩個工作都未見 am_anr 事件。僅靠引擎標籤或未發生 ANR，無法判定切換成功。

**仍待釐清**　各組僅測一次，靜音 AAC 組最後未讀到引擎標籤。不能由此認定是音軌造成 ANR，亦無法排除模擬器繪圖或轉譯的影響。

> 回歸時可同步收集播放器的呈現幀計數、媒體位置與 UI 回應時間。若位置前進但畫面未更新，優先查渲染輸出與 Surface 生命週期。

[雙組測試工作](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52726900946) · [測試實作](https://github.com/fadeboy2000/SammyTVBOX/blob/0f485529e0d456fd5b5ec64378a08dbd0f8cd5da/tools/box5max/audio_track.py)

## 影片開啟時斷線，恢復供應後仍可能停住

每台依相同順序重複 5 組操作，每組 8 輪。4 GB 實際觀察 3,602 秒，2 GB 觀察 3,721 秒。每台各 40 輪，單台全程維持同一主程序 PID。

### 供應恢復後約 22 秒的動態取樣

| 操作 | 4 GB | 2 GB | 分母如何認定 |
| --- | --- | --- | --- |
| 片段降速 | 5/5 | 4/4 | 每個請求約 100 KiB/s，實際命中限速 |
| 開啟時關閉連線 | 0/5 | 0/4 | 伺服器收到片段請求並關閉連線 |
| 開啟時 HTTP 503 | 0/5 | 1/4 | 伺服器回覆暫時無法服務 |
| 播放中斷流 | 5/5 | 2/2 | 斷流前已有動態取樣且命中故障 |

2 GB 每類原定 5 輪。降速、斷線、503 各有 1 輪無請求命中故障，另 3 輪播放中斷流在注入前就無法確認畫面。這 6 輪均不計通過。片段故障只影響自建站，沒有關閉模擬器全部網路。

### 如何重現

以 SEND 打開新的 HLS 網址，前 36 秒拒絕影片片段，保留播放清單。恢復正常供應後，分別在約 10、22 秒取樣。兩台在 18 次實際命中的開啟斷線及 503 試驗中，僅有 1 次在第二個觀察點驗證到動態畫面。

其餘 17 次按遙控器播放鍵後，4 GB 有 10/10 次、2 GB 有 6/7 次驗證到動態畫面。未設同時長的純等待對照，不能認定按鍵是恢復的唯一原因。

**建議**　在直連影片未出首幀時，對可恢復的斷線和 503 加入有上限的延遲重試。尊重 Retry-After，取消或切換影片後停止舊重試。將已有首幀的重連邏輯與初次啟播分開記錄，重試耗盡時留下可操作的播放鍵。

[VodPlaybackController.java 477–509](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/main/java/com/fongmi/android/tv/playback/vod/VodPlaybackController.java#L477-L509) · [恢復測試](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52718076259) · [故障注入與驗證時序](https://github.com/fadeboy2000/SammyTVBOX/blob/1ad4cd8eac8fd63620910d592a4e95a97f42045d/tools/box5max/faults.py)

## 2 GB 後段失去動態畫面，程序仍存活

每輪結尾約在第 82 秒取樣，包含自動恢復及操作後恢復。4 GB 為 39/40，2 GB 為 27/40。2 GB 最後連續 11 輪均未達動態畫面門檻。

| 觀察指標 | 4 GB | 2 GB |
| --- | --- | --- |
| 主程序 PSS 取樣數 | 281 | 260 |
| 主程序／合計 PSS 峰值，MiB | 907.7／973.5 | 556.9／621.1 |
| 原生／Java 堆分類各自峰值，MiB | 229.3／567.7 | 243.8／266.2 |
| 系統最低可用記憶體，MiB | 1,968.8 | 510.6 |
| 主程序最高執行緒數 | 111 | 126 |
| 前四個 15 分鐘區間合計 PSS 中位數 | 255 → 330 → 442 → 303 | 260 → 337 → 448 → 489 |
| 末 15 分鐘相對第 16 至 30 分鐘，MiB | −26.9 | +160.4 |
| 喚醒／背景返回／回收通知／快轉的結尾動態 | 5／5／4／5，各 5 輪 | 3／4／3／3，各 5 輪 |

4 GB 在約第 45 分鐘、開啟新片約 4 秒後出現尖峰，主程序 PSS 從 907.7 MiB 在約 40 秒內回到 188 MiB。當時尚未送快轉鍵。2 GB 末段仍在播放頁，部分輪次只收到 1 個正常片段請求，即使有收到更多請求，也不保證已呈現測試圖。

兩台未見主程序更換或 OOM 訊號。這些資料無法證實持續洩漏。App 宣告 largeHeap，AVD 的 192m 一般堆成長限制不能直接當作此 App 的實際上限。

**建議**　在開新片、首幀、換源、離開和失敗時分開記錄活動頁數量、Surface、播放器實例、緩衝用量與程序 PSS。先確認返回鍵是否只退出全螢幕，再核對過期請求與播放器的釋放順序。

[AndroidManifest.xml 47–53](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/main/AndroidManifest.xml#L47-L53) · [VideoActivity.java 1828–1850](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/leanback/java/com/fongmi/android/tv/ui/activity/VideoActivity.java#L1828-L1850) · [MpvUtil.java 76–89](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/main/java/com/fongmi/android/tv/player/mpv/MpvUtil.java#L76-L89)

## 首頁按鍵延遲與歷史續播

以正式版內建操作腳本及獨立 UI 工具在自建倉口測試。以下只算結束事件或明確的畫面回讀。即使完成多輪，仍保留各自的異常。

| 情境 | 4 GB | 2 GB | 如何判讀 |
| --- | --- | --- | --- |
| 首頁 14 輪 | 28／30 | 18／21 | 超過 2 秒的操作／主執行緒停頓次數 |
| 一般播放 6 輪 | 6 輪有進度 | 6 輪有進度 | 兩台各 1 次意外離開播放頁，另有 2 次停頓 |
| 設定 47 輪 | 1 次訊號 | 1 次訊號 | 各有 1 次 ANR 關鍵字及 1 次空選片，未計通過 |
| 歷史 10 輪 | 4 輪重播 | 4 輪重播 | 各 2 輪離開時超過 20 秒且同標題續播，另各有 1 次焦點問題 |
| 直播頁 37 輪 | 135 次 | 135 次 | 進度前進或 isPlaying 的正向檢查。4 GB 有 1 次視窗未關閉 |
| 搜尋補驗 | 28 輪／192 次 | 28 輪／222 次 | 含恢復事件的完成輪／搜尋請求。各有 1 次慢操作與 3 次停頓 |

主執行緒停頓指投遞回呼後 1.5 秒內尚未執行，恢復時寫入紀錄。慢操作與停頓可能重疊，不應相加。直播頁本表使用自建頻道清單與有限長度試片，正向檢查數並非獨立頻道數。

### 搜尋重啟、切倉與收藏

修正測試計畫讀取後，各台有兩次明確的腳本終止記號和兩次 SIGNALED。四次均回到結果頁，恢復檢查開始後約 1,213 至 1,614 ms 取得結果頁，未包含程序關閉的全部時間。

每台 6 輪皆有目標倉目錄請求、搜尋結果、從結果頁點播、動態影格與收藏 0 → 1 → 0 的資料庫證據。另一組每台 12 次選站讀回均只有站 0，未證明跨站切換成功。

[操作矩陣](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52717805445) · [搜尋與 UI 補驗](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52720836720) · [站點讀回](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52726646224) · [StressTest.java 592–611](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/main/java/com/fongmi/android/tv/api/source/StressTest.java#L592-L611) · [OperationStress.java 806–832](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/main/java/com/fongmi/android/tv/api/source/OperationStress.java#L806-L832)

## 首頁延遲、直播進度與切換檢查

首頁、設定和自建直播使用不同的證據。影片進度由 App 回報，實際畫面另以遠端取樣判讀。

### 4 GB 首頁停頓與設定補驗

重跑 14 輪首頁，收到 20 筆超過 2 秒的操作紀錄。另有 23 筆主執行緒停頓，中位數 4,103 ms，最長 4,332 ms。21 筆取樣時停在 HardwareRenderer.nDestroyHardwareResources，另 2 筆分別在 nPause、nSetStopped。

**如何排查**　優先核對離開播放頁、切回首頁及視窗銷毀時的繪圖負擔。用實機 Perfetto 同步看主執行緒、RenderThread 與 Surface 生命週期。SwiftShader 可能放大成本，不能把四秒數字直接套用到小米盒子。

設定補驗中有一次主程序輸入已等待 5,000 ms。堆疊為 PlayerManager.onPlayTimeout → stop → MPV 查詢 idle-active。這是播放逾時後的停止路徑，並無證據指向設定清單本身。

### 動態 HLS 直播補驗

| 自建站，三個頻道 | 4 GB | 2 GB |
| --- | --- | --- |
| 結束輪數／正向播放檢查 | 12／50 | 15／55 |
| 各頻道不同清單起始序號數 | 114、65、38 | 108、67、42 |
| 各頻道不同片段序號數 | 178、84、70 | 172、91、78 |
| 前景直播頁且見持續動態 | 2 / 8 次 | 1 / 8 次 |
| 停頓紀錄 | 0 | 1 |

每台執行約 9 分鐘。伺服器傳送滾動更新、沒有結尾標記的播放清單。三個頻道都有更新與後續片段請求，但取樣混入換台和選單操作，未驗證全部畫面，不能據此宣稱全程播放穩定。

[首頁與設定補驗](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52726646224) · [動態直播](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52727839134) · [PlayerManager.java 600–613](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/main/java/com/fongmi/android/tv/player/PlayerManager.java#L600-L613) · [OperationStress.java 500–511](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/main/java/com/fongmi/android/tv/api/source/OperationStress.java#L500-L511)

## 第一段四小時播放維持同一主程序

D1 已完成。D2 重建模擬器後執行，包含待機喚醒。兩段各自計量，不串成同一程序運行八小時的結論。

### D1　4 vCPU、4 GB、H.264 720p 直連

| 指標 | 觀察結果 |
| --- | --- |
| 觀察時間 | 14,403 秒，約 4 小時 |
| 每分鐘檢查 | 241 / 241 次達動態門檻，未觸發補按播放或重開 |
| 有效主程序記憶體樣本 | 526 份，涵蓋 14,372 秒，主程序 PID 只有 1 個 |
| 主程序／合計 PSS 峰值 | 171.9／238.6 MiB |
| 原生／Java 堆分類峰值 | 29.2／52.9 MiB，最高 71 個執行緒 |
| 系統最低可用記憶體 | 2,474.5 MiB |
| 末段合計 PSS 中位數變化 | 末 15 分鐘相較第 16–30 分鐘為 −0.3 MiB |

### 每 15 分鐘的合計 PSS 中位數，單位 MiB

| 區段 | 0–15 分 | 15–30 分 | 30–45 分 | 45–60 分 |
| --- | --- | --- | --- | --- |
| 第 1 小時 | 229.6 | 234.3 | 234.9 | 235.3 |
| 第 2 小時 | 235.9 | 235.9 | 236.1 | 236.4 |
| 第 3 小時 | 234.2 | 233.2 | 234.4 | 234.6 |
| 第 4 小時 | 234.6 | 234.8 | 234.1 | 234.0 |

同一部長片只收到一次 MP4 請求。穩定播放下未見持續增長，也未見致命錯誤、ANR 或 OOM 訊號。此結果無法代表高頻切換、重新載入、弱網或長時間待機的行為。

> 每分鐘只觀察三幀，不能排除兩次取樣之間的短暫停頓。未量測聲音、功耗、溫度及實體晶片解碼效能。

[長測工作](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52717197448) · [D1 統計](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52717197448/artifacts/18243545467) · [長測方法](https://github.com/fadeboy2000/SammyTVBOX/blob/40652becab98546ae56d539afa748579a92623de/tools/box5max/layer.py)

## 網路影片在檔案檢查時被捨棄

電視版宣告可接受 HTTP 與 HTTPS 影音。將網路網址送入僅接受本機檔案的流程，會在建立播放請求前提前結束。

### 可重現的分派差異

以 video/mp4 傳入相同測試網址。HomeActivity.checkAction 收到 SEND 時呼叫 VideoActivity.push。收到 VIEW 時先要求檔案權限，再由 checkType 交給 FileChooser.getUri。getFileUri 僅接受 content 和 file，沒有回呼就不會啟動播放。

| 測試輸入 | b201 原邏輯 | 候選分流 | 觀察項目 |
| --- | --- | --- | --- |
| SEND HTTP／HTTPS | 2 / 2 | 2 / 2 | 送到播放入口 |
| VIEW HTTP／HTTPS | 0 / 2 | 2 / 2 | 送到播放入口 |
| VIEW file／content | 2 / 2 | 2 / 2 | 保留檔案入口 |

以上為 Java 分派測試。從指定提交抽取方法，將權限回覆固定為同意，播放入口以計數器替代。候選分流只在測試中執行，尚未整合進 APK。

### 修改與驗收

**分流**　先檢查 action、scheme 和影音類型。合法 HTTP(S) 影音直接送網路播放入口。file、content 保持原有權限和檔案處理。明確區分影片 HLS 與要匯入的直播清單。

**失敗回饋**　對未支援的格式或空網址提供可理解的提示與返回路徑。遙控器連續觸發時只允許最新一次開啟動作更新播放頁。

**回歸測試**　分別在冷啟動及既有首頁送 SEND 和 VIEW，核對同一網址的站端請求、前景播放與影格變動，再驗證本機檔案及拒絕授權流程。

[AndroidManifest.xml 50–61](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/leanback/AndroidManifest.xml#L50-L61) · [HomeActivity.java 813–827](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/leanback/java/com/fongmi/android/tv/ui/activity/HomeActivity.java#L813-L827) · [FileChooser.java 88–95](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/main/java/com/fongmi/android/tv/utils/FileChooser.java#L88-L95) · [FileChooser.java 222–226](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/main/java/com/fongmi/android/tv/utils/FileChooser.java#L222-L226) · [VideoActivity.java 192–196](https://github.com/fadeboy2000/SammyTVBOX/blob/55a480c5261ce45c04f26ab185da04501ad7b48f/app/src/leanback/java/com/fongmi/android/tv/ui/activity/VideoActivity.java#L192-L196)

## 如何辨認有效播放與有效操作

測試只使用公開發行 APK。介面輔助工具以獨立套件執行，測試資料留在一次性模擬器。

### 設備與測試片

近似大陸版小米盒子 5 Max 的四核與 4 GB 容量，另以 2 GB 做壓力對照。Android 11、API 30、Google APIs x86_64、ARMv7 指令轉譯、SwiftShader、1920 × 1080。檔案容量、快閃儲存延遲、溫控與 HyperOS 背景管理未仿真。

| 條件 | 可核對的實際證據 |
| --- | --- |
| H.264、HEVC、HLS | 720p H.264、1080p HEVC、每段約 2 秒的 HLS，均為動態測試圖與無聲音軌。以本機 HTTP 站供應。 |
| 站點資料 | 兩個測試倉，每倉三站，每站 12 筆、兩條播放線。以請求計數核對目錄、搜尋與詳情，不記錄實際片名或搜尋內容。 |
| 播放驗證 | 每次取三張畫面，相隔至少 0.85 秒。播放頁須在前景，中央區域高色差像素占比每次均超過 14%，相鄰影格平均 RGB 差值均大於 0.18。原圖不保存。 |
| 記憶體 | 從 dumpsys meminfo 分別取主程序與 site、spider、retry、web 子程序 PSS。合計峰值取同一輪總和的最大值。Java、Native 為記憶體歸類，不能直接推定剩餘可配置空間。 |
| 異常 | 記錄結束時可見的系統退出原因及 logcat 訊號。緩衝區會輪替，訊號可能來自系統其他程序，須核對歸屬。 |

### 主機端校驗

1,200 次隨機分段讀取共 78,643,200 位元組，逐次比對與來源相符。FFmpeg 以 60 個片段共解出 1,440 幀。三種格式各取 5 組動態、5 組靜止、5 組黑畫面，判定為動態者分別合計 15、0、0 組。

> 畫面取樣能識別測試圖的變動，無法證明取樣間全程無卡頓。解碼標籤只代表應用程式回報的模式，不能證實實體硬體解碼器、聲音或實機效能。

[大陸版規格參考](https://www.ithome.com/0/851/890.htm) · [測試實作](https://github.com/fadeboy2000/SammyTVBOX/tree/9fc8deddb8efb8ca36b1062938d58c3f4ecc9f87/tools/box5max) · [發行頁](https://github.com/fadeboy2000/SammyTVBOX/releases/tag/b10201-leanback)
