# 厮磨 Android 0.1.5 Beta 3

构建标识 `0.1.5-android.7-dev` · versionCode 7 · Android 10+ ARM64 / ARMv7 手机。

[下载 APK](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.3/Simo-0.1.5-android.7-dev.apk) · [对应源码 ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.3/simo-0.1.5-android-beta.3-source.zip) · [SHA256SUMS.txt](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.3/SHA256SUMS.txt)

同步本轮 iOS build 45 / NAS build 46 的播放与摘取修复，保留现有字幕封面、单文件关联、NAS 和 Android 备份功能。

- 普通播放器在续播、句间和片尾保留最近一句字幕，片头预览首句；只显示译文时也适用。
- 确认摘取的开始、结束分别增加 ±0.1 秒、±0.5 秒按钮，保留滚轮与波形调整。端点不会交叉或越界；窄屏及大字体使用两列按钮，宽屏使用四列。
- 点「从开始位置试听」播放所选整段，到结束位置自动暂停。更改范围、离开页面或电话中断会暂停试听，可反复从所选开始位置试听。局部试听使用独立播放器，不更换主播放队列；退出后主播放器保持暂停，按播放继续原位置。
- 电话或其他音频中断后，下次允许播放时重新准备音频引擎并保留队列与位置。原有前台自动恢复条件、手动暂停和外放保护保留。
- 合集仍在摘取页的列表中直接选择；Android 作品详情菜单不订阅播放进度，不需要引入 iOS 的页面隔离结构。

完整构建、回归、宿主界面渲染与 APK 校验结果见 [构建报告](BUILD_REPORT.md)。新增试听状态检查使用音频测试替身，不证明真实 Media3 解码出声或电话恢复已经通过；Android 真机、系统文件选择器、蓝牙、家庭 NAS、PiP 与空间效果仍待验收。

安装包沿用既有开发调试签名与应用标识并提高 versionCode，可覆盖更新，不要先卸载。Android 备份仅适用 Android，不能直接恢复 iOS 备份；恢复替换当前整库，不合并。网络音轨仍不支持摘选导出及此处的局部试听。

[安装与更新](INSTALL.md) · [本轮宿主界面](PLAYBACK_FIX_UI.md) · [设备验收](DEVICE_ACCEPTANCE.md) · [上一版说明](RELEASE_BETA2.md)
