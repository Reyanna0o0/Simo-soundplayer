# 厮磨 Android · 0.1.5 Beta 6

> Android 10+ ARM64 / ARMv7 测试版 · `0.1.5-android.10-dev`（versionCode 10）· GitHub tag `v0.1.5-android-beta.6`

**[下载 APK](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/Simo-0.1.5-android.10-dev.apk)** · [对应源码 ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/simo-0.1.5-android-beta.6-source.zip) · [SHA256SUMS.txt](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/SHA256SUMS.txt) · [发布页](https://github.com/Reyanna0o0/Simo-soundplayer/releases/tag/v0.1.5-android-beta.6)

[简体中文安装说明](docs/INSTALL.md) · [繁體中文](docs/i18n/zh-Hant/INSTALL.md) · [English](docs/i18n/en/INSTALL.md) · [日本語](docs/i18n/ja/INSTALL.md) · [한국어](docs/i18n/ko/INSTALL.md)

支持本地和 NAS 逐轨续播、单部或批量更新作品、自动匹配字幕和台本。作品目录新增收藏夹封面和手动排序。**请先备份再覆盖更新。Android 真机播放、真实 NAS 和账号同步仍待验证。** [版本说明](docs/RELEASE_BETA6.md) · [真机验收清单](docs/DEVICE_ACCEPTANCE.md)

从底栏「作品目录」进入目录设置。可同步已购作品，也可仅选择 SMB 或 WebDAV 目录。完整刷新会检查子文件夹。登录状态、购买清单和索引不随整库备份迁移，恢复后需重新连接。

离线清单为 UTF-8 JSON。以下示例仅使用虚构数据，作品编号在同一清单中须唯一。在线账号连接期间请先断开再导入离线清单。

```json
{"purchases":[{"rjCode":"RJ123456","title":"朝の散歩","circle":"月明社","actors":["音羽"],"purchasedAt":"2025-02-01T00:00:00Z"}]}
```

本测试 APK 使用开发调试签名，可直接安装，不需要 Apple 账户或 IPA 自签。已有同签名开发版应覆盖更新，保留数据；不要先卸载。Android 备份仅供 Android 使用，不能直接恢复 iOS `.simobackup`。

[构建与验证记录](docs/BUILD_REPORT.md)列明自动检查范围、APK 校验与签名信息。Android 真机播放、后台/锁屏、蓝牙/NAS、系统 PiP 和空间效果仍待集中验收；宿主测试及 iOS 页面截图不代替 Android 真机结果。

PDF 保留缩放与页内阅读位置，不提供选字；RTF 正文、基本样式与常见 PNG/JPEG 在 App 内显示，特殊 Office 对象或 Windows 图元明确提示后可用本机兼容应用打开完整原文件，不上传。

## 源码与构建

[构建说明](docs/BUILD.md)单独说明工具链、模型和 native 组件重建。应用使用本仓库的[非商业源码许可](LICENSE)，不是 MIT / GPL 应用；第三方库和模型分别遵循其原有许可。对应说明与上游源码保留在 [third_party](third_party)、[运行组件清单](docs/THIRD_PARTY.md)和 [素材说明](docs/ASSETS.md)。

`.toolchain`、开发签名、设备资料、工作缓存和历史 APK 均不进入此源码副本。该副本中的测试使用合成数据；源码与设备实测结果分开记录。
