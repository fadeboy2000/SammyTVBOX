# PR #21｜記憶體、執行邏輯與防崩潰

優先處理背景檢測的回收尖峰、跨倉誤清理，以及資料庫讀取例外。這三項分別會增加待釋放資源、移除新站點，或讓例外離開工作執行緒。

審查基準為 fongmi 合併提交 bc823f0，包含 PR #14 至 #21 的修改。對照上次 #12 的 342f7c0，共 168 個檔案有變動。與 b116 發行提交 4484e50 相比，這次只變更建置工作流程，App 原始碼相同。

[PR #21](https://github.com/fadeboy2000/SammyTVBOX/pull/21) · [主分支 bc823f0](https://github.com/fadeboy2000/SammyTVBOX/commit/bc823f06236dbdbea2d4247620d0a16a264a12a6) · [與 b116 的差異](https://github.com/fadeboy2000/SammyTVBOX/compare/4484e5065a1ce92aac39a9d3a180dc3b795d0ef2...bc823f06236dbdbea2d4247620d0a16a264a12a6) · [Issue #13](https://github.com/fadeboy2000/SammyTVBOX/issues/13)

### 以重現結果決定順序

| 建議 | 實際觀察 | 第一個修改動作 | 頁 |
| --- | --- | --- | --- |
| P1　回收 | 120 站退出快取，60 秒後仍可取得 120 個物件。延遲清理遇阻可同時啟動 120 條清理執行緒。 | 讓待清理物件也占用額度，工作池限制並行數。 | 2 |
| P1　切倉 | 舊檢測結束時，移除了新倉的同鍵物件。 | 核對倉口世代與實例，保護使用者正在用的物件。 | 2 |
| P1　非同步讀取 | 收藏查詢失敗及歷史備援查詢失敗，均進入未捕捉例外處理器。舊查詢可覆蓋新畫面。 | 在背景工作邊界處理錯誤，套用前再比對請求。 | 4 |
| P2　共用資源 | 搜尋完成仍持有結果。相同節目表補抓占滿共用工作池。 | 完成後釋放工作紀錄，合併重複補抓。 | 3 |
| P2　建置 | 抓取 PR 清單失敗時仍准許發版。 | 取得完整清單才准許發版。 | 6 |

### 安裝檔是否還能縮小

b116 電視版實檔 100.08 MB，較 b115 減少 17.74 MB。以相同 DEFLATE 格式重新壓縮程式內容，電視版另省 2.48 MB，解壓後位元組完全一致。建議先作測試包，保留所有播放器和站點引擎。

### 本次檢查規模

專案內建 5 項測試通過。另執行 18 組診斷與原型對照，全部可重現，包含刻意注入的錯誤。案例中設計的容量、時序與執行緒數只代表各自的壓力條件。

> 證據分級　原始碼片段的 JVM 測試、獨立候選實作、真實 APK 檔案分析與 CI 紀錄分開呈現。未在小米盒子 5 Max 量測 PSS、操作待機或安裝候選包。無法據此將先前退出歸因於記憶體不足。

## 站點數歸零，記憶體可能仍在等待回收

背景檢測會釋放進場前尚未建立的 JS、Python 站點，但離開快取後仍要等 120 秒才開始清理。這段期間的物件沒有列入目前的站點數。

### PoolCheck｜保留正式延遲時間

依程式的 120 站上限快速完成檢測。每個測試替身帶 256 KiB 資料及單一執行緒，清理時讓替身等待放行。以弱參照觀察 GC 後能取回的實例，另計算同時存活的清理執行緒。

| 觀察時點 | 現行路徑 | 判讀 |
| --- | --- | --- |
| 檢測結束 | 快取 0、存活 120 | 測試資料共 30 MiB，未含執行緒或引擎。 |
| 第 60 秒 | 存活 120、已清理 0 | 延遲工作仍持有物件。 |
| 延遲到期，清理卡住 | 清理執行緒同時達 120 條 | 每個站點都可另開一條，未設並行上限。 |
| 放行後 | 已清理 120、存活 0 | 本例能回收，未證明永久洩漏。 |

[SiteStatus.java 107–119](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/api/source/SiteStatus.java#L107-L119) · [SiteStatus.java 336–362](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/api/source/SiteStatus.java#L336-L362) · [BaseLoader.java 232–239](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/api/loader/BaseLoader.java#L232-L239) · [BaseLoader.java 268–283](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/api/loader/BaseLoader.java#L268-L283) · [MemoryWatch.java 123–143](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/utils/MemoryWatch.java#L123-L143)

### 第二個問題是誰有權清理

讓 A 倉檢測先取得 K，檢測返回前切換到 B 並建立同鍵 K。A 的 finally 只按鍵移除。實測 B 的 K 在返回前存在，返回後消失。此案例已控制先後順序，無須靠隨機壓測碰運氣。

[SpiderMap.java 142–179](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/api/loader/SpiderMap.java#L142-L179) · [SpiderMap.java 185–200](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/api/loader/SpiderMap.java#L185-L200) · [JsLoader.java 45–72](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/api/loader/JsLoader.java#L45-L72)

### 候選設計與驗收

**擁有權**　背景試用的物件與前景分開管理。若需共用，取得時保留世代、實例與使用計數，只釋放自己建立且最後一位使用者已離開的物件。

**限制並行**　PoolCandidate 對背景資源設 8 份額度，清理池 2 條。阻塞時只建 8 份，資料 2 MiB，放行後完成全部 120 份且前景同鍵仍在。這是調校起點。

現行 JS 與 Python 上限各為 8 或 20，只計目前快取。建議監測同時列出建置中、使用中、等待清理、清理中四項。

[BaseLoader.java 146–166](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/api/loader/BaseLoader.java#L146-L166) · [BaseLoader.java 244–264](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/api/loader/BaseLoader.java#L244-L264) · [Spider.java 128–149](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/quickjs/src/main/java/com/fongmi/quickjs/crawler/Spider.java#L128-L149)

> 正式實作應讓額度不足時的背景檢測延後或跳過，前景不能等。若清理長時間沒回應，暫停新檢測並記錄等待時間。不可強行中止正在執行的原生引擎。

## 搜尋完成後釋放結果，避免重複補抓

搜尋與節目表各自有可重現的資源占用問題。前者在工作結束後保留資料，後者會讓重複請求占滿其他畫面也在用的執行緒。

### SearchCheck｜完整搜尋的兩個時間差

| 測試方式 | 現行路徑 | 獨立修改版 |
| --- | --- | --- |
| 120 站，每站回傳 256 KiB，接收端只計數 | 處理 120 筆後，仍持有 241 個工作控制物件，120 份結果皆存活。呼叫 stop 才歸零。 | 收到相同 120 筆，結束後工作清單與測試結果都歸零。 |
| 單站立即完成，提交端在初始進度送出前暫停 | 進度依序為 1/1 完成、結算、0/1 未完成。定期檢查仍在排程。 | 先收到 0/1，再收到 1/1 完成與結算。沒有殘留定期檢查。 |

兩個案例使用原始完整搜尋路徑與 Guava。畫面在真實操作中可能也引用同一份資料，因此 30 MiB 測試負載不能直接換算為實機可節省的記憶體。

[SiteViewModel.java 122–125](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/model/SiteViewModel.java#L122-L125) · [ViewModelSearchRunner.java 122–172](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/model/ViewModelSearchRunner.java#L122-L172) · [ViewModelSearchRunner.java 232–261](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/model/ViewModelSearchRunner.java#L232-L261) · [CollectActivity.java 128–144](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/leanback/java/com/fongmi/android/tv/ui/activity/CollectActivity.java#L128-L144)

**修改**　先送初始進度再派工。結算時在主執行緒核對輪次，取消定期檢查並放掉已完成工作的參照。定期檢查建立後要再看一次是否已結束，保留取消舊輪的能力。

> 舊案回歸　SearchTimeout 保留正式 30 秒單站設定。前六個工作忽略中斷，第 33 秒放行前，七站與另一輪單站皆已各結束一次。這一組原本會卡住的時序已改善。

### GuideCheck｜三十次讀取同一頻道

今天有快取，昨天和明天暫不回應。30 次讀取都取得今天，但五條共用執行緒全部等待，另有 55 個補抓排隊。插入的無關工作在放行前無法執行。

**修改**　測試版讓同一日只進行一次請求，變成 2 個等待、0 個排隊，無關工作可完成。正式版鍵值要含倉口、頻道、時區及日期，成功或失敗都移除，確保日後仍能重試。

日期回歸也通過。整批給今天起九日，再補昨天，最後保留八日且仍含今天。合併補抓時應保留目前時區判定及八日窗口。

[LiveApi.java 43–60](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/api/LiveApi.java#L43-L60) · [LiveApi.java 89–106](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/api/LiveApi.java#L89-L106) · [Task.java 18–21](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/utils/Task.java#L18-L21) · [Channel.java 280–309](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/bean/Channel.java#L280-L309)

## 收藏與歷史查詢要能安全地失敗

PR #19 將兩頁的資料庫查詢移到背景。畫面銷毀檢查能攔住部分回呼，但工作內的查詢例外及同一畫面多次刷新仍須分別處理。

### DbCheck｜對電視版方法注入可控制的失敗

| 模擬輸入 | 現行輸出 | 候選版本 |
| --- | --- | --- |
| 收藏查詢直接拋出例外 | 工作執行緒交給未捕捉例外處理器。 | 攔截並交給畫面錯誤處理，未捕捉次數 0。 |
| 歷史跨倉查詢失敗，改查目前倉又失敗 | 第一次被攔截，第二次離開工作執行緒。 | 保留原有備援，第二次失敗也能收尾。 |
| 先送 A，取得舊快照後暫停。再送 B，讓 B 先更新畫面 | 兩頁都先顯示 new，A 回來後被改回 old。 | 兩頁最終均保留 new。 |

保留原始方法、五條工作執行緒及 Guava 委派方式，以資料庫替身控制錯誤與先後順序。測試攔截的是 JVM 未捕捉例外，未讓 Android 程序實際崩潰。這也沒有證明使用者曾遇到資料庫故障。

[HistoryActivity.java 72–81](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/leanback/java/com/fongmi/android/tv/ui/activity/HistoryActivity.java#L72-L81) · [KeepActivity.java 74–83](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/leanback/java/com/fongmi/android/tv/ui/activity/KeepActivity.java#L74-L83) · [History.java 98–123](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/bean/History.java#L98-L123) · [History.java 134–143](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/bean/History.java#L134-L143) · [Keep.java 74–82](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/bean/Keep.java#L74-L82) · [Task.java 52–54](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/utils/Task.java#L52-L54)

### 具體修正

**查詢邊界**　在背景工作內處理資料庫讀取相關例外。既有快照保留，第一次讀取失敗則提供重試。記錄查詢類型及錯誤類別，避免把讀取失敗當作清空資料。

**結果順序**　每頁分配遞增的讀取編號，成功和失敗回到主執行緒時均確認仍是最新且畫面有效。短時間密集刷新可只安排下一次讀取。

**驗收**　重複開啟、刪除、清空與返回，交錯兩次查詢、旋轉或重建畫面。確認沒有恢復已刪項目、沒有無限等待，資料庫恢復後可正常刷新。

> 手機版亦有相同的背景查詢結構。這次行為試驗直接採用電視版方法。手機版應另測畫面與選取狀態，不能把這份結果當作手機端驗收完成。

[HistoryActivity.java 66–83](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/mobile/java/com/fongmi/android/tv/ui/activity/HistoryActivity.java#L66-L83) · [KeepActivity.java 70–80](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/mobile/java/com/fongmi/android/tv/ui/activity/KeepActivity.java#L70-L80)

## 退出原因要有證據，避免調錯記憶體

目前的診斷有機會把一般前景程序收到訊號，顯示成記憶體不足。先區分系統確認、程式推估與未知，才有依據決定是否降低播放緩衝。

### ExitCheck 與 PlayerCheck

| 測試輸入 | 現行結果 | 修改方向或保留條件 |
| --- | --- | --- |
| 模擬前景程序收到訊號 15 或 9，可用 1,500 MiB | 二者均分類成 memory，並啟用低記憶體旗標。 | 候選版保留訊號編號，僅系統明示 LOW_MEMORY 才確認。無法判定時保留未知。 |
| 無系統退出紀錄，最近可用 180 MiB | memory? 也設為已確認記憶體退出。 | 候選版保留推估文字並取消確認旗標。不要自動把未知歸咎於站點。 |
| 裝置回報 2,047／2,048 MiB | 前者主播放目標 80、預載 24 MiB。後者預設、64 MiB。 | 門檻為嚴格小於 2 GiB。先記錄裝置實際回報、程序堆上限及預載量。 |

[MemoryWatch.java 93–104](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/utils/MemoryWatch.java#L93-L104) · [MemoryWatch.java 149–176](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/utils/MemoryWatch.java#L149-L176) · [MemoryWatch.java 180–207](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/utils/MemoryWatch.java#L180-L207) · [SpiderGuard.java 54–65](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/api/source/SpiderGuard.java#L54-L65) · [ExoUtil.java 59–72](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/player/exo/ExoUtil.java#L59-L72)

PR #20 的停止分支測試共八組。播放頁持有本次播放時，系統停止會暫停，明確停止會呼叫 onStop。無擁有頁或播放鍵不同則儲存並清除，閒置時忽略。保留此分流，待機喚醒與解碼器持有量須上機驗收。

[PlaybackService.java 306–313](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/service/PlaybackService.java#L306-L313) · [PlaybackService.java 340–361](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/service/PlaybackService.java#L340-L361) · [PlaybackService.java 463–470](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/service/PlaybackService.java#L463-L470)

### 另三個可重現的邊界條件

**封面**　30 分鐘有效期內連續記錄 2,002 個不同失敗網址，整表清空後只剩 1 筆。候選版逐筆淘汰，保留 2,000 筆，可立即重試的網址由 2,001 降至 2。

**投屏**　記憶體串流宣告 8 位元組、只給 4 位元組時，現行方法交付長度 8 的陣列。候選版檢查讀取完整才交付，合法 4 位元組保持一致。

**下載**　已知 2 MiB 時可攔住 3 MiB。發行大小缺失、標頭為 301 MiB 時仍寫完 301 MiB。候選版將這個分支也限制在 300 MiB。只測寫入階段。

[ImgUtil.java 292–301](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/utils/ImgUtil.java#L292-L301) · [SocketHttpStreamServer.java 170–186](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/dlna/SocketHttpStreamServer.java#L170-L186) · [UpdateService.java 307–328](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/update/UpdateService.java#L307-L328)

## PR 清單讀取失敗時，仍會放行發布

建置 #117 實際因主分支領先一筆而跳過發布。用同一段 Bash 做七組測試後，另外找到兩個會誤放行的條件，需要在發版前補齊。

取原工作流程第 94 至 118 行，保留 Bash 的錯誤處理，替代 GitHub CLI 回應。只讀取 publish 決定，不執行發布或刪除。這些案例針對同一專案、目標為 fongmi 的 PR。

| 測試情境 | 現行判斷 | 候選判斷 |
| --- | --- | --- |
| 比主分支落後 | 擋下 | 擋下 |
| 成功取得清單，無待合併 PR | 允許 | 允許 |
| 已有對應 PR 提交 | 允許 | 允許 |
| 缺少其中一個 PR 提交 | 擋下 | 擋下 |
| 單筆提交比較回傳錯誤 | 擋下 | 擋下 |
| 查詢 PR 清單的命令失敗 | 允許 | 擋下 |
| 第 101 筆才是缺少的提交 | 允許 | 擋下 |

[PR #21](https://github.com/fadeboy2000/SammyTVBOX/pull/21) · [android-build.yml 89–121](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/.github/workflows/android-build.yml#L89-L121) · [建置 #117](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/50569989693/job/156039447611)

### 根因與實作

目前將查詢直接放在 for 迴圈的命令替換裡。若命令失敗且沒有輸出，迴圈一次都不執行，缺漏清單仍為空。另外每頁取 100 筆，沒有繼續讀下一頁。

**先讀資料**　以獨立命令搭配 `gh api --paginate` 取回所有頁面，明確檢查退出狀態。任何頁失敗即寫入 `publish=false` 並記錄原因。成功但確實沒有 PR 才可繼續。

**再比較**　保留主分支、同專案和每個 PR 的比對。測試程式 ci_test.py 內含對照版本，可在 CI 加入七組固定輸入。錯誤時只保留 Actions 測試包。

本次建置紀錄為 behind fongmi by 1。主分支合併提交與 PR 的檔案樹相同，但主分支多一筆合併紀錄。建置成功而沒有新的 Release 與現行規則一致。

> 此變更只檢查提交是否已包含。不能用它證明兩份修改合併後能一起運作。正式發布前仍需跑記憶體、資料庫、播放及覆蓋安裝測試。第 101 筆是邊界模擬，並非專案當前有 101 個 PR。

## 電視版已減少 17.74 MB，原生函式庫占比最高

下載 GitHub Releases 的 b115、b116 電視與手機四份 APK。逐一核對發行 SHA-256 與 ZIP 項目 CRC。下表以封裝後容量計算，1 MB 為 1,000,000 位元組。

| 檔案組成 | b115 電視 | b116 電視 | b116 手機 |
| --- | --- | --- | --- |
| 原生函式庫 lib/ | 55.69 MB | 55.69 MB | 67.84 MB |
| DEX 程式碼 | 19.50 MB | 19.50 MB | 19.15 MB |
| Chaquopy 資源 | 17.64 MB | 11.28 MB | 12.14 MB |
| 電視橫幅 | 11.41 MB | 1.32 MB | 無 |
| assets/libmitv.so | 3.75 MB | 3.75 MB | 3.75 MB |
| 其他資源、封裝及簽章 | 9.84 MB | 8.55 MB | 7.52 MB |
| APK 總量 | 117.82 MB | 100.08 MB | 110.39 MB |

各欄獨立四捨五入。手機版從 117.18 MB 減少 6.78 MB。b115 與 b116 有分支差異，這是逐項檔案對照，無法把所有差額歸給同一個提交。

[b115 電視](https://github.com/fadeboy2000/SammyTVBOX/releases/tag/b10115-leanback) · [b116 電視](https://github.com/fadeboy2000/SammyTVBOX/releases/tag/b10116-leanback) · [b115 手機](https://github.com/fadeboy2000/SammyTVBOX/releases/tag/b10115-mobile) · [b116 手機](https://github.com/fadeboy2000/SammyTVBOX/releases/tag/b10116-mobile)

### 已經有效的瘦身，保留現況

電視橫幅少 10.09 MB，Python 資源少 6.36 MB，舊查表資源少 1.21 MB，另有封裝差額。電視與手機各只保留對應的 lib/ 架構。相同檔案內容逐項比對，相同內容重複儲存的上限各約 0.17 MB。

[AbiApkPackaging.groovy 13–30](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/buildSrc/src/main/groovy/com/fongmi/gradle/AbiApkPackaging.groovy#L13-L30) · [FinalizeApksTask.groovy 82–119](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/buildSrc/src/main/groovy/com/fongmi/gradle/FinalizeApksTask.groovy#L82-L119) · [build.gradle 68–96](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/build.gradle#L68-L96)

### 不宜依大小直接刪除

電視版最大的 libmpv.so 和 libavcodec.so 各為 14.29、13.29 MB。未證明兩者可互換。原生函式庫、站點引擎或反射入口若移除，須先證實無使用者路徑依賴。此審查不建議移除。

> 手機 APK 內的 libmitv.so 資產同為 ARM 32 位元。但程式會從資產讀入並複製到快取。僅靠架構欄位無法確定可以安全移除，下一頁只測試完整保留內容的壓縮方式。

[MainActivity.java 19–32](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/forcetech/src/main/java/com/gsoft/mitv/MainActivity.java#L19-L32) · [Asset.java 9–15](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/catvod/src/main/java/com/github/catvod/utils/Asset.java#L9-L15) · [Force.java 49–71](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/app/src/main/java/com/fongmi/android/tv/player/extractor/Force.java#L49-L71)

## 先做無損壓縮實驗，驗收後再發版

首選保留所有 31 個 DEX 的內容與 ZIP 壓縮格式，只改善壓縮效率。候選資料經解壓逐位元組核對。未產出可安裝的修改版 APK，也未變更正式簽章與發布設定。

| 以 b116 資料實測 | 電視可減 | 手機可減 | 建議 |
| --- | --- | --- | --- |
| DEX 重新 DEFLATE | 2.48 MB | 2.45 MB | 第一批，保留路徑及方法。 |
| libmitv.so 資產單獨壓縮 | 1.94 MB | 1.94 MB | 第二批，先驗收串流複製及啟動。 |
| 兩項資料量合計 | 4.42 MB | 4.39 MB | 未含重排、對齊及簽章差異。 |

以 libdeflate 等級 12 處理已壓縮的 DEX。兩平台各 31 個檔都變小。另將原本未壓縮的 3,745,900 位元組資產壓至 1,804,861。APK 檔案縮小不代表播放器執行時會少用等量記憶體。

不建議為追求傳輸大小而全面壓縮 lib/。四份實檔已按 CPU 架構分包，變更原生庫的儲存方式涉及安裝解壓與載入方式。此項不計入可採用的節省量。

### 實施順序

**只做測試包**　在封裝完成後、對齊及簽章之前處理 DEX。逐項驗證名稱、解壓內容與壓縮方法。原生 lib/ 項目維持原樣。重新對齊與簽章，沿用既有驗證，候選包只上傳測試區。

**可獨立回退**　把資產壓縮放在另一個開關，僅處理 assets/libmitv.so。若快取建立或播放啟動失敗，只撤回這個開關。切勿直接修改已簽章 APK。

[android-build.yml 61–83](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/.github/workflows/android-build.yml#L61-L83) · [FinalizeApksTask.groovy 116–130](https://github.com/fadeboy2000/SammyTVBOX/blob/bc823f06236dbdbea2d4247620d0a16a264a12a6/buildSrc/src/main/groovy/com/fongmi/gradle/FinalizeApksTask.groovy#L116-L130)

### 小米盒子 5 Max 放行條件

在同一台盒子對照原版與測試版。先做乾淨安裝、保留資料覆蓋更新及冷啟動，再跑直播、點播、切台、搜尋、字幕、投屏、外掛、待機喚醒和安裝器回退。手機版分別驗證。

固定片源、解析度及網路，冷啟動 20 次、切台與切倉各 50 次，再跨午夜連播 8 小時。比較 Java／原生堆、PSS、執行緒峰值及回落、首幀和遙控延遲 P95。保留退出原因及時間戳，不記私人播放網址。

> 放行前提　若出現新崩潰、無回應、無法播放、資料遺失或反覆的效能退步，停發並回到上一個可用版本。沒有通過上述測試前，僅保留測試結果，正式 APK 維持不變。
