//! Your devices, as the app plays them: it tells the account's other
//! devices what it plays, does what they ask ("pause", "next"), and hands
//! its music over to one, or takes theirs. The connection and the list are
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
                Happened::Changed => {
                    if self.device_watch.as_ref().is_some_and(|id| self.devices.get(id).is_none()) {
                        self.device_watch = None;
                    }
                }
                Happened::Control { from, cmd } => self.device_command(&from, cmd),
            }
        }
        if !self.devices.joined() {
            return;
        }
        // Another device playing while nothing plays here: it stays the one
        // shown, paused too, until something plays here (or it stops).
        if self.device_watch.is_none() && !self.playing() {
            self.device_watch = self.devices.playing_elsewhere().map(|d| d.id.clone());
        }
        let stopped = |d: &Device| d.state.as_ref().is_some_and(|s| s.track.is_none());
        if self.device_watch.as_ref().and_then(|id| self.devices.get(id)).is_some_and(stopped) {
            self.device_watch = None;
        }
        self.devices_publish();
        // Another device's place moves on in the strip.
        if self.device_shown().is_some_and(|d| d.state.as_ref().is_some_and(|s| s.playing)) {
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
            Cmd::Toggle => self.actions.push(Action::TogglePlay),
            Cmd::Next => self.actions.push(Action::Next),
            Cmd::Previous => self.actions.push(Action::Previous),
            Cmd::Seek { to } => self.actions.push(Action::Seek(to.max(0.0))),
            Cmd::Volume { to } => self.actions.push(Action::SetVolume(to.clamp(0.0, 1.0))),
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
                self.device_watch = None;
            }
        }
    }

    /// Hands what plays here over to another device (`to`): the song, where
    /// it is and what comes next go there, and this one stops.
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
        self.devices.control(to, Cmd::Take { tracks, pos: self.position().max(0.0), playing });
        self.player.pause();
        self.want_play = false;
        self.device_watch = Some(to.to_owned());
    }

    /// The devices' actions.
    pub(super) fn apply_devices(&mut self, action: Action) {
        match action {
            Action::DeviceControl(id, cmd) => self.devices.control(&id, cmd),
            Action::PlayOn(id) => {
                // Already playing there.
                if self.device_shown().is_some_and(|d| d.id == id) {
                    return;
                }
                let mine = id == self.devices.me.id;
                // Whatever plays elsewhere comes here, or goes on to `id`.
                let elsewhere = self.device_shown().map(|d| d.id.clone()).filter(|d| *d != id);
                if self.current().is_some() && !mine && (self.playing() || elsewhere.is_none()) {
                    self.hand_over(&id);
                } else if let Some(from) = elsewhere {
                    self.devices.control(&from, Cmd::HandTo { id: id.clone() });
                    self.device_watch = (!mine).then_some(id);
                }
            }
            Action::SetDevices(on) => {
                self.settings.devices = on;
                self.save_settings();
            }
            _ => {}
        }
    }

    /// The other device to show and control here: the one the music went
    /// to from here, or the one that played while nothing played here.
    pub fn device_shown(&self) -> Option<&Device> {
        self.device_watch.as_ref().and_then(|id| self.devices.get(id))
    }
}
