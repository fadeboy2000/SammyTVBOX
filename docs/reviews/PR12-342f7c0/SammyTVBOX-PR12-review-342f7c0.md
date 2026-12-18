# PR #12 合併後複審與修改建議

b103 擋下了 1 KB 錯誤檔，也減少重複刷新。仍應優先修正切倉後站點與倉口不一致，以及搜尋工作卡住時，連下一輪都無法開始的問題。

以小米盒子 5 Max 電視版為主，檢查兩平台共用的更新與搜尋流程。從 PR #11 合併點 524155f 至 fongmi 的 342f7c0，共 7 個檔案，新增 219 行、刪除 26 行。b103 發行提交 bd6f7f4 與這次合併的 Git 檔案樹一致。

[PR #12](https://github.com/fadeboy2000/SammyTVBOX/pull/12) · [7 個檔案差異](https://github.com/fadeboy2000/SammyTVBOX/compare/524155f03c9bf059e5ce8f1413472199823c3e35...342f7c0a34e2fea5f32afcee83b0302c89238a74) · [342f7c0](https://github.com/fadeboy2000/SammyTVBOX/commit/342f7c0a34e2fea5f32afcee83b0302c89238a74) · [建置 #103](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/50318214879) · [追蹤單 #13](https://github.com/fadeboy2000/SammyTVBOX/issues/13)

### 三個回報的複審結果

| 使用情境 | 已確認的改善 | 仍需處理 | 頁 |
| --- | --- | --- | --- |
| 冷啟動 | 相同倉口與內容不再重建站點或發出第二次點播刷新。 | 有排定切倉時，B 的快取可能被誤當成畫面上的資料。空站點陣列也會覆蓋好站。 | 2 |
| 大量搜尋 | 過期站點取得工作執行緒時會被略過。 | 六個工作拒絕退出時，超過 60 秒仍未結算。黑畫面原因待實機確認。 | 3 |
| 更新下載 | 1 KB 測試檔遭拒，改走下一站。全部失敗時無新檔。 | 換線後仍可能顯示 1 KB。超過發行大小的內容仍會寫到結尾。 | 4 |

### Issue #13 如何調整

保留原有四項 P1。搜尋改列部分改善，其餘三項仍能重現。另將切倉後站點不一致列為第五項 P1，將下載換線進度及寫入上限合列一項 P2。第 5 頁整理原有問題，第 6 頁列出效能比較與上機驗收。

### 建議的修正順序

**第一批**　先修切倉與空站點，兩者都需要驗證候選資料後才替換現況。再處理搜尋整輪期限和外掛初始化，讓切倉、重搜都不必等待上一個工作退出。

**第二批**　修正節目表的日期取捨和更新檔案保護。以失敗情境做回歸，再用同一台盒子量測可操作時間。現有測試沒有理由要求整批撤回 PR #12。

> 證據範圍　專案 5 項測試通過。18 組隔離診斷重跑一致，包含缺陷重現。另查核 GitHub Actions 模擬器產物與備份紀錄。沒有在小米盒子 5 Max 實機安裝、連播或測量記憶體。

[電視版 b103](https://github.com/fadeboy2000/SammyTVBOX/releases/tag/b10103-leanback) · [手機版 b103](https://github.com/fadeboy2000/SammyTVBOX/releases/tag/b10103-mobile) · [發行程式碼](https://github.com/fadeboy2000/SammyTVBOX/commit/bd6f7f4b0e085d05ed53dfd9fd9d46a6f0f343ec) · [前版 PR #11](https://github.com/fadeboy2000/SammyTVBOX/pull/11)

## 顯示已切到 B，站點卻仍來自 A

這需要三個條件同時成立。冷啟動先載入 A，背景檢測已排定切換到 B，而且 B 以前用過，這次收到的內容又與 B 自己的快取相同。

### 程式如何走到這個結果

首頁用 `loadFromCache()` 建好 A 的站點，再呼叫 `quietNext()`、`init()`。後者先把當前配置改為排定的 B。這時 `loadQuiet()` 比較的是 B 和 B，雖然記憶體裡仍是 A，仍可能判定內容相同，略過站點重建及點播刷新。

[HomeActivity.java 1034–1064](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/leanback/java/com/fongmi/android/tv/ui/activity/HomeActivity.java#L1034-L1064) · [SourceManager.java 319–339](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/api/source/SourceManager.java#L319-L339) · [Config.java 131–134](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/bean/Config.java#L131-L134) · [VodConfig.java 95–111](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/api/config/VodConfig.java#L95-L111)

同一輪成功後仍會呼叫 `onLoaded(B)`，外層也可將 B 記為本次啟用。若站點和規則來自不同倉口，首頁和之後的查詢可能使用不同資料。

[VodConfig.java 141–190](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/api/config/VodConfig.java#L141-L190) · [VodConfig.java 266–290](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/api/config/VodConfig.java#L266-L290) · [BaseConfig.java 87–116](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/api/config/BaseConfig.java#L87-L116) · [Config.java 363–368](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/bean/Config.java#L363-L368)

### QuietStartup 隔離案例

| 初始 A，這次目標 | 回報載入 | 站點 | 點播刷新 | 判讀 |
| --- | --- | --- | --- | --- |
| A 內容未變 | A | A | 0 次 | 正常，仍讀取網路 1 次 |
| B 與自己快取相同 | B | A | 0 次 | 切換被誤判為相同 |
| B 內容已變成 B2 | B | B2 | 1 次 | 對照組正常 |
| A 回傳空站點陣列 | A | 空 | 1 次 | 好站已被覆蓋 |

### 修正與驗收

**先比身分**　快取載入時保存實際套用的倉口 ID、URL 與內容版本。目標與這份資料一致才可略過重建。把是否靜默與結果綁在該次工作。

**再提交**　新站點先解析到獨立物件。驗證可用且工作仍有效才一併切換、記錄及通知。A → B 恰刷新一次，失敗保留 A。單獨處理純直播與使用者隱藏全站的情況。

**減少停頓**　畫面已有可用內容時保留清單與焦點，等新內容就緒才替換。來源提供 ETag 或最後修改時間時可做條件請求，收到 304 沿用快取。手動刷新保留完整重載。

[HomeActivity.java 1960–1986](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/leanback/java/com/fongmi/android/tv/ui/activity/HomeActivity.java#L1960-L1986) · [VodConfig.java 411–422](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/api/config/VodConfig.java#L411-L422) · [VodConfig.java 470–481](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/api/config/VodConfig.java#L470-L481) · [HomeActivity.java 2626–2640](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/leanback/java/com/fongmi/android/tv/ui/activity/HomeActivity.java#L2626-L2640)

## 搜尋超過 60 秒仍可能拖住下一輪

b103 的期限會在工作取得執行緒時檢查。當六個執行緒全被占用，排隊中的工作沒有機會執行這段檢查。換關鍵字也會共用這六個位置。

### 保留正式 30 秒設定，直接觀察 65 秒

| 時間 | SearchQueue 用兩個搜尋實例共用同一個執行緒池 | 觀察 |
| --- | --- | --- |
| 第 0 秒 | A 送出七站，前六站用閘鎖模擬外掛忽略中斷。 | 六站執行，一站排隊。 |
| 約 30 秒 | 每站計時器觸發，六站收到中斷，但仍保持執行。 | 第七站尚無自己的計時器。 |
| 第 31 秒 | B 只送一個能立即回傳的工作。 | 同一個池沒有空位。 |
| 第 65 秒 | 讀取兩輪完成次數，這時閘鎖尚未放行。 | 兩輪都是 0，B 啟動 0 站。 |
| 放行後 | A 的第七站和 B 都已過期，直接略過。 | 各結束 1 次，B 仍無結果。 |

[Constant.java 15](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/Constant.java#L15) · [ViewModelSearchRunner.java 41–77](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/model/ViewModelSearchRunner.java#L41-L77) · [ViewModelSearchRunner.java 101–147](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/model/ViewModelSearchRunner.java#L101-L147)

另用 200 ms 縮時重跑。b102 放行後會執行第七站，b103 已略過。電視結果頁未傳入完成回呼，故本測試證明的是排隊與完成時機。只憑此結果，無法判定黑畫面、程序退出或記憶體不足的原因。

[SiteViewModel.java 102–108](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/model/SiteViewModel.java#L102-L108) · [CollectActivity.java 128–135](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/leanback/java/com/fongmi/android/tv/ui/activity/CollectActivity.java#L128-L135) · [CollectActivity.java 165–190](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/leanback/java/com/fongmi/android/tv/ui/activity/CollectActivity.java#L165-L190)

### 建議分開處理等待與資源釋放

**整輪期限**　送出時由獨立排程器建立整輪計時。30 秒取消尚未啟動的工作，60 秒內結算一次並保留已有結果。UI 套用前再核對輪次，結束後忽略晚到回應。

**回收容量**　取消要傳到網路請求。不可中斷的外掛應隔離或暫停派工，容量不足要及時提示。勿靠無上限增加執行緒。驗收時還要確認下一輪能取得健康站結果。

**結果顯示**　結果頁每收到一站就新增資料並通知整個分頁更新。先量測百站同時回傳時的主執行緒耗時。若有尖峰，首批即時顯示，後續按畫格合併更新並保留當前焦點。

> 若再跳回搜尋頁，請記錄按鍵時刻、程序識別碼、Activity 重建、退出原因和記憶體。區分正常返回、崩潰、系統回收或外掛自行結束，才能判斷應修哪一層。

## 錯誤檔已擋下，換線仍可能顯示 1 KB

b103 會先寫獨立暫存檔，檢查最低大小、已知的發行大小、套件解析與名稱後才更名。手動選來源時也會暫停自動檢查。這些防護應保留。

[AutoUpdate.java 119–134](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/update/AutoUpdate.java#L119-L134) · [UpdateCenter.java 129–157](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/update/UpdateCenter.java#L129-L157) · [UpdateService.java 141–166](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/update/UpdateService.java#L141-L166) · [UpdateService.java 193–247](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/update/UpdateService.java#L193-L247)

### DownloadCheck 使用預期大小 2 MiB 的測試資料

| 來源順序 | 實際結果 | 畫面讀取的狀態 |
| --- | --- | --- |
| 1 KB → 正常，無長度 | 第二份檔案 2,097,152 位元組，通過模擬檢查。 | 完成，仍為 1 KB / 1 KB |
| 1 KB → 正常，有長度 | 第二份通過，第一份已丟棄。 | 完成，2 MiB / 2 MiB |
| 1 KB → 1 KB | 無新成品，暫存檔已清。 | 失敗，可重試 |
| 無長度，送入 3 MiB | 完整寫入 3 MiB 後才拒絕。 | 失敗，已超過預期大小 |

第一次下載先把總量改成 1,024。換線沒有重設，第二次長度為 −1 時沿用舊值。完成時又把已下載量改成這個總量。這解釋了數字為何會錯，未觀察到 1 KB 檔本身通過驗證。

[UpdateService.java 249–291](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/update/UpdateService.java#L249-L291) · [UpdateState.java 175–203](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/update/UpdateState.java#L175-L203) · [UpdateProgressDialog.java 105–128](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/leanback/java/com/fongmi/android/tv/ui/dialog/UpdateProgressDialog.java#L105-L128)

### 修正優先順序

**數字與上限**　每次換線重設來源、速度、已讀量和長度，優先用發行大小，完成取實檔大小。在寫入前攔截超量，未知大小也設上限、剩餘空間保留量和整體時限。

**安裝保護**　最終檔名仍共用。兩個不同 File 物件指向相同路徑，延遲丟棄舊檔的模擬會刪掉新檔。按版本與工作編號分檔，保留安裝器使用中的 URI，清檔前核對擁有者。

[UpdateState.java 209–221](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/update/UpdateState.java#L209-L221) · [UpdateCenter.java 92–114](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/update/UpdateCenter.java#L92-L114) · [UpdateService.java 460–486](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/update/UpdateService.java#L460-L486)

**弱網驗收**　測試節點連續慢速回應、錯誤長度與空間不足。應於界限內停止或換線，離開時清除該次暫存檔，原有可用版本維持可讀。

**版本核對**　驗證時一併核對目標版號。保留可讀簽章不同時阻擋，以及無法讀取時交給 Android 安裝器的相容策略。大小及套件名稱無法確認來源真實性。套件解析以測試替身模擬，仍須實機安裝驗證。

[UpdateService.java 498–514](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/update/UpdateService.java#L498-L514) · [OkHttp.java 175–181](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/catvod/src/main/java/com/github/catvod/net/OkHttp.java#L175-L181) · [OkHttp.java 235–238](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/catvod/src/main/java/com/github/catvod/net/OkHttp.java#L235-L238)

## Issue #13 原有問題逐項核對

PR #12 改動了搜尋、配置和更新流程。原單四項 P1 都還有可重現的情境。原單的編號與證據保留，方便下一版用相同輸入回測。

| 原單項目 | b103 觀察 | 修正後應符合 |
| --- | --- | --- |
| P1 ① 空倉 | 第一個備援回傳空陣列仍報成功，未試下一倉。案例中該倉的停用鍵從 2 降為 0。 | 驗證原始站點再套用，空倉跳下一個，全敗保留上次可用資料與偏好。 |
| P1 ② 外掛 | 舊倉初始化未結束，同鍵新站等待鎖。回收掃描後才完成的舊物件，釋放次數為 0。 | 切倉同時切換鎖與站點。新倉能先載入，晚到的舊物件在用完後恰好釋放一次。 |
| P1 ③ 節目表 | 先載入 1/31 至 2/8 的九天，再補 1/30，保留下來的最早日期變成 2/1，當天消失。 | 整批與單日共用八天上限。優先保留頻道時區的今天，再安排回看與預告。 |
| P1 ④ 搜尋 | 逾期工作已會略過，兩輪仍可同時受阻。 | 依第 3 頁驗收完成時限與下輪可用性。 |

[VodConfig.java 193–221](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/api/config/VodConfig.java#L193-L221) · [SiteVisibility.java 210–219](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/utils/SiteVisibility.java#L210-L219) · [SpiderMap.java 23–49](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/api/loader/SpiderMap.java#L23-L49) · [BaseLoader.java 59–75](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/api/loader/BaseLoader.java#L59-L75) · [Channel.java 250–277](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/bean/Channel.java#L250-L277)

### 其餘五項 P2

節目表有兩項。昨天延遲 6.2 秒，今天已有快取仍會遇到外層 5 秒逾時，應先回今天。空 XML 與截斷內容可通過檔頭檢查，應完成解析並確認有效資料後再替換舊檔。

[LiveApi.java 42–51](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/api/LiveApi.java#L42-L51) · [LiveViewModel.java 92–93](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/model/LiveViewModel.java#L92-L93) · [Constant.java 11](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/Constant.java#L11) · [EpgParser.java 77–95](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/api/parser/EpgParser.java#L77-L95) · [EpgParser.java 121–143](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/api/parser/EpgParser.java#L121-L143)

已交付安裝的快取檔仍可能被背景查新版刪除，見第 4 頁。自測 A 的延遲停止能把 B 記成停止並取消排程，寫入前要核對輪次。

[UpdateCenter.java 92–114](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/update/UpdateCenter.java#L92-L114) · [SelfTest.java 76–99](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/api/source/SelfTest.java#L76-L99) · [SelfTest.java 346–350](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/app/src/main/java/com/fongmi/android/tv/api/source/SelfTest.java#L346-L350)

> NAS 同步 #7 四個檔案均通過大小與 MD5。上次 #6 有兩個檔案只核對大小。腳本在無法取得摘要時仍可能清理舊備份，應保留最後完整驗證版直到補驗完成。

[同步 #7](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/50322810950/job/155229801985) · [同步 #6](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/50210396562/job/154853569700) · [nas_sync.sh 97–142](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/scripts/nas_sync.sh#L97-L142)

## 首頁保持可用，實機仍要量按鍵反應

兩版電視模擬器切換九種風格，從設定返回首頁和稍後再次取樣，各 9 次都有清單。這代表取樣時已顯示內容，期間是否短暫黑屏仍無法由快照判斷。

[b102　風格切換後的首頁](https://github.com/fadeboy2000/SammyTVBOX/blob/498425784650f557d02539d39b761359b7c336ea/leanback/05-style1-home.png)

[b103　相同測試的首頁](https://github.com/fadeboy2000/SammyTVBOX/blob/828dcb2390db0b29036227c2689dc10e46b5b658/leanback/05-style1-home.png)

| GitHub Actions 電視版 | b102 | b103 | 解讀 |
| --- | --- | --- | --- |
| 啟動 TotalTime | 1,834 ms | 1,617 ms | 這次少 217 ms，兩版各 1 筆。 |
| 前 30 秒畫格 P90 | 101 ms | 81 ms | 各 43 幀，樣本有限。 |
| 卡頓畫格 | 42 / 43 | 38 / 43 | 仍偏多，需定位主執行緒耗時。 |
| 首頁清單，早／晚 | 9/9、9/9 | 9/9、9/9 | 沒有退回 b101 的持續轉圈現象。 |

API 31、x86_64 模擬器關閉自動倉口，畫面測試用固定來源。這組時間不等於遙控器可操作或首幀時間，也不足以推估盒子的改善比例。

[b102 啟動紀錄](https://github.com/fadeboy2000/SammyTVBOX/blob/498425784650f557d02539d39b761359b7c336ea/leanback/startup.txt) · [b103 啟動紀錄](https://github.com/fadeboy2000/SammyTVBOX/blob/828dcb2390db0b29036227c2689dc10e46b5b658/leanback/startup.txt) · [ci_screenshots.sh 56–82](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/scripts/ci_screenshots.sh#L56-L82) · [ci_screenshots.sh 291–320](https://github.com/fadeboy2000/SammyTVBOX/blob/342f7c0a34e2fea5f32afcee83b0302c89238a74/scripts/ci_screenshots.sh#L291-L320)

### 小米盒子 5 Max 上機驗收

**速度**　固定片源、網路和解析度。各版冷啟動 20 次，切倉和切台各 50 次。量按鍵到焦點、首頁可操作及首幀的中位數與 P95，分開記錄冷、熱快取。

**穩定**　連播 8 小時跨午夜與每日更新，期間斷網、切倉及搜尋後進詳情。記錄程序記憶體、執行緒數、卡頓和退出原因。確認停止後資源回穩，最後可用倉仍可使用。

**發版**　用錯誤頁、無長度回應、取消重試和系統安裝視窗停留測試更新。驗收版先與公開自動更新清單分開，通過後再發行較高版號。

> 重跑方法見測試包 README.md。執行 `python3 recheck.py` 比對 18 組觀察值，另有 65 秒完整期限測試。修正後請對新實作套用相同情境，依預期行為驗收。
