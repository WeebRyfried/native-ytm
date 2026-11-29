//! Listen together, as the app plays it: the host's app tells the room what
//! plays; a listener's app plays the same and keeps to the host's place.
//! The session itself (connection, people, chat) is `crate::together`.

use super::*;
use crate::together::protocol::{self, Out, Status};
use crate::together::{Happened, Identity};

/// Off by more than this, a listener seeks to the host's place.
const DRIFT: f64 = 1.5;
/// A seek or a start takes a moment to settle before drift is judged.
const SETTLE: Duration = Duration::from_secs(3);
/// The host says where it is at least this often.
const HEARTBEAT: Duration = Duration::from_secs(5);

/// A Listen together invite opened from a link (`native-ytm://join/…`),
/// handed over by `main` (from this launch, or a later one).
pub static JOIN_REQUESTED: parking_lot::Mutex<Option<String>> = parking_lot::Mutex::new(None);

impl App {
    /// The relay in use: a test's, Settings', or the app's own. Empty when
    /// there is none (not yet deployed).
    pub fn relay(&self) -> String {
        if let Some(relay) = std::env::var_os("NATIVE_YTM_RELAY").filter(|v| !v.is_empty()) {
            return relay.to_string_lossy().into_owned();
        }
        let own = self.settings.together_relay.trim();
        if own.is_empty() { crate::together::DEFAULT_RELAY.to_owned() } else { own.to_owned() }
    }

    /// The name a session shows unless another is chosen: the YouTube Music
    /// account's, else Discord's; empty when there is neither.
    pub fn together_default_name(&self) -> String {
        let youtube = self.account.as_ref().map(|a| a.name.trim().to_owned()).filter(|n| !n.is_empty());
        youtube
            .or_else(|| self.presence.as_ref().and_then(discord::Presence::user).map(|u| u.name))
            .unwrap_or_default()
    }

    /// The name as it stands: what is being typed, what was chosen, or the
    /// account's. (Blank shows as "Guest".)
    pub fn together_name(&self) -> String {
        self.together
            .name_draft
            .clone()
            .or_else(|| self.settings.together_name.clone())
            .unwrap_or_else(|| self.together_default_name())
    }

    /// The pictures there are to choose from, by source.
    pub fn together_pictures(&self) -> Vec<(&'static str, String)> {
        let mut out = Vec::new();
        if let Some(photo) = self.account.as_ref().and_then(|a| a.photo.clone()) {
            out.push(("youtube", photo));
        }
        if let Some(user) = self.presence.as_ref().and_then(discord::Presence::user) {
            out.push(("discord", user.avatar_url()));
        }
        out
    }

    /// Who this is in a room: the name chosen (blank: "Guest") and the
    /// picture chosen, YouTube Music's by default.
    pub fn together_identity(&self) -> Identity {
        let name = self.together_name().trim().chars().take(32).collect::<String>();
        // The one chosen, else the other there is (unless none was chosen).
        let pictures = self.together_pictures();
        let chosen = self.settings.together_picture.as_str();
        let avatar = pictures
            .iter()
            .find(|(source, _)| *source == chosen)
            .or_else(|| pictures.first().filter(|_| chosen != "none"))
            .map(|(_, url)| url.clone());
        Identity { name: if name.is_empty() { "Guest".to_owned() } else { name }, avatar }
    }

    /// Keeps the name typed before a session, unless it is the account's.
    fn keep_name(&mut self) {
        if let Some(typed) = self.together.name_draft.take() {
            let typed = typed.trim().to_owned();
            let chosen = (typed != self.together_default_name()).then_some(typed);
            if chosen != self.settings.together_name {
                self.settings.together_name = chosen;
                self.save_settings();
            }
        }
    }

    /// Whether the Together tab is in sight.
    pub fn together_shown(&self) -> bool {
        !self.out_of_sight
            && if self.full_view {
                self.full_tab == SideTab::Together
            } else {
                self.settings.side_panel && self.side_tab == SideTab::Together
            }
    }

    /// Listen together's actions.
    pub(super) fn apply_together(&mut self, action: Action) {
        let relay = self.relay();
        match action {
            Action::TogetherStart => {
                if relay.is_empty() {
                    self.toast("Listen together is unavailable", ToastKind::Error);
                    return;
                }
                self.keep_name();
                let me = self.together_identity();
                self.together.start(&relay, &me);
                self.together_sent = None;
                self.together_queue_sent = None;
                self.added_by.clear();
                self.show_together();
            }
            Action::TogetherJoin(link) => {
                let Some(room) = crate::together::protocol::room_from_link(&link) else {
                    self.toast("Invalid invite link", ToastKind::Error);
                    return;
                };
                if relay.is_empty() {
                    self.toast("Listen together is unavailable", ToastKind::Error);
                    return;
                }
                if self.together.session.as_ref().is_some_and(|s| s.room == room) {
                    self.show_together();
                    return;
                }
                self.keep_name();
                let me = self.together_identity();
                self.together.link_draft.clear();
                self.together.join(&relay, room, &me);
                self.together_status = None;
                self.together_resync = Instant::now() - SETTLE;
                // What was playing stops; the host's song takes over.
                self.player.pause();
                self.want_play = false;
                self.show_together();
            }
            Action::TogetherAnswerInvite(yes) => {
                if let Some(room) = self.together.invite.take()
                    && yes
                {
                    self.apply_together(Action::TogetherJoin(room));
                }
            }
            Action::TogetherLeave => {
                let listening = self.together.listening();
                self.together.leave();
                self.added_by.clear();
                self.restore_transitions();
                if listening {
                    self.player.pause();
                    self.want_play = false;
                }
            }
            Action::TogetherSend => {
                let text = std::mem::take(&mut self.together.draft);
                let text = text.trim();
                if let Some(session) = &self.together.session
                    && !text.is_empty()
                {
                    session.send(Out::Chat { text: text.chars().take(500).collect() });
                }
            }
            Action::TogetherKick(id) => {
                if let Some(session) = self.together.session.as_ref().filter(|s| s.hosting) {
                    session.send(Out::Kick { id });
                }
            }
            Action::TogetherLock(on) => {
                if let Some(session) = self.together.session.as_ref().filter(|s| s.hosting) {
                    session.send(Out::Lock { on });
                }
            }
            Action::TogetherPicture(source) => {
                self.settings.together_picture = source;
                self.save_settings();
            }
            Action::TogetherAutoJoin(on) => {
                self.settings.together_auto_join = on;
                self.save_settings();
            }
            Action::TogetherMove(uid, before) => {
                let allowed = self.together.session.as_ref().filter(|s| !s.hosting).map(|s| (s.perms.queue, s.host_name()));
                match allowed {
                    Some((true, _)) => {
                        if let Some(session) = &self.together.session {
                            session.send(Out::Control { cmd: protocol::Control::Move { uid, before } });
                        }
                    }
                    Some((false, host)) => self.toast(format!("{host} controls the queue"), ToastKind::Info),
                    None => {}
                }
            }
            Action::TogetherPerms(perms) => {
                if let Some(session) = self.together.session.as_mut().filter(|s| s.hosting) {
                    session.perms = perms;
                    session.send(Out::Perms { perms });
                }
            }
            _ => {}
        }
    }

    fn show_together(&mut self) {
        if self.full_view {
            self.full_tab = SideTab::Together;
        } else {
            self.side_tab = SideTab::Together;
            self.settings.side_panel = true;
        }
    }

    /// Each frame, with or without a window.
    pub(super) fn together_tick(&mut self) {
        if let Some(room) = JOIN_REQUESTED.lock().take() {
            if self.together.session.as_ref().is_some_and(|s| s.room == room) {
                self.show_together();
            } else if self.settings.together_auto_join {
                self.apply_together(Action::TogetherJoin(room));
            } else {
                self.together.invite = Some(room);
            }
            self.wants_show = true;
        }
        if self.together.session.is_none() {
            return;
        }
        let was_listening = self.together.listening();
        let shown = self.together_shown();
        for happened in self.together.poll(shown) {
            match happened {
                Happened::Joined(name) if !shown && self.together.hosting() => {
                    self.toast(format!("{name} joined"), ToastKind::Info);
                }
                Happened::Chat { name, text } if !shown => {
                    let line: String = text.chars().take(80).collect();
                    self.toast(format!("{name}: {line}"), ToastKind::Info);
                }
                Happened::Add { name, track, next } => self.add_from(name, track, next, shown),
                Happened::Control { name, cmd } => self.control_from(&name, cmd),
                Happened::Ended(words) => {
                    self.added_by.clear();
                    self.restore_transitions();
                    self.toast(words, ToastKind::Info);
                    if was_listening {
                        self.player.pause();
                        self.want_play = false;
                    }
                }
                _ => {}
            }
        }
        let Some(session) = self.together.session.as_mut() else {
            return;
        };
        if shown {
            session.unread = 0;
        }
        let fresh = std::mem::take(&mut session.fresh);
        if session.hosting {
            self.together_publish(fresh);
            self.together_publish_queue(fresh);
            if fresh && let Some(session) = &self.together.session {
                session.send(Out::Perms { perms: session.perms });
            }
        } else {
            if fresh {
                self.together_status = None;
            }
            self.together_follow();
        }
        // Keeps time with the host (and the host's heartbeat) when nothing
        // else asks for a frame.
        crate::theme::repaint_in(&self.ctx, Duration::from_millis(250));
    }

    /// The host: tells the room what plays when it changes, and where it
    /// is every few seconds.
    fn together_publish(&mut self, fresh: bool) {
        let track = self.current().cloned();
        let status = self.player.status();
        // Mid-crossfade the player is already on the next song while the
        // app still names the last: no position to tell until it catches up.
        if self.preload.is_some_and(|(token, _)| token == status.token) {
            return;
        }
        // A song still loading is not moving yet: listeners wait with it.
        let playing = track.is_some()
            && status.token == self.current_token
            && matches!(status.state, PlayState::Playing | PlayState::Buffering);
        let pos = self.position().max(0.0);
        let id = track.as_ref().map(|t| t.video_id.clone()).unwrap_or_default();
        let due = match &self.together_sent {
            None => true,
            Some((sent_id, sent_playing, sent_pos, at)) => {
                let predicted = sent_pos + if *sent_playing { at.elapsed().as_secs_f64() } else { 0.0 };
                fresh
                    || *sent_id != id
                    || *sent_playing != playing
                    || (predicted - pos).abs() > 1.0
                    || at.elapsed() > HEARTBEAT
            }
        };
        if !due {
            return;
        }
        let shared = track.map(shareable);
        if let Some(session) = &self.together.session {
            let (fade, gap) = self.settings.transitions();
            session.send(Out::State { track: shared, pos, playing, fade: fade.as_secs_f64(), gap: gap.as_secs_f64() });
        }
        self.together_sent = Some((id, playing, pos, Instant::now()));
    }

    /// A listener: plays what the host plays, where the host is.
    fn together_follow(&mut self) {
        let Some(session) = &self.together.session else {
            return;
        };
        let Some(state) = session.state.clone() else {
            self.together_report(Status::Joining);
            return;
        };
        let target = session.host_position().unwrap_or(state.pos).max(0.0);
        let host = session.host_name();
        let host_next = host_next(&session.queue);
        // The host's crossfade and gap between songs, for this player.
        if let (Some(fade), Some(gap)) = (state.fade, state.gap) {
            let wanted = (Duration::from_secs_f64(fade.clamp(0.0, 12.0)), Duration::from_secs_f64(gap.clamp(0.0, 5.0)));
            if self.together_fade != Some(wanted) {
                self.player.set_transitions(wanted.0, wanted.1);
                self.together_fade = Some(wanted);
            }
        }
        let fade = state.fade.unwrap_or(0.0);
        let Some(track) = state.track.clone().filter(|t| protocol::valid_video_id(&t.video_id)) else {
            // Nothing playing, or a song from the host's PC.
            if self.playing() {
                self.player.pause();
            }
            self.want_play = false;
            self.together_report(if state.track.is_some() { Status::Unplayable } else { Status::Paused });
            return;
        };
        if self.current().is_none_or(|t| t.video_id != track.video_id) {
            // Crossfading, this player and the host's move to the next song
            // a moment apart: neither is restarted for the other. Faded in
            // first, wait for the host to follow.
            if self.together_left.as_ref().is_some_and(|(id, at)| *id == track.video_id && at.elapsed() < Duration::from_secs_f64(fade + 8.0)) {
                self.together_report(Status::Synced);
                return;
            }
            // The host faded in first: this player is about to, into the
            // same song.
            let status = self.player.status();
            let next_is_it = self
                .queue
                .next_index(Repeat::Off, false)
                .and_then(|i| self.queue.entries.get(i))
                .is_some_and(|e| e.track.video_id == track.video_id);
            let near_end = status
                .duration
                .is_some_and(|d| self.player.position().as_secs_f64() >= d.as_secs_f64() - fade - 3.0);
            if fade > 0.0 && next_is_it && self.preload.is_some() && status.state == PlayState::Playing && near_end {
                self.together_report(Status::Synced);
                return;
            }
            self.pending_queue = None;
            self.queue.replace(vec![track], 0, Source { title: Some(format!("Listening along with {host}")), ..Source::default() });
            // A song takes a moment to start: begin a little ahead, and
            // the drift check settles the rest.
            self.start_current(target + if state.playing { 1.0 } else { 0.0 });
            self.want_play = state.playing;
            self.together_resync = Instant::now();
            self.together_report(Status::Loading);
            return;
        }
        // The host's next song queued here too, so this player preloads it
        // and fades into it as the host's does.
        let mine = self.queue.next_index(Repeat::Off, false).and_then(|i| self.queue.entries.get(i)).map(|e| e.track.video_id.clone());
        if mine != host_next.as_ref().map(|t| t.video_id.clone()) {
            self.queue.clear_upcoming();
            if let Some(next) = host_next {
                self.queue.append(vec![next]);
            }
            self.queue_changed();
        }
        let status = self.player.status();
        if status.token != self.current_token || status.state == PlayState::Loading {
            self.want_play = state.playing;
            self.together_report(Status::Loading);
            return;
        }
        let settled = self.together_resync.elapsed() > SETTLE;
        let pos = self.player.position().as_secs_f64();
        let report = match status.state {
            PlayState::Playing | PlayState::Buffering if !state.playing => {
                self.player.pause();
                self.player.seek(Duration::from_secs_f64(state.pos));
                self.together_resync = Instant::now();
                Status::Paused
            }
            PlayState::Buffering => Status::Loading,
            PlayState::Playing => {
                if (pos - target).abs() > DRIFT && settled {
                    self.player.seek(Duration::from_secs_f64(target));
                    self.together_resync = Instant::now();
                    Status::Behind
                } else if (pos - target).abs() > DRIFT {
                    Status::Behind
                } else {
                    Status::Synced
                }
            }
            PlayState::Paused if state.playing => {
                self.player.seek(Duration::from_secs_f64(target));
                self.player.play();
                self.want_play = true;
                self.together_resync = Instant::now();
                Status::Loading
            }
            PlayState::Paused => {
                if (pos - state.pos).abs() > DRIFT && settled {
                    self.player.seek(Duration::from_secs_f64(state.pos));
                    self.together_resync = Instant::now();
                }
                Status::Paused
            }
            PlayState::Idle => {
                // Played to its end here, or stopped: the host's next song
                // comes soon; if the host is still well inside this one,
                // start it again where they are.
                if state.playing && settled && self.duration().is_some_and(|d| target < d - 2.0) {
                    self.start_current(target);
                    self.want_play = true;
                    self.together_resync = Instant::now();
                    Status::Loading
                } else {
                    Status::Paused
                }
            }
            PlayState::Loading => Status::Loading,
        };
        self.together_report(report);
    }

    /// The host: shows the room its Up Next (what plays and the next 30)
    /// when that changes.
    fn together_publish_queue(&mut self, fresh: bool) {
        let start = self.queue.current.unwrap_or(0);
        let shown: Vec<&crate::queue::Entry> = self.queue.entries.iter().skip(start).take(31).collect();
        let mut hasher = std::hash::DefaultHasher::new();
        for entry in &shown {
            std::hash::Hash::hash(&entry.uid, &mut hasher);
            std::hash::Hash::hash(&self.added_by.get(&entry.uid), &mut hasher);
        }
        std::hash::Hash::hash(&self.queue.current, &mut hasher);
        let print = std::hash::Hasher::finish(&hasher);
        if !fresh && self.together_queue_sent == Some(print) {
            return;
        }
        self.together_queue_sent = Some(print);
        let items = shown
            .iter()
            .enumerate()
            .map(|(i, entry)| protocol::QueueItem {
                uid: entry.uid,
                track: shareable(entry.track.clone()),
                added_by: self.added_by.get(&entry.uid).cloned(),
                current: i == 0 && self.queue.current.is_some(),
            })
            .collect();
        if let Some(session) = &self.together.session {
            session.send(Out::Queue { items });
        }
    }

    /// A listener: a playback or queue action the host allows goes to the
    /// host as a command. False when it isn't allowed (or isn't one).
    pub(super) fn together_control(&mut self, action: &Action) -> bool {
        let Some(session) = &self.together.session else {
            return false;
        };
        let cmd = match action {
            Action::TogglePlay => protocol::Control::PlayPause,
            Action::Next => protocol::Control::Next,
            Action::Previous => protocol::Control::Previous,
            Action::Seek(to) => protocol::Control::Seek { to: to.max(0.0) },
            Action::SeekBy(by) => protocol::Control::Seek { to: (session.host_position().unwrap_or(0.0) + by).max(0.0) },
            Action::PlayQueueEntry(uid) => protocol::Control::Play { uid: *uid },
            Action::RemoveFromQueue(uid) => protocol::Control::Remove { uid: *uid },
            _ => return false,
        };
        if !cmd.allowed(session.perms) {
            return false;
        }
        session.send(Out::Control { cmd });
        true
    }

    /// The host: a listener's command, allowed by the permissions.
    fn control_from(&mut self, name: &str, cmd: protocol::Control) {
        log::info!("Listen together: {name} asked for {cmd:?}");
        let action = match cmd {
            protocol::Control::PlayPause => Action::TogglePlay,
            protocol::Control::Next => Action::Next,
            protocol::Control::Previous => Action::Previous,
            protocol::Control::Seek { to } => Action::Seek(to),
            protocol::Control::Play { uid } => Action::PlayQueueEntry(uid),
            protocol::Control::Remove { uid } => Action::RemoveFromQueue(uid),
            protocol::Control::Move { uid, before } => {
                // To just before another song, or after the last one shown.
                let Some(from) = self.queue.index_of(uid) else {
                    return;
                };
                let to = match before {
                    Some(before) => match self.queue.index_of(before) {
                        Some(at) => at,
                        None => return,
                    },
                    None => self.queue.entries.len(),
                };
                let to = if to > from { to - 1 } else { to };
                if to == from {
                    return;
                }
                Action::MoveInQueue(from, to)
            }
        };
        self.apply(action);
    }

    /// A listener's "Add to queue" or "Play next": the songs go to the
    /// host's queue, when the host allows it.
    pub(super) fn together_add(&mut self, tracks: &[Track], next: bool) {
        let Some(session) = &self.together.session else {
            return;
        };
        if !session.perms.add {
            let host = session.host_name();
            self.toast(format!("{host} controls the queue"), ToastKind::Info);
            return;
        }
        // An album at a time (the relay takes 30 adds in 10 s). The host
        // puts each "play next" song straight after the one playing, so
        // they go last to first to end up in order.
        let mut songs: Vec<&Track> = tracks.iter().filter(|t| protocol::valid_video_id(&t.video_id) && !t.is_local()).take(30).collect();
        if next {
            songs.reverse();
        }
        let sent = songs.len();
        for track in songs {
            session.send(Out::Add { track: shareable(track.clone()), next });
        }
        let words = match (sent, next) {
            (0, _) => "Songs from this PC can't be added",
            (_, true) => "Plays next",
            (_, false) => "Added to queue",
        };
        self.toast(words, ToastKind::Info);
    }

    /// The host: a listener's song into the queue, marked with their name.
    fn add_from(&mut self, name: String, track: Track, next: bool, shown: bool) {
        if !protocol::valid_video_id(&track.video_id) {
            return;
        }
        let title = track.title.clone();
        let empty = self.queue.current.is_none();
        let before = self.queue_max_uid();
        // People's songs line up after the ones added before them, ahead
        // of whatever the queue was going on to (a radio, a playlist);
        // "play next" goes first.
        let current = self.queue.current.unwrap_or(0);
        let last_added = (!next)
            .then(|| {
                (current + 1..self.queue.entries.len())
                    .rev()
                    .find(|&i| self.added_by.contains_key(&self.queue.entries[i].uid))
            })
            .flatten();
        self.queue.play_next(vec![track]);
        if let Some(last) = last_added
            && !empty
        {
            self.queue.move_entry(current + 1, last + 1);
        }
        self.mark_added(before, &name);
        if !shown {
            self.toast(format!("{name} added {title}"), ToastKind::Info);
        }
        if empty {
            self.start_current(0.0);
        } else {
            self.queue_changed();
        }
    }

    /// The highest entry uid in the queue: entries added after have higher.
    pub(super) fn queue_max_uid(&self) -> u64 {
        self.queue.entries.iter().map(|e| e.uid).max().unwrap_or(0)
    }

    fn mark_added(&mut self, before: u64, name: &str) {
        for entry in self.queue.entries.iter().filter(|e| e.uid > before) {
            self.added_by.insert(entry.uid, name.to_owned());
        }
    }

    /// The host's own adds in a session carry their name too.
    pub(super) fn mark_own_adds(&mut self, before: u64) {
        if self.together.hosting() {
            let name = self.together_identity().name;
            self.mark_added(before, &name);
        }
    }

    /// Back to this app's own crossfade and gap, after listening along.
    fn restore_transitions(&mut self) {
        if self.together_fade.take().is_some() {
            let (crossfade, gap) = self.settings.transitions();
            self.player.set_transitions(crossfade, gap);
        }
        self.together_left = None;
    }

    fn together_report(&mut self, status: Status) {
        if self.together_status != Some(status) {
            log::info!("Listen together: {status:?} (player {:?})", self.player.status().state);
        }
        if let Some(session) = &self.together.session {
            crate::together::report_status(session, status, &mut self.together_status);
        }
    }

    /// The "Listen along" button and the party's size, for Discord.
    pub(super) fn together_presence(&self) -> (Option<String>, Option<(String, u32, u32)>) {
        if !self.settings.together_discord {
            return (None, None);
        }
        let Some(session) = &self.together.session else {
            return (None, None);
        };
        let relay = self.relay();
        let url = self.together.invite_url(&relay).filter(|u| u.starts_with("https://"));
        let size = session.peers.len().max(1) as u32;
        (url, Some((session.room.clone(), size, session.most.max(size))))
    }
}

/// The song after the host's current one in its shared Up Next, when it can
/// be played here.
fn host_next(queue: &[protocol::QueueItem]) -> Option<Track> {
    let current = queue.iter().position(|i| i.current)?;
    queue.get(current + 1).map(|i| i.track.clone()).filter(|t| protocol::valid_video_id(&t.video_id))
}

/// A song as the room sees it: a song from this PC keeps its names only,
/// never its file, and can't be played elsewhere.
fn shareable(t: Track) -> Track {
    if t.is_local() {
        Track {
            video_id: String::new(),
            file: None,
            set_video_id: None,
            extra: None,
            thumbnail: t.thumbnail.filter(|u| u.starts_with("https://")),
            ..t
        }
    } else {
        Track { file: None, set_video_id: None, extra: None, ..t }
    }
}
