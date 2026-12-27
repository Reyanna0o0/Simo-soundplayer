# 下載廝磨安裝包

[简体中文](../../DOWNLOAD.md) · **繁體中文** · [English](../en/DOWNLOAD.md) · [日本語](../ja/DOWNLOAD.md) · [한국어](../ko/DOWNLOAD.md)

**iOS 0.1.5 統一正式版 · build 67**

**[下載 IPA](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-build67/simo-0.1.5-build67-unsigned.ipa)** · [更新說明](https://github.com/Reyanna0o0/Simo-soundplayer/releases/tag/v0.1.5-build67) · [原始碼 ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-build67/simo-0.1.5-build67-source.zip) · [校驗值](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-build67/simo-0.1.5-build67-unsigned.ipa.sha256)

IPA 需自行簽署。沿用原簽署帳號與 App 識別碼覆蓋更新，請保留舊 App。 升級前請匯出完整備份並另行保存。舊版可能無法讀取新版資料庫或備份。

整庫還原會取代目前的資料庫。外部與 NAS 檔案需另行保存，換機後重新連線。兩台實機之間的整庫還原仍待驗證。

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

從同一版本頁下載對應的 `.ipa.sha256`，與 IPA 放在同一資料夾後驗證。

</details>

## 補回舊版漏掉的音軌

**請勿先刪除作品。** 更新後，在**原媒體庫重新匯入同一個原始父資料夾**，仍選「整個資料夾算一個作品」，重新掃描以補入漏掉的音軌；請保留原資料夾與檔案。重新關聯只修改已有音軌的路徑，不補入漏軌。選取替代檔案後核對新路徑，最後確認關聯才會儲存。[詳細說明（簡中）](../../FIXES_FOLDER_VARIANTS_RELINK.md)
