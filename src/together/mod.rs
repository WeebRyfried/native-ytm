//! Listen together: one person (the host) plays, friends listen along in
//! step and chat. Friends join from the "Listen along" button on the host's
//! Discord profile, or from an invite link.
//!
//! No audio is passed around. The host's app tells a small relay what plays
//! and where (relay/, a Cloudflare Worker); each listener's app plays the
//! same song from YouTube itself, and keeps to the host's position by the
//! relay's clock. This module keeps the session: the connection, who is
//! there, the chat. Following the host's playback is the app's part
//! (src/app/together.rs).

pub mod net;
pub mod protocol;

use std::collections::VecDeque;
use std::sync::Arc;
use std::sync::mpsc::{Receiver, channel};

use protocol::{In, Out, Peer, State, Status};

/// The relay the app uses unless Settings name another (or, for tests,
/// `NATIVE_YTM_RELAY`): relay/, deployed on Cloudflare. Empty, Listen
/// together says it is unavailable.
pub const DEFAULT_RELAY: &str = "https://native-ytm-relay.ryanhaiqal09.workers.dev";
/// Lines of chat kept.
const CHAT_KEPT: usize = 200;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Connection {
    Connecting,
    Connected,
    Reconnecting,
}

/// A line in the chat: someone's message, or a note ("Alex joined").
#[derive(Debug, Clone)]
pub struct Line {
    pub id: String,
    /// Who wrote it; `None` for a note.
    pub from: Option<(String, String, Option<String>)>,
    pub text: String,
    /// Unix milliseconds.
    pub ts: i64,
}

impl Line {
    /// Whether it goes under the same name as `before`, the line above it:
    /// the same person's, within a few minutes.
    pub fn follows(&self, before: &Line) -> bool {
        const TOGETHER_MS: i64 = 7 * 60 * 1000;
        match (&self.from, &before.from) {
            (Some((id, ..)), Some((above, ..))) => id == above && self.ts - before.ts < TOGETHER_MS,
            _ => false,
        }
    }
}

/// Who the app says it is, from Discord when it is running.
#[derive(Debug, Clone, Default)]
pub struct Identity {
    pub name: String,
    pub avatar: Option<String>,
}

pub struct Session {
    pub room: String,
    pub hosting: bool,
    pub connection: Connection,
    /// This connection's id in the room, once welcomed.
    pub you: Option<String>,
    pub peers: Vec<Peer>,
    pub chat: VecDeque<Line>,
    pub locked: bool,
    pub most: u32,
    /// The host dropped out; the room waits a minute for them.
    pub host_away: bool,
    /// What the host plays, as last heard (listening).
    pub state: Option<State>,
    /// The host's Up Next (listening).
    pub queue: Vec<protocol::QueueItem>,
    /// What listeners may do: the host's choice, as last heard (or made).
    pub perms: protocol::Perms,
    /// The relay's clock less this PC's, in milliseconds, from the
    /// quickest ping answered; and that ping's round trip.
    clock: Option<(i64, i64)>,
    /// Chat lines not yet seen (the tab was not showing).
    pub unread: usize,
    /// Set once welcomed after a (re)connection, for the app to send what
    /// plays at once.
    pub fresh: bool,
    link: net::Link,
    events: Receiver<net::Event>,
}

impl Session {
    pub fn host(&self) -> Option<&Peer> {
        self.peers.iter().find(|p| p.host)
    }

    pub fn host_name(&self) -> String {
        self.host().map_or_else(|| "The host".to_owned(), |p| p.name.clone())
    }

    /// The relay's clock now, in Unix milliseconds.
    pub fn server_now(&self) -> i64 {
        net::now_ms() + self.clock.map_or(0, |(offset, _)| offset)
    }

    /// Where the host's song is now, in seconds.
    pub fn host_position(&self) -> Option<f64> {
        let state = self.state.as_ref()?;
        let moved = if state.playing { (self.server_now() - state.at).max(0) as f64 / 1000.0 } else { 0.0 };
        Some(state.pos + moved)
    }

    pub fn send(&self, message: Out) {
        self.link.send(message);
    }

    fn note(&mut self, text: String) {
        let ts = net::now_ms();
        self.push(Line { id: format!("note-{ts}-{}", self.chat.len()), from: None, text, ts });
    }

    fn push(&mut self, line: Line) {
        if self.chat.iter().any(|l| l.id == line.id) {
            return;
        }
        self.chat.push_back(line);
        while self.chat.len() > CHAT_KEPT {
            self.chat.pop_front();
        }
    }
}

/// What a session's messages mean for the rest of the app.
#[derive(Debug)]
pub enum Happened {
    Joined(String),
    Left(String),
    Chat { name: String, text: String },
    /// The host sent what plays.
    State,
    /// To the host: someone's song for the queue.
    Add { name: String, track: crate::api::model::Track, next: bool },
    /// To the host: someone's command, already checked against the
    /// permissions.
    Control { name: String, cmd: protocol::Control },
    /// The session is over, and why (in words).
    Ended(String),
}

/// The app's Listen together: no session, or one.
pub struct Together {
    pub session: Option<Session>,
    /// An invite opened (a link clicked), waiting for the person to say yes.
    pub invite: Option<String>,
    /// What the invite box in the Together tab holds.
    pub link_draft: String,
    /// The chat box.
    pub draft: String,
    /// The name box before a session, once shown (what the person typed).
    pub name_draft: Option<String>,
    /// This install's id, for the host's kicks to hold.
    pub client: String,
    runtime: tokio::runtime::Handle,
    wake: Arc<dyn Fn() + Send + Sync>,
}

impl Together {
    pub fn new(runtime: tokio::runtime::Handle, client: String, wake: Arc<dyn Fn() + Send + Sync>) -> Self {
        Self { session: None, invite: None, link_draft: String::new(), draft: String::new(), name_draft: None, client, runtime, wake }
    }

    pub fn hosting(&self) -> bool {
        self.session.as_ref().is_some_and(|s| s.hosting)
    }

    pub fn listening(&self) -> bool {
        self.session.as_ref().is_some_and(|s| !s.hosting)
    }

    /// Opens a new room, as its host.
    pub fn start(&mut self, relay: &str, me: &Identity) {
        let room = random_token(20);
        let key = random_token(32);
        self.open(relay, room, Some(key), me);
    }

    /// Joins someone's room.
    pub fn join(&mut self, relay: &str, room: String, me: &Identity) {
        self.open(relay, room, None, me);
    }

    fn open(&mut self, relay: &str, room: String, host_key: Option<String>, me: &Identity) {
        self.leave();
        let hosting = host_key.is_some();
        let hello = Out::Hello {
            name: me.name.clone(),
            avatar: protocol::safe_avatar(me.avatar.as_deref()).map(str::to_owned),
            version: env!("CARGO_PKG_VERSION").to_owned(),
            client: self.client.clone(),
            host_key,
        };
        let (tx, events) = channel();
        let url = socket_url(relay, &room);
        log::info!("Listen together: {} room {room}", if hosting { "opening" } else { "joining" });
        let link = net::connect(&self.runtime, url, hello, tx, self.wake.clone());
        self.session = Some(Session {
            room,
            hosting,
            connection: Connection::Connecting,
            you: None,
            peers: Vec::new(),
            chat: VecDeque::new(),
            locked: false,
            most: 16,
            host_away: false,
            state: None,
            queue: Vec::new(),
            perms: protocol::Perms::default(),
            clock: None,
            unread: 0,
            fresh: false,
            link,
            events,
        });
    }

    /// Leaves the room; the host ends it for everyone.
    pub fn leave(&mut self) {
        // Dropping the link closes the socket, after what was sent.
        if let Some(session) = self.session.take()
            && session.hosting
        {
            session.send(Out::End);
        }
    }

    /// The invite page for the room, for Discord's button and to copy.
    pub fn invite_url(&self, relay: &str) -> Option<String> {
        self.session.as_ref().map(|s| format!("{}/j/{}", relay.trim_end_matches('/'), s.room))
    }

    /// Takes in what the connection said. `chat_seen`: the chat is showing.
    pub fn poll(&mut self, chat_seen: bool) -> Vec<Happened> {
        let mut out = Vec::new();
        let Some(session) = self.session.as_mut() else {
            return out;
        };
        let mut ended = None;
        while let Ok(event) = session.events.try_recv() {
            match event {
                net::Event::Connected => session.connection = Connection::Connected,
                net::Event::Reconnecting => session.connection = Connection::Reconnecting,
                net::Event::Stopped(reason) => {
                    ended = Some(ended_words(&reason, session.hosting, &session.host_name()));
                }
                net::Event::Message(message) => handle(session, message, chat_seen, &mut out),
            }
        }
        if let Some(words) = ended {
            self.session = None;
            out.push(Happened::Ended(words));
        }
        out
    }
}

fn handle(session: &mut Session, message: In, chat_seen: bool, out: &mut Vec<Happened>) {
    match message {
        In::Welcome { you, peers, state, chat, locked, host_away, most, queue, perms } => {
            if !session.hosting {
                session.queue = queue;
                session.perms = perms.unwrap_or_default();
            }
            session.you = Some(you);
            session.peers = peers;
            session.locked = locked;
            session.host_away = host_away && !session.hosting;
            if most > 0 {
                session.most = most;
            }
            for line in chat {
                session.push(Line { id: line.id, from: Some((line.from.id, line.from.name, line.from.avatar)), text: line.text, ts: line.ts });
            }
            if !session.hosting {
                session.state = state;
                out.push(Happened::State);
            }
            session.fresh = true;
        }
        In::Joined { peer } => {
            let name = peer.name.clone();
            session.peers.retain(|p| p.id != peer.id);
            session.peers.push(peer);
            session.note(format!("{name} joined"));
            out.push(Happened::Joined(name));
        }
        In::Left { id } => {
            if let Some(i) = session.peers.iter().position(|p| p.id == id) {
                let peer = session.peers.remove(i);
                if !peer.host {
                    session.note(format!("{} left", peer.name));
                    out.push(Happened::Left(peer.name));
                }
            }
        }
        In::Peer { peer } => {
            if let Some(p) = session.peers.iter_mut().find(|p| p.id == peer.id) {
                *p = peer;
            }
        }
        In::State(state) => {
            if !session.hosting {
                session.state = Some(state);
                out.push(Happened::State);
            }
        }
        In::Queue { items } => {
            if !session.hosting {
                session.queue = items;
            }
        }
        In::Add { from, track, next } => {
            if session.hosting && session.perms.add {
                out.push(Happened::Add { name: from.name, track, next });
            }
        }
        In::Perms { perms } => {
            if !session.hosting {
                session.perms = perms;
            }
        }
        In::Control { from, cmd } => {
            if session.hosting && cmd.allowed(session.perms) {
                out.push(Happened::Control { name: from.name, cmd });
            }
        }
        In::Chat(line) => {
            let mine = session.you.as_deref() == Some(line.from.id.as_str());
            if !mine {
                out.push(Happened::Chat { name: line.from.name.clone(), text: line.text.clone() });
                if !chat_seen {
                    session.unread += 1;
                }
            }
            session.push(Line { id: line.id, from: Some((line.from.id, line.from.name, line.from.avatar)), text: line.text, ts: line.ts });
        }
        In::Pong { c, s } => {
            let now = net::now_ms();
            let rtt = (now - c).max(0);
            // The relay's clock was read about halfway through the trip.
            let offset = s - (c + rtt / 2);
            if session.clock.is_none_or(|(_, best)| rtt <= best + 20) {
                session.clock = Some((offset, rtt));
            }
        }
        In::Locked { on } => session.locked = on,
        In::HostAway => {
            session.host_away = true;
            let name = session.host_name();
            session.note(format!("{name} disconnected"));
        }
        In::HostBack => {
            session.host_away = false;
            let name = session.host_name();
            session.note(format!("{name} is back"));
        }
        In::Error { text } => session.note(text),
        In::Closed { .. } | In::Unknown => {}
    }
}

fn ended_words(reason: &str, hosting: bool, host: &str) -> String {
    match reason {
        "ended" if hosting => "The session ended".to_owned(),
        "ended" => format!("{host} ended the session"),
        "kicked" => "You were removed from the session".to_owned(),
        "full" => "That session is full".to_owned(),
        "locked" => "That session isn't letting anyone else in".to_owned(),
        "no_session" => "That session has ended".to_owned(),
        "taken" | "replaced" => "The session was opened somewhere else".to_owned(),
        "unreachable" => "Couldn't reach the Listen together server".to_owned(),
        _ => "The session closed".to_owned(),
    }
}

/// `https://relay` → `wss://relay/ws/<room>` (and `http` → `ws`, for a
/// relay run locally).
fn socket_url(relay: &str, room: &str) -> String {
    let relay = relay.trim().trim_end_matches('/');
    let base = if let Some(rest) = relay.strip_prefix("https://") {
        format!("wss://{rest}")
    } else if let Some(rest) = relay.strip_prefix("http://") {
        format!("ws://{rest}")
    } else {
        format!("wss://{relay}")
    };
    format!("{base}/ws/{room}")
}

/// Letters and digits, `len` of them, from the system's randomness.
pub fn random_token(len: usize) -> String {
    const ALPHABET: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
    let mut bytes = vec![0u8; len];
    if getrandom::fill(&mut bytes).is_err() {
        // No randomness from the system (never seen): the clock, mixed.
        let mut x = net::now_ms() as u64 ^ u64::from(std::process::id()).rotate_left(32);
        for b in &mut bytes {
            x ^= x << 13;
            x ^= x >> 7;
            x ^= x << 17;
            *b = x as u8;
        }
    }
    // 62 letters: 248 of the 256 byte values map evenly; the rest are
    // folded in, a bias too small to matter for a room's name.
    bytes.iter().map(|b| ALPHABET[usize::from(*b) % ALPHABET.len()] as char).collect()
}

/// Whether a status is worth telling the host about (it changed).
pub fn report_status(session: &Session, status: Status, last: &mut Option<Status>) {
    if *last != Some(status) {
        *last = Some(status);
        session.send(Out::Status { status });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn one_persons_messages_go_under_one_name() {
        let line = |from: Option<&str>, ts: i64| Line { id: String::new(), from: from.map(|id| (id.into(), "Name".into(), None)), text: "hi".into(), ts };
        let first = line(Some("a"), 0);
        assert!(line(Some("a"), 60_000).follows(&first));
        assert!(!line(Some("b"), 60_000).follows(&first), "someone else's, of the same name");
        assert!(!line(Some("a"), 8 * 60_000).follows(&first), "a while later");
        // A note between starts afresh.
        assert!(!line(None, 1).follows(&first) && !line(Some("a"), 2).follows(&line(None, 1)));
    }

    #[test]
    fn socket_urls() {
        assert_eq!(socket_url("https://r.example.dev/", "ROOM"), "wss://r.example.dev/ws/ROOM");
        assert_eq!(socket_url("http://127.0.0.1:8787", "ROOM"), "ws://127.0.0.1:8787/ws/ROOM");
    }

    #[test]
    fn tokens() {
        let a = random_token(20);
        assert_eq!(a.len(), 20);
        assert!(protocol::valid_room(&a));
        assert_ne!(a, random_token(20));
    }
}
