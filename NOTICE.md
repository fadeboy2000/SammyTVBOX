# NOTICE · 來源、版權與第三方授權

本文件說明本儲存庫的來源、授權方式與隨附第三方元件的授權，屬於 GPL-3.0 散布義務的一部分。法律免責內容請見 [DISCLAIMER.md](DISCLAIMER.md)。

## 一、來源

| 項目 | 內容 |
| --- | --- |
| 原始上游 | [FongMi/TV](https://github.com/FongMi/TV)（GNU GPL-3.0） |
| 直接上游 | [lizi94/watch-tv](https://github.com/lizi94/watch-tv)（FongMi/TV 的長輩版分支，GNU GPL-3.0；以其 `main` 分支 `941c084` 為基線） |
| 本儲存庫 | [fadeboy2000/SammyTVBOX](https://github.com/fadeboy2000/SammyTVBOX)，App 名稱「肥山米看電影」 |
| 性質 | 衍生的獨立分支，**非官方版本**，與上游作者無從屬關係 |

## 二、版權

- 原始程式碼版權歸 FongMi/TV 原作者及其貢獻者、lizi94/watch-tv 作者及其貢獻者所有。
- 本分支新增與修改的部分（自動倉口、總倉口、站點健康檢測、介面風格、雲盤帳號、自主測試等）版權歸 SammyTVBOX 貢獻者所有，**同樣以 GPL-3.0 授權**發布。
- [LICENSE.md](LICENSE.md)（GPL-3.0 全文）保持原樣，未作任何修改；本儲存庫不另行改用其他授權條款。

## 三、為什麼必須是 GPL-3.0

本儲存庫包含並修改了上游的 GPL-3.0 程式碼，屬於 GPL-3.0 所定義的衍生著作。依 GPL-3.0 條款，衍生著作**必須**繼續以 GPL-3.0（或相容且更嚴格的授權，例如 AGPL-3.0）散布，**不得**改為 MIT、Apache-2.0、BSD 等寬鬆授權。因此您可以自由使用、修改、再散布本專案，但：

1. 再散布（包括散布 APK）時必須保留本檔、LICENSE.md 與原作者的版權聲明；
2. 必須以 GPL-3.0 提供修改後的**完整原始碼**；
3. 必須清楚標示您做過修改，且不得暗示是原作者的官方版本。

## 四、第三方元件

隨本儲存庫原始碼或建置產物一同散布的第三方元件（含 `app/libs/*.aar`、各 `*/src/main/jniLibs/*.so`、`other/tools/*.jar`）：

| 元件 | 用途 | 授權 | 與本專案授權的相容性 |
| --- | --- | --- | --- |
| AndroidX / Material Components | UI 基礎函式庫 | Apache-2.0 | 相容（Apache-2.0 可單向併入 GPLv3） |
| AndroidX Media3 / ExoPlayer | 播放核心 | Apache-2.0 | 相容 |
| FFmpeg（`lib-decoder-ffmpeg`） | 軟體解碼 | LGPL-2.1+，視編譯選項可能為 GPL | 須依實際編譯選項附上對應授權全文 |
| mpv / libplacebo（`lib-mpvplayer`） | 渲染 | GPL-2.0+ / LGPL-2.1+ | GPLv2+ 與 GPLv3 相容 |
| QuickJS | JS 引擎 | MIT | 相容 |
| Chaquopy | Python 執行環境 | 商業授權（開源專案免費） | 本儲存庫為開源專案，適用其免費條款；閉源散布須自行取得商業授權 |
| OkHttp / Okio | 網路 | Apache-2.0 | 相容 |
| `other/tools/bfg.jar` | 上游附帶工具 | 以其本身聲明為準 | — |

> 若計劃以商業方式散布，請先逐項核對上表，特別是 FFmpeg 的編譯選項（`--enable-gpl` 會使其成為 GPL）與 Chaquopy 的商業條款。

## 五、內容與資料

- 本儲存庫**不包含**任何影片、電視劇或直播內容。
- `sources` 分支是 GitHub Actions 每天自動產生的**公開**檢測結果（`healthy.json`、`merged.json`、`sites.json` 等），內容是從網際網路上已公開的倉口清單收集而來的第三方接口位址與連線檢測分數。App 會以不需要任何金鑰的方式讀取它；任何人都可以讀取，但只有儲存庫擁有者（以及在本儲存庫內執行、使用 GitHub 自動提供之臨時權杖的 Actions）可以寫入。
- 本儲存庫**不包含**任何個人帳號、密碼、Cookie 或存取權杖。部署到 NAS 所需的帳號密碼只存放在 GitHub Actions Secrets（`NAS_USER`、`NAS_PASSWORD`），程式碼中僅以 `${{ secrets.* }}` 參照。
- 使用者在 App 內輸入的雲盤帳號、Cookie 只存在使用者自己的裝置上，並以 Android KeyStore 加密，不會上傳。
- `local.properties`（含本機 SDK 路徑與正式簽章密碼）不入庫。
- `ci/sammytv-ci.jks` 是**刻意公開的 CI 測試用簽章檔**（密碼寫在 `.github/workflows/android-build.yml`），只用來讓每次 CI 建置的測試版 APK 能覆蓋安裝；它**不是**安全憑證，任何人都能用它簽出相同簽章的 APK。請只從本儲存庫的 Releases 或作者提供的管道下載安裝檔。

## 六、二進位散布

透過 Release 或其他管道散布 APK 時，依 GPL-3.0 第 6 條，必須同時提供**對應版本的完整原始碼**（指向本儲存庫對應的 tag 或 commit 即可）。

`app/libs/` 下的 `lib-*.aar`（解碼器、播放器與 ExoPlayer 客製函式庫）**已隨本儲存庫入庫**，複製儲存庫即可編譯。這些 `.aar` 為二進位形式，其內部實作（FFmpeg、mpv、libplacebo 等）的原始碼由對應上游專案提供，不在本儲存庫內；對外散布 APK 時，建議在 Release 說明中註明這些元件的來源，讓接收者能取得對應原始碼。
