# 厮磨 Android 0.1.5 Beta 1

[发布标签 `v0.1.5-android-beta.1`](https://github.com/Reyanna0o0/Simo-soundplayer/releases/tag/v0.1.5-android-beta.1) · 构建标识 `0.1.5-android.5-dev` · versionCode 5 · Android 10+ ARM64 / ARMv7 手机。

**[下载 APK](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.1/Simo-0.1.5-android.5-dev.apk)** · [对应源码 ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.1/simo-0.1.5-android-beta.1-source.zip) · [SHA256SUMS.txt](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.1/SHA256SUMS.txt) · [安装与更新](INSTALL.md)

本测试 APK 使用开发调试签名，可直接安装，无需 Apple 账户或 IPA 自签。已有同签名 Android 开发版请覆盖更新，不要先卸载；源码 ZIP 是构建材料，不是手机安装文件。

## 本版范围

功能基线为完整 iOS 0.1.5 build 41，并保留两条 iOS 版本线共享的 build 42 修复。包括个人音声与社团作品、播放与字幕、摘选、NAS 以及 Android 整库备份。

本轮补充自动 PDF 与双语台本配对、重新扫描字幕补漏、保留身份的个人音频替换、文档重新关联、作品详情拖动与返回导航、收藏草稿、字幕导出/分享/清除、附件视频与文档阅读，并调整锁屏隐私更新和备份期间的播放屏障。具体检查、构建信息、签名和校验见[构建与验证记录](BUILD_REPORT.md)。

Android 真机的实际出声、后台与锁屏、蓝牙/有线输出、家庭 NAS、系统 PiP、文件提供器、空间效果性能和整库迁移仍待集中验收。自动检查、宿主界面图与既有 iOS 模拟器实拍均不代表这些 Android 真机项目已经通过。

## 数据与已接受的平台差异

Android 备份仅用于 Android，不能直接恢复 iOS `.simobackup`。恢复替换整个 Android 媒体库，不合并；外部文件夹/NAS 原媒体、系统授权和密码需单独保留并重新连接。

系统通知、文件选择器、权限和 PiP 遵循 Android；字体、图标与玻璃效果使用已接受的近似。不提供 AirPlay，使用安卓蓝牙、有线及系统输出。空间效果使用同源 Depth Anything V2 Small 的本地模型。DOC/DOCX/MOBI 交由本机兼容应用打开，不上传。五语步骤见[安装说明](INSTALL.md)。

## 已确认的 PDF / RTF 阅读范围

- **简体中文**：PDF 保留缩放和页内阅读位置恢复，不要求文字选取，不新增 PDF 引擎。RTF 正文、基本样式及常见 PNG/JPEG 图片在 App 内显示；特殊 Office 对象或 Windows 图元会明确提示，可用本机兼容应用打开完整原文件，不上传。
- **繁體中文**：PDF 保留縮放與頁內閱讀位置還原，不要求文字選取，不新增 PDF 引擎。RTF 正文、基本樣式與常見 PNG/JPEG 圖片在 App 內顯示；特殊 Office 物件或 Windows 中繼圖元會明確提示，可用本機相容應用程式開啟完整原始檔案，不上傳。
- **English**: PDF retains zoom and the reading position within a page, without text selection or a new PDF engine. RTF text, basic formatting and common PNG/JPEG images display in the app. Special Office objects or Windows metafiles trigger an explicit notice; the complete original file can be opened in a compatible local app, without uploading it.
- **日本語**：PDF はズームとページ内の読書位置の復元を維持し、文字選択や新しい PDF エンジンは追加しません。RTF の本文、基本書式、一般的な PNG/JPEG 画像は App 内で表示します。特殊な Office オブジェクトや Windows メタファイルは明示的に案内し、端末の対応アプリで完全な元ファイルを開けます。アップロードはしません。
- **한국어**: PDF는 확대와 페이지 안의 읽기 위치 복원을 유지하며 텍스트 선택이나 새 PDF 엔진은 추가하지 않습니다. RTF 본문, 기본 서식 및 일반적인 PNG/JPEG 이미지는 앱 안에서 표시합니다. 특수 Office 개체나 Windows 메타파일은 명확히 안내하고, 기기의 호환 앱에서 전체 원본 파일을 열 수 있습니다. 업로드하지 않습니다.

iOS 稳定版 `v0.1.4-build42` 继续保留 Latest；iOS 测试版 `v0.1.5-beta.3`、两个首页下载入口及旧附件保留。Android Beta 1 使用独立 prerelease，不替换 iOS Latest。
