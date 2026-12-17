//! Between the app and the Compose interface: the app's loop on a thread
//! of its own, its state told in named slices of JSON as each changes, and
//! what the interface asks for, as `Action`s (or [`Ui`], for what the
//! desktop's views did to the app themselves).

use std::collections::HashMap;
use std::collections::hash_map::DefaultHasher;
use std::hash::{Hash, Hasher};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{Sender, channel};
use std::sync::{Arc, OnceLock};
use std::time::{Duration, Instant};

use parking_lot::Mutex;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

use crate::api::model::Track;
use crate::app::{App, UpgradePhase};
use crate::cache::Mark;
use crate::host::{self, Ctx};
use crate::model::{Action, LibraryTab, Loadable, Route, SideTab};
use crate::theme::{self, Theme};

/// What the desktop's views changed on the app directly.
#[derive(Clone, Debug, Serialize, Deserialize)]
pub enum Ui {
    /// The app is on screen, or not.
    Visible(bool),
    /// The full player open or shut, and which of its tabs shows.
    FullView(bool),
    FullTab(SideTab),
    /// What the search box holds.
    SearchInput(String),
    CloseSignIn,
    ClosePicker,
    /// "New playlist", for these songs.
    NewPlaylist(Vec<Track>),
    CloseNewPlaylist,
    CloseRename,
    CloseDelete,
    CloseWhatsNew,
    LastFmForm(String, String),
    TogetherName(String),
    TogetherDraft(String),
    /// A link or text opened with the app.
    Link(String),
    FoldersChanged,
    Save,
    /// An action for this device itself, whatever the bar is connected to:
    /// from the notification, the headphones, a call.
    Here(Box<Action>),
}

#[derive(Deserialize)]
#[serde(untagged)]
enum In {
    Action(Box<Action>),
    Ui(Ui),
}

struct Running {
    tx: Sender<In>,
    waker: Ctx,
    live: Arc<Live>,
}

/// What the interface reads on every frame, without waiting for the loop.
struct Live {
    /// Where the bar's song was, when that was, and whether it is moving:
    /// here, or on the device the bar is connected to.
    position: Mutex<(f64, Instant)>,
    moving: AtomicBool,
    /// The same of what plays here.
    here: Mutex<(f64, Instant)>,
    here_moving: AtomicBool,
    scope: Mutex<Option<Arc<crate::visualiser::Scope>>>,
    analyser: Mutex<(crate::visualiser::Analyser, Instant)>,
    focus: Mutex<crate::visualiser::Focus>,
}

static RUNNING: OnceLock<Running> = OnceLock::new();

/// Starts the app's loop. Once a process.
pub fn start() {
    let (tx, rx) = channel::<In>();
    let waker = Ctx::default();
    let live = Arc::new(Live {
        position: Mutex::new((0.0, Instant::now())),
        moving: AtomicBool::new(false),
        here: Mutex::new((0.0, Instant::now())),
        here_moving: AtomicBool::new(false),
        scope: Mutex::new(None),
        analyser: Mutex::new((Default::default(), Instant::now())),
        focus: Mutex::default(),
    });
    if RUNNING.set(Running { tx, waker: waker.clone(), live: live.clone() }).is_err() {
        return;
    }
    let spawned = std::thread::Builder::new().name("app".into()).stack_size(4 << 20).spawn(move || {
        let mut app = App::new(waker.clone());
        *live.scope.lock() = Some(app.player.scope().clone());
        let mut teller = Teller::default();
        loop {
            while let Ok(message) = rx.try_recv() {
                app.touched = true;
                match message {
                    In::Action(action) => app.actions.push(*action),
                    In::Ui(ui) => apply(&mut app, ui),
                }
            }
            app.background();
            // Here, or on the device the bar is connected to.
            let playing = app.bar_playing();
            *live.position.lock() = (app.bar_position(), Instant::now());
            let moving_here = app.player.status().state == crate::player::State::Playing;
            let moving = if app.remote().is_some() { playing } else { moving_here };
            live.moving.store(moving, Ordering::Relaxed);
            *live.here.lock() = (app.position(), Instant::now());
            live.here_moving.store(moving_here, Ordering::Relaxed);
            let playing = playing || app.playing();
            *live.focus.lock() = app.settings.visualiser_focus;
            app.player.scope().on.store(app.settings.visualiser && app.window_focused, Ordering::Relaxed);
            teller.tell(&mut app);
            // Actions an action led to are for now, not the next wake.
            if !app.actions.is_empty() {
                continue;
            }
            waker.wait(match (playing, app.window_focused) {
                (true, true) => Duration::from_millis(500),
                (true, false) => Duration::from_secs(2),
                (false, true) => Duration::from_secs(5),
                (false, false) => Duration::from_secs(60),
            });
        }
    });
    if let Err(error) = spawned {
        log::error!("the app did not start: {error}");
    }
}

/// An action (or [`Ui`]) from the interface, as JSON.
pub fn dispatch(json: &str) -> Result<(), String> {
    let message: In = serde_json::from_str(json).map_err(|e| format!("{e}: {}", json.chars().take(200).collect::<String>()))?;
    let running = RUNNING.get().ok_or("not started")?;
    running.tx.send(message).map_err(|e| e.to_string())?;
    running.waker.wake();
    Ok(())
}

pub fn wake() {
    if let Some(running) = RUNNING.get() {
        running.waker.wake();
    }
}

/// Where the song playing is, in seconds, as near now as can be said.
pub fn position() -> f64 {
    let Some(running) = RUNNING.get() else { return 0.0 };
    let live = &running.live;
    let (position, at) = *live.position.lock();
    let moved = if live.moving.load(Ordering::Relaxed) { at.elapsed().as_secs_f64().min(2.5) } else { 0.0 };
    position + moved
}

/// Where the song playing on this device is: for the notification.
pub fn here_position() -> f64 {
    let Some(running) = RUNNING.get() else { return 0.0 };
    let live = &running.live;
    let (position, at) = *live.here.lock();
    let moved = if live.here_moving.load(Ordering::Relaxed) { at.elapsed().as_secs_f64().min(2.5) } else { 0.0 };
    position + moved
}

/// The visualiser's bands as they are now: the first half of `out` their
/// levels, the second their peaks. Whether anything is left to draw.
pub fn spectrum(out: &mut [f32], playing: bool) -> bool {
    let Some(running) = RUNNING.get() else { return false };
    let Some(scope) = running.live.scope.lock().clone() else { return false };
    let focus = *running.live.focus.lock();
    let bands = out.len() / 2;
    let mut held = running.live.analyser.lock();
    let (analyser, last) = &mut *held;
    let dt = last.elapsed().as_secs_f32().clamp(0.001, 0.1);
    *last = Instant::now();
    let lit = analyser.update(&scope, bands, playing, dt, focus);
    for (slot, v) in out.iter_mut().zip(analyser.levels().iter().chain(analyser.peaks())) {
        *slot = *v;
    }
    lit
}

fn apply(app: &mut App, ui: Ui) {
    match ui {
        Ui::Visible(on) => {
            app.window_focused = on;
            app.out_of_sight = !on;
            if !on {
                app.save_session();
                app.save_settings();
            }
        }
        Ui::FullView(open) => {
            if app.full_view != open {
                app.actions.push(Action::ToggleFullView);
            }
        }
        Ui::FullTab(tab) => {
            app.full_tab = tab;
            if tab == SideTab::Lyrics {
                app.request_lyrics();
            }
        }
        Ui::SearchInput(input) => app.search.input = input,
        Ui::CloseSignIn => {
            if app.sign_in.as_ref().is_some_and(|d| d.busy) {
                app.backend.send(crate::backend::Request::SetAuth(None));
                app.signed_in = false;
            }
            app.sign_in = None;
        }
        Ui::ClosePicker => app.picker = None,
        Ui::NewPlaylist(tracks) => app.new_playlist = Some((String::new(), tracks)),
        Ui::CloseNewPlaylist => app.new_playlist = None,
        Ui::CloseRename => app.rename_playlist = None,
        Ui::CloseDelete => app.delete_playlist = None,
        Ui::CloseWhatsNew => app.whats_new = None,
        Ui::LastFmForm(key, secret) => app.lastfm_form = (key, secret),
        Ui::TogetherName(name) => app.together.name_draft = Some(name),
        Ui::TogetherDraft(text) => app.together.draft = text,
        Ui::Link(link) => open_link(app, link.trim()),
        Ui::FoldersChanged => crate::watch::changed(),
        Ui::Here(action) => app.local_action(*action),
        Ui::Save => {
            app.save_session();
            app.save_settings();
            app.audio_cache.save();
        }
    }
}

/// A link opened with the app: an invite, or a page or a song of YouTube
/// Music's.
fn open_link(app: &mut App, link: &str) {
    if let Some(room) = crate::together::protocol::room_from_link(link) {
        *crate::app::JOIN_REQUESTED.lock() = Some(room);
        return;
    }
    let Some(url) = link.split_whitespace().find(|w| w.starts_with("http")).and_then(|w| reqwest::Url::parse(w).ok()) else {
        if !link.is_empty() {
            app.actions.push(Action::Search(link.to_owned()));
        }
        return;
    };
    let param = |name: &str| url.query_pairs().find(|(k, _)| k == name).map(|(_, v)| v.into_owned());
    let path: Vec<&str> = url.path().split('/').filter(|p| !p.is_empty()).collect();
    let browse = |id: String| Action::Navigate(Route::Browse { browse_id: id, params: None });
    let watch = |id: String| Action::PlayWatch { video_id: Some(id), playlist_id: param("list"), params: None, title: None };
    let action = match path.as_slice() {
        ["watch"] => param("v").map(watch),
        ["playlist"] => param("list").map(|id| browse(format!("VL{}", id.trim_start_matches("VL")))),
        ["browse" | "channel", id] => Some(browse((*id).to_owned())),
        ["search"] => param("q").map(Action::Search),
        [id] if url.host_str() == Some("youtu.be") => Some(watch((*id).to_owned())),
        _ => None,
    };
    if let Some(action) = action {
        app.actions.push(action);
    }
}

// ---- The state, told --------------------------------------------------------

/// Tells the interface each slice as it changes.
#[derive(Default)]
struct Teller {
    told: HashMap<&'static str, u64>,
    heavy_at: Option<Instant>,
    /// The lyrics last made ready: what they were made from, and the lines
    /// to translate.
    lyrics: Option<(u64, Value, Vec<String>)>,
    asked_at: Option<Instant>,
    wash: Option<(String, String)>,
    cached: Option<u64>,
    local: Option<(u64, Option<usize>)>,
}

impl Teller {
    fn send(&mut self, slice: &'static str, value: &Value) {
        let text = value.to_string();
        let mut hasher = DefaultHasher::new();
        text.hash(&mut hasher);
        let hash = hasher.finish();
        if self.told.insert(slice, hash) != Some(hash) {
            host::state(slice, &text);
        }
    }

    fn tell(&mut self, app: &mut App) {
        let touched = std::mem::take(&mut app.touched);
        // The bar's (here, or the device connected to), and this device's
        // own for the notification.
        let here = player(app);
        match remote_player(app) {
            Some(bar) => self.send("player", &bar),
            None => self.send("player", &here),
        }
        self.send("here", &here);
        self.send("toasts", &json!(app.toasts.iter().map(|t| json!({ "text": t.text, "kind": t.kind })).collect::<Vec<_>>()));
        self.theme(app);
        self.lyrics(app);
        self.send("downloads", &downloads(app));
        self.send("together", &together(app));
        self.send("devices", &devices(app));
        self.send("tools", &tools(app));
        // The rest is read through only when something may have changed it,
        // or now and then.
        let due = self.heavy_at.is_none_or(|at| at.elapsed() > Duration::from_secs(3));
        if !touched && !(due && app.window_focused) {
            return;
        }
        self.heavy_at = Some(Instant::now());
        self.send("queue", &queue(app));
        self.send("page", &page(app));
        self.send("search", &search(app));
        self.send("settings", &serde_json::to_value(&app.settings).unwrap_or_default());
        self.send("account", &account(app));
        self.send("dialogs", &dialogs(app));
        self.send("marks", &marks(app));
        self.cached(app);
        self.local(app);
        match app.route.clone() {
            Route::Stats => self.send("stats", &stats(app)),
            Route::Artist(name) => self.send("artist", &artist(app, &name)),
            Route::LocalAlbum(key) => self.send("local_album", &local_album(app, &key)),
            Route::Settings => self.send("storage", &storage(app)),
            _ => {}
        }
    }

    fn theme(&mut self, app: &mut App) {
        let url = app.bar_track().and_then(|t| t.thumbnail.clone());
        if let Some(url) = url.filter(|url| self.wash.as_ref().is_none_or(|(u, _)| u != url))
            && let Some(wash) = app.images.backdrop(&url)
        {
            self.wash = Some((url, hex(&wash.0)));
        }
        let colour = |c: ecolor::Color32| u32::from_be_bytes([255, c.r(), c.g(), c.b()]);
        let p = theme::palette();
        let wash = self.wash.as_ref().map(|(url, pixels)| json!({ "url": url, "pixels": pixels }));
        let looks: Vec<Value> = Theme::ALL
            .iter()
            .map(|t| {
                let p = t.palette();
                json!({ "theme": t, "name": t.name(), "bg": colour(p.bg), "surface": colour(p.surface), "player": colour(p.player),
                    "text": colour(p.text), "text_dim": colour(p.text_dim), "accent": colour(p.accent), "glow": colour(p.glow) })
            })
            .collect();
        self.send(
            "theme",
            &json!({
                "theme": theme::current(), "wash": wash, "looks": looks,
                "bg": colour(p.bg), "sidebar": colour(p.sidebar), "player": colour(p.player), "surface": colour(p.surface),
                "surface_hover": colour(p.surface_hover), "surface_active": colour(p.surface_active), "popup": colour(p.popup),
                "text": colour(p.text), "text_dim": colour(p.text_dim), "text_faint": colour(p.text_faint),
                "accent": colour(p.accent), "accent_text": colour(p.accent_text), "divider": colour(p.divider), "glow": colour(p.glow),
            }),
        );
    }

    fn lyrics(&mut self, app: &mut App) {
        let Some(id) = app.bar_track().map(|t| t.video_id.clone()) else {
            self.send("lyrics", &json!({ "video_id": null, "state": "none", "offset": 0.0 }));
            return;
        };
        let showing = app.full_view && app.full_tab == SideTab::Lyrics && app.window_focused;
        if showing {
            app.request_lyrics();
        }
        let offset = app.personal.lyric_offset(&id);
        let (state, found) = match app.lyrics.get(&id) {
            Some(Loadable::Ready(Some(lyrics))) => ("ready", Some(lyrics.clone())),
            Some(Loadable::Ready(None)) => ("none", None),
            Some(Loadable::Failed(_)) => ("failed", None),
            _ => ("loading", None),
        };
        let Some(found) = found else {
            self.send("lyrics", &json!({ "video_id": id, "state": state, "offset": offset }));
            return;
        };
        let translations = app.settings.lyric_translations;
        let style = app.settings.lyric_readings.then_some(app.settings.reading_style);
        let chosen = app.personal.lyric_source(&id).map(str::to_owned);
        let mut hasher = DefaultHasher::new();
        (Arc::as_ptr(&found) as usize, &id, &chosen, translations, format!("{style:?}")).hash(&mut hasher);
        (found.others.len(), found.translated.lines.len(), crate::readings::dictionary_now().is_some()).hash(&mut hasher);
        let key = hasher.finish();
        if self.lyrics.as_ref().is_none_or(|(k, ..)| *k != key) {
            let waker = app.ctx.clone();
            let view = crate::lyric_view::view(&found, chosen.as_deref(), translations, style, move || waker.wake());
            let value = json!({ "video_id": id, "state": state, "offset": offset, "view": view });
            self.lyrics = Some((key, value, view.untranslated));
        }
        let (_, value, untranslated) = self.lyrics.as_mut().expect("made above");
        value["offset"] = json!(offset);
        if showing && !untranslated.is_empty() && self.asked_at.is_none_or(|at| at.elapsed() > Duration::from_secs(15)) {
            self.asked_at = Some(Instant::now());
            app.actions.push(Action::TranslateLyrics { video_id: id, lines: untranslated.clone() });
        }
        let value = std::mem::take(value);
        self.send("lyrics", &value);
        if let Some((_, slot, _)) = &mut self.lyrics {
            *slot = value;
        }
    }

    fn cached(&mut self, app: &mut App) {
        if !matches!(app.route, Route::Library(LibraryTab::Cached)) {
            return;
        }
        let generation = app.audio_cache.generation();
        if self.cached == Some(generation) {
            return;
        }
        self.cached = Some(generation);
        let (saved, kept) = app.cached_lists();
        let usage = app.audio_cache.usage();
        self.send("cached", &json!({ "saved": *saved, "kept": *kept, "saved_bytes": usage.saved_bytes, "kept_bytes": usage.kept_bytes }));
    }

    fn local(&mut self, app: &mut App) {
        if !matches!(app.route, Route::Library(LibraryTab::Device) | Route::Settings | Route::Stats) {
            return;
        }
        let now = (app.local.generation(), app.local.scanning());
        if self.local == Some(now) && !app.settings_changed() {
            return;
        }
        self.local = Some(now);
        let albums = app.local.album_list();
        self.send(
            "local",
            &json!({
                "folders": app.settings.local_folders, "songs": *app.local.songs(), "albums": *albums,
                "scanning": app.local.scanning(), "scanned": app.local.scanned, "bytes": app.local.bytes(),
            }),
        );
    }
}

fn hex(bytes: &[u8]) -> String {
    use std::fmt::Write as _;
    bytes.iter().fold(String::with_capacity(bytes.len() * 2), |mut s, b| {
        let _ = write!(s, "{b:02x}");
        s
    })
}

fn hundredths(p: f32) -> f64 {
    f64::from((p * 100.0).round()) / 100.0
}

/// "saved", "kept", "waiting", or how far its download is.
fn mark(mark: &Mark) -> Value {
    match mark {
        Mark::Saved => json!("saved"),
        Mark::Kept => json!("kept"),
        Mark::Waiting => json!("waiting"),
        Mark::Saving(p) => json!(hundredths(*p).to_string()),
    }
}

fn marks(app: &App) -> Value {
    Value::Object(app.offline.iter().map(|(id, m)| (id.clone(), mark(m))).collect())
}

/// Connected to another device: its song, the controls going there.
fn remote_player(app: &App) -> Option<Value> {
    let device = app.remote()?;
    let track = app.bar_track().cloned();
    let playing = app.bar_playing();
    Some(json!({
        "track": track,
        "title": track.as_ref().map(|t| t.title.clone()),
        "artist": track.as_ref().map(Track::artist_line),
        "playing": playing,
        "busy": app.bar_busy(),
        "moving": playing,
        "duration": app.bar_duration(),
        "position": if playing { None } else { Some(app.bar_position()) },
        "shuffle": app.bar_shuffle(),
        "repeat": app.bar_repeat(),
        "device": device.name,
        "device_kind": device.kind,
        "reconnecting": !app.remote_live(),
        "full_view": app.full_view,
        "full_tab": app.full_tab,
    }))
}

/// What plays here.
fn player(app: &mut App) -> Value {
    let status = app.player.status();
    let track = app.current().cloned();
    let plays = track
        .as_ref()
        .and_then(|t| Some((t.artists.first()?.name.clone(), t.romanized_title().to_owned())))
        .and_then(|(artist, title)| app.lastfm.plays(&artist, &title));
    let token = app.current_token();
    let coming = app.coming_up().map(|(uid, token, track)| (uid, token, track.clone()));
    let blend = app.player.blend().filter(|b| b.token == token || coming.as_ref().is_some_and(|(_, t, _)| *t == Some(b.token)));
    let upgrade = app.upgrade.as_ref().filter(|u| u.token == token).map(|u| {
        let (phase, at) = match u.phase {
            UpgradePhase::Finding => ("finding", None),
            UpgradePhase::Switching(at) => ("switching", Some(at)),
            UpgradePhase::Done(_) => ("done", None),
            UpgradePhase::Unavailable => ("unavailable", None),
        };
        json!({ "phase": phase, "at": at, "from": u.from, "to": u.to, "reason": u.reason })
    });
    let here = track.as_ref().is_some_and(|t| t.video_id == app.now.video_id);
    json!({
        "track": track,
        "title": track.as_ref().map(|t| app.shown_title(t).to_owned()),
        "artist": track.as_ref().map(Track::artist_line),
        "uid": app.queue.current().map(|e| e.uid),
        "token": token,
        "playing": app.playing(),
        "busy": app.busy(),
        "moving": status.state == crate::player::State::Playing,
        "duration": app.duration(),
        "position": if app.playing() { None } else { Some(app.position()) },
        "downloaded": hundredths(status.downloaded),
        "shuffle": app.queue.shuffle,
        "repeat": app.settings.repeat,
        "like": app.now.like.filter(|_| here),
        "year": app.now.year.filter(|_| here).or(track.as_ref().and_then(|t| t.year)),
        "quality": app.stream_quality(),
        "warning": app.quality_warning(),
        "upgrade": upgrade,
        "plays": plays,
        "coming": coming.map(|(uid, token, track)| json!({ "uid": uid, "token": token, "track": track })),
        "blend": blend.map(|b| json!({ "token": b.token, "at": b.at.as_secs_f64(), "from": b.from.as_secs_f64(), "overlap": b.overlap.as_secs_f64() })),
        "full_view": app.full_view,
        "full_tab": app.full_tab,
    })
}

fn queue(app: &App) -> Value {
    json!({
        "entries": app.queue.entries,
        "current": app.queue.current,
        "title": app.queue.source.title,
        "pending": app.pending_queue.is_some(),
        "added_by": app.added_by,
    })
}

fn page(app: &mut App) -> Value {
    let key = app.route.key();
    // An artist's page: their numbers on Last.fm, the person's plays too.
    let name = match (app.pages.get(&key).and_then(|s| s.data.ready()), &app.route) {
        (Some(page), Route::Browse { browse_id, .. }) => {
            page.header.as_ref().filter(|h| h.banner || browse_id.starts_with("UC") && h.channel_id.is_some()).map(|h| h.title.clone())
        }
        _ => None,
    };
    let artist_stats = name.and_then(|name| app.lastfm.artist_stats(&name));
    let state = app.pages.get(&key);
    let (name, page, error) = match state.map(|s| &s.data) {
        Some(Loadable::Ready(page)) => ("ready", Some(page), None),
        Some(Loadable::Failed(error)) => ("failed", None, Some(error)),
        _ => ("loading", None, None),
    };
    json!({
        "route": app.route, "key": key, "state": name, "error": error, "page": page,
        "loading_more": state.is_some_and(|s| s.loading_more),
        "loading_tracks": state.is_some_and(|s| s.loading_tracks),
        "can_go_back": app.can_go_back(), "can_go_forward": app.can_go_forward(),
        "online": app.online(), "artist_stats": artist_stats,
    })
}

fn search(app: &mut App) -> Value {
    let query = app.search.query.clone();
    let local = if query.is_empty() { Default::default() } else { app.local_hits(&query) };
    let (state, sections, error) = match &app.search.results {
        Loadable::Ready(sections) => ("ready", Some(sections), None),
        Loadable::Failed(error) => ("failed", None, Some(error)),
        Loadable::Loading => ("loading", None, None),
    };
    json!({
        "input": app.search.input, "query": query, "filter": app.search.filter, "state": state, "sections": sections, "error": error,
        "more": app.search.continuation.is_some(), "loading_more": app.search.loading_more,
        "suggestions": { "for": app.search.suggest_for, "queries": app.search.suggestions.queries, "items": app.search.suggestions.items },
        "recent": app.personal.searches, "local": *local,
    })
}

fn account(app: &App) -> Value {
    json!({ "signed_in": app.signed_in, "account": app.account, "playlists": app.playlists, "online": app.online() })
}

fn dialogs(app: &App) -> Value {
    json!({
        "sign_in": app.sign_in.as_ref().filter(|d| !d.silent).map(|d| json!({ "error": d.error, "busy": d.busy })),
        "picker": app.picker,
        "new_playlist": app.new_playlist.as_ref().map(|(_, tracks)| tracks),
        "rename": app.rename_playlist.as_ref().map(|(id, title)| json!({ "id": id, "title": title })),
        "delete": app.delete_playlist.as_ref().map(|(id, title)| json!({ "id": id, "title": title })),
        "whats_new": app.whats_new.as_ref().map(|s| json!({ "releases": s.releases, "after_update": s.after_update })),
        "invite": app.together.invite,
    })
}

fn downloads(app: &App) -> Value {
    json!({
        "active": app.downloads.active().map(|(track, p)| json!({ "track": track, "progress": hundredths(p) })),
        "waiting": app.downloads.waiting.len(), "done": app.downloads.done, "failed": app.downloads.failed,
    })
}

fn together(app: &App) -> Value {
    let relay = app.relay();
    let session = app.together.session.as_ref().map(|s| {
        json!({
            "room": s.room, "hosting": s.hosting, "connection": format!("{:?}", s.connection), "you": s.you,
            "peers": s.peers.iter().map(|p| json!({ "id": p.id, "name": p.name, "avatar": p.avatar, "host": p.host, "status": p.status.label() })).collect::<Vec<_>>(),
            "chat": s.chat.iter().map(|l| json!({
                "id": l.id, "text": l.text, "ts": l.ts,
                "from": l.from.as_ref().map(|(id, name, avatar)| json!({ "id": id, "name": name, "avatar": avatar })),
            })).collect::<Vec<_>>(),
            "locked": s.locked, "most": s.most, "host_away": s.host_away, "host_name": s.host_name(),
            "queue": s.queue, "perms": s.perms, "unread": s.unread,
        })
    });
    json!({
        "available": !relay.is_empty(), "session": session, "name": app.together_name(),
        "pictures": app.together_pictures().into_iter().map(|(source, url)| json!({ "source": source, "url": url })).collect::<Vec<_>>(),
        "picture": app.settings.together_picture, "invite_url": app.together.invite_url(&relay), "draft": app.together.draft,
    })
}

/// The account's other devices: each with what it plays, where it was and
/// when (this phone's clock, ms), for the interface to move on from, and
/// whether it is away a moment; and the one the bar is connected to, if
/// any (listed while away too).
fn devices(app: &App) -> Value {
    let me = &app.devices.me;
    let connected = app.remote();
    let away = connected.filter(|c| app.devices.get(&c.id).is_none());
    let list: Vec<Value> = away
        .into_iter()
        .chain(app.devices.list.iter())
        .map(|d| {
            let (pos, at) = app.devices.anchor(d).unwrap_or((0.0, 0));
            let state = d.state.as_ref();
            json!({
                "id": d.id, "name": d.name, "kind": d.kind,
                "track": state.and_then(|s| s.track.clone()),
                "playing": state.is_some_and(|s| s.playing),
                "pos": pos, "at": at,
                "away": !app.devices.online || app.devices.get(&d.id).is_none(),
            })
        })
        .collect();
    json!({
        "on": app.devices.joined(),
        "me": { "id": me.id, "name": me.name, "kind": me.kind },
        "list": list,
        "connected": connected.map(|d| d.id.clone()),
        "suggested": app.device_suggested().map(|d| d.id.clone()),
    })
}

fn tools(app: &App) -> Value {
    use crate::update::State;
    let update = match app.updater.state() {
        State::Idle => json!({ "state": "idle" }),
        State::Checking => json!({ "state": "checking" }),
        State::UpToDate => json!({ "state": "up_to_date" }),
        State::Available(r) => json!({ "state": "available", "version": r.version, "summary": r.summary, "page": r.page }),
        State::Downloading(r, p) => json!({ "state": "downloading", "version": r.version, "progress": hundredths(p) }),
        State::Ready(_) => json!({ "state": "ready" }),
        State::Failed(error) => json!({ "state": "failed", "error": error }),
    };
    json!({
        "version": crate::update::Updater::current(),
        "update": update,
        "ytdlp": {
            "found": app.backend.ytdlp_found().is_some(), "version": app.tools.version, "latest": app.tools.latest,
            "job": app.tools.job.map(|j| format!("{j:?}")), "said": app.tools.said.as_ref().map(|(text, bad)| json!({ "text": text, "bad": bad })),
        },
        "lastfm": { "status": format!("{:?}", app.lastfm.status()), "user": app.lastfm.stored.user, "waiting": app.lastfm.waiting(), "reads": !crate::lastfm::reads_refused() },
    })
}

fn storage(app: &mut App) -> Value {
    let usage = app.audio_cache.usage();
    let sizes = app.storage();
    json!({
        "sizes": sizes.map(|s| json!({ "downloads": s.downloads, "recent": s.recent, "artwork": s.artwork, "local": s.local,
            "music": s.music, "lyrics": s.lyrics, "other": s.other, "free": s.free })),
        "kept": usage.kept, "saved": usage.saved,
    })
}

fn stats(app: &App) -> Value {
    let (source, period) = (app.stats.source, app.stats.period);
    let (state, summary, error) = match app.stats.summaries.get(&(source, period)).map(|(loaded, ..)| loaded) {
        Some(Loadable::Ready(summary)) => ("ready", Some(&**summary), None),
        Some(Loadable::Failed(error)) => ("failed", None, Some(error)),
        _ => ("loading", None, None),
    };
    json!({
        "source": source, "period": period, "state": state, "summary": summary, "error": error,
        "connected": app.lastfm.stored.user.is_some(),
        "stale": app.stats.stale.get(&period).filter(|_| source == crate::stats::Source::LastFm).map(|(at, trouble)| json!({ "at": at, "trouble": trouble })),
    })
}

fn artist(app: &mut App, name: &str) -> Value {
    let songs = app.artist_songs(name);
    let (loading, page) = match app.artists.get(&name.to_lowercase()) {
        Some(Loadable::Ready(page)) => (false, page.clone()),
        Some(_) => (true, Default::default()),
        None => {
            app.actions.push(Action::Refresh);
            (true, Default::default())
        }
    };
    json!({
        "name": name, "loading": loading, "songs": *songs, "connected": app.lastfm.reader().is_some(),
        "lastfm": page.lastfm.as_ref().and_then(|r| r.as_ref().ok()), "error": page.lastfm.as_ref().and_then(|r| r.as_ref().err()),
        "youtube": page.youtube,
    })
}

fn local_album(app: &mut App, key: &str) -> Value {
    let albums = app.local.album_list();
    let album = albums.iter().find(|a| a.key == key);
    let songs = app.local.album_songs(key);
    let quality = songs.first().and_then(|s| app.local.stream_for(s)).map(|s| s.quality);
    let more: Vec<_> = album.map_or_else(Vec::new, |album| {
        albums.iter().filter(|a| a.key != album.key && a.artist == album.artist && album.artist != "Various artists").collect()
    });
    json!({ "key": key, "album": album, "songs": songs, "quality": quality, "more": more, "scanned": app.local.scanned })
}
