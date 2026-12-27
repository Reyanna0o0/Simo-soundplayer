# Android のインストールと更新

> Simo Android 0.1.5 Beta 6 · `0.1.5-android.10-dev`（versionCode 10）· [リリースタグ `v0.1.5-android-beta.6`](https://github.com/Reyanna0o0/Simo-soundplayer/releases/tag/v0.1.5-android-beta.6)

**[APK をダウンロード](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/Simo-0.1.5-android.10-dev.apk)** · [対応ソース ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/simo-0.1.5-android-beta.6-source.zip) · [SHA256SUMS.txt](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/SHA256SUMS.txt)

[简体中文](../../INSTALL.md) · [繁體中文](../zh-Hant/INSTALL.md) · [English](../en/INSTALL.md) · [한국어](../ko/INSTALL.md)

端末内と NAS のトラックごとに再生位置を保存。作品の個別・一括更新、字幕と台本の自動照合に対応しました。作品カタログにはお気に入りフォルダの表紙と手動並べ替えを追加しました。**上書き更新の前にバックアップしてください。Android 実機での再生、実際の NAS への接続、アカウント同期は未検証です。**

完全更新は変更のある作品に印を付けます。作品カタログ → 作品 → 作品ファイルを更新で内容を確認して適用してください。データベース更新後のバックアップは旧版で復元できません。

下部の「作品一覧」から設定を開きます。購入済み作品を同期するか、SMB・WebDAV フォルダのみを選択できます。全体を再スキャンするとサブフォルダも対象になります。ログイン状態、購入一覧、インデックスはバックアップに含まれません。復元後に再接続してください。

Android 10 以降の ARM64 または ARMv7 スマートフォンが必要です。インストールするのは **APK** です。iOS の IPA やソース ZIP は Android に直接インストールできません。

1. [Simo-0.1.5-android.10-dev.apk](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/Simo-0.1.5-android.10-dev.apk)を取得し、[SHA256SUMS.txt](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-android-beta.6/SHA256SUMS.txt) の同名ファイルの SHA-256 と照合します。ソース ZIP はビルド用で、スマートフォンに直接インストールするファイルではありません。
2. スマートフォンのファイル管理アプリやダウンロード一覧で APK を開きます。必要に応じて、そのブラウザーまたはファイル管理アプリに「不明なアプリのインストール」を許可し、インストールに戻ります。
3. 同じ署名の Simo Android 開発版がある場合は上書き更新します。**先にアンインストールしないでください。** App 内のデータが削除されます。署名の不一致や更新失敗が表示された場合は、既存の App とエラー全文を残し、パッケージと署名を確認してください。
4. Simo を開き、原本を保管できるテスト音声で取り込み、再生、字幕、クリップを確認します。ファイルへのアクセスは Android の選択画面で許可し、ネットワーク接続先は設定から追加します。

このテスト APK は開発用デバッグ署名を使用し、そのままインストールできます。Apple Account、IPA の自己署名、Android Studio、PC のビルド環境は必要ありません。ソースからのビルドは[別の手順](../../BUILD.md)です。

## データとプラットフォームの違い

復元は **Android ライブラリ全体の置き換え**で、統合ではありません。現在の端末にしかないデータは先に別途バックアップしてください。Android バックアップには App 所有のメディア、画像、字幕、リスト、クリップ、再生記録と対応設定が含まれます。外部フォルダーや NAS の元音声は別に保管し、アクセス許可とパスワードは再設定します。**iOS の `.simobackup` を直接取り込み・復元することはできません。**

システムの選択画面、権限、通知、ピクチャ・イン・ピクチャは Android に従います。フォント、アイコン、ガラス表現は了承済みの近似です。AirPlay はなく、Android の Bluetooth、有線、システム出力を使います。空間効果は同系統の Depth Anything V2 Small モデルで端末内処理します。DOC/DOCX/MOBI は端末の対応アプリで開き、添付ファイルをアップロードしません。PDF は既存の内蔵リーダーを使い、ズームとページ内の読書位置の復元を維持します。文字選択・コピーは提供しません。RTF の本文、基本書式、一般的な PNG/JPEG 画像は App 内で表示します。特殊な Office オブジェクトや Windows メタファイルがある場合は明示的に案内し、端末の対応アプリで完全な元ファイルを開けます。ファイルはアップロードしません。

[ビルドと検証の記録](../../BUILD_REPORT.md)に自動チェック、チェックサム、署名情報を記載し、[リリースノート](../../RELEASE_NOTES.md)に機能と制限を説明します。Android 実機での再生、バックグラウンド/ロック画面、Bluetooth/NAS、システム PiP、空間効果の受け入れ確認は未完了です。不具合の報告には、端末、Android と APK のバージョン、再現手順、合成テストファイルでも再現するかを記載してください。
