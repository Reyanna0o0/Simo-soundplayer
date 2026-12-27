# Android installation and updates

> Simo Android 0.1.5 Beta 6 · `0.1.5-android.10-dev` (versionCode 10) · [Release tag `v0.1.5-android-beta.6`](https://github.com/Reyanna0o0/Simo-soundplayer/releases/tag/v0.1.5-android-beta.6)

**[Download APK](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/Simo-0.1.5-android.10-dev.apk)** · [Corresponding source ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/simo-0.1.5-android-beta.6-source.zip) · [SHA256SUMS.txt](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/SHA256SUMS.txt)

[简体中文](../../INSTALL.md) · [繁體中文](../zh-Hant/INSTALL.md) · [日本語](../ja/INSTALL.md) · [한국어](../ko/INSTALL.md)

Resume individual tracks on your device or NAS, update one work or several at once, and match subtitles and scripts automatically. The catalog now supports folder covers and manual ordering. **Back up before updating in place. Playback, NAS access and account sync still need testing on a physical Android device.**

A full refresh flags changes. Go to Catalog → Works → Update work files to review and apply them. Earlier versions cannot restore backups created after this database upgrade.

Open Catalog → Catalog settings. Sync purchases or choose an SMB or WebDAV folder independently. Full refresh checks subfolders. After restoring a backup, sign in and rebuild the index. Sessions, the purchase list and the index stay on the original device.

Requires Android 10 or newer on an ARM64 or ARMv7 phone. Install the **APK**, not an iOS IPA or a source ZIP.

1. Download [Simo-0.1.5-android.10-dev.apk](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/Simo-0.1.5-android.10-dev.apk) and compare its SHA-256 with the matching filename in [SHA256SUMS.txt](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/SHA256SUMS.txt). The source ZIP is for building the app, not for direct installation on a phone.
2. Open the APK in your phone’s file manager or Downloads. If prompted, allow that browser or file manager to install unknown apps, then return to installation.
3. Update an existing Simo Android development build in place when it has the same signing identity. **Do not uninstall first:** uninstalling removes app-owned data. If Android reports a signature mismatch or refuses the update, keep the existing app and the complete error message while checking the package and signing identity.
4. Open Simo and check import, playback, subtitles and clips using a test audio file whose original you can retain. Grant file access through Android’s picker; add network sources separately in Settings.

This test APK uses a development/debug signing key and is ready to install. No Apple account, IPA signing tool, Android Studio or desktop build environment is needed. Building from source is a separate workflow; see the [build guide](../../BUILD.md).

## Data and platform differences

A restore **replaces the entire Android library; it does not merge libraries**. Save a separate backup of data unique to the current phone first. Android backups include app-owned media, artwork, subtitles, lists, clips, listening records and supported settings. Keep external-folder and NAS audio separately, and reconnect files, permissions and passwords. **iOS `.simobackup` files cannot be imported or restored directly.**

Android controls system pickers, permission dialogs, notifications and picture-in-picture. Fonts, icons and glass effects use the accepted visual approximations. AirPlay is not included; use Android Bluetooth, wired and system outputs. Spatial artwork uses a local model from the same Depth Anything V2 Small family. DOC/DOCX/MOBI open through compatible apps on the phone without uploading attachments. PDF keeps the existing built-in reader, with zoom and restoration of the reading position within a page; text selection and copying are not included. RTF text, basic formatting and common PNG/JPEG images display in the app. Special Office objects or Windows metafiles produce an explicit notice, with an option to open the complete original file in a compatible app on the phone. Files are not uploaded.

The [build and validation report](../../BUILD_REPORT.md) records automated checks, checksums and signing information; the [release notes](../../RELEASE_NOTES.md) describe features and limits. Physical Android acceptance testing of playback, background/lock-screen behavior, Bluetooth/NAS, system picture-in-picture and spatial effects remains incomplete. For feedback, include the phone model, Android version, APK version, reproduction steps, and whether a synthetic test file reproduces the issue.
