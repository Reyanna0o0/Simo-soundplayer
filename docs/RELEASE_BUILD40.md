# 0.1.4 正式版 · build 40：选图与台本编辑修正

发行标签 `v0.1.4-build40`，App 内版本 `0.1.4 (40)`。本版从 [0.1.4 / build 37 正式版](https://github.com/Reyanna0o0/Simo-soundplayer/releases/tag/v0.1.4) 移植下列三项修正，**不包含 NAS、网络来源或整库备份／恢复功能**。这些功能继续在 [0.1.5 / build 39 测试版](https://github.com/Reyanna0o0/Simo-soundplayer/releases/tag/v0.1.5-beta.2) 中提供，尚未完成真机验收。

保留外放保护、后台暂停策略、米白默认、五种界面语言和普通字号版式。支持 iOS / iPadOS 18 起，需自行签名安装。

## 本次更新

- **文件选图**：修正从「文件」选图后结果可能在窗口关闭时丢失的处理。成功后继续裁剪与编辑草稿流程；取消保留原图，读取失败显示原因。
- **从作品内选择**：封面、头像和通话背景可从已登记的作品封面及附件选择；封面／头像仅图片，背景允许图片或视频。资料仍需在编辑页点「保存」后生效，原素材不被移动或修改。准备较大文件时点取消，会立即停止接受迟到的选择结果。
- **台本与字幕**：「更多」一级提供编辑入口；无轴台本与有轴字幕使用相同文字布局。无轴台本继续手动滚动并记住阅读位置，不跟随音频、不点按跳播，也不自动生成时间轴。

## 下载与更新

- [正式版 IPA](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.4-build40/simo-0.1.4-build40-unsigned.ipa)
- [IPA SHA-256](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.4-build40/simo-0.1.4-build40-unsigned.ipa.sha256)
- [对应源码 ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.4-build40/simo-0.1.4-build40-source.zip)

从此前正式版更新时，沿用原 Apple 账户、签名设置和应用标识覆盖安装，**不要先卸载原 App**。本次构建号为 40，App 版本保留为 0.1.4；精确源码提交、校验值与工具链见同版附件。IPA 不含个人媒体或签名。

已经使用 0.1.5 测试版的用户请注意：切回本正式版的数据兼容性尚未验证，且本版不能读取测试版的整库备份。build 40 的编号更大不表示包含 NAS 功能。

## 验证范围

本版将上述界面和选择流程修正移植到正式版代码，不把测试版的 NAS 代码或验证结论带入正式版。新增功能仍需真实文件提供器、文件选图到裁剪保存的完整流程以及手机触控操作验收；此前 build 37 的手动验收不能代替本轮验收。

本次正式版核心 3,755 项、文件选择状态 13 项、作品素材复制／清理 8 项检查通过；资源检查覆盖 320 个文件、3 份许可，1,383 个文案键覆盖五种语言。iPhoneOS Release 构建通过，工程不包含 NAS / AMSMB2 依赖。这些结果不等同于新增功能的真机操作验收。

[安装与更新](INSTALL.md) · [使用说明](USAGE.md) · [详细发布记录](RELEASE_STATUS.md)

## Other languages

- **繁體中文**：0.1.4（40）正式版同步檔案選圖修正、作品內素材選擇及台本／字幕介面調整，不包含 NAS 或整庫備份。沿用原簽名身分覆蓋更新；測試版降回正式版的資料相容性未驗證。
- **English**: Stable 0.1.4 (40) receives the file-image fix, selection from work assets, and script/subtitle interface updates. It does not include NAS or full-library backup. Update existing stable installations with the same signing identity; beta-to-stable data compatibility remains unverified.
- **日本語**：安定版 0.1.4（40）に画像選択の修正、作品内素材の選択、台本・字幕画面の改善を反映しました。NAS と全体バックアップは含みません。同じ署名 ID で上書き更新してください。ベータ版から戻す際の互換性は未検証です。
- **한국어**: 안정판 0.1.4(40)에 파일 이미지 선택 수정, 작품 내 자료 선택, 대본·자막 화면 개선을 반영했습니다. NAS와 전체 라이브러리 백업은 포함하지 않습니다. 기존 서명 정보로 덮어써 업데이트하며, 베타판에서 돌아올 때의 데이터 호환성은 미검증입니다.
