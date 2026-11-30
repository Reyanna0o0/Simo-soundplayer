# Android 0.1.5 Beta 1 构建与验证

最终验证时间（UTC）：2026-11-30T06:08:17.212927+00:00。全功能基线：iOS build 41（v0.1.5-beta.3），包含稳定 build 42 的共用修复。基线提交：8e637731da437b79e3a2210d7e11d2904b5463de。

APK：Simo-0.1.5-android.5-dev.apk，versionCode 5；Android 10+（API 29），target API 36，ARM64/ARMv7。已签名调试测试包，251,375,612 bytes（239.73 MiB）。

SHA-256：8541288d4ecd881086eb0ce611e765190dc5d6847caa04da3922084ad4300666

签名证书 SHA-256：f41e9575ae399a14ad21c450ace4dee6a1ce3b302a257d5d15ae16dde20fef3c。与此前 android.2/3/4-dev 使用相同开发签名。密钥不包含在源码中。

运行 scripts/check.sh，四组完整成功，0 失败、0 错误、0 跳过：

| 分组 | 测试数 |
| --- | ---: |
| core | 200 |
| backup | 8 |
| ui（API 29） | 90 |
| ui36（API 36） | 3 |
| 合计 | 301 |

- Lint：0 错误、93 警告。完整分类见 [验证数据](VALIDATION.json)。包括依赖更新、Android API/命名建议等；TrustAll 警告来自第三方 bcpkix jar，并非应用网络客户端。导出的媒体服务过滤同包或可信控制器。
- 108 张宿主渲染：107 张实际 Android DecorView/Dialog Canvas 图及 1 张实际分享 Intent 中的报告导出 PNG。包含关键页面普通/1.3/2 倍字体、窄屏与横屏；不代表整个视觉矩阵或双端逐像素验证。
- APK v2 签名验证通过；双 ABI 共 18 个原生库的 ELF LOAD 和 ZIP 数据地址满足 16 KiB 对齐；空间模型、随包许可、CommonMark 0.33.0 官方许可元数据及全文通过核验。
- 验证前后 281 个源码/资源/测试/构建输入 SHA-256 一致。公开源码的同一 281 项也逐文件一致，见 [BUILD_INPUTS.json](BUILD_INPUTS.json)。聚合值：4656cdc99cb214a9806a5b583dd0cab46ea5ac979364f7ef3ba28c0f0c3e1942。
- 五语 Android 增补无缺键或占位符差异，原 iOS 字典不改动，见 [本地化审计](UI_LOCALIZATION_AUDIT.json)。
- 自动 PDF/双语配对、重扫保留手改、音频替换身份、分组拖放、收藏草稿、返回导航、字幕快照导出、PDF 缩放/位置、GIF/RTF、锁屏隐私和备份播放隔离已纳入本轮回归。测试夹具修正后再次完整运行，未跳过失败。

宿主限制：备份目录 fsync 用测试 FileChannel shadow；IME 用真实 Dialog 合成 insets；通话图用预解码原图避免宿主 JNI 图片 I/O 问题；滚轮通过无障碍动作和框架帧推进；API 29 启动模拟安装时权限授权；系统选择器以真实 ActivityResult 回调替代；FileProvider 跨测试目录缓存单独隔离，仍核验真实分享 URI/字节。PDF 捏合/宽度恢复使用测试页，实际 PDF 渲染、视频硬件解码和传感器仍需设备。

**尚无 Android 真机或模拟器通过记录。** 真实播放、蓝牙/有线、后台中断、NAS、系统 PiP、系统提供器、复杂文档/WebView、空间效果性能及完整双端视觉仍按 [设备清单](DEVICE_ACCEPTANCE.md) 验收。已确认的平台例外见 [安装说明](INSTALL.md)。本报告不声称全部手机或所有格式无遗漏。

源码安装、原生库重建与第三方源码见 [BUILD.md](BUILD.md)、[THIRD_PARTY.md](THIRD_PARTY.md)。详细测试类及数量见 [VALIDATION.json](VALIDATION.json)。
