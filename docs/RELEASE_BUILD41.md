# 0.1.5 测试版 · build 41：通常版漏导与重新关联修复

2026-11-30，发行标签 `v0.1.5-beta.3`，App 内版本 `0.1.5 (41)`。这是 Pre-release，在 build 39 基础上修复导入与重新关联问题，保留既有 NAS 与整库备份／恢复功能。**NAS 尚未真机实测，真机整库恢复也未完成验收。**

## 本次更新

两项反馈均认可为功能 Bug：

- **通常版漏导**：把整个父文件夹作为一个作品时，内容不同的通常版、SEなし、特典目录不应被同名归并。现在保留内容目录与文件名身份，分别收录各版本；纯 WAV／MP3 格式镜像仍按原编码选项处理。
- **重新关联选择回退**：选择通常版音轨返回列表后，旧目录加载任务曾重新预选 SEなし 路径，覆盖手动选择。现在返回时保留选择，确认关联后才保存；取消不保存。

## 已导入作品补回漏轨

**不要先删除作品。** 更新后，在**原媒体库重新导入同一个原始父文件夹**，仍选择「整个文件夹算一个作品」。匹配原来源后重新扫描，补入之前漏掉的通常版；继续保留原目录和全部原文件。

「重新关联」只改变已有音轨／附件的路径，**不会补入漏掉的音轨**。需要替换已有音轨文件时，选取后返回配对列表，核对「关联到」的新路径，再点「确认关联」。

## 下载与覆盖更新

- [测试版 IPA](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-beta.3/simo-0.1.5-build41-unsigned.ipa)
- [IPA SHA-256](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-beta.3/simo-0.1.5-build41-unsigned.ipa.sha256)
- [对应源码 ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-beta.3/simo-0.1.5-build41-source.zip)

支持 iOS / iPadOS 18 起，需要自行签名。沿用原 Apple 账户、签名设置及应用标识覆盖安装，**不要先卸载 App**。

本次直接发布已验证的候选 IPA，不重新打包。IPA 构建提交为 `23c5f8f1f49c6d098831aac07ea6c16eabc433c9`；发行 tag 在此基础上仅追加发布文档，产品代码不变。同版构建 JSON、SHA-256 与源码 ZIP 随 Release 提供。

## 验证范围

- 两条功能线分别完成核心检查：各 **3,770 项通过、0 失败**；独立导入回归 **49 个用例与 3 个风险探针通过**，关联加载会话 **7 项通过**。
- 真实 SwiftUI 导航对照复现旧版选择返回后恢复 SEなし，修复版 **4/4 流程通过**。使用实际关联页面源码、合成目录与 Store／模型替身，并非完整 App 的真机端到端验收。
- 独立真实 SQLite 检查确认：旧作品重新扫描补入通常版后，既有音轨 ID、自定义分组、作品名、播放进度、字幕、阅读位置、播放列表和统计保留。
- 两版 iPhoneOS Release 构建与 IPA 完整性、版本、源码绑定、无签名和构建路径检查通过。
- **本轮未操作用户真机或真实作品**；系统文件授权与用户原目录的完整流程仍需手动复测。NAS 仍未真机实测，整库恢复验收状态不变。

[两项问题的判断、原因与补漏步骤](FIXES_FOLDER_VARIANTS_RELINK.md) · [完整发布记录](RELEASE_STATUS.md) · [安装方法](INSTALL.md)

不需要 NAS 的用户可选 [0.1.4 / build 42 正式版](RELEASE_BUILD42.md)，包含相同修复。整库恢复会**替换当前库，不合并**；外部文件夹与 NAS 音频仍需重新关联／连接。测试版切回正式版的数据兼容性尚未验证。[NAS 范围与限制](NAS_AND_BACKUP.md) · [换机步骤](MIGRATION.md)

## Other languages

- **繁體中文**：本版修正通常版／SEなし 等內容版本漏匯，以及重新關聯返回後選擇被覆蓋。補回漏軌時，在原媒體庫重新匯入同一個原始父資料夾，仍視為一個作品；不要先刪除作品。重新關聯只改已有音軌的路徑。
- **English**: Fixes omitted content editions and relink choices reverting on return. To recover missing tracks, re-import the same original parent folder into the same library as one work; do not delete the existing work first. Relinking changes existing track paths only.
- **日本語**：通常版・SEなし などの取り込み漏れと、再関連付けで選んだファイルが元に戻る問題を修正しました。不足分は、元の親フォルダを同じライブラリへ一つの作品として再取り込みしてください。先に作品を削除しないでください。再関連付けは既存トラックのパスのみ変更します。
- **한국어**: 일반판·SEなし 등의 트랙 누락과 재연결 선택이 되돌아가는 문제를 수정했습니다. 누락된 트랙은 같은 라이브러리에 원래 상위 폴더를 하나의 작품으로 다시 가져와 추가하세요. 작품을 먼저 삭제하지 마세요. 재연결은 기존 트랙의 경로만 변경합니다.

**NAS / restore:** 尚未真機驗收 · Not yet validated on physical devices · 実機での確認は未完了 · 실제 기기 검증 미완료.
