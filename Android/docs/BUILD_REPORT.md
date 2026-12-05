# Android 0.1.5 Beta 2 构建与验证记录

生成时间（UTC）：2026-12-05T03:39:30.195309+00:00

`0.1.5-android.6-dev` / versionCode 6，最低 API 29（Android 10），targetSdk 36。APK 为开发签名调试包，大小 251,545,370 bytes（239.89 MiB）。

SHA-256：`59fb84ff9d56812fd80dca9d39b36fb9e30e59755da06bd184e79b36ee26e2a0`

运行 `scripts/check.sh`，四个独立 JVM 的全部测试通过；源码/资源/测试/构建输入在开始和结束时的 SHA-256 清单一致。

| 分组 | 测试数 | 失败/错误/跳过 |
| --- | ---: | ---: |
| core | 214 | 0 |
| backup | 8 | 0 |
| ui | 93 | 0 |
| ui36 | 3 | 0 |
| 合计 | 318 | 0 |

- core 包含 Android API 29 / 36 的真实 Application、数据库和 MainActivity Compose 启动、双库切换；另有导入/重扫/重关联、字幕/台本/PDF、队列与配置等回归。
- backup 在 API 29 / 36 验证导出、预检、冷启动恢复、原库回滚副本、取消恢复状态门禁和 schema 校验。SQLite 校验使用临时副本，回归确认原候选字节及文件集合不变。目录 fsync 由测试专用 Java FileChannel.force shadow 提供，APK 始终调用 Android Os API。
- ui / ui36 采用 Robolectric Native graphics，API 29 / 36 分进程执行，共保存 113 张 PNG：112 张实际 Android DecorView 与 Dialog 的 Canvas 宿主截图，以及 1 张从真实分享 Intent 读取的生产报告导出图。完整 App 双库、播放器、通话取景、弹层、字幕、台本导入、报告等截图分别注明来源。字体1/1.3/2及窄屏/横屏覆盖关键控件；IME用真实Dialog窗口合成insets，不是实际键盘。PixelCopy 在该宿主环境不回调，未将其超时当作产品截图。
- Robolectric 会缓存 libcore Linux 对象，切换目录 fsync shadow 可能产生 ClassCastException；因此分组独立 JVM，原生图形按 API 29 / 36 分开。四个 XML 目录均保留，未忽略失败测试。
- 通话外观测试预先解码同一原始PNG，验证布局与数据库草稿；此前宿主原生图片I/O产生 JNI CharBuffer 进程崩溃；该宿主限制沿用初版验证记录。原生滚轮通过真实accessibility动作和框架computeScroll帧推进验证数值与提交，不等同真机手指滚动。
- 本轮新增独立字幕封面草稿与大字体长按菜单、单条断链图标、外部 URI 持久授权和不复制文件、升级到 schema 28、含新设置的整库备份恢复、视频关联队列身份保护回归。
- 本地导入用真实 WAV 和 ActivityResult 回调验证预览、取消、个人音声新建创作者返回与确认后落库；系统文件选择器本身未操作。内嵌作品/创作者通话草稿验证取消、事务回滚及保存。报告完成后浏览器、横滑、重播和实际分享 PNG 单独覆盖；字幕浮窗验证设置、应用内预览和启动参数，未启动系统画中画。
- Lint：0 错误，96 警告。完整分类见 `test-summary.json`。TrustAllX509TrustManager 来自第三方 bcpkix jar；本项目未使用信任全部证书的客户端。导出的媒体服务使用 onGetSession 过滤本包与可信控制器。
- APK v2 签名验证通过；ARM64/ARMv7 双 ABI 共 18 个原生库的 ELF LOAD 与 ZIP 数据位置均满足 16 KiB；模型字节数及 SHA-256、许可证随包内容通过。CommonMark 0.33.0 的官方 POM 许可证元数据、BSD 2-Clause 全文及组件清单已随包检查。

尚未连接安卓真机或使用模拟器；上述结果不证明真机播放、后台/中断、蓝牙/有线输出、真实 NAS、系统画中画、空间效果性能或与 iOS 逐像素一致。设备验收按 `docs/DEVICE_ACCEPTANCE.md`。

证据：`build-check.log`、`tests/`、`lint-results-debug.html`、`apk-verification.json`、`source-sha256.json`、`ui-host/`。空间模型真实 Mac 推理结果单列于 `spatial/host-inference.json`。

签名证书 SHA-256：`f41e9575ae399a14ad21c450ace4dee6a1ce3b302a257d5d15ae16dde20fef3c`，与 Beta 1 相同。公开校验数据见 [VALIDATION.json](VALIDATION.json)、[BUILD_INPUTS.json](BUILD_INPUTS.json)、[APK_VERIFICATION.json](APK_VERIFICATION.json)、[五语审计](UI_LOCALIZATION_AUDIT.json)。

[本轮新功能的宿主界面证据](FEATURE_UI.md)。完整宿主图像和原始测试输出保留在构建工作区，未作为真机验收证据。
