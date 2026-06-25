# Smart Villager Mod

Minecraft Java Edition 26.2向けのFabric MODです。既存の村人が、近くのプレイヤーや周囲の状況に応じてチャット欄へ簡単なメッセージを表示します。

新しいアイテム、ブロック、GUI、テクスチャ、独自エンティティ、外部LLM APIは追加しません。

## 実装されている反応

村人から5ブロック以内にプレイヤーがいると、次の優先順位で1つのメッセージを表示します。

1. 村人から10ブロック以内にゾンビがいる
2. 近くのプレイヤーがメインハンドまたはオフハンドにエメラルドを持っている
3. ワールドが夜である
4. 通常の挨拶

判定は20 tick（約1秒）ごとに行います。同じ村人の発言には600 tick（約30秒）のクールタイムがあります。メッセージは村人から5ブロック以内のプレイヤーにだけ送られます。

## 開発環境

| 項目 | バージョン |
|---|---|
| Minecraft Java Edition | 26.2 |
| Java | 25 |
| Fabric Loader | 0.19.3 |
| Fabric API | 0.153.0+26.2 |
| Fabric Loom | 1.17.12 |
| Gradle | 9.5.1 |

Fabric公式の26.2用テンプレートはLoom `1.17-SNAPSHOT`を例示していますが、このプロジェクトでは公開済みの同系列安定版`1.17.12`を固定しています。Minecraft 26.2の開発環境では、従来のYarn mappings依存を`build.gradle`へ明示せず、Fabric公式テンプレートと同じ構成を使用します。

## 必要なもの

- 64 bit版Java Development Kit（JDK）25
- インターネット接続（初回ビルド時にMinecraft、Fabric、Gradleの依存ファイルを取得します）

`JAVA_HOME`をJDK 25のインストール先に設定し、`java -version`でJava 25が表示されることを確認してください。

## ビルド方法

PowerShellまたはコマンドプロンプトで、このREADMEがあるフォルダを開いて実行します。

```powershell
.\gradlew.bat build
```

初回はGradle 9.5.1と依存ファイルをダウンロードするため、時間がかかる場合があります。

> **OneDrive上でビルドする場合:** Fabric LoomはMinecraftのjarを一時加工するため、同期中のファイルがロックされると`AccessDeniedException`になることがあります。その場合はOneDriveの同期を一時停止するか、プロジェクトを英数字だけのローカルフォルダ（例: `C:\minecraft-mod\smart-villager`）へコピーしてビルドしてください。

## 実行方法（開発環境）

Minecraftクライアントを開発用構成で起動します。

```powershell
.\gradlew.bat runClient
```

起動後、シングルプレイのワールドを作成または読み込みます。

## 生成されたjarファイル

ビルドに成功すると、配布用jarは次の場所に生成されます。

```text
build/libs/smart-villager-1.0.0.jar
```

`-sources.jar`は開発用のソースjarです。Minecraftへ導入するのは、名前に`sources`を含まないjarです。

通常のMinecraftランチャーで使う場合は、Minecraft 26.2用のFabric Loader 0.19.3とFabric API 0.153.0+26.2を導入し、生成されたjarとFabric APIのjarをMinecraftの`mods`フォルダへ配置してください。

## 動作確認手順

1. `.\gradlew.bat runClient`でMinecraftを起動する。
2. シングルプレイワールドを開く。
3. 村人を用意し、5ブロック以内へ近づいて通常挨拶が出ることを確認する。
4. 約30秒待ち、エメラルドをメインハンドまたはオフハンドに持って近づき、専用メッセージが出ることを確認する。
5. `/time set night`を実行し、約30秒待って村人の近くにいると夜用メッセージが出ることを確認する。
6. 村人から10ブロック以内にゾンビを出し、約30秒待って警告が出ることを確認する。
7. 発言後30秒間、同じ村人が連続発言しないことを確認する。

動作確認をしやすくするには、チートを許可したクリエイティブワールドで次のコマンドを利用できます。

```text
/summon minecraft:villager
/summon minecraft:zombie
/give @s minecraft:emerald
/time set night
```

## 主なクラスと処理

### `SmartVillagerMod`

`src/main/java/jp/ac/aichi/smartvillager/SmartVillagerMod.java`にあるMODのメインクラスです。

- `ServerTickEvents.END_SERVER_TICK`へ処理を登録します。
- 20 tickごとに、プレイヤー周辺の読み込み済み村人を探します。
- 村人のUUIDをキーに、最後に発言したサーバーtickを保存します。
- ゾンビ、エメラルド、夜、通常挨拶の順に条件を判定します。
- `ServerPlayer#sendSystemMessage`で近くのプレイヤーのチャット欄にだけ表示します。

### Mixinについて

このMVPでは既存エンティティの内部処理を書き換える必要がないため、Mixinは使用していません。Fabricのライフサイクルイベントだけで実装しています。

## MVPの制限

- シングルプレイを対象としています。
- クールタイムはゲーム終了時に保存されません。
- 村人ごとの記憶、好感度、クエスト、LLM連携はありません。
- 発言内容はあらかじめ定義した候補からランダムに選択されます。
