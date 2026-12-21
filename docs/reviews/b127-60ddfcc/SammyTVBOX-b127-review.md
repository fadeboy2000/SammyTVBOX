# b127 穩定性複審與修改建議

優先修正背景檢測誤記完成、切倉誤刪及問題紀錄堆積。舊版六類回歸已有改善，建議沿用修正，另將重現案例加入持續整合。

電視與手機版發行標籤 b10127-leanback、b10127-mobile 都指向 60ddfcc。審查時 fongmi 為 f1547e7，兩者檔案樹相同。相較 #21 的 bc823f0，共變更 34 個檔案，新增 1,486 行、刪除 47 行。以電視版及共用邏輯為主。

[發行程式 60ddfcc](https://github.com/fadeboy2000/SammyTVBOX/tree/60ddfcc84cc42d7172d0683ae970b55366c2e630) · [主分支 f1547e7](https://github.com/fadeboy2000/SammyTVBOX/commit/f1547e765c10dce46cbe3c276d713b2ce123467a) · [#22](https://github.com/fadeboy2000/SammyTVBOX/pull/22) · [#23](https://github.com/fadeboy2000/SammyTVBOX/pull/23) · [#24](https://github.com/fadeboy2000/SammyTVBOX/pull/24)

### 六類回歸已通過本次輸入

| 測項與檔名 | 故障條件及 b127 觀察值 |
| --- | --- |
| 搜尋 SearchCheck | 模擬畫面不保存結果。收到 120 筆，完成後殘留結果及工作均為 0。單站進度依序 0/1、1/1、完成，定時工作已取消。 |
| 收藏與歷史 DbCheck | 延後舊查詢並注入資料庫例外。兩頁都保留新版，兩次錯誤均有處理，沒有未捕捉例外。 |
| 節目表 GuideCheck | 重讀 30 次，今天全數命中。阻擋鄰日回應後，執行中 2、排隊 0，無關工作能完成。上次為 5、55，無關工作等候。 |
| 封面 InputCheck | 插入 2,002 個失敗網址，保留 2,000 筆，只有最舊 2 筆可再試。 |
| 投屏 InputCheck | 宣告 8 位元組只送 4，拒絕交付。完整的 4 位元組可讀，非法長度或超過 4 MiB 也會拒絕。 |
| 下載 WriteCheck | 已知 2 MiB 正常通過。大小未知且回應宣告 301 MiB，寫入 0；未宣告時到 300 MiB 停止。只測寫入。 |

[ViewModelSearchRunner.java 146–171](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/model/ViewModelSearchRunner.java#L146-L171) · [KeepActivity.java 77–100](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/leanback/java/com/fongmi/android/tv/ui/activity/KeepActivity.java#L77-L100) · [HistoryActivity.java 75–98](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/leanback/java/com/fongmi/android/tv/ui/activity/HistoryActivity.java#L75-L98) · [LiveApi.java 42–70](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/api/LiveApi.java#L42-L70)

[ImgUtil.java 60–69](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/utils/ImgUtil.java#L60-L69) · [SocketHttpStreamServer.java 170–190](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/dlna/SocketHttpStreamServer.java#L170-L190) · [UpdateService.java 307–330](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/update/UpdateService.java#L307-L330)

> 方法與限制　以 JDK 21、128 MiB 堆上限執行 15 個 Java 程式。擷取原始方法並用替身控制時間、資料庫、網路和站點。沒有實裝小米盒子 5 Max，不能據此推算閃退率、播放流暢度或原生記憶體。

## 不要讓逾時與切倉改錯狀態

背景檢測已有 12 分鐘整輪上限和兩條清理執行緒。剩下的問題分別發生在「這輪算不算完成」及「拿哪一代的站點去移除」。

### P1　等待回收逾時，零站檢測仍寫入完成時間

Probe 直接執行單站檢測流程，固定亮屏、倉口相同、執行緒數 50。把待釋放量維持在 9，超過預算 8，工作就會等待。原始 45 秒等待到期只取消工作，complete 仍為真。寫入時間後，同倉下一次排程可能受 24 小時間隔限制。

| 控制條件 | 實際評估站數 | 寫入完成時間 |
| --- | --- | --- |
| b127，待回收 0 | 1 | 是 |
| b127，待回收 9 | 0 | 是，與預期不符 |
| ProbeFix，分別設 0 與 9 | 1 ／ 0 | 是 ／ 否，測試等待縮至 300 毫秒 |

**修正**　分開記錄嘗試與完成。回傳已測、略過、逾時、取消等結果。逾時或待機中止時保存進度，亮屏且壓力解除後延遲補測。對固定失敗站限制次數，避免整批重跑。

[SiteStatus.java 52–58](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/api/source/SiteStatus.java#L52-L58) · [SiteStatus.java 326–395](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/api/source/SiteStatus.java#L326-L395) · [BaseLoader.java 286–326](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/api/loader/BaseLoader.java#L286-L326)

### P1　切倉剛好發生在驗證與移除之間

SwitchRace 在 A 倉通過世代檢查後暫停舊工作。主線切至 B 倉並建立同鍵 K，再讓舊工作繼續。第二個 remove 重新讀取目前世代，傳回 B 的物件，K 已消失。若在進入檢查前切倉，原程式可正確拒絕。

**修正**　SwitchFix 在原世代的鎖內移除，B 的 K 仍在。正式版建議把世代、鍵及預期實例綁定，鎖內再次比對，退役世代交原清理流程處理。驗收時應再覆蓋同代重建及只銷毀一次。

[SiteStatus.java 107–122](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/api/source/SiteStatus.java#L107-L122) · [BaseLoader.java 236–253](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/api/loader/BaseLoader.java#L236-L253) · [SpiderMap.java 142–164](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/api/loader/SpiderMap.java#L142-L164)

> 證據界線　測試刻意安排交錯，證明存在可達順序。未量到自然發生機率，也未執行外掛銷毀。零站寫入是本機檢測問題，與雲端每日發布排程分開追蹤。

## 限制上傳等待期間的記憶體占用

先限制入列量，再把上傳與本機記錄拆開。檔案數及每日次數限制在工作被取出後才生效，無法限制正在排隊的字串。

### P1　阻擋共用工作執行緒，觀察物件是否仍被引用

ProblemUpload 透過 ProblemLog.post 排程，與 reportText 共用單一執行緒。LogQueue 先阻擋該執行緒，再送 240 個不同的 64 Ki 字元 ASCII 字串。以弱參照檢查原字串，沒有連線到紀錄倉庫。

| 方案 | 阻擋中原字串存活 | 解除後處理／超量 |
| --- | --- | --- |
| 原版無界佇列 | 240，約 15 MiB 文字量 | 240 ／ 0，原字串歸零 |
| LogBound，16 格、截至 4 Ki 字元 | 0，另存 16 份短文 | 16 ／ 224，超量只計數 |

這是刻意施壓，沒有證明實際頻率或 OOM。對照版犧牲 224 份明細，不能直接套用。建議以總位元組和項數雙上限、依事件合併、保留首例與嚴重事件專用容量。上傳另設單一排程並限制重試，不讓主執行緒等待。

[ProblemLog.java 54–80](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/utils/problem/ProblemLog.java#L54-L80) · [ProblemLog.java 111–117](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/utils/problem/ProblemLog.java#L111-L117) · [ProblemLog.java 203–209](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/utils/problem/ProblemLog.java#L203-L209) · [ProblemUpload.java 75–88](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/utils/problem/ProblemUpload.java#L75-L88)

### 上傳前後的資料完整性

| 優先與測試 | 現況及對照 | 建議驗收 |
| --- | --- | --- |
| P1　遮罩 | 4 類合成標記殘留 2 類，先處理授權值後為 0。 | 以允許清單產生欄位，先清理再截短。增加混合大小寫、換行及巢狀資料回歸。 |
| P2　檔名 | 同秒同碼，兩簽名不同，間隔 500 ms。目錄只有 1 檔，加唯一識別後為 2。 | 穩定事件 ID、原子寫入並檢查結果，重送時沿用 ID。 |
| P2　回執 | 模擬 201、422、503 後留檔 0、0、1。取消 422 一律成功後為 0、1、1。 | 只有確認遠端同內容才刪。隔離永久失敗，避免第一檔阻塞後續。 |

[ProblemLog.java 165–178](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/utils/problem/ProblemLog.java#L165-L178) · [ProblemLog.java 374–390](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/utils/problem/ProblemLog.java#L374-L390) · [ProblemLog.java 482–486](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/utils/problem/ProblemLog.java#L482-L486) · [ProblemUpload.java 102–139](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/utils/problem/ProblemUpload.java#L102-L139)

> LogFiles 與 LogFix 用暫存目錄、假回應、合成文字測試。未讀取私人紀錄，沒有證據顯示真實個資已外傳。

## 待機退出判斷與 APK 瘦身

前景強制停止已略過通報。待機判斷比略過條件更早執行，需要把兩路判斷統一。APK 先保留播放器與原生程式庫，另做無損封裝試驗。

### P2　ExitCheck／ExitFix，最後心跳距今 20 秒

代入系統原因 reason10、reason11，前景均略過，待機各呼叫一次通報並準備提示。將原因過濾前移後，兩條路徑都為 0，待機 native 仍通報。測的是呼叫點，未驗證後端是否收件。

前景播放中，memory、signal(9)、native 都對站點記失敗兩次。原版已能區分訊號與確認低記憶體，但扣分仍相同。對照版僅讓 native 記兩次以測分支可分離。正式版建議先保留退出原因，具重複且可歸因的站點證據才扣分，不能只靠 native。

[MemoryWatch.java 270–310](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/utils/MemoryWatch.java#L270-L310) · [MemoryWatch.java 400–428](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/app/src/main/java/com/fongmi/android/tv/utils/MemoryWatch.java#L400-L428)

### 官方發行檔逐項核對，單位為位元組

| 指標 | TV armv7 | 手機 arm64 |
| --- | --- | --- |
| APK 總量／相較 b116 | 100,077,613 ／ 持平 | 110,426,520 ／ +32,768 |
| lib 目錄 | 55,685,604 | 67,841,088 |
| DEX ／ Python 資產 | 19,523,427 ／ 11,276,943 | 19,170,616 ／ 12,139,370 |
| 完全相同內容可省上限 | 165,935 | 166,741 |
| 重壓 DEX 試算節省 | 2,483,726 | 2,446,906 |
| 另壓 assets/libmitv.so | 1,941,039 | 1,941,039 |

兩個 APK 均已核對發行 SHA-256 與 ZIP CRC。重壓後解回原位元組，合計理論少 4.42／4.39 MB。未生成可安裝檔，對齊、簽章、直接映射或以檔案描述符讀取的限制都可能抵銷收益。同內容不同路徑也可能各有用途。

**上線前**　分別建置兩種壓縮實驗，檢查簽章與對齊，先跑全新安裝及跨版升級、直播、點播、切倉、待機、復播，再比較冷啟動 P95 和播放 PSS。任一讀取失敗、功能退化或資源惡化就保留原封裝。

[電視版 b127](https://github.com/fadeboy2000/SammyTVBOX/releases/tag/b10127-leanback) · [手機版 b127](https://github.com/fadeboy2000/SammyTVBOX/releases/tag/b10127-mobile) · [歷次證據 #13](https://github.com/fadeboy2000/SammyTVBOX/issues/13)
