# 小米盒子 5 Max 近似測試工具

只在隔離的 lab/box5max-b196 分支運作。以 [b196 電視版](https://github.com/fadeboy2000/SammyTVBOX/releases/tag/b10196-leanback) 的 ARMv7 發行 APK 為目標，不改產品程式、不建置或發布新版本。使用者裝置只需要唯讀採樣時，請直接看最後一節。

## 這輪實驗

- [API 31 安裝前檢查](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52488476162) 的系統僅宣告 x86_64 和 arm64-v8a，安裝失敗。這部分不計播放回合。
- [API 30 實際執行工作](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52489161476) 固定 [8eaec4b](https://github.com/fadeboy2000/SammyTVBOX/tree/8eaec4baa6fcc39c53d7152d9f84a08c31b5be59) 的測試程式。兩台全新的 1080p AVD 使用不同 RAM、相同 4 vCPU 與預設動畫。並行工作落在不同宿主，無法推出效能因果。流程只上傳數值及分類結果，不上傳畫面、記憶體傾印或原始 logcat。
- [4 GB 補驗工作](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/52490323223) 使用 [4295243](https://github.com/fadeboy2000/SammyTVBOX/tree/42952439479e11d641f0c2428b60ed097008fbb9)，補查前景辨識、操作與站點輸入。只送受控站網址。補驗不能算第二組獨立硬體樣本。
- [既有站點實連工作](https://github.com/fadeboy2000/SammyTVBOX/actions/runs/51873284186) 與本次不同。history_stats.py 只讀取其四份封存中的 stress.jsonl 和 memory.txt，需將工作 artifacts 的清單存為 history/list.json，四個原始 ZIP 依 ID 放在 history/ 下。既有封存可能含敏感紀錄，僅保留在私人分析目錄，勿上傳。附上的 historical.json 已只留統計。
- 分支現行腳本整合前景辨識修正，並將 VIEW 與 SEND 入口獨立驗收，保留兩種記憶體設定。已增加結果檢查、選配長測和唯讀採樣，整合後的長測未另行啟動。完整重現首輪請使用上述 8eaec4b。沒有自動排程，只有本測試分支的 tools/box5max/RUN 檔變動會啟動兩組工作。請在有意重新測試時才變更該檔。

## 在 Linux 驗證測試站

從專案根目錄執行下列指令，需 Python 3.10 以上、Pillow 及含 libx264/libx265 的 FFmpeg。預留約 250 MB。測試站只綁定 127.0.0.1，Android AVD 透過 10.0.2.2 存取。使用 HTTP Range 和 HLS VOD，切換台清單不是實時直播訊號。每個測試都要獨占 8766 埠。

```sh
bash tools/box5max/media.sh
python3 tools/box5max/test_lab.py -v
python3 tools/box5max/fixture_test.py
python3 tools/box5max/visual_test.py
python3 tools/box5max/assess.py result/stats.json
```

最後一個指令讀取模擬器工作下載的統計檔。結束碼 2 表示覆蓋不完整或發現警示，不直接代表 App 有 bug。結果中的 pattern_motion 只適用本色塊試片。首輪每台對 Chromium 公開短片僅做一次外網意圖測試，不適用色塊判斷。播放鍵、解碼器按鈕、時間軸、畫面、實際輸出硬體是不同證據。

## 入口分派驗證

在有 b196 發行提交的 Git 工作目錄以 JDK 21 與 Python 執行 `python3 tools/box5max/intent_probe.py`。程式透過 git show 擷取 HomeActivity、FileChooser 與 VideoActivity 的固定方法片段，權限及播放呼叫用計數器替代。HTTP(S) 回傳 0 代表沒有進播放入口，並非讀取失敗。candidate 只用於比較路徑，未改 APK。播放意圖案例只驗證基本 MP4，未驗證所有協定與檔案類型。

## 延長操作測試（選配，未執行長測）

只用全新且可拋棄的官方 API 30 Google APIs x86_64 AVD。run.py 會安裝 APK、更改該模擬器測試設定、產生受控站點及強制停止測試 App。soak.py 會清除該測試 App 的兩個進度檔並隨機操作，不能對個人常用裝置執行。請勿登入帳號。每種模式使用獨立乾淨的 AVD，避免設定、播放記錄與歷史資料交叉污染。測試目標只設定本機站點，應用自身的其他連線不受這項設定保證。

```sh
# 僅限全新的 AVD，先按 workflow 準備 tv.apk、驗證 SHA-256 並產生 media/
python3 tools/box5max/run.py 4096
# 在同一台尚未關閉的測試 AVD，選一種模式進行
python3 tools/box5max/soak.py player --seconds 1800 --seed 196 --disposable-emulator
```

支援 home、search、player、mpv、history、settings、live。搜尋亂數由 APK 內片名次序和回合決定，其他模式才用 seed。每輪 60 到 10,800 秒，輸出 result/soak-模式-種子.json。在近期紀錄中多次空選片、程序消失、超過 200 秒無紀錄或工作提早結束，會中止並保留統計。因時限切斷的最後一輪記 interrupted，不當作已完成。home 和 settings 只可證明操作流程有返回，無法證明每一個設定項目都測過。若要增加更多網路來源，先篩選有權測試的端點，低頻實連與高頻壓力分開。

## 唯讀校準

在已連線的單一 ADB 裝置上可執行 `python3 tools/box5max/profile.py > profile.json`。不需要 root，不安裝 APK，不更改設定，不收集裝置序號、網址、畫面或原始系統紀錄。每隔約 5 秒讀取一次，共 12 次。建議在首頁及同片播放時各取一份，識別實機 Android API、ABI、系統分配、記憶體和程序差異。系統不提供的欄位會缺漏。這個工具尚未在使用者的實體盒子驗證。
