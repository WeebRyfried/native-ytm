//! Your devices, as the app plays them, the way Spotify's do: the player
//! bar plays here, or is connected to another of the account's devices
//! (picked from the Devices button) and then shows and controls what plays
//! there. Picking a device moves the music there; playing something while
//! connected plays it there. The connection and the list are
//! `crate::devices`.

use super::*;
use crate::devices::{Cmd, Device, Happened};

/// What plays is told again at least this often, for a device that joins
/// late to see where it is (the others work it out in between).
const HEARTBEAT: Duration = Duration::from_secs(60);
/// The most songs handed over with the one playing.
const HANDED_OVER: usize = 50;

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
            match happened {
                Happened::Changed => {}
                Happened::Control { from, cmd } => self.device_command(&from, cmd),
            }
        }
        // The device connected to went away: the bar plays here again.
        if self.device_watch.as_ref().is_some_and(|id| self.devices.get(id).is_none()) {
            self.device_watch = None;
        }
        if self.device_handoff.as_ref().is_some_and(|id| self.devices.get(id).is_none()) {
            self.device_handoff = None;
        }
        if !self.devices.joined() {
            return;
        }
        // Nothing here at all, and music on another device: the bar shows
        // that one, as Spotify's does on opening.
        if self.device_watch.is_none() && self.device_handoff.is_none() && self.current().is_none() && self.pending_queue.is_none() {
            self.device_watch = self.devices.playing_elsewhere().map(|d| d.id.clone());
        }
        // Something started here while connected: once it is in the queue,
        // it goes to the device connected to.
        if let Some(id) = self.device_handoff.clone()
            && self.current().is_some()
            && self.pending_queue.is_none()
        {
            self.device_handoff = None;
            self.hand_over(&id);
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
        let playing = track.is_some() && self.playing();
        let pos = self.position().max(0.0);
        let volume = if self.settings.muted { 0.0 } else { self.settings.volume };
        let id = track.as_ref().map(|t| t.video_id.clone()).unwrap_or_default();
        let due = match &self.devices_sent {
            None => true,
            Some((sent_id, sent_playing, sent_pos, sent_volume, at)) => {
                let predicted = sent_pos + if *sent_playing { at.elapsed().as_secs_f64() } else { 0.0 };
                *sent_id != id
                    || *sent_playing != playing
                    || (predicted - pos).abs() > 2.0
                    || (sent_volume - volume).abs() > 0.01
                    || (playing && at.elapsed() > HEARTBEAT)
            }
        };
        // Mid-crossfade the player is already on the next song while the
        // app still names the last.
        let status = self.player.status();
        if !due || self.preload.is_some_and(|(token, _)| token == status.token) {
            return;
        }
        self.devices.publish(track.map(|t| Track { file: None, set_video_id: None, extra: None, ..t }), pos, playing, volume);
        self.devices_sent = Some((id, playing, pos, volume, Instant::now()));
    }

    /// What another of the account's devices asks of this one.
    fn device_command(&mut self, from: &str, cmd: Cmd) {
        let name = self.devices.get(from).map_or_else(|| "another device".to_owned(), |d| d.name.clone());
        log::info!("Devices: {name} asks {cmd:?}");
        match cmd {
            Cmd::Toggle => self.local_action(Action::TogglePlay),
            Cmd::Next => self.local_action(Action::Next),
            Cmd::Previous => self.local_action(Action::Previous),
            Cmd::Seek { to } => self.local_action(Action::Seek(to.max(0.0))),
            Cmd::Volume { to } => self.local_action(Action::SetVolume(to.clamp(0.0, 1.0))),
            Cmd::HandTo { id } => self.hand_over(&id),
            Cmd::Take { tracks, pos, playing } => {
                let tracks: Vec<Track> = tracks.into_iter().filter(|t| crate::together::protocol::valid_video_id(&t.video_id)).collect();
                if tracks.is_empty() {
                    return;
                }
                if self.together.listening() {
                    self.toast(format!("{name} sent its music here, but you're listening along"), ToastKind::Info);
                    return;
                }
                // This device plays now: the bar is its own again.
                self.device_watch = None;
                self.device_handoff = None;
                self.pending_queue = None;
                self.radio_dry = false;
                self.queue.replace(tracks, 0, crate::queue::Source { title: Some(format!("From {name}")), ..crate::queue::Source::default() });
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

    /// An action done here, not passed on to the device connected to (it
    /// is this one another device controls).
    fn local_action(&mut self, action: Action) {
        let connected = self.device_watch.take();
        self.apply(action);
        self.device_watch = connected;
    }

    /// Hands what plays here over to another device (`to`): the song, where
    /// it is and what comes next go there, this one stops, and the bar is
    /// connected to it.
    fn hand_over(&mut self, to: &str) {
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
            .map(|t| Track { file: None, set_video_id: None, extra: None, ..t })
            .collect();
        let playing = self.playing() || self.want_play;
        let pos = self.position().max(0.0);
        // Shown there at once, before the device says so itself.
        self.devices.assume(to, Some(tracks[0].clone()), pos, playing);
        self.devices.control(to, Cmd::Take { tracks, pos, playing });
        self.player.pause();
        self.want_play = false;
        self.device_watch = Some(to.to_owned());
    }

    /// While connected to another device, what the bar asks goes there:
    /// play, pause, skip, seek, the volume. Playing something new plays it
    /// there once it is found. True when the action is taken care of.
    pub(super) fn remote_action(&mut self, action: &Action) -> bool {
        let Some(id) = self.device_watch.clone() else {
            return false;
        };
        let Some(device) = self.devices.get(&id).cloned() else {
            return false;
        };
        let state = device.state.clone().unwrap_or_default();
        let at = self.devices.position(&device);
        let cmd = match action {
            Action::TogglePlay => {
                self.devices.assume(&id, state.track.clone(), at, !state.playing);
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
            Action::PlayTracks { .. }
            | Action::PlayTrack(_)
            | Action::PlaySong { .. }
            | Action::PlayWatch { .. }
            | Action::PlayPlaylist { .. }
            | Action::StartRadio(_)
            | Action::PlayQueueEntry(_) => {
                // Found here (its queue made), then handed over.
                self.device_handoff = Some(id);
                return false;
            }
            _ => return false,
        };
        self.devices.control(&id, cmd);
        true
    }

    /// The devices' actions.
    pub(super) fn apply_devices(&mut self, action: Action) {
        match action {
            Action::DeviceControl(id, cmd) => self.devices.control(&id, cmd),
            Action::PlayOn(id) => self.play_on(id),
            Action::SetDevices(on) => {
                self.settings.devices = on;
                self.save_settings();
            }
            _ => {}
        }
    }

    /// The bar to `id`, as Spotify does: this device, or another, the music
    /// moving there when it plays somewhere (else connecting to what plays
    /// there).
    fn play_on(&mut self, id: String) {
        let connected = self.device_watch.clone();
        let device_has = |app: &App, id: &str| app.devices.get(id).is_some_and(|d| d.state.as_ref().is_some_and(|s| s.track.is_some()));
        let device_plays = |app: &App, id: &str| app.devices.get(id).is_some_and(|d| d.state.as_ref().is_some_and(|s| s.playing && s.track.is_some()));
        if id == self.devices.me.id {
            // Back here: the music connected to comes with it.
            self.device_watch = None;
            self.device_handoff = None;
            if let Some(from) = connected.filter(|from| device_has(self, from)) {
                self.devices.control(&from, Cmd::HandTo { id });
            }
            return;
        }
        if connected.as_deref() == Some(id.as_str()) || self.devices.get(&id).is_none() {
            return;
        }
        let from_plays = connected.as_deref().is_some_and(|from| device_plays(self, from));
        if self.playing() {
            self.hand_over(&id);
        } else if let Some(from) = connected.clone().filter(|_| from_plays) {
            self.devices.control(&from, Cmd::HandTo { id: id.clone() });
            self.device_watch = Some(id);
        } else if device_has(self, &id) {
            self.device_watch = Some(id);
        } else if self.current().is_some() && connected.is_none() {
            self.hand_over(&id);
        } else if let Some(from) = connected.filter(|from| device_has(self, from)) {
            self.devices.control(&from, Cmd::HandTo { id: id.clone() });
            self.device_watch = Some(id);
        } else {
            self.device_watch = Some(id);
        }
    }

    /// The device the bar is connected to, if another.
    pub fn remote(&self) -> Option<&Device> {
        self.device_watch.as_ref().and_then(|id| self.devices.get(id))
    }

    /// Kept for the interface's older name.
    pub fn device_shown(&self) -> Option<&Device> {
        self.remote()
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
}
