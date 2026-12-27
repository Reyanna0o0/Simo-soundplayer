# Simo をダウンロード

[简体中文](../../DOWNLOAD.md) · [繁體中文](../zh-Hant/DOWNLOAD.md) · [English](../en/DOWNLOAD.md) · **日本語** · [한국어](../ko/DOWNLOAD.md)

**iOS 0.1.5 正式版 · build 67**

**[IPA をダウンロード](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-build67/simo-0.1.5-build67-unsigned.ipa)** · [更新内容](https://github.com/Reyanna0o0/Simo-soundplayer/releases/tag/v0.1.5-build67) · [ソース ZIP](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-build67/simo-0.1.5-build67-source.zip) · [チェックサム](https://github.com/Reyanna0o0/Simo-soundplayer/releases/download/v0.1.5-build67/simo-0.1.5-build67-unsigned.ipa.sha256)

IPA は自己署名が必要です。アプリを削除せずに同じ署名アカウントとアプリ ID で上書き更新してください。 更新前にライブラリ全体のバックアップを書き出し、別の場所に保管してください。旧版では更新後のライブラリやバックアップを読み込めない場合があります。

復元するとライブラリ全体が置き換わります。外部・NAS ファイルは別途保管し、移行後に再接続してください。実機間の全体復元は未検証です。

**iOS / iPadOS 18 以降**が必要です。Windows または Mac でダウンロードしてください。GitHub アカウントは不要です。

## 3 つの手順

1. **上でバージョンを選び、その IPA リンクをクリック**して、ダウンロードが終わるまで待ちます。
2. **選んだバージョンの `.ipa` ファイルを確認します**。「ダウンロード」フォルダを開くか、ブラウザのダウンロード一覧から「フォルダーに表示」「Finder に表示」を選んでください。
3. **署名してインストールします**。IPA を Sideloadly にドラッグし、[インストール手順](INSTALL.md)に従ってください。`unsigned` は未署名という意味で、インストール用ツールが署名を行います。

**すでにインストール済みの場合**は、同じ Apple Account、署名ツール、アプリ識別子で上書きしてください。**先に旧版を削除しないでください。**

## 困ったとき

| 状況 | 対処 |
| --- | --- |
| リンクを押しても反応しない・ダウンロードに失敗する | ブラウザの一覧を確認して再試行します。[リリースページ](https://github.com/Reyanna0o0/Simo-soundplayer/releases)の `Assets` から `.ipa` で終わるファイルを選ぶこともできます |
| ダウンロードしたファイルが見つからない | ブラウザのダウンロード一覧で「フォルダーに表示」「Finder に表示」を選びます |
| IPA をダブルクリックしてもインストールできない | Sideloadly にドラッグし、[インストール手順](INSTALL.md)を進めてください |
| スマートフォンにダウンロードしてしまった | この Sideloadly の手順にはパソコンが必要です。パソコンで同じリンクを開いてください |

解決しない場合は、端末とエラー内容を添えて[不具合を報告](https://github.com/Reyanna0o0/Simo-soundplayer/issues/new?template=bug-report.yml)してください。報告テンプレートは簡体字中国語です。

<details>
<summary>任意：ファイルの検証・ソースの取得</summary>

同じリリースから対応する `.ipa.sha256` をダウンロードし、IPA と同じフォルダで検証します。

</details>

## 旧版で取り込めなかったトラックを追加する

**先に作品を削除しないでください。** 更新後、**同じライブラリに、元の親フォルダをもう一度取り込み**、フォルダ全体を一つの作品として扱う設定を選びます。再スキャンで不足分を追加するため、元のフォルダとファイルを残してください。再関連付けは既存トラックのパスを変更する操作で、不足分は追加しません。ファイルを選び直したら新しいパスを確認し、最後に関連付けを確定して保存します。[詳細（簡体字中国語）](../../FIXES_FOLDER_VARIANTS_RELINK.md)
