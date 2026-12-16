//! What the app and the relay say to each other (relay/src/index.js has the
//! other side): JSON, one message per WebSocket text frame, tagged by `t`.

use serde::{Deserialize, Serialize};

use crate::api::model::Track;

/// From the app to the relay.
#[derive(Debug, Clone, Serialize)]
#[serde(tag = "t", rename_all = "snake_case")]
pub enum Out {
    /// The first message: who this is. With `host_key`, it opens the room
    /// (or takes it back after a dropped connection).
    Hello {
        name: String,
        avatar: Option<String>,
        version: String,
        client: String,
        #[serde(skip_serializing_if = "Option::is_none")]
        host_key: Option<String>,
    },
    /// What plays, from the host: the song, where it is, and whether it is
    /// moving. The relay stamps it with its own clock.
    /// `fade`: the host's crossfade into the next song, and `gap`: its
    /// pause between songs, in seconds, for listeners' players to match.
    State { track: Option<Track>, pos: f64, playing: bool, fade: f64, gap: f64 },
    /// The host's Up Next, for everyone to see.
    Queue { items: Vec<QueueItem> },
    /// A listener's song for the host's queue: next, or at the end.
    Add { track: Track, next: bool },
    /// The host: what listeners may do.
    Perms { perms: Perms },
    /// A listener: playback or the queue, for the host to do if allowed.
    Control { cmd: Control },
    /// How a listener is keeping up, for the host's list.
    Status { status: Status },
    Chat { text: String },
    Kick { id: String },
    Lock { on: bool },
    /// The host ends the session for everyone.
    End,
    Ping { c: i64 },
}

/// From the relay to the app.
#[derive(Debug, Clone, Deserialize)]
#[serde(tag = "t", rename_all = "snake_case")]
pub enum In {
    Welcome {
        you: String,
        peers: Vec<Peer>,
        state: Option<State>,
        #[serde(default)]
        chat: Vec<Chat>,
        #[serde(default)]
        locked: bool,
        #[serde(default)]
        host_away: bool,
        #[serde(default)]
        most: u32,
        #[serde(default)]
        queue: Vec<QueueItem>,
        #[serde(default)]
        perms: Option<Perms>,
    },
    Joined { peer: Peer },
    Left { id: String },
    /// Someone's status changed.
    Peer { peer: Peer },
    State(State),
    Queue { items: Vec<QueueItem> },
    /// To the host: someone's song for the queue.
    Add { from: ChatFrom, track: Track, next: bool },
    Perms { perms: Perms },
    /// To the host: someone's command.
    Control { from: ChatFrom, cmd: Control },
    Chat(Chat),
    Pong { c: i64, s: i64 },
    Locked { on: bool },
    HostAway,
    HostBack,
    /// The room is closed to this connection, and why: "ended", "kicked",
    /// "full", "locked", "no_session", "taken", "bad", "replaced".
    Closed { reason: String },
    Error { text: String },
    #[serde(other)]
    Unknown,
}

#[derive(Debug, Clone, Deserialize, PartialEq, serde::Serialize)]
pub struct Peer {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub avatar: Option<String>,
    #[serde(default)]
    pub version: Option<String>,
    #[serde(default)]
    pub host: bool,
    #[serde(default)]
    pub status: Status,
}

#[derive(Debug, Clone, Deserialize, serde::Serialize)]
pub struct State {
    pub track: Option<Track>,
    pub pos: f64,
    pub playing: bool,
    /// The relay's clock when it had this, in Unix milliseconds.
    pub at: i64,
    /// The host's crossfade and gap between songs, in seconds (none from
    /// an app or relay before 0.5.3).
    #[serde(default)]
    pub fade: Option<f64>,
    #[serde(default)]
    pub gap: Option<f64>,
}

/// What the host lets listeners do.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct Perms {
    /// Add to queue and Play next.
    pub add: bool,
    /// Play, pause, skip and seek.
    pub playback: bool,
    /// Play a song from the queue, or take one out.
    pub queue: bool,
}

/// Full control, unless the host takes some away.
impl Default for Perms {
    fn default() -> Self {
        Self { add: true, playback: true, queue: true }
    }
}

impl Perms {
    pub fn full(self) -> bool {
        self.add && self.playback && self.queue
    }
}

/// A listener's command for the host's player.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(tag = "do", rename_all = "snake_case")]
pub enum Control {
    PlayPause,
    Next,
    Previous,
    Seek { to: f64 },
    /// A song in the host's queue, by its entry id there.
    Play { uid: u64 },
    Remove { uid: u64 },
    /// A song moved to just before another (none: after the last shown).
    Move { uid: u64, before: Option<u64> },
}

impl Control {
    /// Whether `perms` allow it.
    pub fn allowed(self, perms: Perms) -> bool {
        match self {
            Control::PlayPause | Control::Next | Control::Previous | Control::Seek { .. } => perms.playback,
            Control::Play { .. } | Control::Remove { .. } | Control::Move { .. } => perms.queue,
        }
    }
}

/// A song in the host's Up Next, and who added it (when someone did, in
/// the session).
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct QueueItem {
    /// Its entry id in the host's queue, for commands about it.
    #[serde(default)]
    pub uid: u64,
    pub track: Track,
    #[serde(default)]
    pub added_by: Option<String>,
    /// The one playing.
    #[serde(default)]
    pub current: bool,
}

#[derive(Debug, Clone, Deserialize)]
pub struct Chat {
    pub id: String,
    pub from: ChatFrom,
    pub text: String,
    /// Unix milliseconds.
    pub ts: i64,
}

#[derive(Debug, Clone, Deserialize)]
pub struct ChatFrom {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub avatar: Option<String>,
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Status {
    Host,
    Loading,
    Synced,
    Behind,
    Paused,
    Unplayable,
    /// Also any status a newer app sends that this one doesn't know.
    #[default]
    #[serde(other)]
    Joining,
}

impl Status {
    pub fn label(self) -> &'static str {
        match self {
            Status::Joining => "Joining",
            Status::Host => "Host",
            Status::Loading => "Loading",
            Status::Synced => "In sync",
            Status::Behind => "Catching up",
            Status::Paused => "Paused",
            Status::Unplayable => "Can't play this one",
        }
    }
}

/// A YouTube video id: eleven of letters, digits, `-` and `_`. Anything
/// else from the room is not played (it never reaches yt-dlp).
pub fn valid_video_id(id: &str) -> bool {
    id.len() == 11 && id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

/// A room's name: letters and digits, as the relay takes them.
pub fn valid_room(room: &str) -> bool {
    (16..=32).contains(&room.len()) && room.bytes().all(|b| b.is_ascii_alphanumeric())
}

/// Where people's pictures may come from: Discord's and YouTube's own
/// servers. A picture from anywhere else would have the app fetch whatever
/// address someone in the room chose.
const PICTURE_HOSTS: [&str; 4] = [
    "https://cdn.discordapp.com/",
    "https://yt3.ggpht.com/",
    "https://yt3.googleusercontent.com/",
    "https://lh3.googleusercontent.com/",
];

pub fn safe_avatar(url: Option<&str>) -> Option<&str> {
    url.filter(|u| u.len() <= 400 && PICTURE_HOSTS.iter().any(|host| u.starts_with(host)))
}

/// The room in an invite: a `native-ytm://join/<room>` link, the relay's
/// `https://…/j/<room>` page, or the room alone.
pub fn room_from_link(link: &str) -> Option<String> {
    let link = link.trim().trim_end_matches('/');
    let tail = link
        .strip_prefix("native-ytm://join/")
        .or_else(|| link.split_once("/j/").map(|(_, room)| room))
        .unwrap_or(link);
    let room = tail.split(['?', '#', '/']).next().unwrap_or("");
    valid_room(room).then(|| room.to_owned())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn video_ids() {
        assert!(valid_video_id("dQw4w9WgXcQ"));
        assert!(valid_video_id("-_abcdefghi"));
        assert!(!valid_video_id("--help12345x"));
        assert!(!valid_video_id("local:12345"));
        assert!(!valid_video_id("abc"));
    }

    #[test]
    fn rooms_from_links() {
        let room = "AbCdEfGhIjKlMnOpQrSt";
        assert_eq!(room_from_link(&format!("native-ytm://join/{room}")).as_deref(), Some(room));
        assert_eq!(room_from_link(&format!("native-ytm://join/{room}/")).as_deref(), Some(room));
        assert_eq!(room_from_link(&format!("https://relay.example.workers.dev/j/{room}")).as_deref(), Some(room));
        assert_eq!(room_from_link(&format!("  {room} ")).as_deref(), Some(room));
        assert_eq!(room_from_link("native-ytm://join/short"), None);
        assert_eq!(room_from_link("https://example.com/j/bad-room-name-here"), None);
    }

    #[test]
    fn permissions() {
        let full = Perms::default();
        assert!(full.full());
        let only_add = Perms { add: true, playback: false, queue: false };
        assert!(!Control::Next.allowed(only_add));
        assert!(!Control::Remove { uid: 3 }.allowed(only_add));
        assert!(Control::Seek { to: 4.0 }.allowed(Perms { playback: true, ..only_add }));
        // An older relay without permissions: full control.
        let welcome: In = serde_json::from_str(r#"{"t":"welcome","you":"a","peers":[],"state":null}"#).unwrap();
        assert!(matches!(welcome, In::Welcome { perms: None, .. }));
        let cmd: Control = serde_json::from_str(r#"{"do":"play","uid":7}"#).unwrap();
        assert_eq!(cmd, Control::Play { uid: 7 });
    }

    #[test]
    fn messages_parse() {
        let welcome: In = serde_json::from_str(
            r#"{"t":"welcome","you":"a1","peers":[{"id":"a1","name":"Ryan","avatar":null,"version":"0.5.0","host":true,"status":"host"}],"state":null,"chat":[],"locked":false,"host_away":false,"most":16}"#,
        )
        .unwrap();
        assert!(matches!(welcome, In::Welcome { ref peers, .. } if peers[0].host));
        let odd: In = serde_json::from_str(r#"{"t":"something_new","x":1}"#).unwrap();
        assert!(matches!(odd, In::Unknown));
        let peer: Peer = serde_json::from_str(r#"{"id":"b","name":"Alex","status":"dancing"}"#).unwrap();
        assert_eq!(peer.status, Status::Joining);
        let hello = serde_json::to_string(&Out::Hello {
            name: "Ryan".into(),
            avatar: None,
            version: "0.5.0".into(),
            client: "c".into(),
            host_key: None,
        })
        .unwrap();
        assert!(hello.starts_with(r#"{"t":"hello""#) && !hello.contains("host_key"));
    }
}
