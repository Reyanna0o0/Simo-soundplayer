# 下載廝磨安裝包

[简体中文](../../DOWNLOAD.md) · **繁體中文** · [English](../en/DOWNLOAD.md) · [日本語](../ja/DOWNLOAD.md) · [한국어](../ko/DOWNLOAD.md)

| 穩定版 · v0.1.4（build 42） | 測試版 · v0.1.5（build 41） |
| --- | --- |
| 修正通常版／SEなし 等內容版本漏匯，以及重新關聯返回後選擇被覆蓋。 | 包含相同修正，以及既有 NAS 存取與整庫備份、還原；NAS 尚未真機實測。 |
| **[下載穩定版 IPA](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.4-build42/simo-0.1.4-build42-unsigned.ipa)** | **[下載測試版 IPA](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-beta.3/simo-0.1.5-build41-unsigned.ipa)** |
| [原始碼 ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.4-build42/simo-0.1.4-build42-source.zip) · [更新說明（簡中）](../../RELEASE_BUILD42.md) | [原始碼 ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-beta.3/simo-0.1.5-build41-source.zip) · [更新說明（簡中）](../../RELEASE_BUILD41.md) |

兩個版本均為未簽名 IPA，需要自行簽名安裝；這是同一 App 的兩個版本選項。

**0.1.5 為測試版。還原備份會替換目前整個媒體庫，不會合併。完整真機還原與家庭 NAS 使用仍未完成驗收。** 請保留重要原始檔案與現有 App。[測試版範圍與限制（簡中）](../../RELEASE_BUILD41.md)

測試版切回穩定版的資料相容性尚未驗證；穩定版 build 42 無法還原測試版的整庫備份。

適用於 **iOS / iPadOS 18 或更新版本**。請在 Windows 或 Mac 電腦上下載，無需登入 GitHub。

## 三步完成

1. **在上方選擇版本並點擊對應 IPA 連結**，等待瀏覽器顯示下載完成。
2. **找到所選版本的 `.ipa` 安裝包**：查看「下載 / Downloads」資料夾，或在瀏覽器下載清單點「在資料夾中顯示」「在 Finder 中顯示」。
3. **簽名安裝**：將 IPA 拖入 Sideloadly，依照[安裝教學](INSTALL.md)完成。`unsigned` 表示尚未簽名，由安裝工具處理即可。

**更新現有 App 時**，請沿用原 Apple 帳號、簽名工具與 App 識別碼覆蓋安裝，**請勿先移除舊版**。

## 遇到問題

| 情況 | 處理方法 |
| --- | --- |
| 點連結沒有反應或下載失敗 | 查看瀏覽器下載清單並重試；也可開啟[版本頁](https://github.com/Reyanna0o0/Simo-soundplayer/releases)，在 `Assets`（附件）選取以 `.ipa` 結尾的檔案 |
| 找不到下載好的檔案 | 在瀏覽器下載清單點「在資料夾中顯示」或「在 Finder 中顯示」 |
| 連按兩下 IPA 無法安裝 | 將它拖入 Sideloadly，再依照[安裝教學](INSTALL.md)操作 |
| 檔案下載到了手機 | 這套 Sideloadly 安裝流程需要電腦；在電腦上開啟同一連結下載即可 |

需要協助時，可[回報問題](https://github.com/Reyanna0o0/Simo-soundplayer/issues/new?template=bug-report.yml)，說明裝置與錯誤訊息。問題範本目前為簡中。

<details>
<summary>選用：核對下載檔案或取得原始碼</summary>

從所選的[穩定版](https://github.com/Reyanna0o0/Simo-soundplayer/releases/tag/v0.1.4-build42)或[測試版](https://github.com/Reyanna0o0/Simo-soundplayer/releases/tag/v0.1.5-beta.3)頁面下載同名 `.ipa.sha256`，依照[檔案核對說明](INSTALL.md#verify)操作。原始碼 ZIP 也須選擇同一版本，一般安裝只需要 IPA。

</details>

## 補回舊版漏掉的音軌

**請勿先刪除作品。** 更新後，在**原媒體庫重新匯入同一個原始父資料夾**，仍選「整個資料夾算一個作品」，重新掃描以補入漏掉的音軌；請保留原資料夾與檔案。重新關聯只修改已有音軌的路徑，不補入漏軌。選取替代檔案後核對新路徑，最後確認關聯才會儲存。[詳細說明（簡中）](../../FIXES_FOLDER_VARIANTS_RELINK.md)
