#!/usr/bin/env python3
"""Audit visible text call literals and reviewed dynamic labels; never modify the original iOS dictionaries."""
from pathlib import Path
import json
import re

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'app/src/main/java/io/github/reyanna/simo'
ASSETS = ROOT / 'app/src/main/assets/localization'
LOCALES = ['zh-Hans', 'zh-Hant', 'en', 'ja', 'ko']
LITERAL = re.compile(r'\.text\("((?:[^"\\]|\\.)*)"')
QUOTED = re.compile(r'"((?:[^"\\]|\\.)*)"')
HAN = re.compile(r'[\u4e00-\u9fff]')

def literals(value):
    for match in QUOTED.finditer(value):
        try:
            decoded = json.loads('"' + match[1] + '"')
        except (ValueError, json.JSONDecodeError):
            continue
        if HAN.search(decoded) and '$' not in decoded:
            yield decoded

def balanced(value, start, opening='(', closing=')'):
    depth = 1
    quoted = escaped = False
    end = start
    while end < len(value):
        character = value[end]
        if quoted:
            if escaped:
                escaped = False
            elif character == '\\':
                escaped = True
            elif character == '"':
                quoted = False
        elif character == '"':
            quoted = True
        elif character == opening:
            depth += 1
        elif character == closing:
            depth -= 1
            if depth == 0:
                break
        end += 1
    return value[start:end]

keys, dynamic = set(), set()
for path in sorted((SOURCE / 'ui').rglob('*.kt')) + sorted((SOURCE / 'catalog').glob('*.kt')) + [SOURCE / 'MainActivity.kt']:
    source = path.read_text()
    for match in LITERAL.finditer(source):
        try:
            keys.add(json.loads('"' + match[1] + '"'))
        except ValueError:
            pass  # Kotlin interpolation is checked through reviewed dynamic labels below.
    for match in re.finditer(r'\.text\((?!\")', source):
        dynamic.update(literals(balanced(source, match.end())))
    # These enums provide labels through text(value.title), not text("literal").
    for match in re.finditer(r'enum class (?:LocalImportKind|StatisticsModule|SubtitlePipContentStatus|CatalogSort)\b[^\{]*\{', source):
        dynamic.update(literals(balanced(source, match.end(), '{', '}')))

reviewed = {
    '播放进度停住，请重试', 'NAS 字幕更新',
    '请选择音轨或附件。',
    '请选择对应文件。',
    '无法读取所选文件。',
    '请选择全屏字幕封面。',
    '网络来源请在 NAS 与网络来源中重新连接。',
    '导出内容已失效，请重新选择。',
    '音频', '视频', '文件夹', 'ZIP 压缩包', 'ZIP压缩包', '作品附件',
    '资料恢复尚未完成，请重试恢复或回滚。', '待恢复操作已取消。', '恢复状态已更新。',
    '恢复未完成，请重试。', '请关闭厮磨后重新打开，完成恢复。',
    '此设备暂不支持系统画中画。', '无法开启系统画中画，请检查此 App 的画中画权限。', '无法开启系统画中画。',
    '无法读取这张图片，请重新选择。', '图片过大或可用空间不足。', '无法清理空间效果缓存，请稍后重试。',
}
# Android.5 import, relink, PDF, subtitle export, backup and ordering errors reviewed against the source.
reviewed.update({
    '{#0}的分组操作',
    '{#0}的附件操作',
    '{#0}的音轨操作',
    'あ、そこはだめ',
    '以下 PDF 需要导入后手动核对：',
    '保存到文件',
    '保存未完成。',
    '分享导出文件',
    '导出摘选字幕',
    '摘选保留自己的字幕副本，导出不会修改原音轨字幕。',
    '无法打开原网页。',
    '无法读取 PDF。',
    '无法读取台本。',
    '正在核对字幕和 PDF 台本…',
    '第 {#0} 页',
    '自动配对字幕 {#0} 首 · PDF 台本 {#1} 首',
    '视频预览已结束',
    '调整{#0}的分组顺序',
    '适合宽度',
    '音频未替换。',
    'ZIP 包含不安全路径。',
    'ZIP 包含重复或冲突的目标路径。',
    'ZIP 文件数量超出上限。',
    'ZIP 路径越界。',
    '导入文件',
    '导入来源不可用。',
    '文件夹内没有可导入的音频或视频。',
    '文件夹内没有可重新关联的音轨或附件。',
    '文件夹层级过深。',
    '文件数量超出本次导入上限。',
    '无法保存导入文件。',
    '无法建立媒体副本。',
    '无法访问选定文件夹。',
    '无法读取字幕，已保留在作品附件中。',
    '无法读取译文字幕。',
    '未能唯一确定对应音轨，已保留为附件，可手动导入。',
    '本机可用空间不足。',
    '没有找到可导入的音频、视频或附件。',
    '没有读到可用字幕，已保留在作品附件中。',
    '这份导入已提交，请返回媒体库。',
    'WAV 文件块过多。',
    'WAV 格式块无效。',
    'WAV 采样格式无效。',
    '新音频文件为空。',
    '新音频时长无效，请重新选择。',
    '无法读取所选音频。',
    '请选择支持的音频文件。',
    '请选择本机或文件应用中的音频。',
    'PDF 没有可读取的页面。',
    '空间不足，无法打开 PDF。',
    '无法写入导出文件。',
    '上次恢复被中断，已还原原媒体库。',
    '备份',
    '备份不包含符号链接。',
    '备份内容与清单不一致。',
    '备份包含重复或无效路径。',
    '备份文件不完整或校验失败。',
    '备份条目格式不受支持。',
    '备份校验失败，恢复已取消，原媒体库保持不变。',
    '备份清单包含冲突路径。',
    '备份清单缺失或过大。',
    '备份清单过大。',
    '备份版本不受当前版本支持。',
    '备份资料目录无效。',
    '已有待完成的恢复。',
    '恢复已安排，请重新启动完成。',
    '恢复已开始，请重试恢复或回滚。',
    '恢复状态无效。',
    '数据库正在使用，请稍后再试。',
    '整库恢复完成。外部文件夹与 NAS 需要重新连接；原库回滚副本已保留。',
    '整库恢复已完成。',
    '无法保存恢复状态。',
    '无法写入所选位置。',
    '无法清除恢复状态。',
    '无法读取备份。',
    '校验备份',
    '这不是 Android 版厮磨的备份。iPhone 备份需要跨平台转换，当前不能直接恢复。',
    '媒体来源尚不可用，请重新关联文件或连接网络来源。',
    '新音频来源无法读取。',
    '无法取得音频播放权限，请稍后重试。',
    '资料恢复尚未完成。',
    '只能移除自定义分组。',
    '备份数据库结构与该版本不符，不能替换当前媒体库。',
    '作品内容已变化，请重新拖动。',
    '分类已变化，请重新拖动。',
    '排序条目不一致。',
    '请选择作品内音轨或附件。',
    '请选择个人音声中的音频。',
    '原音频已变化，请重新选择。',
    '新音频已变化，请重新选择。',
    '这个文件已被使用。',
    '这个替换操作已保存。',
    '「{#0}」不是当前可以读取的音频文件。',
    '当前安装包无法解码「{#0}」，请检查设备架构与音频格式。',
    '无法读取音频：{#0}',
    '音频格式无效：{#0}',
    '音频时长无效：{#0}',
    '音频没有完整采样帧：{#0}',
    '音频无法解码：{#0}',
    'WAV 文件不完整：{#0}',
    'WAV 没有完整采样帧：{#0}',
})
# Attachment preview and document parsing errors (Android.5).
reviewed.update({
    '放大',
    '缩小',
    '用本机应用查看完整文件',
    '当前无法打开视频预览，请等待资料操作完成后重试。',
    '无法取得视频播放权限，请稍后重试。',
    '无法读取视频。',
    '此视频的封装或编码不受系统支持，或文件已损坏。可重试，或通过导出按钮选择其他播放器。',
    '文档包含不安全的路径。',
    '文档过大，无法在 App 中打开。',
    '无法识别文档文字编码。',
    '无法读取电子书文字编码。',
    '无法读取附件。',
    '电子书包含不支持的 XML 声明。',
    '电子书包含外部章节。',
    '电子书包含重复文件。',
    '电子书单个文件超过 8 MB。',
    '电子书展开后超过 64 MB。',
    '电子书文件过多，无法在 App 中打开。',
    '电子书没有可阅读的章节。',
    '电子书目录文件不存在。',
    '电子书章节格式不受支持。',
    '电子书缺少内容目录。',
    '电子书缺少目录信息。',
    '电子书路径无效。',
    '这本电子书的正文已加密，无法在 App 中打开。',
    'RTF 二进制内容无效。',
    'RTF 内容过大。',
    'RTF 嵌套层次过多。',
    'RTF 文件不完整。',
    'RTF 文件超过 8 MB。',
    'RTF 转义不完整。',
    'RTF 转义无效。',
    '无法读取 RTF 文件。',
    '此 RTF 含有 Office 对象或 Windows 图元，App 内无法完整显示。可用本机兼容应用查看完整原文件。',
    '此 RTF 的部分插图损坏或过大，App 内无法显示。可用本机兼容应用查看完整原文件。',
})
reviewed.update({'分类名称已存在。', '分类已变化，请重新打开。'})
dynamic.update(reviewed)
for path in sorted((SOURCE / 'catalog').glob('*.kt')) + [SOURCE / 'ui' / 'CatalogScreen.kt']:
    dynamic.update(label for label in literals(path.read_text()) if "|" not in label)
required = keys | dynamic

def placeholders(value):
    return sorted(re.findall(r'\{#\d+\}|%(?:(?:\d+)\$)?(?:lld|ld|d|@|s|\.\d+f|f)', value))

report = {
    'date': '2026-12-27',
    'source': 'Android beta 6 / android.10-dev with per-track resume, NAS updates and subtitles',
    'scope': 'UI and MainActivity direct literal text() calls; literal labels and error fallbacks inside dynamic text(...) expressions; LocalImportKind, StatisticsModule and SubtitlePipContentStatus enum labels; explicitly reviewed recovery, PiP, image/cache, import, relink, PDF, attachment/document, subtitle export, ordering and backup errors, including the nine allowed runtime audio templates. Arbitrary runtime errors, database values, user content, and Android system UI are outside this lexical audit.',
    'directLiteralKeys': len(keys), 'dynamicLabelKeys': len(dynamic), 'requiredKeys': len(required),
    'dynamicLabels': sorted(dynamic), 'locales': {},
}
key_sets = []
for locale in LOCALES:
    original = json.loads((ASSETS / f'{locale}.json').read_text())
    android = json.loads((ASSETS / f'android-{locale}.json').read_text())
    merged = original | android
    mismatches = [key for key, value in android.items() if placeholders(key) != placeholders(value)]
    report['locales'][locale] = {'originalKeys': len(original), 'androidKeys': len(android),
        'missing': sorted(required - merged.keys()), 'placeholderMismatches': sorted(mismatches)}
    key_sets.append(set(android))
report['identicalOverrideKeySets'] = all(keys == key_sets[0] for keys in key_sets)
(ROOT / 'docs/UI_LOCALIZATION_AUDIT.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')
print(json.dumps({key: value for key, value in report.items() if key not in ('dynamicLabels', 'scope')}, ensure_ascii=False, indent=2))
if not report['identicalOverrideKeySets'] or any(locale['missing'] or locale['placeholderMismatches'] for locale in report['locales'].values()):
    raise SystemExit(1)
