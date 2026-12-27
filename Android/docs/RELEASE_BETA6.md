# 厮磨 Android 0.1.5 Beta 6

**这是 Android 测试版，仍待真机验证。** 适用于 Android 10 及以上的 ARM64 / ARMv7 手机，版本为 `0.1.5-android.10-dev`，versionCode 10。

[下载 APK](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/Simo-0.1.5-android.10-dev.apk) · [安装与更新](https://github.com/Reyanna0o0/Simo-soundplayer/blob/v0.1.5-android-beta.6/Android/docs/INSTALL.md) · [构建与验证记录](https://github.com/Reyanna0o0/Simo-soundplayer/blob/v0.1.5-android-beta.6/Android/docs/BUILD_REPORT.md) · [校验值](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/SHA256SUMS.txt)

**更新前请先导出整库备份并另存，保留 NAS 和外部文件原件。** APK 沿用 Beta 5 的开发签名，可尝试覆盖更新。请保留原 App，遇到签名冲突时先停下检查。资料库从版本 28 升至 30，旧版无法直接读取新版备份。Android 和 iOS 的整库备份仍不互通。

## 播放与续播

- 本地和 NAS 音轨分别保存进度。暂停时拖动进度条，松手就记录目标位置。切回上一首时优先使用刚保存的位置。
- 在应用内和系统媒体控制中，「上一首」按队列后退，取消播放超过 3 秒就从头播放的行为。未开启列表循环时，队首保持原位。
- 沿用续播规则，进度不足 5 秒或已进入最后 10 秒的音轨会从头播放。升级时迁移仍存在的有效进度，已被旧版覆盖的历史位置无法找回。
- NAS 开始播放或跳转时先读取较小的数据块。遇到暂时断线或读取超时，可重新打开连接并从原位置重读一次。文件版本有变化时仍会中止。播放器已就绪却长时间不走时尝试恢复，暂停或正常缓冲期间不会强制启动。

## 更新已有 NAS 作品

1. **单部更新**　在媒体库打开作品，进入「作品菜单 → 更新作品内容」，查看新增音轨、特典、字幕和附件变化。
2. **批量更新**　在 NAS 作品索引执行「完整刷新」。回到「作品目录 → 作品」，使用「更新作品内容」，也可在 NAS 来源菜单里只查看该来源。按需勾选，点「核对所选作品」，展开查看文件路径，再点「应用更新」。
3. **核对结果**　媒体库和作品目录显示「有更新」或「待核对」。同名音频有变化、文件缺失或归属冲突时，原记录会保留。用户主动移除的文件不会重新补入。预览后目录再变动时，请重新核对。

更新按原始来源和文件夹识别，保留手动分组、顺序、续播点和字幕选择。只写入厮磨的媒体库，NAS 保持只读。适用于已关联目录的 SMB 或 WebDAV 作品。快速索引与检查新增不会重查旧作品。批量更新逐部保存，取消时已完成的部分保留。

## 字幕、台本和目录

- NAS 作品入库或更新后，在后台尝试匹配 VTT 等字幕以及 PDF、TXT、Markdown 台本。选择「本篇」后仍参考原始目录。旧作品打开详情时可补配，作品菜单也提供「重新匹配字幕和台本」。
- 成功挂载的字幕从详情分组中收起，仍可在「作品文件」浏览。未匹配、读取失败或与手动编辑冲突的文件保留在附件中。不会自动覆写手动修改的字幕。
- 索引只读取目录。入库后会按需读取匹配所需的附件，自动处理限已知大小的文本或字幕 4 MiB 以内、PDF 16 MiB 以内。较大的文件仍可在作品文件中查找。降低了长 PDF 提取时的内存占用。
- 声优和社团可以手动调整顺序，作品目录与媒体库共用排序。收藏夹按当前范围显示封面和作品数，已合并的版本在同一收藏夹内只计一次。

## 验证范围

使用本机 Android 测试环境、临时资料库和本机 WebDAV 服务验证升级、续播、字幕和更新流程。网络重连、时钟停滞等场景有独立测试。真实 Android 手机上的安装、出声、后台播放、耳机按键、实际 SMB 或 WebDAV 网络表现、官网登录和已购同步仍待验证。

[真机验收清单](https://github.com/Reyanna0o0/Simo-soundplayer/blob/v0.1.5-android-beta.6/Android/docs/DEVICE_ACCEPTANCE.md) · [Beta 5 的账号与目录说明](https://github.com/Reyanna0o0/Simo-soundplayer/blob/v0.1.5-android-beta.5/Android/docs/RELEASE_BETA5.md)
