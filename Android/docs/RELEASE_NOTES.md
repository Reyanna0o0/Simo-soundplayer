# 厮磨 Android 0.1.5 Beta 2

构建标识 `0.1.5-android.6-dev` · versionCode 6 · Android 10+ ARM64 / ARMv7 手机。

[下载 APK](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.2/Simo-0.1.5-android.6-dev.apk) · [对应源码 ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.2/simo-0.1.5-android-beta.2-source.zip) · [SHA256SUMS.txt](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.2/SHA256SUMS.txt)

同步 iOS 本次字幕封面、图片调整和逐文件关联更新，同时保留原有 Android 播放、字幕、NAS 与备份功能。

- 在「编辑作品资料」的通话角色上方设置全屏字幕封面。可跟随作品主封面并独立裁剪，也可从照片、文件或作品内选择图片。
- 长按字幕封面、通话头像或通话背景，选择图片与调整裁剪，收起原有常驻图片操作行。
- 缺失的本地音轨或附件各自显示断链图标；点图标或对应菜单，只重新关联这一项。仅保存位置和 Android 持久访问授权，不复制文件；原字幕、排序、播放记录及其余音轨保留。
- 取消不保存；文件再次删除后恢复对应断链提示。网络临时离线或权限不确定不直接视为删除。
- 数据库升级到 28；备份保留新封面设置与关联记录。备份不包含外部媒体或跨设备的系统访问权限，换设备后仍需重新授权或关联。

安装包沿用 Beta 1 的开发调试签名，保留应用标识并提高 versionCode，可覆盖更新；不要先卸载。Android 备份仅用于 Android，不能直接恢复 iOS 备份。恢复会替换当前整库，不合并。新库降回旧版本未验证。

[构建与验证记录](BUILD_REPORT.md)列明最终测试、APK 校验及签名。Android 真机实际出声、后台、蓝牙、家庭 NAS、系统文件选择器、PiP 和空间效果仍待验收；宿主自动测试和界面渲染不代表这些设备项目已通过。

[安装与更新](INSTALL.md) · [上一版本与已确认的平台差异](RELEASE_BETA1.md)
