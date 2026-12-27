#!/usr/bin/env python3
"""Collect all independently executed test groups and artifact verification."""
import argparse
from collections import Counter
from datetime import datetime,timezone
import json
from pathlib import Path
import shutil
import xml.etree.ElementTree as E
root=Path(__file__).resolve().parent.parent
p=argparse.ArgumentParser();p.add_argument('--log',type=Path,required=True);args=p.parse_args()
out=root/'validation';out.mkdir(exist_ok=True)
log=args.log.read_text();assert log.count('BUILD SUCCESSFUL')==4 and 'BUILD FAILED' not in log
artifact=json.loads((out/'apk-verification.json').read_text())
groups={};total=Counter()
for name,folder in [('core','testDebugUnitTest'),('backup','testBackup'),('ui','testUi'),('ui36','testUi36')]:
    source=root/'app/build/test-results'/folder;files=sorted(source.glob('TEST-*.xml'));assert files,name
    dest=out/'tests'/name;dest.mkdir(parents=True,exist_ok=True)
    for old in dest.glob('TEST-*.xml'):old.unlink()
    summaries=[];counts=Counter()
    for file in files:
        xml=E.parse(file).getroot();item={key:int(xml.attrib[key]) for key in ['tests','failures','errors','skipped']}
        assert item['failures']==item['errors']==item['skipped']==0,(name,file.name,item)
        counts.update(item);summaries.append(dict(name=xml.attrib['name'],seconds=float(xml.attrib['time']),**item));shutil.copy2(file,dest/file.name)
    groups[name]={'counts':dict(counts),'suites':summaries};total.update(counts)
issues=E.parse(root/'app/build/reports/lint-results-debug.xml').getroot().findall('issue')
severity=Counter(x.attrib['severity'] for x in issues);assert not severity['Error'] and not severity['Fatal'],severity
warnings=Counter(x.attrib['id'] for x in issues)
for ext in ['xml','txt','html']:shutil.copy2(root/f'app/build/reports/lint-results-debug.{ext}',out/f'lint-results-debug.{ext}')
shutil.copy2(args.log,out/'build-check.log')
shutil.copy2(root/'.toolchain/validation-inputs.json',out/'source-sha256.json')
summary={'generatedAtUtc':datetime.now(timezone.utc).isoformat(),'command':'scripts/check.sh','groups':groups,'total':dict(total),
    'lint':{'severity':dict(severity),'categories':dict(warnings)},'apk':artifact,
    'sourceManifest':'source-sha256.json','screenshots':sorted(x.name for x in (out/'ui-host').glob('*.png')),
    'limits':['Host Robolectric tests and Canvas renders; no emulator or physical Android device tested.',
        'Call-profile geometry uses predecoded original artwork after a host native image I/O crash; file decoding is not established by these tests.',
        'Native wheel values use accessibility actions with explicit framework computeScroll frame pumping; no physical touchscreen evidence.',
        'Backup directory fsync uses a test-only host FileChannel.force shadow. The APK uses Android Os.open/fsync/close.',
        'Startup fixtures verify the declared/requested signature receiver permission before granting it, modeling Android install-time behavior absent in the API 29 host.',
        'TrustAllX509TrustManager lint warning is in transitive bcpkix-jdk18on 1.79; not the application network client.',
        'The exported Media3 service filters sessions to same-package or trusted controllers in onGetSession.',
        'Local import UI tests deliver real fixture files through ActivityResult callbacks; they do not operate the system file picker.',
        'Subtitle PiP tests cover in-app settings, Canvas preview and requested parameters; they do not establish real system PiP behavior.',
        'The sign-in launch intent, fixture API responses and a local WebDAV test server were checked. No live account, official login challenge or real NAS was used.',
        'Real media output, Bluetooth/wired routing, NAS credentials, interruptions, PiP, thermal and memory behavior still need physical-device acceptance.']}
(out/'test-summary.json').write_text(json.dumps(summary,ensure_ascii=False,indent=2)+'\n')
export_count=sum(name == 'report-browser-all-rankings.png' for name in summary['screenshots'])
rows='\n'.join(f'| {name} | {value["counts"]["tests"]} | 0 |' for name,value in groups.items())
report=f'''# Android 构建与验证记录

生成时间（UTC）：{summary['generatedAtUtc']}

`{artifact['versionName']}` / versionCode {artifact['versionCode']}，最低 API {artifact['minSdk']}（Android 10），targetSdk {artifact['targetSdk']}。APK 为开发签名调试包，大小 {artifact['bytes']:,} bytes（{artifact['bytes']/1024**2:.2f} MiB）。

SHA-256：`{artifact['sha256']}`

运行 `scripts/check.sh`，四个独立 JVM 的全部测试通过；源码/资源/测试/构建输入在开始和结束时的 SHA-256 清单一致。

| 分组 | 测试数 | 失败/错误/跳过 |
| --- | ---: | ---: |
{rows}
| 合计 | {total['tests']} | 0 |

- core 包含 Android API 29 / 36 的真实 Application、数据库和 MainActivity Compose 启动、双库切换；另有导入/重扫/重关联、字幕/台本/PDF、队列与配置等回归。
- backup 在 API 29 / 36 验证导出、预检、冷启动恢复、原库回滚副本、取消恢复状态门禁和 schema 校验。SQLite 校验使用临时副本，回归确认原候选字节及文件集合不变。目录 fsync 由测试专用 Java FileChannel.force shadow 提供，APK 始终调用 Android Os API。
- ui / ui36 采用 Robolectric Native graphics，API 29 / 36 分进程执行，共保存 {len(summary['screenshots'])} 张 PNG：{len(summary['screenshots']) - export_count} 张实际 Android DecorView 与 Dialog 的 Canvas 宿主截图，以及 {export_count} 张从真实分享 Intent 读取的生产报告导出图。完整 App 双库、播放器、通话取景、弹层、字幕、台本导入、报告等截图分别注明来源。字体1/1.3/2及窄屏/横屏覆盖关键控件；IME用真实Dialog窗口合成insets，不是实际键盘。PixelCopy 在该宿主环境不回调，未将其超时当作产品截图。
- Robolectric 会缓存 libcore Linux 对象，切换目录 fsync shadow 可能产生 ClassCastException；因此分组独立 JVM，原生图形按 API 29 / 36 分开。四个 XML 目录均保留，未忽略失败测试。
- 通话外观测试预先解码同一原始PNG，验证布局与数据库草稿；此前宿主原生图片I/O产生 JNI CharBuffer 进程崩溃，限制与日志见 `host-limitations/`。原生滚轮通过真实accessibility动作和框架computeScroll帧推进验证数值与提交，不等同真机手指滚动。
- 在 API 29 和 36 上验证了数据库从版本 28 升级、逐轨续播、作品更新和本机 WebDAV 的 VTT 配对。另验证了时钟停住时的重试、文件版本变化保护、目录排序、收藏分组和批量操作。实际听感和 NAS 网速需在真机上验证。
- 作品目录使用虚构购买记录、本机 WebDAV 服务器及临时数据库，覆盖去重、附件按需读取与入库。尚未验证真机 WebView 登录、在线同步或真实共享盘。
- 另覆盖作品分组折叠与展开、跨组拖动、PDF / TXT / Markdown 筛选、按碟号与音效版本缩小候选、译文共用时移除时间和按点选顺序分配。另保留摘取微调、试听中断和字幕显示回归。试听引擎由测试替身驱动，真实 Media3 出声与电话中断仍待实机验收。
- 本地导入用真实 WAV 和 ActivityResult 回调验证预览、取消、个人音声新建创作者返回与确认后落库；系统文件选择器本身未操作。内嵌作品/创作者通话草稿验证取消、事务回滚及保存。报告完成后浏览器、横滑、重播和实际分享 PNG 单独覆盖；字幕浮窗验证设置、应用内预览和启动参数，未启动系统画中画。
- Lint：0 错误，{severity['Warning']} 警告。官网登录页启用 JavaScript，以及两处预览文件可用空间检查各有一条提示。登录页限制主框架域名，不提供 JavaScript 原生桥。完整分类见 `test-summary.json`。TrustAllX509TrustManager 来自第三方 bcpkix jar；本项目未使用信任全部证书的客户端。导出的媒体服务使用 onGetSession 过滤本包与可信控制器。
- APK v2 签名验证通过；ARM64/ARMv7 双 ABI 共 {len(artifact['nativeLibraries'])} 个原生库的 ELF LOAD 与 ZIP 数据位置均满足 16 KiB；模型字节数及 SHA-256、许可证随包内容通过。CommonMark 0.33.0 的官方 POM 许可证元数据、BSD 2-Clause 全文及组件清单已随包检查。

尚未连接安卓真机或使用模拟器；上述结果不证明真机播放、后台/中断、蓝牙/有线输出、真实 NAS、系统画中画、空间效果性能或与 iOS 逐像素一致。设备验收按 `docs/DEVICE_ACCEPTANCE.md`。

仓库保留汇总记录 `docs/VALIDATION.json`、`docs/APK_VERIFICATION.json` 与 `docs/BUILD_INPUTS.json`。完整 XML 和界面截图可用项目测试脚本在本地重新生成。
'''
(out/'BUILD_REPORT.md').write_text(report)
print(f'Collected {total["tests"]} passing tests, {severity["Warning"]} lint warnings, {len(summary["screenshots"])} host renders.')
