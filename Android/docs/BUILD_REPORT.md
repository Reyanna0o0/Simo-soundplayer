# Android 构建与验证记录

生成时间（UTC）：2026-12-27T15:06:53.922653+00:00

`0.1.5-android.10-dev` / versionCode 10，最低 API 29（Android 10），targetSdk 36。APK 为开发签名调试包，大小 253,295,816 bytes（241.56 MiB）。

SHA-256：`1fc5fab486f8f2133702b381003f3223c6380206b51404bb0610a3f7961e48e5`

运行 `scripts/check.sh`，四个独立 JVM 的全部测试通过；源码/资源/测试/构建输入在开始和结束时的 SHA-256 清单一致。

| 分组 | 测试数 | 失败/错误/跳过 |
| --- | ---: | ---: |
| core | 251 | 0 |
| backup | 8 | 0 |
| ui | 100 | 0 |
| ui36 | 3 | 0 |
| 合计 | 362 | 0 |

- core 包含 Android API 29 / 36 的真实 Application、数据库和 MainActivity Compose 启动、双库切换；另有导入/重扫/重关联、字幕/台本/PDF、队列与配置等回归。
- backup 在 API 29 / 36 验证导出、预检、冷启动恢复、原库回滚副本、取消恢复状态门禁和 schema 校验。SQLite 校验使用临时副本，回归确认原候选字节及文件集合不变。目录 fsync 由测试专用 Java FileChannel.force shadow 提供，APK 始终调用 Android Os API。
- ui / ui36 采用 Robolectric Native graphics，API 29 / 36 分进程执行，共保存 122 张 PNG：121 张实际 Android DecorView 与 Dialog 的 Canvas 宿主截图，以及 1 张从真实分享 Intent 读取的生产报告导出图。完整 App 双库、播放器、通话取景、弹层、字幕、台本导入、报告等截图分别注明来源。字体1/1.3/2及窄屏/横屏覆盖关键控件；IME用真实Dialog窗口合成insets，不是实际键盘。PixelCopy 在该宿主环境不回调，未将其超时当作产品截图。
- Robolectric 会缓存 libcore Linux 对象，切换目录 fsync shadow 可能产生 ClassCastException；因此分组独立 JVM，原生图形按 API 29 / 36 分开。四个 XML 目录均保留，未忽略失败测试。
- 通话外观测试预先解码同一原始PNG，验证布局与数据库草稿；此前宿主原生图片I/O产生 JNI CharBuffer 进程崩溃，限制与日志见 `host-limitations/`。原生滚轮通过真实accessibility动作和框架computeScroll帧推进验证数值与提交，不等同真机手指滚动。
- 在 API 29 和 36 上验证了数据库从版本 28 升级、逐轨续播、作品更新和本机 WebDAV 的 VTT 配对。另验证了时钟停住时的重试、文件版本变化保护、目录排序、收藏分组和批量操作。实际听感和 NAS 网速需在真机上验证。
- 作品目录使用虚构购买记录、本机 WebDAV 服务器及临时数据库，覆盖去重、附件按需读取与入库。尚未验证真机 WebView 登录、在线同步或真实共享盘。
- 另覆盖作品分组折叠与展开、跨组拖动、PDF / TXT / Markdown 筛选、按碟号与音效版本缩小候选、译文共用时移除时间和按点选顺序分配。另保留摘取微调、试听中断和字幕显示回归。试听引擎由测试替身驱动，真实 Media3 出声与电话中断仍待实机验收。
- 本地导入用真实 WAV 和 ActivityResult 回调验证预览、取消、个人音声新建创作者返回与确认后落库；系统文件选择器本身未操作。内嵌作品/创作者通话草稿验证取消、事务回滚及保存。报告完成后浏览器、横滑、重播和实际分享 PNG 单独覆盖；字幕浮窗验证设置、应用内预览和启动参数，未启动系统画中画。
- Lint：0 错误，100 警告。官网登录页启用 JavaScript，以及两处预览文件可用空间检查各有一条提示。登录页限制主框架域名，不提供 JavaScript 原生桥。完整分类见 `VALIDATION.json`。TrustAllX509TrustManager 来自第三方 bcpkix jar；本项目未使用信任全部证书的客户端。导出的媒体服务使用 onGetSession 过滤本包与可信控制器。
- APK v2 签名验证通过；ARM64/ARMv7 双 ABI 共 18 个原生库的 ELF LOAD 与 ZIP 数据位置均满足 16 KiB；模型字节数及 SHA-256、许可证随包内容通过。CommonMark 0.33.0 的官方 POM 许可证元数据、BSD 2-Clause 全文及组件清单已随包检查。

尚未连接安卓真机或使用模拟器；上述结果不证明真机播放、后台/中断、蓝牙/有线输出、真实 NAS、系统画中画、空间效果性能或与 iOS 逐像素一致。设备验收按 `docs/DEVICE_ACCEPTANCE.md`。

仓库保留汇总记录 `docs/VALIDATION.json`、`docs/APK_VERIFICATION.json` 与 `docs/BUILD_INPUTS.json`。完整 XML 和界面截图可用项目测试脚本在本地重新生成。
