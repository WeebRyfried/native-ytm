//! Your devices: every copy of the app signed in to the same YouTube Music
//! account, on a PC, a phone or a tablet, sees the others by name and what
//! each plays, and can control one ("pause", "next") or move the music to
//! it, its queue and its place with it.
//!
//! They meet at the relay (relay/, a Cloudflare Worker, `/d/<account>`),
//! as a phone on mobile data cannot reach a PC at home itself. `<account>`
//! is a hash the apps make of the account, so the relay never learns whose
//! it is. No audio goes through it: a device that takes the music over
//! plays it from YouTube itself. This module keeps the connection and the
//! list; the app's part (src/app/devices.rs) plays and is played.

use std::sync::Arc;
use std::sync::mpsc::{Receiver, Sender, channel};
use std::time::{Duration, Instant};

use futures_util::{SinkExt, StreamExt};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender, unbounded_channel};
use tokio_tungstenite::tungstenite::Message;

use crate::api::model::Track;
use crate::settings::Repeat;

/// How long the list is kept with the relay out of reach.
const KEPT_OFFLINE: Duration = Duration::from_secs(20);
/// How long a device that left is waited for.
const KEPT_LEFT: Duration = Duration::from_secs(30);

/// What sort of device, for its icon.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Kind {
    Computer,
    Phone,
    Tablet,
}

/// What a device plays, and where it was by the relay's clock (`s`, ms).
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct Playing {
    #[serde(default)]
    pub track: Option<Track>,
    #[serde(default)]
    pub pos: f64,
    #[serde(default)]
    pub playing: bool,
    #[serde(default)]
    pub volume: f32,
    #[serde(default)]
    pub shuffle: bool,
    #[serde(default)]
    pub repeat: Repeat,
    #[serde(default)]
    pub s: i64,
}

/// A command for another device.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "do", rename_all = "snake_case")]
pub enum Cmd {
    /// Play, or pause.
    Toggle,
    Next,
    Previous,
    Seek { to: f64 },
    Volume { to: f32 },
    Shuffle { on: bool },
    Repeat { to: Repeat },
    /// Hand the music over to this device (`id`): it gets a `Take`, and the
    /// one handing over stops.
    HandTo { id: String },
    /// Play these (the first now, from `pos`; the rest next): handed over
    /// from another device, or started there for this one. `radio`: one
    /// song, its radio to follow; `title`: what the queue is called.
    Take {
        tracks: Vec<Track>,
        pos: f64,
        playing: bool,
        #[serde(default, skip_serializing_if = "std::ops::Not::not")]
        radio: bool,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        title: Option<String>,
    },
    /// Add these after the song playing (`next`), or at the end.
    Add { tracks: Vec<Track>, next: bool },
}

/// From the app to the relay.
#[derive(Debug, Clone, Serialize)]
#[serde(tag = "t", rename_all = "snake_case")]
enum Out {
    Hello { id: String, name: String, kind: Kind, version: String },
    State { track: Option<Track>, pos: f64, playing: bool, volume: f32, shuffle: bool, repeat: Repeat },
    Control { to: String, cmd: Cmd },
    Ping { c: i64 },
}

/// A device as the relay tells of it.
#[derive(Debug, Clone, Deserialize)]
struct Info {
    id: String,
    name: String,
    kind: Kind,
    #[serde(default)]
    version: Option<String>,
    #[serde(default)]
    state: Option<Playing>,
}

/// From the relay to the app.
#[derive(Debug, Clone, Deserialize)]
#[serde(tag = "t", rename_all = "snake_case")]
enum In {
    Welcome { devices: Vec<Info> },
    Joined { device: Info },
    Left { id: String },
    State { id: String, state: Playing },
    Control { from: String, cmd: Cmd },
    Pong { c: i64, s: i64 },
    Closed { reason: String },
}

/// Another device of the account.
#[derive(Clone, Debug)]
pub struct Device {
    pub id: String,
    pub name: String,
    pub kind: Kind,
    pub version: Option<String>,
    pub state: Option<Playing>,
}

/// This device, as the others see it.
#[derive(Clone, Debug)]
pub struct Me {
    pub id: String,
    pub name: String,
    pub kind: Kind,
}

/// What came in since the last look.
#[derive(Debug)]
pub enum Happened {
    /// The list changed, or what one plays.
    Changed,
    /// Another device asks this one to do something.
    Control { from: String, cmd: Cmd },
}

/// The account's room at the relay: `<account>`, from the account's handle
/// (or, without one, its name and picture). Every device signed in to it
/// makes the same.
pub fn account_key(handle: Option<&str>, name: &str, photo: Option<&str>) -> String {
    let who = match handle.map(str::trim).filter(|h| !h.is_empty()) {
        Some(handle) => format!("handle {}", handle.to_lowercase()),
        None => format!("name {}\nphoto {}", name.trim(), photo.unwrap_or_default()),
    };
    let digest = Sha256::digest(format!("native-ytm devices\n{who}").as_bytes());
    digest.iter().map(|b| format!("{b:02x}")).collect()
}

/// A new id for this install, kept by the app.
pub fn new_id() -> String {
    let mut bytes = [0u8; 12];
    let _ = getrandom::fill(&mut bytes);
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

pub struct Devices {
    pub me: Me,
    /// The others, in the order they came.
    pub list: Vec<Device>,
    /// Connected to the relay right now.
    pub online: bool,
    /// When the connection to the relay dropped: the list is kept a while,
    /// as it most often comes straight back.
    offline_since: Option<Instant>,
    /// Devices that left a moment ago, and when: a phone changing networks
    /// comes back within seconds, and the bar connected to it waits.
    left: Vec<(Device, Instant)>,
    /// The account this is connected for (`account_key`) and where.
    joined: Option<(String, String)>,
    link: Option<UnboundedSender<Out>>,
    events: Receiver<Event>,
    sender: Sender<Event>,
    /// The relay's clock less this one's, in ms, as last measured.
    offset: Option<i64>,
    runtime: tokio::runtime::Handle,
    wake: Arc<dyn Fn() + Send + Sync>,
}

impl Devices {
    pub fn new(runtime: tokio::runtime::Handle, me: Me, wake: Arc<dyn Fn() + Send + Sync>) -> Self {
        let (sender, events) = channel();
        Self {
            me,
            list: Vec::new(),
            online: false,
            offline_since: None,
            left: Vec::new(),
            joined: None,
            link: None,
            events,
            sender,
            offset: None,
            runtime,
            wake,
        }
    }

    /// Connects for this account at this relay (none: lets go), unless it
    /// already is.
    pub fn join(&mut self, at: Option<(String, String)>) {
        if self.joined == at {
            return;
        }
        // Dropping the old sender closes its socket.
        self.link = None;
        self.list.clear();
        self.left.clear();
        self.online = false;
        self.offline_since = None;
        self.offset = None;
        self.joined = at.clone();
        // What the old connection still says is not for the new one.
        let (sender, events) = channel();
        self.sender = sender;
        self.events = events;
        let Some((relay, account)) = at else {
            return;
        };
        let url = format!("{}/d/{account}", relay.trim_end_matches('/').replacen("http", "ws", 1));
        let hello = Out::Hello {
            id: self.me.id.clone(),
            name: self.me.name.clone(),
            kind: self.me.kind,
            version: env!("CARGO_PKG_VERSION").to_owned(),
        };
        let (tx, rx) = unbounded_channel();
        self.runtime.spawn(run(url, hello, rx, self.sender.clone(), self.wake.clone()));
        self.link = Some(tx);
    }

    pub fn joined(&self) -> bool {
        self.joined.is_some()
    }

    /// What came in, applied to the list.
    pub fn poll(&mut self) -> Vec<Happened> {
        let mut out = Vec::new();
        while let Ok(event) = self.events.try_recv() {
            match event {
                Event::Connected => {
                    // The relay says who is there in its welcome.
                    self.online = true;
                    self.offline_since = None;
                    out.push(Happened::Changed);
                }
                Event::Reconnecting => {
                    // Kept as they were for now: most drops are a moment.
                    self.online = false;
                    self.offline_since.get_or_insert_with(Instant::now);
                    out.push(Happened::Changed);
                }
                Event::Stopped => {
                    self.online = false;
                    self.offline_since = None;
                    self.list.clear();
                    self.left.clear();
                    out.push(Happened::Changed);
                }
                Event::Message(message) => match message {
                    In::Welcome { devices } => {
                        let devices: Vec<Device> = devices.into_iter().map(Device::from).collect();
                        // Those gone while this one was away left too.
                        let now = Instant::now();
                        for gone in self.list.drain(..).filter(|d| !devices.iter().any(|n| n.id == d.id)) {
                            self.left.push((gone, now));
                        }
                        self.left.retain(|(d, _)| !devices.iter().any(|n| n.id == d.id));
                        self.list = devices;
                        out.push(Happened::Changed);
                    }
                    In::Joined { device } => {
                        let mut device = Device::from(device);
                        // Back after a moment: as it was until it says.
                        if let Some(i) = self.left.iter().position(|(d, _)| d.id == device.id) {
                            let (was, _) = self.left.remove(i);
                            device.state = device.state.or(was.state);
                        }
                        self.list.retain(|d| d.id != device.id);
                        self.list.push(device);
                        out.push(Happened::Changed);
                    }
                    In::Left { id } => {
                        if let Some(i) = self.list.iter().position(|d| d.id == id) {
                            let gone = self.list.remove(i);
                            self.left.retain(|(d, _)| d.id != id);
                            self.left.push((gone, Instant::now()));
                        }
                        out.push(Happened::Changed);
                    }
                    In::State { id, state } => {
                        if let Some(device) = self.list.iter_mut().find(|d| d.id == id) {
                            device.state = Some(state);
                            out.push(Happened::Changed);
                        }
                    }
                    In::Control { from, cmd } => out.push(Happened::Control { from, cmd }),
                    In::Pong { c, s } => {
                        let now = now_ms();
                        // Halfway through the round trip, the relay read its clock.
                        let offset = s - (c + now) / 2;
                        self.offset = Some(self.offset.map_or(offset, |o| (o * 3 + offset) / 4));
                    }
                    In::Closed { reason } => log::info!("Devices: the relay closed the connection ({reason})"),
                },
            }
        }
        // Out of reach for long, or gone for good: no longer listed.
        if self.offline_since.is_some_and(|at| at.elapsed() > KEPT_OFFLINE) && !self.list.is_empty() {
            self.left.clear();
            self.list.clear();
            out.push(Happened::Changed);
        }
        let before = self.left.len();
        self.left.retain(|(_, at)| at.elapsed() <= KEPT_LEFT);
        if self.left.len() != before {
            out.push(Happened::Changed);
        }
        out
    }

    /// A device that left a moment ago and may yet come back.
    pub fn lost(&self, id: &str) -> Option<&Device> {
        self.left.iter().find(|(d, _)| d.id == id).map(|(d, _)| d)
    }

    /// Tells the others what this one plays.
    pub fn publish(&self, state: Playing) {
        let Playing { track, pos, playing, volume, shuffle, repeat, .. } = state;
        self.send(Out::State { track, pos, playing, volume, shuffle, repeat });
    }

    pub fn control(&self, to: &str, cmd: Cmd) {
        self.send(Out::Control { to: to.to_owned(), cmd });
    }

    fn send(&self, message: Out) {
        if let Some(link) = &self.link {
            let _ = link.send(message);
        }
    }

    pub fn get(&self, id: &str) -> Option<&Device> {
        self.list.iter().find(|d| d.id == id)
    }

    /// Where a device is in its song now, by the relay's clock.
    pub fn position(&self, device: &Device) -> f64 {
        let Some(state) = &device.state else {
            return 0.0;
        };
        if !state.playing {
            return state.pos;
        }
        let relay_now = now_ms() + self.offset.unwrap_or(0);
        let since = ((relay_now - state.s).max(0) as f64) / 1000.0;
        let pos = state.pos + since;
        match state.track.as_ref().and_then(|t| t.duration) {
            Some(duration) => pos.min(f64::from(duration)),
            None => pos,
        }
    }

    /// Where a device was, and when by this one's clock (ms since 1970):
    /// for an interface that works out where it is from there itself.
    pub fn anchor(&self, device: &Device) -> Option<(f64, i64)> {
        let state = device.state.as_ref()?;
        Some((state.pos, state.s - self.offset.unwrap_or(0)))
    }

    /// What a device plays, as this one expects it to after a command, until
    /// the device says so itself.
    pub fn assume(&mut self, id: &str, track: Option<Track>, pos: f64, playing: bool) {
        let s = now_ms() + self.offset.unwrap_or(0);
        if let Some(device) = self.list.iter_mut().find(|d| d.id == id) {
            let was = device.state.take().unwrap_or_default();
            device.state = Some(Playing { track, pos, playing, s, ..was });
        }
    }

    /// A device's shuffle or repeat as just set from here.
    pub fn assume_order(&mut self, id: &str, shuffle: Option<bool>, repeat: Option<Repeat>) {
        if let Some(state) = self.list.iter_mut().find(|d| d.id == id).and_then(|d| d.state.as_mut()) {
            state.shuffle = shuffle.unwrap_or(state.shuffle);
            state.repeat = repeat.unwrap_or(state.repeat);
        }
    }

    /// A device's volume as just set from here: whether it moved enough to
    /// be worth sending (a slider sends many, and the relay takes a few a
    /// second).
    pub fn assume_volume(&mut self, id: &str, to: f32) -> bool {
        let Some(state) = self.list.iter_mut().find(|d| d.id == id).and_then(|d| d.state.as_mut()) else {
            return true;
        };
        let worth = (state.volume - to).abs() >= 0.04 || to <= 0.0 || to >= 1.0;
        if worth {
            state.volume = to;
        }
        worth
    }

    /// The device playing now, of the others; the one that started last
    /// when more than one is.
    pub fn playing_elsewhere(&self) -> Option<&Device> {
        self.list
            .iter()
            .filter(|d| d.state.as_ref().is_some_and(|s| s.playing && s.track.is_some()))
            .max_by_key(|d| d.state.as_ref().map_or(0, |s| s.s))
    }
}

impl From<Info> for Device {
    fn from(info: Info) -> Self {
        Self { id: info.id, name: info.name, kind: info.kind, version: info.version, state: info.state }
    }
}

// ---- The connection ---------------------------------------------------------------------

#[derive(Debug)]
enum Event {
    Connected,
    Reconnecting,
    Message(In),
    Stopped,
}

/// Connects, says hello, passes messages both ways and keeps the clock
/// measured; after a drop (a network change, a laptop waking) it connects
/// again, for as long as the app holds on. Unlike a Listen together room
/// this never gives up: the relay out of reach only means no devices.
async fn run(url: String, hello: Out, mut rx: UnboundedReceiver<Out>, events: Sender<Event>, wake: Arc<dyn Fn() + Send + Sync>) {
    let emit = |event: Event| {
        let _ = events.send(event);
        wake();
    };
    let mut failures = 0u32;
    // What this device plays, sent again after every reconnection.
    let mut last_state: Option<Out> = None;
    loop {
        let attempt = tokio::time::timeout(Duration::from_secs(10), tokio_tungstenite::connect_async(url.as_str())).await;
        let mut socket = match attempt {
            Ok(Ok((socket, _))) => socket,
            _ => {
                failures += 1;
                if failures == 3 {
                    log::info!("Devices: the relay is out of reach; trying now and then");
                }
                if wait_or_quit(&mut rx, &mut last_state, backoff(failures)).await {
                    return;
                }
                continue;
            }
        };
        let text = serde_json::to_string(&hello).unwrap_or_default();
        if socket.send(Message::text(text)).await.is_err() {
            failures += 1;
            continue;
        }
        if let Some(state) = &last_state {
            let _ = socket.send(Message::text(serde_json::to_string(state).unwrap_or_default())).await;
        }
        failures = 0;
        emit(Event::Connected);
        for _ in 0..2 {
            let _ = socket.send(ping()).await;
        }
        // The relay drops sockets that go quiet for long.
        let mut pings = tokio::time::interval_at(tokio::time::Instant::now() + Duration::from_secs(30), Duration::from_secs(30));
        let closed = loop {
            tokio::select! {
                incoming = socket.next() => match incoming {
                    Some(Ok(Message::Text(text))) => match serde_json::from_str::<In>(&text) {
                        Ok(In::Closed { reason }) => break Some(reason),
                        Ok(message) => emit(Event::Message(message)),
                        Err(error) => log::debug!("Devices: a message not understood: {error}"),
                    },
                    // Another copy of this device connected in its place.
                    Some(Ok(Message::Close(frame))) => break frame.map(|f| f.reason.to_string()).filter(|r| r == "replaced"),
                    None | Some(Err(_)) => break None,
                    Some(Ok(_)) => {}
                },
                outgoing = rx.recv() => match outgoing {
                    Some(message) => {
                        if matches!(message, Out::State { .. }) {
                            last_state = Some(message.clone());
                        }
                        let text = serde_json::to_string(&message).unwrap_or_default();
                        if socket.send(Message::text(text)).await.is_err() {
                            break None;
                        }
                    }
                    None => {
                        let _ = socket.close(None).await;
                        return;
                    }
                },
                _ = pings.tick() => {
                    if socket.send(ping()).await.is_err() {
                        break None;
                    }
                }
            }
        };
        if let Some(reason) = closed {
            log::info!("Devices: closed by the relay ({reason})");
            let _ = socket.close(None).await;
            // Another copy with this id took over, or the relay turned this
            // away: nothing to gain from trying again.
            if reason == "bad" || reason == "replaced" {
                return emit(Event::Stopped);
            }
        }
        emit(Event::Reconnecting);
        failures += 1;
        if wait_or_quit(&mut rx, &mut last_state, backoff(failures)).await {
            return;
        }
    }
}

fn ping() -> Message {
    Message::text(serde_json::to_string(&Out::Ping { c: now_ms() }).unwrap_or_default())
}

fn backoff(failures: u32) -> Duration {
    Duration::from_secs(match failures {
        0 | 1 => 1,
        2 => 3,
        3 => 10,
        4 => 30,
        _ => 60,
    })
}

/// Waits `delay`, keeping the last state the app sends meanwhile (to send
/// once connected) and dropping commands, which would come late. True when
/// the app let go.
async fn wait_or_quit(rx: &mut UnboundedReceiver<Out>, last_state: &mut Option<Out>, delay: Duration) -> bool {
    let sleep = tokio::time::sleep(delay);
    tokio::pin!(sleep);
    loop {
        tokio::select! {
            _ = &mut sleep => return false,
            message = rx.recv() => match message {
                None => return true,
                Some(state @ Out::State { .. }) => *last_state = Some(state),
                Some(_) => {}
            },
        }
    }
}

fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map_or(0, |d| d.as_millis() as i64)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn one_account_one_key() {
        let a = account_key(Some("@Someone"), "Someone", None);
        assert_eq!(a, account_key(Some(" @someone "), "Another name", Some("https://x")));
        assert_eq!(a.len(), 64);
        assert_ne!(a, account_key(Some("@someone-else"), "Someone", None));
        // Without a handle, the name and picture.
        let b = account_key(None, "Someone", Some("https://lh3.googleusercontent.com/a/x"));
        assert_ne!(a, b);
        assert_eq!(b, account_key(Some(""), "Someone", Some("https://lh3.googleusercontent.com/a/x")));
    }

    #[test]
    fn commands_read_as_the_relay_passes_them() {
        let toggle: Cmd = serde_json::from_str(r#"{"do":"toggle"}"#).unwrap();
        assert_eq!(toggle, Cmd::Toggle);
        let seek: Cmd = serde_json::from_str(r#"{"do":"seek","to":12.5}"#).unwrap();
        assert_eq!(seek, Cmd::Seek { to: 12.5 });
        let hand = serde_json::to_string(&Cmd::HandTo { id: "abc".into() }).unwrap();
        assert_eq!(hand, r#"{"do":"hand_to","id":"abc"}"#);
        let message: In = serde_json::from_str(r#"{"t":"control","from":"pc","cmd":{"do":"next"}}"#).unwrap();
        assert!(matches!(message, In::Control { cmd: Cmd::Next, .. }));
    }

    #[test]
    fn a_welcome_reads() {
        let text = r#"{"t":"welcome","you":"me-000000001","devices":[{"id":"pc-0000000001","name":"DESKTOP-TEST","kind":"computer","version":"0.5.6","state":{"track":{"video_id":"dQw4w9WgXcQ","title":"Song"},"pos":12.5,"playing":true,"volume":0.8,"s":1000}}]}"#;
        let In::Welcome { devices } = serde_json::from_str::<In>(text).unwrap() else { panic!() };
        let device = Device::from(devices[0].clone());
        assert_eq!(device.kind, Kind::Computer);
        assert_eq!(device.state.unwrap().track.unwrap().video_id, "dQw4w9WgXcQ");
    }

    #[test]
    fn the_new_commands_read_and_the_old_still_do() {
        let take = Cmd::Take { tracks: vec![], pos: 0.0, playing: true, radio: false, title: None };
        assert_eq!(serde_json::to_string(&take).unwrap(), r#"{"do":"take","tracks":[],"pos":0.0,"playing":true}"#);
        // As 0.5.7 sends it.
        let old: Cmd = serde_json::from_str(r#"{"do":"take","tracks":[],"pos":3.0,"playing":false}"#).unwrap();
        assert!(matches!(old, Cmd::Take { radio: false, title: None, .. }));
        let repeat: Cmd = serde_json::from_str(r#"{"do":"repeat","to":"All"}"#).unwrap();
        assert_eq!(repeat, Cmd::Repeat { to: Repeat::All });
        let add: Cmd = serde_json::from_str(r#"{"do":"add","tracks":[],"next":true}"#).unwrap();
        assert!(matches!(add, Cmd::Add { next: true, .. }));
        // A state from 0.5.7, without shuffle or repeat.
        let state: Playing = serde_json::from_str(r#"{"track":null,"pos":1.0,"playing":true,"volume":1.0,"s":5}"#).unwrap();
        assert!(!state.shuffle && state.repeat == Repeat::Off);
    }

    #[test]
    fn a_device_away_a_moment_is_waited_for() {
        let (runtime, me) = (tokio::runtime::Runtime::new().unwrap(), Me { id: "me".into(), name: "Me".into(), kind: Kind::Phone });
        let mut devices = Devices::new(runtime.handle().clone(), me, Arc::new(|| {}));
        let info = |id: &str| Info {
            id: id.into(),
            name: id.into(),
            kind: Kind::Tablet,
            version: None,
            state: Some(Playing { playing: true, ..Playing::default() }),
        };
        let tell = |devices: &mut Devices, event: Event| {
            devices.sender.send(event).unwrap();
            devices.poll();
        };
        tell(&mut devices, Event::Connected);
        tell(&mut devices, Event::Message(In::Welcome { devices: vec![info("tab")] }));
        assert!(devices.get("tab").is_some());
        tell(&mut devices, Event::Message(In::Left { id: "tab".into() }));
        assert!(devices.get("tab").is_none());
        assert!(devices.lost("tab").is_some());
        // Back: as it was until it says otherwise.
        tell(&mut devices, Event::Message(In::Joined { device: Info { state: None, ..info("tab") } }));
        assert!(devices.lost("tab").is_none());
        assert!(devices.get("tab").and_then(|d| d.state.as_ref()).is_some_and(|s| s.playing));
        // This one's own connection drops: the list stays for now.
        tell(&mut devices, Event::Reconnecting);
        assert!(!devices.online && devices.get("tab").is_some());
        // Back, and the tablet went meanwhile.
        tell(&mut devices, Event::Connected);
        tell(&mut devices, Event::Message(In::Welcome { devices: vec![] }));
        assert!(devices.get("tab").is_none() && devices.lost("tab").is_some());
    }

    #[test]
    fn where_a_device_is_now() {
        let (runtime, me) = (tokio::runtime::Runtime::new().unwrap(), Me { id: "me".into(), name: "Me".into(), kind: Kind::Phone });
        let devices = Devices::new(runtime.handle().clone(), me, Arc::new(|| {}));
        let track = Track { video_id: "x".into(), title: "x".into(), duration: Some(100), ..Track::default() };
        let mut device = Device { id: "pc".into(), name: "PC".into(), kind: Kind::Computer, version: None, state: None };
        device.state = Some(Playing { track: Some(track.clone()), pos: 10.0, playing: false, volume: 1.0, s: now_ms() - 5000, ..Playing::default() });
        assert_eq!(devices.position(&device), 10.0);
        device.state = Some(Playing { track: Some(track), pos: 10.0, playing: true, volume: 1.0, s: now_ms() - 5000, ..Playing::default() });
        assert!((devices.position(&device) - 15.0).abs() < 0.5);
    }
}
