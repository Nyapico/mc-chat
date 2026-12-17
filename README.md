# domchat

hub / main / sigen のチャットと入退出を統合する。発言はどのサーバーに居ても

```
[main]<MCID> 内容
```

の形で全員に届く。入退出はネットワークへの**参加・退出だけ**を流す
（hub → main のようなサーバー間の移動では何も出ない）。

## 2つの jar が要る

| jar | 入れる場所 | やること |
|---|---|---|
| `domchat-proxy-<ver>.jar` | Velocity（proxy） | 発言を全プレイヤーへ配る。参加・退出を出す |
| `domchat-bukkit-<ver>.jar` | hub / main / sigen | 発言を proxy へ渡す。ローカル配信と移動時の参加/退出メッセージを止める |

proxy 側だけでは作れない。1.19.1 以降の署名付きチャットは proxy からキャンセルできないので、
「自分と同じサーバーの発言にもタグを付ける」にはバックエンド側が要る。

流れは一方通行:

```
プレイヤーが発言
  → domchat-bukkit が viewers からプレイヤーを外す（イベントはキャンセルしない）
  → プラグインメッセージ domchat:chat で proxy へ
  → domchat-proxy が書式を当てて全プレイヤーへ送る（発言元サーバーの人も含む）
```

**イベントをキャンセルしないのが要点。** キャンセルすると main の DiscordSRV が転送を
やめてしまう。viewers からプレイヤーだけを外せば、コンソールのログも Discord への転送も
今まで通り動く。

## 1.1.0: 町/国チャットと国名（Towny 連携）

Towny が入っているのは **main だけ**。TownyChat は `depend: [Towny]` なので hub / sigen には
置けない。そこで「所属は main が知り、配信先は proxy が決める」形にしている。

```
main                          hub / sigen                 proxy
Towny + TownyChat             Towny なし                  所属表を持つ
 /tc → TownyChat が main 内へ  /tc /nc は domchat が登録    誰がどの町・国かを知っている
 → domchat が proxy へコピー   → proxy へ送信要求          → 一致する人へ直接送る
 → 所属表を push
```

- **main に誰も居なくても hub から /nc を打てる。** proxy → バックエンドのプラグインメッセージは
  プレイヤー経由でしか送れないので、宛先の判定を main へ問い合わせる作りにはしていない
- 所属表は `plugins/domchat/members.yml` に残る。proxy だけ再起動しても国名が消えない。
  所属が変わるのは main の中だけなので、表が古いまま取り残されることはない
- **main 内の配信は TownyChat のまま。** range・ミュート・チャンネル離脱は main では今まで通り効く。
  domchat が配るのは他サーバーに居る同じ町・国の人の分だけ

### 漏れ止め（最重要）

TownyChat は旧 `AsyncPlayerChatEvent`、domchat は Paper の `AsyncChatEvent` を使う。
Paper の `ChatProcessor#process()` は旧イベントを発火したあと**必ず**新イベントも発火するので、
何もしないと `/tc` の発言が `ChatForwarder` から全サーバーへ流れる。
`TownyChannelBridge` が `ChannelMark` に印を付け、`ChatForwarder` がそれを見て中継をやめている。

### 電文

`domchat:towny`（`domchat:chat` は 1.0.0 のまま変えていない）。
形式は `net.domchat.proxy.TownyPayload` と `net.domchat.bukkit.TownyWire` の**両方**に書いてある。
片方だけ直すと所属表が壊れる。

### 自己検証

```bash
     net.domchat.proxy.SelfTest
```

電文の往復・所属の判定・書式の差し込みをサーバー無しで確認する。

### できないこと

- hub / sigen の `/tc` `/nc` は TownyChat のミュート・チャンネル離脱・range を見ない。
  それらの状態は main の TownyChat が持っていて proxy には無い。DiscordSRV にも乗らない
- 一度も main に入っていない人には国名が付かない（Towny の住民になっていないため）
- `/ac` は hub / sigen では OpenInv の `/ac`（anychest）と衝突するので既定では登録しない
- main での見え方（Towny の `config.yml` の chat）と他サーバーでの見え方（proxy の書式）は別物。
  手で揃える必要がある

## 1.2.0: 入退出の表示を個人ごとに切れる

```
/joinmsg          切り替え（別名 /joinmessage /jm）
/joinmsg on|off   明示して設定
```

- **既定は表示する**（1.1.0 までと同じ）
- 消えるのは「参加しました」「退出しました」の行だけ。**チャットは影響を受けない**
- 設定は `plugins/domchat/presence-off.yml` に UUID で残るので、proxy を再起動しても続く
- 入退出の行を配っているのは proxy なので、**コマンドも proxy 側**にある
  （バックエンドの jar は版番号だけ 1.2.0 に上げてあり、中身は 1.1.0 と同じ）

## 1.3.0: Discord とゲームの相互中継

proxy の `discord` 設定で、全体チャット・ネットワークへの参加退出を Discord へ送り、
Discord の通常発言と返信をゲームへ配る。新しい依存 jar は不要。

```yaml
discord:
  enabled: false
  channel-id: "000000000000000000"
  servers: [main, hub, sigen, halloween]
  presence: true
  inbound: true
  poll-seconds: 2
  inbound-format: "&9[Discord]&r <%player%> %message%"
```

- 旧 proxy 設定の `discord-public` は `discord` に置き換える。設定が無い・不正なら無効。
  チャンネル ID は17〜20桁の数字。`poll-seconds` は1〜30秒に丸める。
- Bot トークンは proxy の `plugins/domchat/discord.token` に1行で保存する。
  ファイルが無い場合だけ環境変数 `DOMCHAT_DISCORD_BOT_TOKEN` を使う。
- `servers` は Velocity の接続先名（大文字小文字を区別しない）。Discord のタグは小文字の接続先名。
  全体チャットを送る台はバックエンドの `discord-public.enabled: true` も必要。
  DiscordSRV の同じチャンネルへの送受信は止め、二重配信を避ける。
- 参加退出は vanish・除外サーバーの判定後に送る。`/joinmsg` はゲーム内の受信だけに効く。
  `presence: false` なら Discord への参加退出を止める。
- `inbound: true` で受信。起動前の履歴、Bot、自分自身、Webhook、通常発言と返信以外は流さない。
  Bot には対象チャンネルの閲覧・メッセージ送信・履歴閲覧権限と、本文を読める設定が必要。
- 受信は既存の全体配信を使い、除外サーバーには届けない。表示名と本文の色コードは展開しない。
  制御文字・改行を空白にし、`§` を除く。本文は256文字まで抜粋し、超過時は `…` を添える。
  本文なしの添付は `[画像]`、スタンプは `[スタンプ]` と表示する。
- 送信は既存の30秒 TTL・重複排除・429待機を維持。401/403は送信と受信それぞれの処理を止める。
  本文・トークン・HTTP応答本文はログに残さない。

実通信なしの自己試験:

```bash
bash build.sh
     net.domchat.proxy.DiscordPublicSelfTest
```

## 1.3.1: MCID・顔画像で Discord に投稿

`discord.webhook: true`（既定）で、DiscordSRV と同様に MCID を投稿者名、顔画像を
アバターに使う。チャット本文にサーバー名・名前の接頭辞は付かない。
統合版の名前の先頭の `.` も保持する。
投稿者名は1〜80文字に収め、大小文字を問わず `discord` を `dísc0rd` に置換する。

- 参加退出は `webhook` の設定にかかわらず Bot の埋め込み1件で投稿する（本文は空）。
  参加は緑（`0x00FF00`）で `<MCID> がサーバーに参加しました`、退出は赤（`0xFF0000`）で
  `<MCID> がサーバーから退出しました`。埋め込みの author に名前（256文字以内）と顔 URL を入れる。
  名前の Markdown エスケープは行わない。Bot には埋め込みリンク権限も必要。
- Bot の Webhook 管理権限で、対象チャンネルの名前が `domchat` の Webhook を取得・作成する。
  取得・作成が401/403なら警告を1行出して従来の Bot 投稿へ切り替える。
  `webhook: false` ではチャットを1.3.0と同じ本文・Bot 投稿に戻せる。
- Webhook ID・トークンはメモリだけに保持。送信が404/401なら破棄し、次の送信前に再取得する。
  429・5xxの再試行と30秒TTLは従来どおり。URL・トークン・応答本文をログに出さない。
- Java版は UUID の顔画像、統合版は Geyser API の `texture_id` の顔画像を使う。
  統合版の取得失敗時は Steve。成功・失敗とも1時間メモリにキャッシュする。
  HTTPは送信ワーカーで実行し、各リクエストのタイムアウトは2秒。
- 自分の Webhook 投稿も既存の受信フィルターで除外し、ゲームへ戻さない。

```bash
bash build.sh
```

## 1.4.0: 死亡文を Discord へ

- バックエンドの `PlayerDeathEvent`（MONITOR）で死亡文を取り、同梱の `lang/ja_jp.tsv`
  （1.21.8 の ja_jp.json から death. / entity.minecraft. / item.minecraft. / block.minecraft. /
  chat.square_brackets だけ抜いたもの）で日本語に組み立てる。§ の色コードは落とす。
  他のプラグインが死亡文を消した（null）ときは送らない。ゲーム内の死亡表示には触らない。
- `domchat:discordpublic` の版番号 2 として proxy へ送る（版番号 1 は全体チャット）。
- proxy は送り主の UUID 一致・`discord.servers` に入っている台・vanish 中でないことを確かめ、
  入退出と同じ埋め込み（灰色・顔画像）で `[台名] 死亡文` を Bot 投稿する。
- バックエンドの `discord-public.deaths`（既定 true）で台ごとに切れる。`discord-public.enabled` が前提。
- どの台の出来事か分かるよう、Discord 側に台名を付ける: 発言は webhook の投稿者名を `[main] Steve` に、
  参加・退出は `[main] Steve がサーバーに参加しました` に（Bot 投稿の発言は元から `[main] Steve: 内容`）。

## 設定

- proxy: `plugins/domchat/config.yml` — サーバー名とタグの対応、除外サーバー、書式
- バックエンド: `plugins/domchat/config.yml` — `enabled` / `towny-bridge` /
  `snapshot-interval-minutes` / `channel-commands`

`%message%` には色コードを効かせていない（発言者が `&c` と打っても色にならない）。

## ビルド

```bash
bash build.sh     # dist/ に2つ出る
```

velocity.jar は 18MB あるのでリポジトリに入れていない。
`VELOCITY_JAR=/path/to/velocity.jar bash build.sh` で差し替えられる。

（`Towny-0.103.2.0.jar` / `TownyChat-0.122.jar`、どちらも本番・公式リリースから取得）。

## 配置するときの注意

- **必ず proxy を先に、バックエンドを後に入れる。**
  逆にすると、バックエンドがローカル配信を止めているのに中継先が居ない状態になり、
  **チャットが誰にも見えなくなる**
- 戻すときはバックエンドの `enabled: false`、または2つの jar を消して再起動
- 開発機で単騎（プロキシ無し）で動かすときは `enabled: false`
- 1.1.0 では **main に TownyChat を同時に入れる**。TownyChat だけ先に入れて domchat が 1.0.0 の
  ままだと、`/tc` の発言が全サーバーへ漏れる。順番は proxy → main（TownyChat と一緒に）→ hub / sigen
