//! SquadTP Conquestの試合結果JSONを監視し、Discordのチャンネルに投稿するbot。

mod report;

use std::path::{Path, PathBuf};
use std::time::Duration;
use std::{env, fs, io};

use anyhow::{Context, Result};
use serenity::http::{Http, HttpError, StatusCode};
use serenity::model::id::ChannelId;

use report::Match;

const POLL_INTERVAL: Duration = Duration::from_secs(5);
/// 投稿に失敗したとき(Discordの障害、権限不足など)に次に試すまでの間隔。
const RETRY_INTERVAL: Duration = Duration::from_secs(60);

#[tokio::main]
async fn main() -> Result<()> {
    if let Err(e) = dotenvy::dotenv()
        && !e.not_found()
    {
        return Err(e).context(".envを読めません");
    }
    let token = var("DISCORD_TOKEN")?;
    let channel: ChannelId = var("DISCORD_CHANNEL_ID")?
        .parse()
        .ok()
        .context("DISCORD_CHANNEL_IDはチャンネルIDの数字にしてください")?;
    let dir = PathBuf::from(var("MATCH_DIR")?);

    let http = Http::new(&token);
    // トークンやチャンネルの設定ミスは、最初の試合を待たずに起動時に知らせる。
    http.get_channel(channel).await.context(
        "Discordのチャンネルを確認できません(トークン、チャンネルID、botの権限を確認してください)",
    )?;
    if !dir.is_dir() {
        println!(
            "{} はまだありません。最初の試合が終わるとMod側が作ります",
            dir.display()
        );
    }
    println!("{} を監視しています", dir.display());

    loop {
        let wait = match post_pending(&http, channel, &dir).await {
            Ok(()) => POLL_INTERVAL,
            Err(e) => {
                eprintln!("{e:#}({}秒後に再試行します)", RETRY_INTERVAL.as_secs());
                RETRY_INTERVAL
            }
        };
        tokio::time::sleep(wait).await;
    }
}

fn var(name: &str) -> Result<String> {
    env::var(name)
        .ok()
        .filter(|v| !v.is_empty())
        .with_context(|| format!("環境変数{name}を設定してください"))
}

/// 未投稿の試合を古い順に投稿し、済んだファイルを`posted/`へ移す。
/// 何度試しても通らないファイルは`failed/`へ移し、後続の試合を止めない。
async fn post_pending(http: &Http, channel: ChannelId, dir: &Path) -> Result<()> {
    for path in pending(dir).with_context(|| format!("{} を読めません", dir.display()))? {
        let json = fs::read(&path).with_context(|| format!("{} を読めません", path.display()))?;
        let message = match Match::parse(&String::from_utf8_lossy(&json)) {
            Ok(m) => m.message(),
            Err(e) => {
                eprintln!(
                    "{} を解釈できないのでfailed/へ移します: {e:#}",
                    path.display()
                );
                move_to(&path, "failed")?;
                continue;
            }
        };
        match channel.send_message(http, message).await {
            Ok(_) => {
                move_to(&path, "posted")?;
                println!("投稿しました: {}", path.display());
            }
            Err(e) if is_bad_request(&e) => {
                eprintln!(
                    "{} をDiscordが受け付けないのでfailed/へ移します: {e}",
                    path.display()
                );
                move_to(&path, "failed")?;
            }
            Err(e) => {
                return Err(e).with_context(|| format!("{} を投稿できません", path.display()));
            }
        }
    }
    Ok(())
}

/// ファイル名は終了時刻で始まるので、名前順がそのまま試合順になる。
fn pending(dir: &Path) -> io::Result<Vec<PathBuf>> {
    let entries = match fs::read_dir(dir) {
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(Vec::new()),
        entries => entries?,
    };
    let mut files = entries
        .map(|e| e.map(|e| e.path()))
        .collect::<io::Result<Vec<_>>>()?;
    files.retain(|p| p.extension().is_some_and(|e| e == "json") && p.is_file());
    files.sort();
    Ok(files)
}

fn move_to(path: &Path, folder: &str) -> Result<()> {
    let target = path.with_file_name(folder);
    fs::create_dir_all(&target)
        .and_then(|()| fs::rename(path, target.join(path.file_name().unwrap_or_default())))
        .with_context(|| format!("{} を{folder}/へ移せません", path.display()))
}

fn is_bad_request(e: &serenity::Error) -> bool {
    matches!(e, serenity::Error::Http(HttpError::UnsuccessfulRequest(r)) if r.status_code == StatusCode::BAD_REQUEST)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serenity::http::HttpBuilder;
    use std::io::{Read, Write};
    use std::net::TcpListener;

    /// 決めたステータスを順に返すだけの偽Discord。
    fn fake_discord(statuses: &'static [&'static str]) -> Http {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        std::thread::spawn(move || {
            for status in statuses {
                let (mut stream, _) = listener.accept().unwrap();
                let mut request = Vec::new();
                let mut buf = [0; 4096];
                loop {
                    let n = stream.read(&mut buf).unwrap();
                    request.extend_from_slice(&buf[..n]);
                    let text = String::from_utf8_lossy(&request).to_lowercase();
                    let Some(head) = text.find("\r\n\r\n") else {
                        continue;
                    };
                    let length: usize = text[..head]
                        .lines()
                        .find_map(|l| l.strip_prefix("content-length: "))
                        .map_or(0, |v| v.parse().unwrap());
                    if request.len() >= head + 4 + length {
                        break;
                    }
                }
                let body = if *status == "200 OK" {
                    MESSAGE
                } else {
                    r#"{"code":0,"message":"no"}"#
                };
                write!(stream, "HTTP/1.1 {status}\r\ncontent-type: application/json\r\nconnection: close\r\ncontent-length: {}\r\n\r\n{body}", body.len()).unwrap();
            }
        });
        HttpBuilder::new("token")
            .proxy(url)
            .ratelimiter_disabled(true)
            .build()
    }

    const MESSAGE: &str = r#"{"id":"1","channel_id":"2","author":{"id":"3","username":"bot","discriminator":"0000","avatar":null},
        "content":"","timestamp":"2027-01-01T00:00:00Z","edited_timestamp":null,"tts":false,"mention_everyone":false,
        "mentions":[],"mention_roles":[],"attachments":[],"embeds":[],"pinned":false,"type":0}"#;
    const MATCH: &str = r#"{"version":1,"id":"x","endedAt":"2027-01-01T00:00:00Z","mode":"tdm","durationSeconds":1,"players":[]}"#;

    #[tokio::test]
    async fn files_move_only_when_settled() {
        let dir = env::temp_dir().join(format!("conquest-bot-test-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        for (name, body) in [
            ("1.json", "{broken"),
            ("2.json", MATCH),
            ("3.json", MATCH),
            ("4.json", MATCH),
            ("5.tmp", ""),
        ] {
            fs::write(dir.join(name), body).unwrap();
        }
        // 2は投稿成功、3は拒否、4は権限エラーなので残して再試行。
        let http = fake_discord(&["200 OK", "400 Bad Request", "403 Forbidden"]);
        let result = post_pending(&http, ChannelId::new(2), &dir).await;
        assert!(result.is_err());
        for file in [
            "failed/1.json",
            "posted/2.json",
            "failed/3.json",
            "4.json",
            "5.tmp",
        ] {
            assert!(dir.join(file).is_file(), "{file}");
        }
        fs::remove_dir_all(&dir).unwrap();
    }
}
