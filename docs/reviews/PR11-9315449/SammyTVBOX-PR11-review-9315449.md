# PR #11 合併前審查｜建議先補四項

建議先修正空倉切換、切倉時的外掛清理、混合節目表與搜尋逾時，再合併。首頁、選站、直播清單已有可驗證的改善，這些修改應保留。

審查範圍為 fongmi 的 b101（19765c1）至 PR #11 第二筆提交 9315449，共 2 筆提交、32 個檔案，新增 530 行、刪除 135 行。這份報告以小米盒子 5 Max 的日常使用為主，另檢查兩平台的更新流程。

[PR #11](https://github.com/fadeboy2000/SammyTVBOX/pull/11) · [完整差異](https://github.com/fadeboy2000/SammyTVBOX/compare/19765c1db5b8e52030ea3bd471e35f8143a30a8d...9315449f732edffaf55418806fe49dd99258dfbc) · [第一筆 6447778](https://github.com/fadeboy2000/SammyTVBOX/commit/6447778d684fa2889ae5bf2356cbb92028d1f57c) · [第二筆 9315449](https://github.com/fadeboy2000/SammyTVBOX/commit/9315449f732edffaf55418806fe49dd99258dfbc)

> 重要版本差異　PR 仍開啟，但第一筆提交已由建置 #102 發布為電視和手機 b102。第二筆只改 NAS 腳本。延後合併不會撤回 b102，建議修正後發行版號高於 10102 的版本。

### 合併前先修的問題

| 優先 | 觸發條件與後果 | 判定 | 頁 |
| --- | --- | --- | --- |
| P1 | 第一個備援倉合法但沒有站點，後面的好倉被跳過，停用偏好也可能被清空 | 原問題只修到多子倉及快取 | 3 |
| P1 | 切倉後舊站才初始化完成，清理漏掉它，新倉同鍵站仍等舊鎖 | 新版的並行時序可重現 | 4 |
| P1 | 整份 XML 和單日節目表混用，補昨天時可能淘汰今天 | 新增的 8 天限制可重現 | 5 |
| P1 | 六個工作都不響應中斷，後續站點排隊無期限，其他搜尋也可能受阻 | 新版排程可重現 | 6 |

### 主要程式位置

[VodConfig.java 143–163](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/config/VodConfig.java#L143-L163) · [SpiderMap.java 30–48](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/loader/SpiderMap.java#L30-L48) · [Channel.java 252–277](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/bean/Channel.java#L252-L277) · [ViewModelSearchRunner.java 94–113](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/model/ViewModelSearchRunner.java#L94-L113)

### 同時安排的修正

P2　安裝器取檔與背景更新競爭、自主測試的舊停止工作可能寫到新一輪、節目表未完整驗證就替換，以及備份驗證不足仍可清理舊版。詳見第 5、7、8 頁。

本次保留讀不到簽章時的相容策略。外掛信任、區網配對、正式金鑰與冷啟動重構另案處理。這些既有風險未列入上述四項的優先級。第 9 頁說明適用條件。

**證據**　核對 GitHub Actions 及 b102 的 18 份介面快照，執行 15 個 Java 隔離程式、1 個評分合併程式與專案 5 項 Python 測試。未在本機建置 APK、連接實機或 NAS，也未變更 PR。

## 首頁已恢復，選站不再錯過已完成的好站

同一套電視模擬器流程中，b102 的 9 輪風格切換，在額外操作前及後續取樣都看得到首頁清單。原先要靠返回鍵收起進度圈的情境，這次未重現。

[b101 第 1 輪　仍顯示進度圈](https://github.com/fadeboy2000/SammyTVBOX/blob/b5a2ce6d253af90cf40964890550c1f2d24f1c25/leanback/05-style1-home.png)

[b102 第 1 輪　已顯示首頁清單](https://github.com/fadeboy2000/SammyTVBOX/blob/498425784650f557d02539d39b761359b7c336ea/leanback/05-style1-home.png)

| 測項 | b101 | PR #11 的 App 程式 |
| --- | --- | --- |
| 從設定返回首頁，首次取樣仍只有進度圈 | 7 / 9 | 0 / 9 |
| 後續首頁取樣，只有進度圈 | 3 / 9 | 0 / 9 |
| 原站無分類、第一候選很慢、第二候選有四類 | 15,017 ms 回原站 | 1,565 ms 選中第二站 |
| 選站 350 ms 後取消 | 仍寫入自動選擇 | 保留手動選擇 |

同一程序重建時，HOME 事件後新增 evaluateBoot()。自動選站依完成順序取結果，達 3 個分類時，排名靠前的未完成站最多再等 1.5 秒。隔離測試第二站在 58 ms 完成。僅達 2 個分類時仍可能等到總期限，原站自己的讀取時間另計。

[HomeActivity.java 689–713](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/leanback/java/com/fongmi/android/tv/ui/activity/HomeActivity.java#L689-L713) · [HomePicker.java 58–69](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/source/HomePicker.java#L58-L69) · [HomePicker.java 93–141](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/source/HomePicker.java#L93-L141) · [ci_screenshots.sh 293–321](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/scripts/ci_screenshots.sh#L293-L321)

[b101 首次](https://github.com/fadeboy2000/SammyTVBOX/blob/b5a2ce6d253af90cf40964890550c1f2d24f1c25/leanback/poster-1.xml) · [b102 首次](https://github.com/fadeboy2000/SammyTVBOX/blob/498425784650f557d02539d39b761359b7c336ea/leanback/poster-1.xml) · [b102 後次](https://github.com/fadeboy2000/SammyTVBOX/blob/498425784650f557d02539d39b761359b7c336ea/leanback/style-home-1.xml) · [b101 啟動紀錄](https://github.com/fadeboy2000/SammyTVBOX/blob/b5a2ce6d253af90cf40964890550c1f2d24f1c25/leanback/startup.txt) · [b102 啟動紀錄](https://github.com/fadeboy2000/SammyTVBOX/blob/498425784650f557d02539d39b761359b7c336ea/leanback/startup.txt)

### 其餘已驗證的改善

直播 TXT 同組 5,000 個不同台名，舊版有 12,497,500 次 Channel.equals 比對，改用索引後測得 0 次。讀完第一台中斷會清空群組並保留中斷旗標，清除旗標後同物件重試可讀齊 5,000 台。直播欄寬已移除逐台量字，取播放網址也有獨立的兩條執行緒。

[LiveParser.java 88–119](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/parser/LiveParser.java#L88-L119) · [LiveParser.java 175–197](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/parser/LiveParser.java#L175-L197) · [LiveActivity.java 337–361](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/leanback/java/com/fongmi/android/tv/ui/activity/LiveActivity.java#L337-L361) · [LiveViewModel.java 97–100](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/model/LiveViewModel.java#L97-L100) · [Task.java 22–30](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/utils/Task.java#L22-L30)

> API 31 模擬器的 TotalTime 從 2,354 變為 1,834 ms，但 30 秒時 P90 幀時間由 81 變為 101 ms，b102 有 42 / 43 幀被標記卡頓。每版各一次，使用固定來源，無法推算小米盒子的整體加速或故障率。

## 備援倉沒有站點，仍可能被選用

多子倉全部回空時已能保住父倉。另一條路徑仍可能讓使用者遇到空首頁，甚至失去原本隱藏站點的設定。這也會影響每日更新遇到暫時空資料時的復原。

### 直接載入與備援都需要檢查可用性

loadDirect() 已加上非空檢查，但它只控制是否寫入 JSON 快取。普通配置的 sites 為空時，parseConfig() 仍可正常返回。load() 會呼叫 onLoaded()，failover() 也會直接更新第一個回傳空資料的倉口、送出已切換通知並結束。

[VodConfig.java 129–170](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/config/VodConfig.java#L129-L170) · [VodConfig.java 255–266](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/config/VodConfig.java#L255-L266) · [VodConfig.java 288–315](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/config/VodConfig.java#L288-L315) · [BaseConfig.java 103–107](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/config/BaseConfig.java#L103-L107)

| 隔離案例 | 觀察結果 | 判讀 |
| --- | --- | --- |
| 兩個子倉都空 | 丟出 Depot has no sites，沒有更新子倉或刪除父倉。 | 這個案例已修正。 |
| 首個子倉空、下一個有效 | 有效子倉成功被選用。 | 一般切換仍可用。 |
| 第一備援是空單倉，第二備援有站 | 回傳成功，已更新的倉為 empty，原始站點數 0，未寫入快取。 | 後面的有效倉沒有被嘗試。 |
| 空單倉原有 2 個停用鍵 | 同一模擬偏好範圍剩 0 個。 | 下次資料回來，原本停用的站可能重現。 |

### 資料改變發生在成功判斷之前

setSites() 先覆寫目前清單，再呼叫 SiteVisibility.prune()。停用鍵和空清單取交集後，空集合會被保存。子倉判斷發生得更晚。只在 failover() 返回前再檢查，仍然無法復原先前改動。

[VodConfig.java 317–326](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/config/VodConfig.java#L317-L326) · [VodConfig.java 361–372](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/config/VodConfig.java#L361-L372) · [VodConfig.java 420–431](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/config/VodConfig.java#L420-L431) · [SiteVisibility.java 57–89](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/utils/SiteVisibility.java#L57-L89) · [SiteVisibility.java 210–218](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/utils/SiteVisibility.java#L210-L218)

**最小修改**　在套用站點型配置前，先在區域變數解析有效站點。沒有有效原始站點就拒絕這個候選，繼續下一倉。純直播或使用者手動隱藏全部站點應依原用途處理。

**完整修正**　只在確認該輪仍有效後才替換目前配置、首頁站與快取，接著整理停用偏好。所有候選都失敗時，恢復上一份成功配置並保留選站及停用記錄。

> 驗收　讓目前倉逾時，備援 A 只有空陣列，B 可播放。應選 B，A 的停用偏好不變。再讓兩倉都失敗，確認原配置、快取和最後成功時間都保留。測試未接觸真實設定。

## 換掉快取後，舊站仍可能擋住新站

主執行緒不再直接清空正在建立 Spider 的 Map，這項改善值得保留。仍須處理兩個獨立問題，分別是新倉沿用舊鎖，以及背景清理漏接晚完成的站點。

### 可重現的事件順序

| 順序 | 舊倉與清理工作 | 新倉和使用者的影響 |
| --- | --- | --- |
| 1 | 站點 A 取得鍵 K 的鎖，進入耗時初始化，尚未放進 Map。 | 此時切倉，detach() 立即交換站點 Map。 |
| 2 | 背景工作只走訪一次舊 Map 的 values()，當時數量是 0，清理工作結束。 | 新倉要求同一個 K。鎖表沒有跟著交換，新的執行緒停在 BLOCKED。 |
| 3 | 解除測試閘鎖，A 被放進已退休的舊 Map，舊集合數量變為 1。 | 新倉此時才繼續。舊站 destroy() 呼叫次數仍是 0。 |

[SpiderMap.java 23–48](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/loader/SpiderMap.java#L23-L48) · [BaseLoader.java 59–76](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/loader/BaseLoader.java#L59-L76) · [JarLoader.java 126–142](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/loader/JarLoader.java#L126-L142) · [JsLoader.java 32–53](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/loader/JsLoader.java#L32-L53) · [PyLoader.java 31–49](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/loader/PyLoader.java#L31-L49)

SpiderLifecycle 直接使用 PR 的 SpiderMap，以可控制的假工廠取代外掛，再模擬 BaseLoader 的單次清理。新快取沒有取回舊物件，但新工作必須等同鍵鎖。JS 與 Python 依站點鍵判定，JAR 另包含檔案識別值。

> 可以確認的是同鍵等待與沒有呼叫 destroy()。是否長期保留記憶體或引發 ANR，還取決於外掛資源和呼叫執行緒。這項測試未載入任何第三方程式。

### 建議修改與驗收

**隔離新舊倉**　讓每輪載入擁有自己的站點表、鎖表及進行中任務。切倉以單次原子操作替換整組參照，將舊組標為停止接收工作。網路與外掛初始化都放在全域鎖外。

**釋放資源**　初始化完成時再次確認所屬倉口。已失效的結果不得交給新請求，最後使用者退出後確保只釋放一次。釋放與完成登記要共用同一套狀態判斷，避免掃描和後續寫入交錯。

**回歸測試**　刻意卡住舊倉 K，等背景清理跑完再開新倉 K。新倉應可先取得結果。放行舊倉後，舊物件恰好釋放一次。另測不同鍵、同倉重複請求、快速往返 50 次及使用中切倉。

## 限制為八天，卻把今天的節目刪掉

同一頻道可以同時用完整 XML 和按日期查詢的網址。兩個寫入入口對保留日期的規則不同，當未來節目較多時，更新反而會讓當天節目消失。

### 混合來源的重現步驟

| 步驟 | 執行結果 |
| --- | --- |
| 1　完整 XML 綁定 | 模擬 setDataList() 一次寫入 1 月 31 日至 2 月 8 日共九天。全部保存，今天 1 月 31 日可讀。 |
| 2　查詢當天節目 | getEpg() 先查今天，已有資料。昨天缺少資料，單日 API 正常回傳 1 月 30 日。 |
| 3　執行 setData() | 按日期排序保留最後八天，最早變成 2 月 1 日。昨天和今天都被刪除，回傳結果找不到今天。 |

[Live.java 293–301](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/bean/Live.java#L293-L301) · [Channel.java 366–372](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/bean/Channel.java#L366-L372) · [EpgParser.java 327–334](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/parser/EpgParser.java#L327-L334) · [Channel.java 249–277](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/bean/Channel.java#L249-L277) · [LiveApi.java 42–51](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/LiveApi.java#L42-L51)

只使用單日查詢時，連續模擬 30 天後的日期數已由 32 降到 8。建議保留上限，讓整批和單日都經同一個合併方法，以頻道所在時區的今天為中心，先留今天，再依回看與預告需求分配其餘七天。

**驗收**　同時提供今天與未來八天資料，再補昨天，當天節目必須仍在。加入跨午夜、時區切換、完整 XML 和單日查詢同時完成的測試，兩個入口都要滿足上限。

### P2　今天已有快取，仍可能等到外層逾時

單日已限制 2 MiB、8 秒，順序改為今天、昨天、明天，但仍在三次同步查詢後才回傳。測試先放入今天，模擬昨天延遲 6.2 秒，外層等到 5 秒逾時，今天仍在快取。實際 ViewModel 的失敗處理送出空節目物件。

[LiveApi.java 24–27](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/LiveApi.java#L24-L27) · [LiveApi.java 79–88](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/LiveApi.java#L79-L88) · [Constant.java 9–15](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/Constant.java#L9-L15) · [LiveViewModel.java 92–94](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/model/LiveViewModel.java#L92-L94) · [ViewModelTaskRunner.java 33–48](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/model/ViewModelTaskRunner.java#L33-L48)

**修改**　今天有快取就先送出，鄰近日另開可取消的低優先工作。今天沒資料時，只讓今天的請求占用畫面等待時間。

### P2　檔頭檢查無法保護完整快取

EpgPrefix 測得 HTML 被拒絕，但空的 <tv></tv> 及截斷的 <tv><programme> 仍通過，候選檔在解析前就會覆蓋舊檔。應完成解壓、解析及頻道涵蓋檢查後再替換，失敗時繼續使用舊快取。

[EpgParser.java 77–95](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/parser/EpgParser.java#L77-L95) · [EpgParser.java 121–135](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/parser/EpgParser.java#L121-L135) · [EpgParser.java 244–252](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/parser/EpgParser.java#L244-L252)

## 單站有逾時，整輪搜尋仍可能等不到結束

將 30 秒改成從每站實際開始才計算，解決了排隊期間就逾時的問題。但所有畫面共用六條工作執行緒，排在後面的站沒有最晚開始時間。

### 可重現的等待

SearchQueue 使用 PR 的 ViewModelSearchRunner 與專案相同版本的 Guava。為縮短測試，把每站的 30 秒改成 200 毫秒。提交 7 個工作，前 6 個模擬收到中斷後仍等待的外部呼叫。這只模擬不理會中斷的行為，未連線到實際站點。

| 觀察時刻 | 已開始站數 | 收到中斷 | 整輪完成回呼 |
| --- | --- | --- | --- |
| 經過 750 毫秒 | 6 / 7 | 6 次 | 0 次 |
| 主動放行前六個工作後 | 7 / 7 | 6 次 | 1 次 |

[ViewModelSearchRunner.java 41–66](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/model/ViewModelSearchRunner.java#L41-L66) · [ViewModelSearchRunner.java 90–132](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/model/ViewModelSearchRunner.java#L90-L132) · [Constant.java 15](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/Constant.java#L15)

逾時會結束對應的結果並呼叫 cancel(true)，但無法保證工作立刻釋出執行緒。第七站沒有開始，計時器也沒有建立。若只是每站很慢且都能及時退出，60 站、每站 30 秒、並行 6 站，整輪仍可能接近 5 分鐘。這是排程估算。

> 點播的自動換源另有 20 秒保護。這能讓該流程自行結算，但不保證釋放底層搜尋池。電視搜尋結果頁採逐站顯示，可先看到已完成結果。此處風險是後續站點長時間沒有結果，未證實主執行緒無回應。

[VodFallbackPolicy.java 109–119](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/playback/vod/VodFallbackPolicy.java#L109-L119) · [VodFallbackPolicy.java 153–177](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/playback/vod/VodFallbackPolicy.java#L153-L177) · [CollectActivity.java 128–135](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/leanback/java/com/fongmi/android/tv/ui/activity/CollectActivity.java#L128-L135) · [CollectActivity.java 185–190](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/leanback/java/com/fongmi/android/tv/ui/activity/CollectActivity.java#L185-L190)

### 建議保留逐站顯示，補全整輪控制

**排程**　保留每站執行期限，再為每輪設定總期限。先選常用且健康的站，有工作空位才補下一站。期限到時讓未開始者結算為略過，只完成一次，保留已取得的結果。

**取消**　把取消一路傳到網路請求。記錄長時間不退出的工作，暫停對該站重複派工。不可用無限制增加執行緒來處理卡住的來源。

**畫面**　逐筆 App.post 可避免 postValue 合併。真正執行 setValue 前再驗證搜尋輪次，避免舊關鍵字的回呼排到新畫面。結果密集時分批套用，保留焦點。

[SiteViewModel.java 102–108](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/model/SiteViewModel.java#L102-L108) · [App.java 82–89](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/App.java#L82-L89) · [ViewModelSearchRunner.java 114–132](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/model/ViewModelSearchRunner.java#L114-L132)

## 背景工作要能辨認原本的檔案和測試輪次

這兩個問題都出現在前一個操作尚未完全結束時。測試刻意控制回呼順序來驗證風險，尚未量測日常使用的發生頻率。

### 安裝已交給系統，背景查詢仍可刪除原檔

自動和手動檢查現在都能越過舊快取。問題在於 checkBeyondCached() 查到較新版本後，只檢查狀態和 File 參照，就先刪掉快取。install() 交出 URI 時沒有更新安裝狀態，下載也重用同一個 update.apk 路徑。

[AutoUpdate.java 78–94](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/update/AutoUpdate.java#L78-L94) · [AutoUpdate.java 117–127](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/update/AutoUpdate.java#L117-L127) · [SettingActivity.java 362–369](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/leanback/java/com/fongmi/android/tv/ui/activity/SettingActivity.java#L362-L369) · [UpdateCenter.java 92–114](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/update/UpdateCenter.java#L92-L114)

| 模擬時序 | 結果與風險 |
| --- | --- |
| 已裝 10102，快取 10104，查得 10104 | 快取保留，符合預期。此處使用假設版號。 |
| 快取 10103，查得 10104，安裝先啟動 | 在狀態仍是已下載時放行回呼，舊檔被刪除。若安裝器尚未開檔，可能讀取失敗。 |

CachedRace 用暫存空檔驗證刪檔條件，未啟動 Android 安裝器。另以 b102 電視 APK 大小模擬每 2 毫秒讀 16 KiB，總長度未知時從每塊一次降至 36 次進度通知嘗試，限頻有效。

[UpdateService.java 166–181](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/update/UpdateService.java#L166-L181) · [UpdateService.java 232–245](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/update/UpdateService.java#L232-L245) · [UpdateService.java 387–410](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/update/UpdateService.java#L387-L410) · [UpdateState.java 194–203](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/update/UpdateState.java#L194-L203)

**修改**　每個版本使用獨立檔名，下載至暫存檔，驗證後再發布。交給系統安裝的檔案保留到安裝結果明確或安全清理時機，不能只靠目前狀態判定檔案是否仍在使用。

### 舊測試的停止工作可能把下一輪標成已停止

停止寫檔移到背景可改善按鍵反應，但 markStopped() 執行時才讀全域 state。StopGeneration 先延後 A 的停止工作，讓 A 清除狀態，模擬 B 開始存檔與排程，最後才執行 A 的工作。B 的記憶體停止旗標為 false，存檔卻寫入 stopped=true，排程也遭撤銷。

[SelfTest.java 76–99](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/source/SelfTest.java#L76-L99) · [SelfTest.java 346–354](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/source/SelfTest.java#L346-L354) · [SelfTest.java 384–416](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/source/SelfTest.java#L384-L416) · [SelfTest.java 474–487](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/source/SelfTest.java#L474-L487)

**修改**　每輪建立唯一編號。停止時擷取原輪狀態，寫檔、撤銷排程和完成回呼都核對編號。集中處理存檔與清除，檢查改名是否成功，停止按鍵仍要立即回應。

> 已改善　晚到進度不再讓 DONE 回到 RUNNING。缺時間、缺續跑次數、停止欄位為物件等測試均安全拒絕續跑。站點等待仍可能持續到工作本身結束。

[SelfTestActivity.java 201–214](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/ui/activity/SelfTestActivity.java#L201-L214) · [SelfTest.java 241–282](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/source/SelfTest.java#L241-L282) · [SelfTest.java 526–548](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/source/SelfTest.java#L526-L548)

## PR 尚未合併，兩平台已經能收到 b102

這次已能攔下落後主分支的版本，但只要包含最新 fongmi，開發分支就可以在審查完成前發布。是否允許這項行為，應與版本來源檢查分開決定。

| 實際核對 | 結果 |
| --- | --- |
| 建置 #102 | 第一筆提交 6447778。比較結果 behind_by = 0，通過建置與簽章檢查，完成兩平台發行與截圖。 |
| 更新清單 | 兩平台標籤 b10102-leanback、b10102-mobile 均指向 6447778。以發行資料測試，b100、b101 都會選到 b102。 |
| PR 最新提交 | 9315449 只更動 nas_sync.sh，沒有更動 App。不能將 #102 說成第二筆提交的完整建置。 |

[建置 #102](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/50206687581) · [電視 b102](https://github.com/fadeboy2000/SammyTVBOX/releases/tag/b10102-leanback) · [手機 b102](https://github.com/fadeboy2000/SammyTVBOX/releases/tag/b10102-mobile) · [兩筆提交差異](https://github.com/fadeboy2000/SammyTVBOX/compare/6447778d684fa2889ae5bf2356cbb92028d1f57c...9315449f732edffaf55418806fe49dd99258dfbc)

發布步驟先於截圖，截圖工作允許失敗。若希望一般盒子只收到審核過的版本，建議將開發分支保留為 Actions 測試檔，正式發行限合併後的指定提交或經授權的手動發布，並保留現有主分支檢查。

[android-build.yml 6–16](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/.github/workflows/android-build.yml#L6-L16) · [android-build.yml 88–105](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/.github/workflows/android-build.yml#L88-L105) · [android-build.yml 115–135](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/.github/workflows/android-build.yml#L115-L135) · [UpdateCenter.java 146–160](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/update/UpdateCenter.java#L146-L160)

### P2　NAS 驗證不完整時，仍可能清理舊備份

在 9315449 對應的同步工作 #6 中，四個檔案大小都相符。電視版 APK、ZIP 的 MD5 通過，手機版 APK、ZIP 各有一次 MD5 不可用警告。沒有觀察到內容不符，也沒有足夠證據證明手機檔案已完成內容核對。

[同步工作 #6](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/50210396562/job/154853569700) · [nas_sync.sh 85–96](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/scripts/nas_sync.sh#L85-L96) · [nas_sync.sh 99–126](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/scripts/nas_sync.sh#L99-L126) · [nas_sync.sh 128–142](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/scripts/nas_sync.sh#L128-L142)

**修改**　MD5 無結果時明確記為「只核對大小」，保留最後完整驗證的版本，稍後補驗。區分找不到發布與 GitHub 查詢失敗。若需要來源可信度，再對受信任的發行摘要核對 SHA-256。

### 每日評分合併已修正三個案例

無新分數時檔案時間不再前移，同倉只交回 A 時保留 B，舊檔損壞時退出碼為 2 且拒絕覆寫。另建議將每站資料的有效期限獨立保存，避免只更新 A 就讓 B 的舊分數看起來也剛測過。

[merge_selftest.py 21–66](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/scripts/merge_selftest.py#L21-L66) · [nas_sync.sh 30–35](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/scripts/nas_sync.sh#L30-L35)

## 哪些可以延後，哪些需要一起驗收

你列出的五項都可另案安排。這次仍要保護安裝中的檔案，並明確區分 Android 系統更新檢查、App 內部檢查與發布來源可信度。

### 一、讀不到簽章時交由 Android 安裝器判定

同套件覆蓋安裝時，Android 會檢查簽署身分是否相容。為照顧舊系統，這輪可先維持「無法取得憑證時由系統判斷」。若 App 已讀到兩組不相符的憑證，應保留原有攔截。尚無實機數據可判斷舊系統誤擋的頻率。

目前 checkArchive() 的 catch 涵蓋整段讀取，其他例外也會回傳通過。通知上的安裝按鈕可直接開系統安裝器，與對話框的路徑不同。建議下一步統一兩個入口，分開記錄套件無效、版本不符、憑證不可讀與憑證不相符，並在背景完成檢查。

[UpdateService.java 282–295](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/update/UpdateService.java#L282-L295) · [UpdateService.java 321–334](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/update/UpdateService.java#L321-L334) · [UpdateService.java 399–437](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/update/UpdateService.java#L399-L437) · [UpdateProgressDialog.java 63–81](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/leanback/java/com/fongmi/android/tv/ui/dialog/UpdateProgressDialog.java#L63-L81)

### 二、分案處理的四項工作

| 範圍 | 後續安排及驗收 |
| --- | --- |
| 外掛下載及驗證 | 配置和外掛採嚴格 TLS，執行前驗證受信任的簽章和檔案摘要。不能只依賴快取 MD5。 |
| 區網遙控配對 | 本機功能和遠端控制分開授權，加入電視端確認、短效授權、撤銷與未配對拒絕測試。 |
| 正式簽章分離 | 現有 CI 使用固定測試金鑰。正式發布前規劃金鑰與更新通道，先驗證舊安裝保留資料升級或移轉。 |
| 冷啟動主執行緒 | 用 Perfetto 分開測資料庫、配置解析與首個可聚焦畫面。先移出實測最慢的同步讀取。 |

[OkHttp.java 235–264](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/catvod/src/main/java/com/github/catvod/net/OkHttp.java#L235-L264) · [JarLoader.java 96–113](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/loader/JarLoader.java#L96-L113) · [Nano.java 61–78](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/server/Nano.java#L61-L78) · [android-build.yml 48–76](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/.github/workflows/android-build.yml#L48-L76) · [HomeActivity.java 1033–1057](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/leanback/java/com/fongmi/android/tv/ui/activity/HomeActivity.java#L1033-L1057)

### 三、合併前及上機測試

先將第 3 至 6 頁的情境加入自動回歸。已通過的多站同時執行時不連帶記點、空直播網址略過、停止後畫面不倒退也要保留。點播解析併發與盒子端站點輪替可待量測後再調整。

[SpiderGuard.java 77–100](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/source/SpiderGuard.java#L77-L100) · [BaseConfig.java 94–116](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/config/BaseConfig.java#L94-L116) · [LiveConfig.java 185–195](https://github.com/fadeboy2000/SammyTVBOX/blob/9315449f732edffaf55418806fe49dd99258dfbc/app/src/main/java/com/fongmi/android/tv/api/config/LiveConfig.java#L185-L195)

> 實機建議　固定來源和解析度，每項短操作至少 30 次，記錄 P95 與最差一次。切倉 50 次、快速連切 50 台，連播 8 小時跨午夜和更新。觀察焦點、首幀、PSS、外掛釋放與舊快取回復，並測斷網及恢復。
