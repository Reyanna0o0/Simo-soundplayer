# 下载厮磨安装包

**简体中文** · [繁體中文](i18n/zh-Hant/DOWNLOAD.md) · [English](i18n/en/DOWNLOAD.md) · [日本語](i18n/ja/DOWNLOAD.md) · [한국어](i18n/ko/DOWNLOAD.md)

| 0.1.4 正式版 · build 42 | 0.1.5 测试版 · build 41 |
| --- | --- |
| **[下载正式版 IPA](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.4-build42/simo-0.1.4-build42-unsigned.ipa)** | **[下载测试版 IPA](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-beta.3/simo-0.1.5-build41-unsigned.ipa)** |
| 修复通常版等内容版本漏导和重新关联选择回退。[更新说明](RELEASE_BUILD42.md) | 相同修复，以及既有 NAS 来源与整库备份／恢复。[更新说明与已知限制](RELEASE_BUILD41.md) |

测试版的恢复会替换当前整库，不合并作品；恢复前另存新机需要保留的资料。NAS 功能尚未真机实测，整库恢复仍待验收。测试版切回正式版的数据兼容性尚未验证。覆盖更新沿用原 Apple 账户、签名设置和应用标识，**不要先卸载旧版**。

适用于 **iOS / iPadOS 18 或更新版本**。在 Windows 或 Mac 电脑上下载，无需登录 GitHub。

**已导入作品有漏轨？** 更新后，在原媒体库重新导入**同一个原始父文件夹**，仍选「整个文件夹算一个作品」，补入遗漏音轨；**不要先删除作品**。重新关联只修改已有音轨路径，不补入漏轨。[修复判断与补漏步骤](FIXES_FOLDER_VARIANTS_RELINK.md)

## 三步完成

1. **点击上方下载链接**，等待浏览器显示下载完成。
2. **找到安装包**：打开电脑的「下载 / Downloads」文件夹，找到所选版本的 `.ipa` 文件。也可以在浏览器下载列表中点「在文件夹中显示」或「在访达中显示」。
3. **签名安装**：把 IPA 拖进 Sideloadly，按[安装教程](INSTALL.md#方式一sideloadlywindows--mac)完成。文件名中的 `unsigned` 表示还需要签名，由安装工具处理即可。

**已经装过厮磨？** 用原 Apple 账户、原签名工具和原应用标识覆盖安装，**不要先卸载旧版**。

## 遇到问题

| 情况 | 怎么做 |
| --- | --- |
| 点下载链接没反应或下载失败 | 查看浏览器下载列表并重试；也可打开[版本列表](https://github.com/Reyanna0o0/Simo-soundplayer/releases)，选择所需版本，在 `Assets`（附件）中点击以 `.ipa` 结尾的文件 |
| 找不到下载好的文件 | 打开浏览器下载列表，点文件旁的「在文件夹中显示」或「在访达中显示」 |
| 双击 IPA 无法安装 | 把它拖进 Sideloadly，再按[安装教程](INSTALL.md#方式一sideloadlywindows--mac)操作 |
| 下载到了手机上 | 这套 Sideloadly 安装步骤需要电脑；在电脑上打开同一个链接下载即可 |

需要进一步帮助时，可[反馈问题](https://github.com/Reyanna0o0/Simo-soundplayer/issues/new?template=bug-report.yml)，说明设备和报错文字。

<details>
<summary>可选：校验下载文件或获取源码</summary>

想核对文件完整性，可从所选的[版本页](https://github.com/Reyanna0o0/Simo-soundplayer/releases)下载同名 `.ipa.sha256`，按[文件校验说明](INSTALL.md#可选核对下载文件)操作。源码 ZIP、许可和构建信息也保留在版本页，普通安装只需 IPA。

</details>
