//! Mod側が書き出す試合JSONと、そこから作るDiscordメッセージ。

use std::cmp::Reverse;
use std::fmt::Write;

use serde::Deserialize;
use serenity::builder::{CreateAllowedMentions, CreateEmbed, CreateEmbedFooter, CreateMessage};
use serenity::model::Timestamp;
use serenity::model::channel::Nonce;

pub const FORMAT_VERSION: u32 = 1;

/// 1メッセージに載せる最大人数。埋め込みの合計6000文字の上限に収めるため。
const MAX_PLAYERS: usize = 40;
const MAX_SQUADS: usize = 20;
const NAME_WIDTH: usize = 16;

const BLUE: u32 = 0x3B6FE0;
const RED: u32 = 0xE03B3B;
const GRAY: u32 = 0x808080;
const GOLD: u32 = 0xFFC83B;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Match {
    pub id: String,
    ended_at: Timestamp,
    mode: String,
    duration_seconds: u32,
    winner: Option<String>,
    tickets_a: Option<i32>,
    tickets_b: Option<i32>,
    breakthrough: Option<Breakthrough>,
    winner_squad: Option<u32>,
    #[serde(default)]
    squads: Vec<Squad>,
    mvp: Option<String>,
    players: Vec<Player>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Breakthrough {
    attacker: String,
    sector: u32,
    sector_count: u32,
    attacker_tickets: u32,
}

#[derive(Deserialize)]
struct Squad {
    number: u32,
    kills: u32,
}

#[derive(Deserialize)]
struct Player {
    uuid: String,
    name: String,
    team: String,
    squad: Option<u32>,
    round: Round,
    lifetime: Lifetime,
}

#[derive(Deserialize)]
struct Round {
    kills: u32,
    deaths: u32,
    assists: u32,
    revives: u32,
    captures: u32,
    score: i64,
}

#[derive(Deserialize)]
struct Lifetime {
    kills: u32,
    deaths: u32,
    wins: u32,
    losses: u32,
    level: u32,
}

impl Match {
    pub fn parse(json: &str) -> anyhow::Result<Self> {
        #[derive(Deserialize)]
        struct Header {
            version: u32,
        }
        let Header { version } = serde_json::from_str(json)?;
        anyhow::ensure!(
            version == FORMAT_VERSION,
            "未対応の形式バージョンです: {version} (対応: {FORMAT_VERSION})"
        );
        Ok(serde_json::from_str(json)?)
    }

    pub fn message(&self) -> CreateMessage {
        CreateMessage::new()
            .embeds(self.embeds())
            .allowed_mentions(CreateAllowedMentions::new())
            // 送信後の応答だけ失われた場合に、再送しても二重投稿にならないようにする。
            .nonce(Nonce::String(self.id.clone()))
            .enforce_nonce(true)
    }

    fn embeds(&self) -> Vec<CreateEmbed> {
        let mut players: Vec<&Player> = self.players.iter().collect();
        players.sort_by_key(|p| Reverse(p.round.score));
        let hidden = players.len().saturating_sub(MAX_PLAYERS);
        players.truncate(MAX_PLAYERS);

        let mut embeds = vec![self.summary()];
        if self.mode == "sdm" {
            if !players.is_empty() {
                embeds.push(table_embed("戦績", GRAY, round_table(&players, true)));
            }
        } else {
            for (team, color) in [("a", BLUE), ("b", RED)] {
                let members: Vec<&Player> =
                    players.iter().copied().filter(|p| p.team == team).collect();
                if !members.is_empty() {
                    embeds.push(table_embed(
                        team_name(team),
                        color,
                        round_table(&members, false),
                    ));
                }
            }
        }
        if !players.is_empty() {
            let mut legend = "K キル / D デス / A アシスト / R 蘇生 / C 占領".to_owned();
            if hidden > 0 {
                write!(legend, "\nスコア上位{MAX_PLAYERS}人を表示(ほか{hidden}人)").unwrap();
            }
            embeds.push(
                table_embed("通算", GRAY, lifetime_table(&players))
                    .footer(CreateEmbedFooter::new(legend)),
            );
        }
        embeds
    }

    fn summary(&self) -> CreateEmbed {
        let (title, color) = match (self.winner.as_deref(), self.winner_squad) {
            (Some(team), _) => (
                format!("{}の勝利", team_name(team)),
                if team == "a" { BLUE } else { RED },
            ),
            (None, Some(squad)) => (format!("分隊{squad}の勝利"), GOLD),
            (None, None) => ("引き分け".to_owned(), GRAY),
        };
        let mut embed = CreateEmbed::new()
            .title(title)
            .color(color)
            .timestamp(self.ended_at)
            .field("モード", mode_name(&self.mode), true)
            .field("試合時間", duration(self.duration_seconds), true);
        if let Some((label, text)) = self.result() {
            embed = embed.field(label, text, false);
        }
        if let Some(mvp) = self
            .players
            .iter()
            .find(|p| Some(&p.uuid) == self.mvp.as_ref())
        {
            let text = format!("{} ({})", escape(&mvp.name), mvp.round.score);
            embed = embed.field("MVP", text, false);
        }
        embed
    }

    fn result(&self) -> Option<(&'static str, String)> {
        if let Some(b) = &self.breakthrough {
            return Some((
                "結果",
                format!(
                    "攻撃側 {} / セクター {}/{} / 攻撃側の残チケット {}",
                    team_name(&b.attacker),
                    b.sector,
                    b.sector_count,
                    b.attacker_tickets
                ),
            ));
        }
        if !self.squads.is_empty() {
            let mut squads: Vec<&Squad> = self.squads.iter().collect();
            squads.sort_by_key(|s| Reverse(s.kills));
            let text = squads
                .iter()
                .take(MAX_SQUADS)
                .map(|s| format!("分隊{}: {}キル", s.number, s.kills))
                .collect::<Vec<_>>()
                .join("\n");
            return Some(("順位", text));
        }
        let (a, b) = (self.tickets_a?, self.tickets_b?);
        let label = if self.mode == "koth" {
            "得点"
        } else {
            "残チケット"
        };
        Some((label, format!("チームA {a} - {b} チームB")))
    }
}

fn table_embed(title: &str, color: u32, table: String) -> CreateEmbed {
    CreateEmbed::new()
        .title(title)
        .color(color)
        .description(format!("```\n{table}```"))
}

fn round_table(players: &[&Player], with_squad: bool) -> String {
    let squad_column = |text: &str| {
        if with_squad {
            format!("{text:>2} ")
        } else {
            String::new()
        }
    };
    let mut out = format!(
        "{}{:<NAME_WIDTH$} {:>3} {:>3} {:>3} {:>3} {:>3} {:>6}\n",
        squad_column("SQ"),
        "NAME",
        "K",
        "D",
        "A",
        "R",
        "C",
        "SCORE"
    );
    for p in players {
        let r = &p.round;
        let squad = p.squad.map_or("-".to_owned(), |s| s.to_string());
        writeln!(
            out,
            "{}{:<NAME_WIDTH$} {:>3} {:>3} {:>3} {:>3} {:>3} {:>6}",
            squad_column(&squad),
            cell(&p.name),
            r.kills,
            r.deaths,
            r.assists,
            r.revives,
            r.captures,
            r.score
        )
        .unwrap();
    }
    out
}

fn lifetime_table(players: &[&Player]) -> String {
    let mut out = format!(
        "{:<NAME_WIDTH$} {:>3} {:>6} {:>5} {:>9} {:>4}\n",
        "NAME", "LV", "KILLS", "K/D", "W-L", "WIN%"
    );
    for p in players {
        let l = &p.lifetime;
        let kd = f64::from(l.kills) / f64::from(l.deaths.max(1));
        let games = l.wins + l.losses;
        let rate = if games == 0 {
            "-".to_owned()
        } else {
            format!("{:.0}%", f64::from(l.wins) * 100.0 / f64::from(games))
        };
        let record = format!("{}-{}", l.wins, l.losses);
        writeln!(
            out,
            "{:<NAME_WIDTH$} {:>3} {:>6} {kd:>5.2} {record:>9} {rate:>4}",
            cell(&p.name),
            l.level,
            l.kills
        )
        .unwrap();
    }
    out
}

/// コードブロックを壊す文字を除き、列幅に切り詰めた名前。
fn cell(name: &str) -> String {
    name.chars()
        .filter(|c| *c != '`' && !c.is_control())
        .take(NAME_WIDTH)
        .collect()
}

/// `_`などがDiscordの書式として解釈されないようにした名前。
fn escape(name: &str) -> String {
    name.chars().fold(String::new(), |mut out, c| {
        if c.is_ascii_punctuation() {
            out.push('\\');
        }
        out.push(c);
        out
    })
}

fn team_name(key: &str) -> &str {
    match key {
        "a" => "チームA",
        "b" => "チームB",
        other => other,
    }
}

fn mode_name(key: &str) -> &str {
    match key {
        "conquest" => "コンクエスト",
        "tdm" => "チームデスマッチ",
        "breakthrough" => "ブレイクスルー",
        "sdm" => "分隊デスマッチ",
        "koth" => "キングオブザヒル",
        other => other,
    }
}

fn duration(seconds: u32) -> String {
    let (h, m, s) = (seconds / 3600, seconds / 60 % 60, seconds % 60);
    if h > 0 {
        format!("{h}:{m:02}:{s:02}")
    } else {
        format!("{m}:{s:02}")
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{Value, json};

    fn player(i: usize, team: &str) -> Value {
        json!({
            "uuid": format!("u{i}"), "name": format!("Long_Name_{i:06}"), "team": team, "squad": 1,
            "round": {"kills": 999, "deaths": 999, "assists": 999, "revives": 999, "captures": 999,
                      "objectiveKills": 1, "score": 900_000 - i},
            "lifetime": {"kills": 100_000, "deaths": 3, "assists": 0, "revives": 0, "captures": 0,
                         "objectiveKills": 0, "score": 1, "wins": 1000, "losses": 1000, "level": 100},
        })
    }

    fn render(extra: Value, players: Vec<Value>) -> Value {
        let mut m = json!({"version": 1, "id": "20270101T000000Z-abcdef01", "endedAt": "2027-01-01T00:00:00Z",
                           "mode": "conquest", "durationSeconds": 754, "players": players});
        m.as_object_mut()
            .unwrap()
            .extend(extra.as_object().unwrap().clone());
        serde_json::to_value(Match::parse(&m.to_string()).unwrap().message()).unwrap()
    }

    /// Discordが数える埋め込みの合計文字数。
    fn embed_chars(message: &Value) -> usize {
        let len = |v: &Value| v.as_str().map_or(0, |s| s.encode_utf16().count());
        message["embeds"]
            .as_array()
            .unwrap()
            .iter()
            .map(|e| {
                let fields = e["fields"].as_array().into_iter().flatten();
                len(&e["title"])
                    + len(&e["description"])
                    + len(&e["footer"]["text"])
                    + fields
                        .map(|f| len(&f["name"]) + len(&f["value"]))
                        .sum::<usize>()
            })
            .sum()
    }

    #[test]
    fn team_match() {
        let m = render(
            json!({"winner": "b", "ticketsA": 0, "ticketsB": 31, "mvp": "u1"}),
            vec![player(0, "a"), player(1, "b")],
        );
        assert_eq!(m["embeds"][0]["title"], "チームBの勝利");
        assert_eq!(m["embeds"][0]["fields"][1]["value"], "12:34");
        assert_eq!(
            m["embeds"][0]["fields"][2]["value"],
            "チームA 0 - 31 チームB"
        );
        assert_eq!(
            m["embeds"][0]["fields"][3]["value"],
            "Long\\_Name\\_000001 (899999)"
        );
        assert_eq!(m["embeds"].as_array().unwrap().len(), 4);
        assert_eq!(m["enforce_nonce"], true);
    }

    #[test]
    fn biggest_message_fits_discord_limits() {
        let squads: Vec<Value> = (1..=100)
            .map(|n| json!({"number": n, "kills": 999}))
            .collect();
        let players: Vec<Value> = (0..100).map(|i| player(i, "squad")).collect();
        let m = render(
            json!({"mode": "sdm", "winnerSquad": 7, "squads": squads, "mvp": "u0"}),
            players,
        );
        assert_eq!(m["embeds"][0]["title"], "分隊7の勝利");
        assert!(
            m["embeds"][2]["footer"]["text"]
                .as_str()
                .unwrap()
                .contains("ほか60人")
        );
        assert!(embed_chars(&m) <= 6000, "{}", embed_chars(&m));
    }

    /// Modが実際に書き出したファイル。
    #[test]
    fn files_written_by_the_mod() {
        for (json, title) in [
            (include_str!("../testdata/tdm.json"), "チームAの勝利"),
            (include_str!("../testdata/sdm.json"), "分隊1の勝利"),
        ] {
            let m = serde_json::to_value(Match::parse(json).unwrap().message()).unwrap();
            assert_eq!(m["embeds"][0]["title"], title);
            for e in m["embeds"].as_array().unwrap() {
                println!(
                    "{} {} {}",
                    e["title"],
                    e["fields"],
                    e["description"].as_str().unwrap_or("")
                );
            }
        }
    }

    #[test]
    fn draw_without_players() {
        let m = render(json!({"ticketsA": 5, "ticketsB": 5}), vec![]);
        assert_eq!(m["embeds"][0]["title"], "引き分け");
        assert_eq!(m["embeds"].as_array().unwrap().len(), 1);
    }

    #[test]
    fn unknown_version_is_rejected() {
        assert!(Match::parse(r#"{"version": 2}"#).is_err());
    }
}
