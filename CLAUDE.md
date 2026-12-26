# CLAUDE.md

このリポジトリではAndroidのpdf閲覧アプリ開発をしています。

ステートレスであり、徹底的にユーザーデータを破棄し続けることを設計思想とします。
キャッシュさえもなるべく作成せず、自動で生成されたものについてはこまめに削除します。

プロジェクトルートで`build.sh`を実行するとビルド&インストールできます。
スクリプトは対話式で2回入力を求めるため、Claudeが実行する場合は以下のコマンドを使う：

```bash
echo -e "d\nn" | bash build.sh
```

- 1回目 `d/r/c` → `d`（debugビルド）
- 2回目 `y/n` → `n`（インストールはしない、端末がつながっていないことが多いため）
- インストールは手動で行う

## コミット

- 区切りのよいところで、確認を待たずにこまめにコミットしてよい
- 大きなファイルが含まれるときなど、特殊な場合だけは先に確認する

- パスワードや鍵は決してコミットしない（`signing/` の中身に限らず、`.claude/settings.json` の許可ルールやスクリプトに書かれたコマンドも含む）
- クローン直後に `./dev-init.sh` を実行する（コミットメッセージを Conventional Commits 形式に限定するフックが有効になる）

## テスト

- 自動テストはなるべく入れる
- 次の場合はユーザーに確認する: 意図した仕様が不明確なとき、テストの実行時間が非常に長いとき
- 実行: `./gradlew :app:testDebugUnitTest`
- 実機でしか確認できず、すぐに確認できない項目は `TODO.md` に書く

---

## リリースビルドと署名

### 署名設定ファイル（`signing/` 配下、gitignore済み）
- `signing/keystore.properties` - パスワード・エイリアス記載（コミット不可）
- `signing/android-stateless-pdf-viewer.jks` - キーストア本体（コミット不可）
  - エイリアス: `my-key-alias`
  - `keystore.properties` の `storeFile` は rootProject 基準の相対パスで記載

### リリースビルド
```bash
echo -e "r\nn" | bash build.sh
```
出力先: `app/build/outputs/apk/release/app-release.apk`

### 注意
- debugビルドのAPKが端末に入っている状態でリリースビルドをインストールしようとすると `INSTALL_FAILED_UPDATE_INCOMPATIBLE` エラーが出る
- 一度アンインストールしてから入れ直す: `adb uninstall boem.dev.statelesspdfviewer`

---

## 実装済み内容

### アーキテクチャ

- **言語**: Kotlin
- **PDF表示**: Android組み込みの `android.graphics.pdf.PdfRenderer`（外部ライブラリ不使用、キャッシュ生成なし）
- **テキスト検索・選択・復号**: `com.tom-roush:pdfbox-android:2.0.27.0`（Maven Central）
- **ページ表示**: `RecyclerView` + `LinearLayoutManager`（縦スクロール。横に動くのは拡大中だけ）
- **非同期処理**: Kotlinコルーチン（`lifecycleScope` + `Dispatchers.Default`）

### ファイル構成

- `MainActivity.kt` - メニュー、検索・ページナビ UI、パスワード入力、ライフサイクル管理
- `PdfViewModel.kt` - PDFの読み込み・復号、テキスト抽出と検索。画面回転をまたいで保持
- `InMemoryFileDescriptor.kt` - 復号結果を `PdfRenderer` に渡すためのメモリ上のFD
- `PageText.kt` - 文字位置・単語選択・座標変換（Android非依存、`PageTextTest.kt` でテスト）
- `PageTextExtractor.kt` - pdfboxから1ページ分の文字と位置を取り出す
- `PageLink.kt` - 本文中のURL検出とリンクの当たり判定
- `ZoomRecyclerView.kt` - 拡大と横移動
- `DetailRenderer.kt` - 拡大時の部分描画
- `FastScrollBar.kt` / `ScrollAids.kt` - 2段階スクロールバーとページ番号表示
- `ViewMath.kt` - ズーム・スクロール位置の計算（`ViewMathTest.kt` でテスト）
- `LinkPopup.kt` - リンクの「Jump to …」ポップアップ
- `PdfDecryption.kt` - パスワード付きPDFの復号（抽出とあわせて `PdfBoxTest.kt` でテスト）
- `PdfPageImageView.kt` - ページ画像。ハイライトとハンドルの描画、ジェスチャ
- `SelectionController.kt` - 選択状態とコピー等のフローティングメニュー
- `PdfPageAdapter.kt` - RecyclerViewアダプター。ページをビットマップとしてレンダリング
- `res/layout/activity_main.xml` - ツールバー＋検索バー＋ページバー＋RecyclerView
- `res/layout/item_pdf_page.xml` - 1ページ分のViewHolder
- `res/menu/main_menu.xml` - ハンバーガーアイコン（`ic_menu`）1つ
- `res/menu/popup_menu.xml` - ポップアップの Search / Page 項目

### メニュー構造

ツールバー右上のハンバーガーアイコン（三本線）を押すとポップアップが出る：
- **Search** → テキスト検索バーを開く（PageバーはClose）
- **Page** → ページナビゲーションバーを開く（SearchバーはClose）
- 開いているバーは、同じ項目をもう一度選ぶか「戻る」で閉じる（テキスト選択中の「戻る」は選択解除が先）

### パスワード付きPDF

- `PdfRenderer` が `SecurityException` を投げたらパスワード入力ダイアログを出す（キャンセルで終了）
- pdfboxでメモリ上に復号し、`StorageManager.openProxyFileDescriptor` で `PdfRenderer` に渡す。**平文はディスクに書かない**
- パスワードは保存しない（自動入力・状態保存の対象外）。復号結果は `PdfViewModel` がメモリにだけ持つ
- 大きな暗号化PDFはメモリ不足で開けないことがある

### テキスト選択

- 長押しで単語を選択、ハンドル（または長押しのままドラッグ）で範囲変更、Copy / Select all
- 選択中の「戻る」は選択解除。Android 16（API 36）以降は戻るキーが届かないため `OnBackPressedCallback` で受け、15以前はフローティングメニューの標準動作に任せる
- 選択は1ページ内のみ。縦書きは真下に詰めて続く文字を列とみなす（`joinVerticalRuns`）。ルビや縦中横のある組版では崩れることがある。画像だけのPDFは選択不可

### URLリンク

- 対象はPDFの埋め込みリンク（URL・文書内ジャンプ）と、本文中の `http://` `https://` `www.` で始まるURL。外へ開くのは http / https / mailto のみ
- タップしても直接は開かず、「Jump to …」のポップアップを出し、それを押したら移動する
- http / https はOSに依頼して既定ブラウザで開く（リンク先の専用アプリには渡さない）。文書内ジャンプはアプリ内で該当ページの先頭へ
- ポップアップは外側に触れる・スクロール・「戻る」で消える。閉じるためのタップが別のリンク上でも、次は出さない（もう一度タップ）
- 本文中のURLが行をまたぐと1行目までになる

### ズームとスクロール

- ピンチ、ダブルタップ（1倍⇔2.5倍）で拡大。最大5倍。横に動かせるのは拡大中だけ
- 拡大中は見えている部分だけを表示解像度で描き直して重ねる（`DetailRenderer.kt`）
- スクロールバーは誤操作防止の2段階。右端の帯をタップすると3秒だけ現れ、その間につまみを引くと動かせる。普段は非表示で触れない
- スクロール中は下中央に「3 / 42」を出し、止まると消える

### テキスト検索バー

- pdfbox-androidでページごとにテキスト抽出し、キーワードを含むページ番号リストを返す
- 前/次ボタンで該当ページに `LinearLayoutManager.scrollToPositionWithOffset()` でジャンプ
- 該当箇所を黄色で塗り、ページ内の最初の該当箇所まで移動する（前/次はページ単位）
- 検索結果カウント表示（例: `1 / 3 ページ`）、前/次ボタンの有効/無効も連動
- 検索トリガー: `IME_ACTION_SEARCH` / `IME_ACTION_DONE` / Enterキーすべて対応
- 検索はIOスレッドで実行、キャンセル可能（`Job`管理）

### ページナビゲーションバー

- 左側: ページ番号入力欄（数字入力→Enterで直接ジャンプ）
- 右側: `/ 42` のような総ページ数表示
- 上下矢印ボタンで1ページずつ移動（ボタン押下時に現在表示位置を取得して基準にする）

### スクロール余白

RecyclerViewの下部に `画面高さ / 3` のpaddingを追加（`clipToPadding=false`）。
最終ページが見切れないようにするため。

### アプリアイコン

ベクタ画像（`ic_launcher_foreground.xml` / `ic_launcher_background.xml`）。
- 背景: 濃いインディゴ（`#1A237E`）
- 前景: 白いドキュメント（右上折り返し角）＋グレーのテキスト行＋ゴールドの虫眼鏡

### ランチャーからの起動

- 案内文と「ファイルを開く」ボタンを出し、システムのファイルピッカーで選ぶ
- 選んだPDFは `ACTION_VIEW` で自分自身を起動して開き（外部から開いた場合と同じタスク扱い）、ボタンの画面は閉じる
- 読み取り権限は永続化しない

### 外部アプリからの呼び出し

`AndroidManifest.xml` に `ACTION_VIEW` + `application/pdf` のintent-filterを設定済み。
ファイルマネージャーなどからPDFを選ぶとこのアプリで開ける。

### タスク管理（マルチウィンドウ）

- `android:documentLaunchMode="intoExisting"` によりPDFごとに別タスクとして扱われる
  - ファイルマネージャーから新しいPDFを開く → 新しいタスク（ウィンドウ）を作成し、既存タスクは残す
  - 同じPDFを再度開く → 既存タスクを前面に呼び出す（重複タスクは作らない）
- Homeボタン・他アプリへの切り替えではタスクを破棄しない（タスク一覧に残り続け、開いていたページからそのまま再開できる）
  - そのため `android:noHistory` / `android:excludeFromRecents` は付与していない
  - 戻るボタンでルートActivityがfinishした場合は、Android標準の挙動としてタスクは自動的に一覧から消える

### ステートレス設計の実装箇所

- `android:allowBackup="false"` でバックアップ無効
- `PdfViewModel.onCleared()`（Activityが本当に終了するタイミング）で `PdfRenderer` と pdfbox の文書をクローズ
- `onDestroy()` で `cacheDir` / `externalCacheDir` を全削除
  - Homeボタン等での一時退避（`onPause`/`onStop`）ではキャッシュを消さない（pdfbox-androidの内部リソースキャッシュを壊さないため）
- `SharedPreferences` は一切使用しない
- 読書位置・閲覧履歴は保存しない（検討して見送り。理由: ハッシュと固定枠にしても「何を読んだか」が端末に残り、設計思想に反する）

### 既知の制限

- テキスト検索の前/次はページ単位。行をまたぐ語はヒットしない
- テキスト抽出に失敗した場合、検索は単に結果0件になる

## 次回接続時の手順

### 物理USB接続

1. USBでスマホと物理的に接続（スマホはデバッグモード）
2. `~/adb_connect_usb.sh`を実行

## ワイヤレス接続(出先では無理)

1. USBでスマホと物理的に接続（スマホはデバッグモード）
2. windowsのCドライブ以下のデスクトップにある`スマホとワイヤレスadb接続.bat`を実行