# 厮磨 iOS 0.1.5 · 统一正式版（build 60）

原普通版与 NAS 测试版现在共用一个安装包，适用于 iOS / iPadOS 18 及以上。

## 从哪里开始

1. 在「作品目录」右上角切换范围。媒体库、NAS 和 DLsite 已购可以分别查看。按作品编号核对来源后，可把已有文件加入媒体库。只同步购买记录不会下载音频。缺少有效资料的编号单列待核实。
2. 在设置里按需连接 DLsite。关联后可使用官网资料和封面，手动修改优先。编辑作品时可恢复官网资料。封面缓存可以开关并调整上限。
3. 连接 SMB 或 WebDAV 后选定作品目录。新增作品放在同一层时用「检查新增」。旧作品改变目录结构或要补扫附件时用「完整刷新」。快速索引只读取当前层，深层音轨要另行核对。管理权限默认只读。
4. 入库时选择本篇，其他版本按文件夹分组。在详情页点分组名折叠或展开，点「作品文件」逐层找插图、台本和翻译。加大了分组图标，长标题可换行，数量和操作按钮留有独立空间。文件能在列表里找到，能否预览还取决于格式。
5. 支持匹配 PDF、TXT 和 Markdown 台本。可按顺序点选音轨，核对同一台词的不同版本后再应用。媒体库增加购买和更新日期排序。播放与拖动进度时优先读取音频，网络摘选和导出需要先取得所需音频。

## 安装与保留资料

下载 [未签名 IPA](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5/simo-0.1.5-build60-unsigned.ipa)，使用自己的账户签名。已有安装请先备份，沿用原签名账户和应用标识覆盖更新，保留旧 App。恢复整库会替换当前资料。外部和 NAS 媒体需要另存并重新授权或连接。请避免降级。

[安装教程](https://github.com/Reyanna0o0/Simo-soundplayer/blob/v0.1.5/docs/INSTALL.md) · [从源码构建](https://github.com/Reyanna0o0/Simo-soundplayer/blob/v0.1.5/docs/BUILD.md) · [授权条款](https://github.com/Reyanna0o0/Simo-soundplayer/blob/v0.1.5/LICENSE)

## 本次验证

核心自检通过 4,004 项。另检查了备份、目录与文件访问，使用模拟器验证长标题、大字号和折叠交互。开发签名版已在 iPhone 原位更新并启动。未在本轮重跑实际账号同步、家庭 NAS 全流程或双机整库恢复。6 项需本机 SMB 测试服务的用例跳过。

**English** · The stable iOS app now combines local playback, NAS and the work catalog. Self-sign the unsigned IPA and update in place. Back up before restoring, as restore replaces the library.
