# SquadTP Conquest Discord bot

試合が終わるたびに、結果と参加者の戦績をDiscordのチャンネルに投稿する。

- 勝敗、モード、試合時間、残チケット(モードにより得点・セクター・分隊順位)、MVP
- 試合の戦績: キル、デス、アシスト、蘇生、占領、スコア
- 通算の戦績: レベル、キル、K/D、勝敗、勝率

Modが書き出すファイルを読む方式なので、**Minecraftサーバーと同じマシン**(または同じフォルダが見える場所)で動かす。
botが止まっていた間の試合は、次に起動したときに古い順で投稿される。

## 準備

1. [Discord Developer Portal](https://discord.com/developers/applications)でアプリを作り、Botのトークンを取得する
2. OAuth2のURL Generatorで`bot`を選び、権限「View Channels」「Send Messages」「Embed Links」を付けてサーバーに招待する
3. 投稿先チャンネルのIDをコピーする(Discordの開発者モードをオンにして、チャンネルを右クリック)
4. ゲーム内で`/conquest config set matchExportEnabled true`を実行する
5. `.env.example`を`.env`にコピーして、トークン、チャンネルID、試合フォルダのパスを書く

```
cargo run --release
```

`.env`は実行したときのフォルダ(とその親)から読まれる。

Discordには投稿時だけ接続するので、メンバー一覧ではオフライン表示のままになる。

## ファイルの流れ

試合フォルダは`<サーバーフォルダ>/squadtpconquest/matches/`。

| 場所 | 意味 |
|---|---|
| `*.json` | 未投稿 |
| `posted/` | 投稿済み。自動では消えない |
| `failed/` | 読めない、またはDiscordが内容を拒否した。理由はbotの出力に出る |

通信エラーや権限不足のときはファイルを動かさず、60秒ごとに再試行する。

## JSONの形式(version 1)

```json
{
  "version": 1,
  "id": "20270101T120000Z-1a2b3c4d",
  "endedAt": "2027-01-01T12:00:00Z",
  "mode": "conquest",
  "durationSeconds": 754,
  "winner": "a",
  "ticketsA": 31,
  "ticketsB": 0,
  "mvp": "<UUID>",
  "players": [
    {
      "uuid": "<UUID>", "name": "Steve", "team": "a",
      "round": {"kills": 12, "deaths": 4, "assists": 3, "revives": 1, "captures": 2, "objectiveKills": 5, "score": 1850},
      "lifetime": {"kills": 320, "deaths": 210, "assists": 90, "revives": 25, "captures": 40, "objectiveKills": 80,
                   "score": 46500, "wins": 18, "losses": 12, "level": 10}
    }
  ]
}
```

- `mode`: `conquest` / `tdm` / `breakthrough` / `sdm` / `koth`
- `winner`は`a`か`b`。引き分けと分隊デスマッチでは省略。`mvp`は得点者がいなければ省略
- `koth`の`ticketsA`/`ticketsB`は得点
- `breakthrough`はチケットの代わりに`"breakthrough": {"attacker", "sector", "sectorCount", "attackerTickets"}`
- `sdm`はチケットの代わりに`"squads": [{"number", "kills"}]`と`"winnerSquad"`(引き分けなら省略)。プレイヤーに`squad`が付く
- 途中で抜けたプレイヤーも、その試合でスコアかデスがあれば含まれる
