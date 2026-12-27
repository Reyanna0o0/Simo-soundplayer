# Android 安裝與更新

> 廝磨 Android 0.1.5 Beta 6 · `0.1.5-android.10-dev`（versionCode 10）· [發佈標籤 `v0.1.5-android-beta.6`](https://github.com/Reyanna0o0/Simo-soundplayer/releases/tag/v0.1.5-android-beta.6)

**[下載 APK](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/Simo-0.1.5-android.10-dev.apk)** · [對應原始碼 ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/simo-0.1.5-android-beta.6-source.zip) · [SHA256SUMS.txt](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/SHA256SUMS.txt)

[简体中文](../../INSTALL.md) · [English](../en/INSTALL.md) · [日本語](../ja/INSTALL.md) · [한국어](../ko/INSTALL.md)

支援本機與 NAS 逐軌續播、單部或批次更新作品，以及自動配對字幕和腳本。作品目錄加入收藏夾封面與手動排序。**請先備份再覆蓋更新。Android 實機播放、實際 NAS 與帳號同步仍待驗證。**

完整重新整理只會標示變更。在「作品目錄 → 作品 → 更新作品內容」核對後再套用。資料庫升級後，舊版無法讀取新備份。

從底部的「作品目錄」開啟目錄設定。可同步已購作品，也可只選 SMB 或 WebDAV 資料夾。完整重新整理會檢查子資料夾。登入狀態、已購清單和索引不隨整庫備份移轉，還原後請重新連線。

需要 Android 10 或更新版本，以及 ARM64 或 ARMv7 手機。Android 安裝檔為 **APK**；iOS 的 IPA 與原始碼 ZIP 不能直接安裝到 Android 手機。

1. 下載 [Simo-0.1.5-android.10-dev.apk](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/Simo-0.1.5-android.10-dev.apk)，依 [SHA256SUMS.txt](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/SHA256SUMS.txt) 中同名檔案的 SHA-256 核對。原始碼 ZIP 用於自行建置，不是手機安裝檔。
2. 在手機檔案管理員或下載清單開啟 APK。若系統要求授權，允許該瀏覽器或檔案管理員「安裝未知應用程式」，再回到安裝流程。
3. 已安裝相同簽章的厮磨 Android 開發版時，請覆蓋更新。**不要先解除安裝**；解除安裝會刪除 App 自有資料。若提示簽章不符或無法更新，先保留原 App 與完整錯誤訊息，再核對安裝包來源及簽章。
4. 開啟厮磨，使用可保留原件的測試音訊檢查匯入、播放、字幕與摘選。透過系統選擇器授權檔案存取；網路來源在設定中另行加入。

本測試 APK 使用開發除錯簽章，可直接安裝；不需要 Apple 帳號、IPA 自簽、Android Studio 或電腦建置環境。原始碼建置請另見[建置說明](../../BUILD.md)。

## 資料與平台差異

還原會**取代整個 Android 媒體庫，不會合併**。請先另存目前裝置獨有資料。Android 備份可包含 App 自有媒體、封面、字幕、清單、摘選、收聽紀錄及支援的設定；外部資料夾與 NAS 原音訊、系統授權及密碼需另行保留並重新連接。**不能直接匯入或還原 iOS `.simobackup`**。

系統檔案選擇、權限、通知與子母畫面遵循 Android。字型、圖示及玻璃效果使用已接受的近似；不提供 AirPlay，改用 Android 藍牙、有線及系統輸出。空間效果使用同源 Depth Anything V2 Small 本機模型。DOC/DOCX/MOBI 交由手機相容應用程式開啟，不上傳附件。

PDF 沿用內建閱讀器，保留縮放與頁內閱讀位置還原，不提供文字選取或複製。RTF 正文、基本樣式與常見 PNG/JPEG 圖片在 App 內顯示；遇到特殊 Office 物件或 Windows 中繼圖元時，會明確提示，並可透過本機相容應用程式開啟完整原始檔案，不上傳檔案。

[建置與驗證紀錄](../../BUILD_REPORT.md)列出自動檢查範圍、校驗與簽章資訊；[發佈說明](../../RELEASE_NOTES.md)說明功能與限制。Android 實機播放、背景/鎖屏、藍牙/NAS、系統子母畫面及空間效果仍待集中驗收。回報時請註明手機型號、Android 版本、APK 版本、重現步驟及是否可用合成測試檔案重現。
