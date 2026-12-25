# 厮磨 Android 0.1.5 Beta 4

适用于 Android 10 及以上 ARM64 / ARMv7 手机，构建标识 `0.1.5-android.8-dev`，versionCode 8。

[下载 APK](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.4/Simo-0.1.5-android.8-dev.apk) · [安装与更新](https://github.com/Reyanna0o0/Simo-soundplayer/blob/v0.1.5-android-beta.4/Android/docs/INSTALL.md) · [验证记录](https://github.com/Reyanna0o0/Simo-soundplayer/blob/v0.1.5-android-beta.4/Android/docs/BUILD_REPORT.md)

## 作品分组与台本

- 在作品详情点分组名折叠或展开，也可以一次收起或展开多个分组。加大文件夹和展开图标，长标题能换行，右侧保留操作菜单。
- 从作品附件选取台本，支持 PDF、TXT、Markdown。自动配对会参考目录、碟号、音效版本和轨道名称。说明文件和证据不足的 PDF 留在附件中。
- 一次选择多份台本后，可以按顺序点选音轨。左侧圆圈显示序号，支持跳过、撤销和只应用已选部分。应用后返回核对页，确认导入后才写入。
- 同一录音的多种格式可以一起匹配。不同音效版本可手动确认共用台本文字和译文，避免直接套用另一版的时间轴。
- 使用项目保留的源码重新编译两套 ARM 音频库，移除了编译机的个人目录路径。

本次同步聚焦于分组和台本。Android 沿用已有 NAS 功能，尚未包含 iOS 统一版的 DLsite 登录、跨来源作品目录和 NAS 附件全量索引。

## 更新前

已核对应用标识和签名证书与 Beta 3 相同。请先备份，再直接覆盖安装，保留旧 App。Android 备份仅供 Android 使用。此 APK 采用开发调试签名。验证在电脑上完成，尚未在 Android 真机上验收覆盖安装、音频播放及 NAS 访问。

**English** · This Android beta adds collapsible groups, script selection from work attachments, ordered track assignment and optional text sharing across editions. Physical Android testing is pending.
