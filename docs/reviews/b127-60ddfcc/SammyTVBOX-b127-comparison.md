# 倉口每日更新應該改哪裡

建議保留 SammyTVBOX 的站點身分、固定鍵值、逐站外掛與清單上限。借用參考專案的同倉備援和分倉快取，加入期限與發布前檢查。優先修正評分後清單仍可能驟減的問題。

基準為 SammyTVBOX b127 的 60ddfcc，和 jovian-zhibai/tvbox-sync-config 的 a299c0f。以下稱為 Sammy 和 Sync。比較 GitHub 排程、下載失敗時如何取捨、合併後清單的穩定性及日常維護成本。

[Sammy 60ddfcc](https://github.com/fadeboy2000/SammyTVBOX/tree/60ddfcc84cc42d7172d0683ae970b55366c2e630) · [Sync a299c0f](https://github.com/jovian-zhibai/tvbox-sync-config/tree/a299c0f2058a9c84c9d3125cde276dbfa940e66e) · [公開輸出索引](https://github.com/jovian-zhibai/tvbox-sync-config/blob/a299c0f2058a9c84c9d3125cde276dbfa940e66e/output/status.json)

### 兩個專案如何走到發布

| 步驟 | Sammy | Sync |
| --- | --- | --- |
| 排程，台北時間 | 每日 02:00 更新，02:30 另排模擬器自測。 | 10:00、22:00 更新，每小時健康檢查，11:00 發現來源。啟用狀態變動可另觸發重建。 |
| 來源與備援 | 候選清單加導航探索。鏡像可各自列為候選，評分與歷史依網址。 | 同一來源 ID 可列多條網址，依序嘗試。全失敗可讀上次成功的單倉檔。 |
| 判斷健康 | 倉口依抽測、速度、歷史等評分，至少 40 分。站點另看首頁、空站和模擬器紀錄。 | 更新器先粗驗設定。獨立健康工作另檢查站數等條件，連敗 3 次停用、連勝 2 次恢復。 |
| 交付 | 健康倉清單、總倉、分數及鍵值對照。對電視盒限制 250 站、15 種 jar。 | 可訂閱分倉、多倉及聚合單倉。分倉方便追查，單倉保留更多項目，也可能引入重複。 |

[source-health.yml 5–16](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/.github/workflows/source-health.yml#L5-L16) · [site-selftest.yml 6–12](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/.github/workflows/site-selftest.yml#L6-L12) · [update.yml 4–12](https://github.com/jovian-zhibai/tvbox-sync-config/blob/a299c0f2058a9c84c9d3125cde276dbfa940e66e/.github/workflows/update.yml#L4-L12) · [health.yml 6–12](https://github.com/jovian-zhibai/tvbox-sync-config/blob/a299c0f2058a9c84c9d3125cde276dbfa940e66e/.github/workflows/health.yml#L6-L12) · [discover.yml 6–12](https://github.com/jovian-zhibai/tvbox-sync-config/blob/a299c0f2058a9c84c9d3125cde276dbfa940e66e/.github/workflows/discover.yml#L6-L12)

### 比較的界線

直接執行原專案的更新、合併及健康判斷程式。用固定資料取代傳輸與站點回應，只讀公開快照，不下載或執行外掛。資料準時更新、可供選擇與能實際播放是三個不同指標。以下沒有把站數換算為播放成功率。

> 建議先在伺服器並行產生兩份結果，手機與盒子維持原訂閱格式。排程增加一倍不能解決發布門檻、空設定或快取過期。

## 同樣 12 倉，哪一份資料會留下

每倉 6 個獨立站，先產生 72 個 v1 站點，再把成功回應換為 v2。下表均為「本輪新版數／沿用舊版數」。0／72 表示保留上一份，並未取得新版。

| 第二輪條件 | Sammy | Sync | 改良模型 |
| --- | --- | --- | --- |
| 全部可用 | 72／0 | 72／0 | 72／0 |
| 4 倉逾時，無備援 | 48／0 | 48／24 | 48／24 |
| 9 倉逾時，無備援 | 0／72 | 18／54 | 0／72 |
| 4 倉主網址逾時，備援正常 | 48／0 | 72／0 | 72／0 |
| 同上，Sammy 也另列 4 條備援 | 72／0 | 72／0 | 72／0 |
| 4 倉回傳空 sites | 48／0 | 48／0 | 48／0 |
| 4 倉逾時，舊檔設為 72 小時前 | 48／0 | 48／24 | 48／0 |
| 僅 4 倉可讀，當中 3 倉評分低 | 6／0 | 24／48 | 0／72 |

### 備援有用，關鍵是是否已經列出同一批網址

Sammy 只列主網址時，Sync 多取回 24 站。把四條等價網址也交給 Sammy，差距歸零。以來源 ID 分組的價值是主網址正常時可跳過鏡像、失敗能沿用同一份紀錄。前提是已驗證內容等價，不能把不同倉誤併。

### 快取讓清單較完整，也會讓成功數失真

4 倉逾時時 Sync 的 ok 為 12，其中 cached 為 4，實際本輪取得 8 倉。空 sites 也顯示 12 倉成功，4 份本地快取被空清單取代。原健康流程另有 5 站門檻，不能事後復原已覆蓋內容。

將快取檔案時間倒推 72 小時只測單輪更新器，未模擬連續 72 次健康排程。獨立執行 health.main，依次失敗三次、成功兩次，得到啟用、啟用、停用、停用、啟用。停用的來源會在下次更新略過。

[update.py 235–245](https://github.com/jovian-zhibai/tvbox-sync-config/blob/a299c0f2058a9c84c9d3125cde276dbfa940e66e/scripts/update.py#L235-L245) · [update.py 499–564](https://github.com/jovian-zhibai/tvbox-sync-config/blob/a299c0f2058a9c84c9d3125cde276dbfa940e66e/scripts/update.py#L499-L564) · [health.py 80–126](https://github.com/jovian-zhibai/tvbox-sync-config/blob/a299c0f2058a9c84c9d3125cde276dbfa940e66e/scripts/health.py#L80-L126) · [health.py 156–211](https://github.com/jovian-zhibai/tvbox-sync-config/blob/a299c0f2058a9c84c9d3125cde276dbfa940e66e/scripts/health.py#L156-L211)

> 右欄為離線規則原型。主站失聯才用備援，再考慮 48 小時內快取。排除已知低分及空倉，沿用 Sammy 合併器，未過門檻則保留有效快照。48 小時是試驗參數。

## 鍵值穩定，清單仍可能大幅換站

鍵值是否改變，要和站點是否還留在清單分開衡量。保留同一個鍵有助於續播，但若站點已被擠出前 250 名，當天仍找不到它。

### 合成輸入，獨立控制一個變因

| 輸入與指標 | Sammy | Sync 聚合單倉 |
| --- | --- | --- |
| 4 倉共 24 個不同 API，各倉鍵重名。全排列對首輪，比較 23 × 24 個鍵 | 固定對照表後，0／552 改鍵 | 216／552 改鍵，約 39.1% |
| 24 筆，只有 12 種 API，其他識別欄位一致 | 12 筆，12 種 | 24 筆，12 種 |
| 4 倉各有不同根 spider，站點未指定 jar | 4／4 對應原外掛 | 依聚合根值推算 1／4 對應 |
| 12 倉各 30 個不同站 | 250 筆 | 360 筆 |

Sync 以第一份成功設定作基底，重鍵加來源前綴。外掛案例只推算解析後的歸屬，沒有載入或測播。單獨訂閱各倉仍可保留原來的根設定。Sammy 依 type、api、ext 和必要的 jar 合併，更符合既有盒子限制。

[merge_depots.py 47–74](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/scripts/merge_depots.py#L47-L74) · [merge_depots.py 141–180](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/scripts/merge_depots.py#L141-L180) · [update.py 363–411](https://github.com/jovian-zhibai/tvbox-sync-config/blob/a299c0f2058a9c84c9d3125cde276dbfa940e66e/scripts/update.py#L363-L411)

### 公開快照重播，20 份設定、1,741 筆輸入

從 Sync 已發布資料按 status 順序及反序各合併一次。固定替代基底網址，不帶即時評分。用來源和原始列號追蹤，Sync 兩次輸出 1,734、1,731 筆，共同 1,730 筆中有 496 筆改鍵（28.7%）。Sammy 的原始列交集為 0，跨來源同站可選不同代表列，故另以站點身分計算。

| Sammy 前後清單交集 | 原排序 | 同分同熱度優先留舊站 |
| --- | --- | --- |
| 公開資料，依站點身分 | 21／250（8.4%） | 250／250 |
| 合成 360 站反序 | 140／250 | 250／250 |
| 另加 6 個新站，同分／高分入選數 | 6／6 | 0／6 |

> 反序是壓力測試，不能視作每日流失率。優先留舊站使同分新站全數落選。建議讓新站先在清單外受測，再試留少量探索名額，不能用「清單不變」代替品質。

## 先檢查最後要交付的清單

優先處理健康倉縮水與舊分數覆蓋。這兩項即使所有網址已備援也會發生。之後再分階段試行快取與同分排序，每一項都能單獨停用。

### P1　現有保護條件早於最後評分

上次 12 倉，本輪 4 倉下載正常，已達 30% 門檻。讓其中 3 倉過去九次失敗、延遲 10 秒且探測失敗，評分後只餘 1 倉。原流程仍發布 6 站，比上次 72 站少 91.7%。Sync 的 24 筆新版包括這些低分倉，不能視為同等品質。

完整掃描本輪可用 0 到 12 倉，未另加低分時，Sammy 在 0 至 3 倉沿用整份舊檔，4 倉就改發 24 個新站。改良模型要求至少 4 倉、合併後至少 22 站且其中 22 站為新版（本例 30% 向上取整）。只剩 3 倉時會犧牲 18 個可用新站，保留 72 舊站。

**落地**　在暫存區核對健康倉、去重後有效站、新版站及快取年齡。實際門檻依上次健康規模與近幾日中位數校準。清單、分數、鍵表同批切換。無有效快照時標示降級及原因，禁止空檔取代最後良好版。

[source_health.py 479–487](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/scripts/source_health.py#L479-L487) · [source_health.py 533–581](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/scripts/source_health.py#L533-L581)

### P1　別讓無期限的模擬器分數決定去留

同一鍵今天直接評分 90，舊 emu 為 10 就遭移除。今天 10、舊值 90 卻入選。移除舊值後兩例分別入選、排除。自測是逐站合併、時間記在倉級，不能用整倉時間推定每站剛測過。建議逐站保存測試時間、設定版本及類型。證據過期或衝突則重測，避免一概偏向其中一方。

[merge_depots.py 181–217](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/scripts/merge_depots.py#L181-L217) · [merge_selftest.py 45–64](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/scripts/merge_selftest.py#L45-L64) · [source_health.py 583–589](https://github.com/fadeboy2000/SammyTVBOX/blob/60ddfcc84cc42d7172d0683ae970b55366c2e630/scripts/source_health.py#L583-L589)

### P2　並行試跑與撤回

先跑 14 天不對外發布。逐輪記錄主站、備援、快取、停用、過期數，站點交集與改鍵率，另以固定樣本實測首頁、搜尋及首幀成功率和耗時。新舊同時段比較，區分網路故障與內容失效。

> 發布條件建議　舊鍵誤換、逾期快取及錯配 jar 均為零。固定樣本播放成功率與啟動耗時無退化才小範圍切換。任何硬條件失敗即回上一批。14 天觀察與實機驗收尚未執行。
