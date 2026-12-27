# Android 安装与更新

> 厮磨 Android 0.1.5 Beta 6 · `0.1.5-android.10-dev`（versionCode 10）· [发布标签 `v0.1.5-android-beta.6`](https://github.com/Reyanna0o0/Simo-soundplayer/releases/tag/v0.1.5-android-beta.6)

**[下载 APK](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/Simo-0.1.5-android.10-dev.apk)** · [对应源码 ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/simo-0.1.5-android-beta.6-source.zip) · [SHA256SUMS.txt](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/SHA256SUMS.txt)

[繁體中文](i18n/zh-Hant/INSTALL.md) · [English](i18n/en/INSTALL.md) · [日本語](i18n/ja/INSTALL.md) · [한국어](i18n/ko/INSTALL.md)

支持本地和 NAS 逐轨续播、单部或批量更新作品、自动匹配字幕和台本。作品目录新增收藏夹封面和手动排序。**请先备份再覆盖更新。Android 真机播放、真实 NAS 和账号同步仍待验证。**

完整刷新只标记变化。在「作品目录 → 作品 → 更新作品内容」核对文件后再应用。资料库升级后，旧版不能读取新备份。

从底栏「作品目录」进入目录设置。可同步已购作品，也可仅选择 SMB 或 WebDAV 目录。完整刷新会检查子文件夹。登录状态、购买清单和索引不随整库备份迁移，恢复后需重新连接。

需要 Android 10 或更新版本，ARM64 或 ARMv7 手机。Android 安装文件是 **APK**；iOS 的 IPA 与源码 ZIP 不能直接安装到安卓手机。

1. 下载 [Simo-0.1.5-android.10-dev.apk](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/Simo-0.1.5-android.10-dev.apk)，按 [SHA256SUMS.txt](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/SHA256SUMS.txt) 中同名文件的 SHA-256 核对。源码 ZIP 用于自行构建，不是手机安装文件。
2. 在手机文件管理器或下载列表打开 APK。如果 Android 要求授权，允许正在使用的浏览器或文件管理器“安装未知应用”，再返回安装。
3. 已装同签名厮磨 Android 开发版时选择覆盖更新。**不要先卸载**；卸载会删除 App 内保存的数据。若系统提示签名不符或无法覆盖，先保留原 App 和完整错误信息，核对安装包来源与签名。
4. 打开厮磨，用可保留原件的测试音频检查导入、播放、字幕与摘选。文件访问由系统选择器授权；网络来源在设置中单独添加。

本测试 APK 使用开发调试签名，可直接安装；不需要 Apple 账户、IPA 自签、Android Studio 或电脑构建环境。源代码构建另见[构建说明](BUILD.md)。

## 数据与平台差异

Android 整库恢复会**替换整个 Android 媒体库，不合并**。恢复前另存当前设备独有资料。App 自有音频、封面、字幕、列表、摘选、收听记录和支持的设置可随 Android 备份保存；外部文件夹和 NAS 原音频、系统授权、密码需单独保留并重新连接。**不能直接导入或恢复 iOS 的 `.simobackup`**。

系统文件选择器、权限、通知和画中画遵循 Android。字体、图标和玻璃效果采用已接受的近似；无 AirPlay，使用安卓蓝牙、有线及系统输出。空间效果采用同源 Depth Anything V2 Small 的本地模型。DOC/DOCX/MOBI 由手机兼容应用打开，附件不上传。

PDF 沿用内置阅读器，保留缩放与页内阅读位置恢复，不提供文字选取或复制。RTF 正文、基本样式及常见 PNG/JPEG 图片在 App 内显示；遇到特殊 Office 对象或 Windows 图元时，会明确提示，并可通过本机兼容应用打开完整原文件，不上传文件。

[构建与验证记录](BUILD_REPORT.md)列明自动检查范围、校验及签名信息；[发布说明](RELEASE_NOTES.md)说明功能与限制。Android 真机播放、后台/锁屏、蓝牙/NAS、系统 PiP 和空间效果仍待集中验收。反馈问题时请注明手机型号、Android 版本、安装包版本、复现步骤及是否能使用合成测试文件重现。
