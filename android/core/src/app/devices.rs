//! Your devices, as the app plays them. Each device plays its own music.
//! The player bar plays here or, connected to another of the account's
//! devices (picked from the Devices button), shows and controls what plays
//! there, and what is started goes there, this device's own music left as
//! it is, until it disconnects. Music moves from one device to another only
//! when asked ("Play here"). The connection and the list are
//! `crate::devices`.

use super::*;
use crate::devices::{Cmd, Device, Happened, Playing};
use crate::settings::Repeat;

/// What plays is told again at least this often, for a device that joins
/// late to see where it is (the others work it out in between).
const HEARTBEAT: Duration = Duration::from_secs(60);
/// The most songs sent to another device at once.
const HANDED_OVER: usize = 100;

/// The bar's connection to another of the account's devices, and what this
/// one last told the others.
#[derive(Default)]
pub struct Link {
    /// The device the bar is connected to, if another.
    to: Option<String>,
    /// Its name, kept for saying it went.
    name: String,
    /// Something being found (a playlist's songs, a radio) to play there.
    handoff: Option<Handoff>,
    /// What the others were last told plays here, and when.
    sent: Option<(Playing, Instant)>,
    /// Its volume before Mute here turned it down, to go back to.
    unmute: Option<f32>,
}

/// Music asked for while connected, to go to `to` once found; `shuffle`
/// as a playlist's Play (off) or Shuffle (on) asks.
struct Handoff {
    to: String,
    shuffle: Option<bool>,
}

/// A song as it goes to another device: without what only this one knows.
fn portable(track: Track) -> Track {
    Track { file: None, set_video_id: None, extra: None, ..track }
}

impl App {
    /// Connected while signed in, with the setting on; for tests, any
    /// account named by `NATIVE_YTM_DEVICES`.
    fn devices_account(&self) -> Option<(String, String)> {
        let relay = self.relay();
        if relay.is_empty() || !self.settings.devices {
            return None;
        }
        if let Some(key) = std::env::var_os("NATIVE_YTM_DEVICES").filter(|v| !v.is_empty()) {
            let key = crate::devices::account_key(Some(&key.to_string_lossy()), "", None);
            return Some((relay, key));
        }
        let account = self.account.as_ref().filter(|_| self.signed_in)?;
        Some((relay, crate::devices::account_key(account.handle.as_deref(), &account.name, account.photo.as_deref())))
    }

    pub(super) fn devices_tick(&mut self) {
        let at = self.devices_account();
        self.devices.join(at);
        for happened in self.devices.poll() {
            if let Happened::Control { from, cmd } = happened {
                self.device_command(&from, cmd);
            }
        }
        if !self.devices.joined() {
            self.disconnect();
            return;
        }
        if let Some(id) = self.link.to.clone() {
            match self.devices.get(&id).or_else(|| self.devices.lost(&id)) {
                Some(device) => self.link.name = device.name.clone(),
                // Gone, and not back after a while: the bar plays here again.
                None => {
                    let name = std::mem::take(&mut self.link.name);
                    self.disconnect();
                    self.toast(format!("Lost the connection to {name}"), ToastKind::Info);
                }
            }
        }
        self.devices_publish();
        // The bar's place in another device's song moves on.
        if self.remote().is_some_and(|d| d.state.as_ref().is_some_and(|s| s.playing)) {
            crate::theme::repaint_in(&self.ctx, Duration::from_millis(500));
        }
    }

    /// Tells the others what plays here, when it changes, and now and then.
    fn devices_publish(&mut self) {
        let track = self.current().filter(|t| !t.is_local()).cloned();
        // A song still loading counts as playing: the others shouldn't see
        // it stop and start again.
        let playing = track.is_some() && (self.playing() || (self.want_play && self.busy()));
        let pos = self.position().max(0.0);
        let volume = if self.settings.muted { 0.0 } else { self.settings.volume };
        let state = Playing {
            track: track.map(portable),
            pos,
            playing,
            volume,
            shuffle: self.queue.shuffle,
            repeat: self.settings.repeat,
            s: 0,
        };
        let due = match &self.link.sent {
            None => true,
            Some((sent, at)) => {
                let predicted = sent.pos + if sent.playing { at.elapsed().as_secs_f64() } else { 0.0 };
                sent.track.as_ref().map(|t| &t.video_id) != state.track.as_ref().map(|t| &t.video_id)
                    || sent.playing != playing
                    || (predicted - pos).abs() > 2.0
                    || (sent.volume - volume).abs() > 0.01
                    || sent.shuffle != state.shuffle
                    || sent.repeat != state.repeat
                    || (playing && at.elapsed() > HEARTBEAT)
            }
        };
        // Mid-crossfade the player is already on the next song while the
        // app still names the last.
        let status = self.player.status();
        if !due || self.preload.is_some_and(|(token, _)| token == status.token) {
            return;
        }
        self.devices.publish(state.clone());
        self.link.sent = Some((state, Instant::now()));
    }

    /// What another of the account's devices asks of this one.
    fn device_command(&mut self, from: &str, cmd: Cmd) {
        let name = self.devices.get(from).map_or_else(|| "another device".to_owned(), |d| d.name.clone());
        log::info!("Devices: {name} asks {}", serde_json::to_value(&cmd).ok().and_then(|v| v["do"].as_str().map(str::to_owned)).unwrap_or_default());
        let valid = |tracks: Vec<Track>| -> Vec<Track> {
            tracks.into_iter().filter(|t| crate::together::protocol::valid_video_id(&t.video_id)).collect()
        };
        match cmd {
            Cmd::Toggle => self.local_action(Action::TogglePlay),
            Cmd::Next => self.local_action(Action::Next),
            Cmd::Previous => self.local_action(Action::Previous),
            Cmd::Seek { to } => self.local_action(Action::Seek(to.max(0.0))),
            Cmd::Volume { to } => self.local_action(Action::SetVolume(to.clamp(0.0, 1.0))),
            Cmd::Shuffle { on } => self.local_action(Action::SetShuffle(on)),
            Cmd::Repeat { to } => {
                if self.settings.repeat != to {
                    self.settings.repeat = to;
                    self.queue_changed();
                    self.save_settings();
                }
            }
            Cmd::HandTo { id } => self.hand_over(&id, false),
            Cmd::Add { tracks, next } => {
                let tracks = valid(tracks);
                if !tracks.is_empty() && !self.together.listening() {
                    self.local_action(if next { Action::PlayNext(tracks) } else { Action::AddToQueue(tracks) });
                }
            }
            Cmd::Take { tracks, pos, playing, radio, title } => {
                let mut tracks = valid(tracks);
                if tracks.is_empty() {
                    return;
                }
                if self.together.listening() {
                    self.toast(format!("{name} sent its music here, but you're listening along"), ToastKind::Info);
                    return;
                }
                // This device plays now: its bar is its own again.
                self.disconnect();
                if radio && playing && tracks.len() == 1 {
                    // One song, its radio to follow, as when played here.
                    self.local_action(Action::PlayTrack(tracks.remove(0)));
                    return;
                }
                self.pending_queue = None;
                self.radio_dry = false;
                let title = title.unwrap_or_else(|| format!("From {name}"));
                self.queue.replace(tracks, 0, crate::queue::Source { title: Some(title), ..crate::queue::Source::default() });
                if playing {
                    self.start_current(pos.max(0.0));
                } else {
                    // Paused there: it waits here at the same place, loaded
                    // once played (as the last queue does after a restart).
                    self.player.stop();
                    self.preload = None;
                    self.player.clear_preload();
                    self.start_at = pos.max(0.0);
                    self.current_uid = self.queue.current().map(|e| e.uid);
                    self.want_play = false;
                }
            }
        }
    }

    /// An action done here, not passed on to the device the bar is
    /// connected to, and what it leads to (a seek back to the start) with
    /// it: another device's command, or the system's media controls, which
    /// are this device's.
    pub fn local_action(&mut self, action: Action) {
        let connected = self.link.to.take();
        let handoff = self.link.handoff.take();
        let before = self.actions.len();
        self.apply(action);
        while self.actions.len() > before {
            let next = self.actions.remove(before);
            self.apply(next);
        }
        // Unless it moved the bar itself.
        if self.link.to.is_none() {
            self.link.to = connected;
        }
        if self.link.handoff.is_none() {
            self.link.handoff = handoff;
        }
    }

    /// Hands what plays here over to another device (`to`): the song, where
    /// it is and what comes next go there, and this one stops. `follow`:
    /// the bar is connected to it then (asked here, not by another device).
    fn hand_over(&mut self, to: &str, follow: bool) {
        if to == self.devices.me.id || self.devices.get(to).is_none() {
            return;
        }
        let Some(current) = self.current().cloned() else {
            return;
        };
        if current.is_local() {
            self.toast("A song on this PC can't play on another device", ToastKind::Info);
            return;
        }
        let start = self.queue.current.unwrap_or(0);
        let tracks: Vec<Track> = std::iter::once(current)
            .chain(self.queue.entries.iter().skip(start + 1).map(|e| e.track.clone()).filter(|t| !t.is_local()))
            .take(HANDED_OVER)
            .map(portable)
            .collect();
        let playing = self.playing() || self.want_play;
        let pos = self.position().max(0.0);
        let title = self.queue.source.title.clone();
        // Shown there at once, before the device says so itself.
        self.devices.assume(to, Some(tracks[0].clone()), pos, playing);
        self.devices.control(to, Cmd::Take { tracks, pos, playing, radio: false, title });
        self.player.pause();
        self.want_play = false;
        if follow {
            self.connect(to.to_owned());
        }
    }

    /// While connected to another device, what the bar asks goes there:
    /// play, pause, skip, seek, the volume, shuffle and repeat; songs added
    /// go to its queue; music started is found here and played there. True
    /// when the action is taken care of.
    pub(super) fn remote_action(&mut self, action: &Action) -> bool {
        let Some(id) = self.link.to.clone() else {
            return false;
        };
        let transport = matches!(
            action,
            Action::TogglePlay
                | Action::Next
                | Action::Previous
                | Action::Seek(_)
                | Action::SeekBy(_)
                | Action::SetVolume(_)
                | Action::ToggleMute
                | Action::ToggleShuffle
                | Action::SetShuffle(_)
                | Action::CycleRepeat
        );
        let Some(device) = self.devices.get(&id).cloned() else {
            // Away a moment: the controls wait for it. Music started now
            // plays here.
            if transport {
                return true;
            }
            if matches!(
                action,
                Action::PlayTracks { .. }
                    | Action::PlayTrack(_)
                    | Action::PlaySong { .. }
                    | Action::PlayWatch { .. }
                    | Action::PlayPlaylist { .. }
                    | Action::StartRadio(_)
                    | Action::PlayQueueEntry(_)
                    | Action::PlayNext(_)
                    | Action::AddToQueue(_)
            ) {
                self.disconnect();
            }
            return false;
        };
        let state = device.state.clone().unwrap_or_default();
        let at = self.devices.position(&device);
        let name = device.name.clone();
        let cmd = match action {
            Action::TogglePlay => {
                self.devices.assume(&id, state.track.clone(), at, !state.playing && state.track.is_some());
                Cmd::Toggle
            }
            Action::Next => Cmd::Next,
            Action::Previous => Cmd::Previous,
            Action::Seek(to) => {
                self.devices.assume(&id, state.track.clone(), to.max(0.0), state.playing);
                Cmd::Seek { to: to.max(0.0) }
            }
            Action::SeekBy(by) => {
                let to = (at + by).max(0.0);
                self.devices.assume(&id, state.track.clone(), to, state.playing);
                Cmd::Seek { to }
            }
            Action::SetVolume(volume) => {
                let to = volume.clamp(0.0, 1.0);
                if !self.devices.assume_volume(&id, to) {
                    return true;
                }
                Cmd::Volume { to }
            }
            Action::ToggleMute => {
                let to = if state.volume > 0.0 {
                    self.link.unmute = Some(state.volume);
                    0.0
                } else {
                    self.link.unmute.take().unwrap_or(0.5)
                };
                self.devices.assume_volume(&id, to);
                Cmd::Volume { to }
            }
            Action::ToggleShuffle | Action::SetShuffle(_) => {
                let on = match action {
                    Action::SetShuffle(on) => *on,
                    _ => !state.shuffle,
                };
                self.devices.assume_order(&id, Some(on), None);
                Cmd::Shuffle { on }
            }
            Action::CycleRepeat => {
                let to = state.repeat.next();
                self.devices.assume_order(&id, None, Some(to));
                Cmd::Repeat { to }
            }
            Action::PlayNext(tracks) | Action::AddToQueue(tracks) => {
                let next = matches!(action, Action::PlayNext(_));
                let tracks: Vec<Track> = tracks.iter().filter(|t| !t.is_local()).cloned().map(portable).collect();
                let n = tracks.len();
                let said = match (n, next) {
                    (0, _) => "A song on this PC can't play on another device".to_owned(),
                    (1, true) => format!("Song will play next on {name}"),
                    (n, true) => format!("{n} songs will play next on {name}"),
                    (1, false) => format!("Added to the queue on {name}"),
                    (n, false) => format!("{n} songs added to the queue on {name}"),
                };
                self.toast(said, ToastKind::Info);
                if n == 0 {
                    return true;
                }
                Cmd::Add { tracks, next }
            }
            Action::PlayQueueEntry(uid) => {
                // A song of this device's queue: played there, with what
                // follows it here.
                if let Some(index) = self.queue.index_of(*uid) {
                    let tracks: Vec<Track> = self.queue.entries[index..].iter().map(|e| e.track.clone()).collect();
                    let title = self.queue.source.title.clone();
                    self.send_tracks(&id, tracks, None, title, false);
                }
                return true;
            }
            Action::PlayTracks { .. } | Action::PlayTrack(_) | Action::PlaySong { .. } | Action::PlayWatch { .. } | Action::StartRadio(_) => {
                self.link.handoff = Some(Handoff { to: id, shuffle: None });
                return false;
            }
            Action::PlayPlaylist { shuffle, .. } => {
                self.link.handoff = Some(Handoff { to: id, shuffle: Some(*shuffle) });
                return false;
            }
            _ => return false,
        };
        self.devices.control(&id, cmd);
        true
    }

    /// Whether music asked for now is for another device: then a playlist's
    /// Play or Shuffle leaves this one's shuffle as it is.
    pub(super) fn sending_away(&self) -> bool {
        self.link.handoff.is_some()
    }

    /// A new queue made here (`tracks`, from `start`): when it was asked for
    /// while connected to another device, it plays there, and this device's
    /// own queue stays as it was. `radio`: one song, its radio to follow.
    /// True when sent.
    pub(super) fn send_new(&mut self, tracks: &[Track], start: usize, title: Option<String>, radio: bool) -> bool {
        let Some(handoff) = self.link.handoff.take() else {
            return false;
        };
        if self.devices.get(&handoff.to).is_none() {
            // It went meanwhile: played here instead.
            self.disconnect();
            return false;
        }
        let mut tracks: Vec<Track> = tracks.iter().skip(start).cloned().collect();
        // A playlist's Shuffle: any of its songs first.
        if handoff.shuffle == Some(true) {
            fastrand::shuffle(&mut tracks);
        }
        self.send_tracks(&handoff.to, tracks, handoff.shuffle, title, radio);
        true
    }

    /// Plays `tracks` on another device, from the first.
    fn send_tracks(&mut self, to: &str, tracks: Vec<Track>, shuffle: Option<bool>, title: Option<String>, radio: bool) {
        let tracks: Vec<Track> = tracks.into_iter().filter(|t| !t.is_local()).take(HANDED_OVER).map(portable).collect();
        let Some(first) = tracks.first().cloned() else {
            self.toast("A song on this PC can't play on another device", ToastKind::Info);
            return;
        };
        let state = self.devices.get(to).and_then(|d| d.state.clone()).unwrap_or_default();
        if let Some(on) = shuffle.filter(|on| *on != state.shuffle) {
            self.devices.control(to, Cmd::Shuffle { on });
            self.devices.assume_order(to, Some(on), None);
        }
        self.devices.assume(to, Some(first), 0.0, true);
        self.devices.control(to, Cmd::Take { tracks, pos: 0.0, playing: true, radio, title });
    }

    /// The devices' actions.
    pub(super) fn apply_devices(&mut self, action: Action) {
        match action {
            Action::DeviceControl(id, cmd) => self.devices.control(&id, cmd),
            Action::Connect(id) => self.connect(id),
            Action::Disconnect => self.disconnect(),
            Action::MoveTo(id) => self.move_to(id),
            Action::SetDevices(on) => {
                self.settings.devices = on;
                self.save_settings();
            }
            _ => {}
        }
    }

    /// The bar to `id`, to show and control what plays there (this device:
    /// disconnects). Nothing moves, and nothing stops.
    fn connect(&mut self, id: String) {
        if id == self.devices.me.id {
            return self.disconnect();
        }
        if self.link.to.as_deref() == Some(id.as_str()) {
            return;
        }
        let Some(name) = self.devices.get(&id).map(|d| d.name.clone()) else {
            return;
        };
        self.disconnect();
        self.link.name = name;
        self.link.to = Some(id);
    }

    /// The bar is this device's again. What plays elsewhere plays on, and
    /// what plays here (if anything) is as it was.
    fn disconnect(&mut self) {
        self.link.to = None;
        // Music still being found for it is let go.
        if self.link.handoff.take().is_some() {
            self.pending_queue = None;
        }
    }

    /// The bar's music moves to `id` (this device, or another), and the bar
    /// goes with it.
    fn move_to(&mut self, id: String) {
        let me = id == self.devices.me.id;
        match self.link.to.clone() {
            Some(from) if from == id => {}
            // Connected elsewhere: that device hands its music over.
            Some(from) => {
                let Some(device) = self.devices.get(&from).cloned() else {
                    return;
                };
                let Some(state) = device.state.clone().filter(|s| s.track.is_some()) else {
                    return self.connect(id);
                };
                let pos = self.devices.position(&device);
                self.devices.control(&from, Cmd::HandTo { id: id.clone() });
                self.devices.assume(&from, state.track.clone(), pos, false);
                if me {
                    self.disconnect();
                } else {
                    self.devices.assume(&id, state.track, pos, state.playing);
                    self.connect(id);
                }
            }
            None if !me => self.hand_over(&id, true),
            None => {}
        }
    }

    /// The device the bar is connected to, if another: there, or away a
    /// moment.
    pub fn remote(&self) -> Option<&Device> {
        let id = self.link.to.as_ref()?;
        self.devices.get(id).or_else(|| self.devices.lost(id))
    }

    /// Nothing here at all, and music on another device: the bar offers to
    /// connect to it. Nothing goes there until then.
    pub fn device_suggested(&self) -> Option<&Device> {
        if self.link.to.is_some() || self.current().is_some() || self.pending_queue.is_some() {
            return None;
        }
        self.devices.playing_elsewhere()
    }

    /// Whether the device the bar is connected to can be reached now.
    pub fn remote_live(&self) -> bool {
        self.devices.online && self.link.to.as_ref().is_some_and(|id| self.devices.get(id).is_some())
    }

    // ---- What the player bar shows: here, or the device connected to ----

    pub fn bar_track(&self) -> Option<&Track> {
        match self.remote() {
            Some(device) => device.state.as_ref().and_then(|s| s.track.as_ref()),
            None => self.current(),
        }
    }

    pub fn bar_position(&self) -> f64 {
        match self.remote() {
            Some(device) => self.devices.position(device),
            None => self.position(),
        }
    }

    pub fn bar_playing(&self) -> bool {
        match self.remote() {
            Some(device) => device.state.as_ref().is_some_and(|s| s.playing),
            None => self.playing(),
        }
    }

    /// Loading: here, or music being found to play there.
    pub fn bar_busy(&self) -> bool {
        match self.remote() {
            Some(_) => self.link.handoff.is_some() && self.pending_queue.is_some(),
            None => self.busy(),
        }
    }

    pub fn bar_duration(&self) -> Option<f64> {
        match self.remote() {
            Some(device) => device.state.as_ref().and_then(|s| s.track.as_ref()).and_then(|t| t.duration).map(f64::from),
            None => self.duration(),
        }
    }

    pub fn bar_volume(&self) -> f32 {
        match self.remote() {
            Some(device) => device.state.as_ref().map_or(1.0, |s| s.volume),
            None if self.settings.muted => 0.0,
            None => self.settings.volume,
        }
    }

    pub fn bar_shuffle(&self) -> bool {
        match self.remote() {
            Some(device) => device.state.as_ref().is_some_and(|s| s.shuffle),
            None => self.queue.shuffle,
        }
    }

    pub fn bar_repeat(&self) -> Repeat {
        match self.remote() {
            Some(device) => device.state.as_ref().map_or(Repeat::Off, |s| s.repeat),
            None => self.settings.repeat,
        }
    }
}
