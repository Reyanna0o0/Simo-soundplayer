# 0.1.5 测试版 · build 39：选图与台本界面更新

发行标签 `v0.1.5-beta.2`，App 内版本 `0.1.5 (39)`。这是包含 NAS 与整库备份功能的**测试版**；[0.1.4 / build 40 正式版](https://github.com/Reyanna0o0/Simo-soundplayer/releases/tag/v0.1.4-build40) 同步提供下列三项修正，不含 NAS 与整库备份功能。两版均支持 iOS / iPadOS 18 起，需自行签名安装。

**NAS 功能尚未真机实测；真机整库备份／恢复也未完成验收。** 核心和模拟器检查、安装完成均不能替代这两项验收。

## 本次更新

- **文件选图**：修正从「文件」选图后结果可能在窗口关闭时丢失的处理。成功后继续裁剪与编辑草稿流程；取消保留原图，读取失败显示原因。
- **从作品内选择**：封面、头像和通话背景可从已登记的作品封面及附件选择；封面／头像仅图片，背景允许图片或视频。资料仍需在编辑页点「保存」后生效，原素材不被移动或修改。准备较大文件时点取消，会立即停止接受迟到的选择结果。
- **台本与字幕**：「更多」一级提供编辑入口；无轴台本与有轴字幕使用相同文字布局。无轴台本继续手动滚动并记住阅读位置，不跟随音频、不点按跳播，也不自动生成时间轴。

## 下载与覆盖更新

- [测试版 IPA](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-beta.2/simo-0.1.5-build39-unsigned.ipa)
- [IPA SHA-256](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-beta.2/simo-0.1.5-build39-unsigned.ipa.sha256)
- [对应源码 ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-beta.2/simo-0.1.5-build39-source.zip)

沿用原 Apple 账户、签名设置与应用标识覆盖安装，**不要先卸载原 App**。IPA 不含用户媒体库、备份或个人签名。精确源码提交、SHA-256 和构建信息以同版附件为准。

发布包补充了准备作品素材时的取消处理并重新构建，与本轮较早安装到维护者手机的候选 build 39 不是同一份 IPA；已经使用早期候选包的用户可用本页附件覆盖更新。

## 验证边界

此前 build 39 候选的核心检查 3,755 项、文件选择状态检查 13 项、作品素材复制与清理检查 8 项通过，独立模拟器 Photos 打开／取消返回编辑器通过。Files 的模拟器文件提供器导航未完成，不能记为「选图 → 裁剪 → 保存」端到端通过。新增入口仍需真实文件提供器与手机操作验收。[逐项判断与检查范围](FIXES_BUILD39.md)

本轮较早的候选 build 39 已覆盖安装到一台 iPhone，设备系统确认版本号；随后电脑自动启动请求被 iOS 签名／信任检查拦截，尚无本轮成功启动和新增功能完整真机验收结论。

最终发布代码的 iPhoneOS Release 构建通过；文件选择状态 13 项、作品素材复制／清理 8 项重跑通过。核心实现未变，沿用上述 3,755 项检查记录。

NAS 的既有自动化与模拟器证据仍属于 [build 38 验证记录](NAS_BACKUP_VALIDATION.md)，没有新增家庭 NAS、真机后台／锁屏、Wi-Fi 断连或大库恢复结论。限速 HTTP 夹具中 M4A 首播等待约 18 秒；WAV 仅覆盖 PCM 48 kHz / 16-bit / stereo。功能范围与限制见 [NAS 操作说明](NAS_AND_BACKUP.md)。

整库恢复会**替换当前资料库，不合并**；外部文件夹与 NAS 音频不复制，恢复后需重新关联／连接。测试版切回正式版的数据兼容性尚未验证，正式版无法还原测试版的整库备份。[五语换机步骤](MIGRATION.md) · [安装方法](INSTALL.md)

## Other languages

- **繁體中文**：0.1.5（39）測試版修正檔案選圖，新增作品內素材選擇，統一台本與字幕的文字及編輯入口。NAS 尚未真機實測，整庫還原未完成真機驗收。還原會取代目前資料庫；測試版切回穩定版的資料相容性未驗證。
- **English**: Beta 0.1.5 (39) fixes file-image selection, adds selection from registered work assets, and aligns script/subtitle layout and edit access. NAS use on physical devices and full-library restore acceptance remain unverified. Restore replaces the current library. Downgrading to stable has not been validated.
- **日本語**：0.1.5（39）ベータ版はファイル画像選択、作品内素材の選択、台本と字幕の表示・編集項目を改善しました。NAS の実機テストと実機での全体復元確認は未完了です。復元は現在のライブラリを置き換えます。安定版へ戻す際のデータ互換性は未検証です。
- **한국어**: 0.1.5(39) 베타는 파일 이미지 선택을 수정하고 작품 내 자료 선택 및 대본·자막 화면과 편집 메뉴를 개선합니다. NAS 실제 기기 테스트와 전체 라이브러리 복원 검증은 미완료입니다. 복원은 현재 라이브러리를 교체하며, 안정판으로 되돌릴 때의 데이터 호환성은 검증되지 않았습니다.
