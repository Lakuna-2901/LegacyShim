# legacyshim 0.3.5 — 旧Bukkit/Spigotプラグイン互換レイヤー

Paper 1.21.1 / Java 21 向けの互換レイヤーです。古いBukkit/Spigotプラグインのjarを変換して、現行Paperで動く形にします。元jarは変更しません。
使い方は2通り：変換プラグイン版（起動コマンド変更なし・おすすめ）と javaagent版。

## 検証状況(最初に読んでください)
- 実在の旧プラグイン(1.12以前)は5本で、起動とコンソールからのコマンド数種だけを試しました。
  変換で起動するようになったのは mcMMO(1.7.10用)の1本です。
- その mcMMO は、プレイヤー1人が実際に遊んで確認しました(Paper 1.21.1 build 133):
  - 経験値が計算と一致: 採掘、伐採、掘削、農業。増加だけ確認: 剣、斧、弓、素手、軽業、釣り
  - 発動を確認(効果の正しさは未確認): Super Breaker、Tree Feller、Giga Drill Breaker、Green Terra、Serrated Strikes、Skull Splitter
  - **既知の不具合:** Y=0より下でブロックを置くとエラーになり、そのチャンクのY=0より下では採掘の経験値も入りません
  - 未確認: 修理、手なずけ、Berserk、爆破採掘、再参加後の保存。動かない見込み: 錬金術、氷上の釣り、Master Angler
- 実際の Paper 1.21.1 build 133 では、自作の試験用プラグインで次を確認しました:
  オンライン一覧(参加者0人)、ItemStackとInventoryの数値ID、Sound、CraftBukkit名のリフレクション、変換コマンド、javaagent、追加ルール(Soundとクラス名)。
- 体力、ダメージ、getShooter、視線判定、メソッド参照は模擬サーバー(test.sh)だけの確認です。
- /reload と保存データの往復は実機で未確認です。

## 変換プラグイン版(起動コマンドを変えない使い方)
1. **ワールド・plugins・DB をバックアップする**
2. `build/LegacyShim-plugin.jar` を plugins/ に入れて起動
3. 古いjarを `plugins/LegacyShim/in/` に置く(ファイル名に空白は不可)
4. `/legacyshim scan <file.jar>` で確認(権限 legacyshim.admin、既定はOP)
5. `/legacyshim convert <file.jar>`。未解決があると出力しません。承知の上なら末尾に `force`
6. 再起動。出力は `plugins/<名前>-shim.jar`。元jarは読むだけです

- 同じ name のプラグインが既にあると拒否します。
- 変換版は元と同じ name なので、同じデータフォルダを読み書きします。
- 診断結果は4種類です。「拒否」と「未解決」が0なら `force` は不要です。
  - 変換できる箇所 (`REWRITE`)
  - Paperが対応 (`SERVER`): 読み込み時と同じPaper自身の変換を実際に通し、解消した箇所
  - 危険なため拒否 (`REFUSED`): NMSや、候補が複数ある呼び出し
  - 未解決 (`UNRESOLVED`): 対応する変換がない箇所
- **すべて0でも機能の動作は保証しません。** 特に、数値IDでアイテムを探す処理は結果が変わることがあり、件数を警告します。
- `Class.forName`、`loadClass(String)`、`Sound.valueOf` は実行時に名前を確認する処理へ置き換え、`run-time name check` と報告します。
- 変換後のjarは、ライセンスの確認なしに配布しないでください。署名は除去されます。
- 版番号付きCraftBukkit名は、そのまま存在すれば変えず、無ければサーバー側のパッケージ名へ合わせます
  (javaagent版のバイトコード変換は版番号なしのパッケージのみ)。

## 追加ルール(プログラムを変えずに対応を増やす)
`plugins/LegacyShim/rules/` に `*.rules` ファイル(UTF-8)を置くと、scan と convert のたびに名前順で読みます。再起動は不要です。

    # 消えたクラスを、同じ使い方ができる別のクラスへ
    class    org/bukkit/OldName org/bukkit/NewName
    # 名前が変わった定数。Sound は valueOf("旧名") にも効きます
    field    org/bukkit/Sound OLD_NAME NEW_NAME
    # 数値IDを受け取っていたメソッド
    material org/bukkit/Owner method (I)V

- 見本: `examples/renames-1.21.1.rules`(旧バイオーム名など。使う場合は内容を確認してからコピー)
- 旧名がサーバーに**存在しないときだけ**使います。変換先が無ければ使わず、報告に `NOTE` と出します。
- 書式の誤り、NMS(`net/minecraft/`)、ファイル間の矛盾が1つでもあれば、ファイル名と行番号を示して変換を中止します。
- クラスとインターフェースの取り違え、抽象クラスの生成は `UNRESOLVED` と報告します。
- **意味が同じかどうかは確認できません。** 正しい対応先を選ぶのはルールを書く人の責任です。
- `class` は `Class.forName("旧名")` のような文字列には効きません。
- 使ったルールファイルのSHA-256を、報告と変換後のjar(META-INF/legacyshim.txt)に記録します。
- ルールを変えても変換済みのjarは変わりません。作り直すには古い `-shim.jar` を外してから変換してください。

## javaagent版
    ./build.sh            # ASMの場所は ASM_JAR / ASM_COMMONS_JAR で指定
    ./test.sh

    # 1) 静的診断(実行しない・書き込まない)
    java -jar build/legacyshim.jar analyze --api <paper-api.jar:依存jar> [--rules ファイルかフォルダ] plugin.jar
    # 2) サーバーのコピーで報告のみ
    java -javaagent:legacyshim.jar -jar paper.jar nogui
    # 3) 変換を有効化
    java -javaagent:legacyshim.jar=mode=rewrite -jar paper.jar nogui

オプション(カンマ区切り): `mode=report|rewrite` `report=ファイル` `rules=ファイルかフォルダ` `lib=フォルダ`
jarの名前は変えないでください(Boot-Class-Path がファイル名を参照します)。

**データ保全:** 本番サーバーで直接使わず、ワールド、plugins、DBを丸ごと複製して試してください。

## 原則
呼び先が**サーバーに存在しないときだけ**変換します。安全な変換が一意に決まらなければ、
手を付けずに `UNRESOLVED` と報告します。NMSは名前と引数が一致しても `refused (NMS)` として拒否します(実行時は本来のエラーになります)。空のスタブはありません。

## 実装済み
- 戻り値の変更: `Player[] getOnlinePlayers()`、int版の体力・ダメージ(切り上げ)、`getShooter()`(該当型でなければnull。nullにするのはこのメソッドだけ)、共変戻り値、戻り値の追加
- 引数の拡大: int→long/float/double、型の一般化(候補が1つの場合)
- 数値ID: `new ItemStack(id,…)`、Inventoryの contains/first/all/remove、spawnFallingBlock、sendBlockChange、視線判定の `HashSet<Byte>`
- メソッド参照も同じ変換を適用
- 1.9以前の `Sound` 名(定数と valueOf。表は src/resources)
- `org.bukkit.craftbukkit.vX_Y_RZ` の版番号除去(バイトコードと Class.forName/loadClass)
- 消えた `org.bukkit.potion.Potion` の代替(変換プラグイン版だけ。変換後のjarに同梱)と `YamlConfiguration.loadConfiguration(InputStream)`
- 利用者定義のルール(examples/extra.rules)、利用者が用意する依存ライブラリ(lib=)
- 報告ファイル、オフライン診断

## 未実装・制限
- NMS(`net.minecraft.server.*`)は変換しません
- CraftBukkit の版番号を除いても、中のメソッドがNMS型を使う場合は動きません
- バージョン文字列を分割して版を調べるコードは直せません
- 1.18で世界の下限が Y=-64 に下がったことを想定していない処理は、変換も報告もできません(mcMMOの既知の不具合の原因)
- 次は**報告にも出ません**: 完全に削除されたメソッドのオーバーライド、新しく追加された抽象メソッドの実装漏れ、
  クラスとインターフェースの種類の変更、staticかどうかだけが変わったフィールド、他プラグインとの食い違い
- 旧シグネチャのオーバーライドと消えたクラスの型参照は、報告しますが変換はしません
- 旧シグネチャを**オーバーライド/実装**するコード、`super.` 呼び出し、コンストラクタ参照
- 削除されたイベントやクラスの代替、`Method` 名を文字列で引くリフレクション
- paper-plugin.yml 形式、独自ClassLoader、plugin.yml の libraries から読むクラス
- Java 8より前の形式のインターフェース内の呼び出し
- オフライン診断(analyze)はPaper自身の変換を通さないため、誤報が出ます。`/legacyshim scan` は通します

## 挙動が変わりうる点(要確認)
- 旧データ値のポーション(`new ItemStack(Material.POTION, 1, (short) 8196)` など)は、Paperで種類が失われ水入り瓶になります。
- 代替の `Potion` はjarごとに別のクラスです。プラグイン同士で `Potion` を受け渡す場合は動きません。
- 数値IDは `LEGACY_` 素材になります。`remove(id)` などはサーバー側でデータ値0の素材に変換されるため、
  色違いなどは対象になりません。
- `new ItemStack(id, 数, データ値)` が正しい現代アイテムになるかは実機で確認してください。
- `lib=` のjarはブートストラップに追加され、サーバー同梱の同名クラスより優先されます。信頼できるものだけを置いてください。
- 長時間の再読み込み(/reload)でのメモリ保持は未確認です。

## 今後の候補
- Y=0より下での不具合への対応
- ItemStackのデータ値と保存データの往復試験

## ライセンス
ビルドしたjarには ASM(BSD 3-Clause、NOTICE-ASM.txt)が含まれます。
Mojang、CraftBukkit、Legacy Connector のコードは含みません。
本プロジェクトは MIT License です(LICENSE)。
**変換した旧プラグインには、元のプラグインのライセンスがそのまま適用されます。** MITにはなりません。
