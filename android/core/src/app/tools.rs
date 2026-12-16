//! yt-dlp for the app: installing it and keeping it up to date. (Signing in
//! is Android's own web view; its cookies arrive as `Action::SignIn`.)

use std::sync::mpsc::{Receiver, Sender, channel};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use super::App;
use crate::backend::Request;
use crate::model::ToastKind;

/// What yt-dlp is busy with, for the interface.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Job {
    Installing,
    Checking,
    Updating,
}

enum Event {
    Installed(Result<std::path::PathBuf, String>),
    Checked { version: Option<String>, latest: Result<String, String>, auto: bool },
    Updated(Result<String, String>),
}

pub struct Tools {
    /// The version installed, and the newest, as last checked.
    pub version: Option<String>,
    pub latest: Option<String>,
    pub job: Option<Job>,
    /// What the last check or update said, and whether it went wrong.
    pub said: Option<(String, bool)>,
    /// When to check for a yt-dlp update by itself.
    check_due: Option<Instant>,
    done: (Sender<Event>, Receiver<Event>),
}

impl Default for Tools {
    fn default() -> Self {
        Self {
            version: None,
            latest: None,
            job: None,
            said: None,
            check_due: Some(Instant::now() + Duration::from_secs(20)),
            done: channel(),
        }
    }
}

fn unix_now() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_secs())
}

impl App {
    fn send_tool(&self) -> (Sender<Event>, impl Fn() + Send + Sync + 'static) {
        let waker = self.waker.clone();
        (self.tools.done.0.clone(), move || waker.wake())
    }

    pub(super) fn tools_tick(&mut self) {
        while let Ok(event) = self.tools.done.1.try_recv() {
            self.on_tool(event);
        }
        if self.tools.check_due.is_some_and(|at| Instant::now() >= at) {
            self.tools.check_due = None;
            let day = 24 * 3600;
            if self.settings.ytdlp_auto_update
                && self.online()
                && self.backend.ytdlp_found().is_some()
                && unix_now().saturating_sub(self.settings.ytdlp_checked) > day
            {
                self.check_ytdlp(true);
            }
        }
    }

    pub(super) fn install_ytdlp(&mut self) {
        if self.tools.job == Some(Job::Installing) {
            return;
        }
        self.tools.job = Some(Job::Installing);
        self.tools.said = None;
        let http = self.backend.http.clone();
        let (tx, wake) = self.send_tool();
        self.backend.runtime.spawn(async move {
            let result = crate::ytdlp::install(&http).await.map_err(|e| format!("{e:#}"));
            let _ = tx.send(Event::Installed(result));
            wake();
        });
    }

    /// The version installed and the newest; `auto` updates when there is
    /// a newer one.
    pub(super) fn check_ytdlp(&mut self, auto: bool) {
        let Some(path) = self.backend.ytdlp_found() else {
            return;
        };
        if self.tools.job.is_some() {
            return;
        }
        self.tools.job = Some(Job::Checking);
        self.tools.said = None;
        let http = self.backend.http.clone();
        let (tx, wake) = self.send_tool();
        self.backend.runtime.spawn(async move {
            let (version, latest) = tokio::join!(crate::ytdlp::version(&path), crate::ytdlp::latest(&http));
            let _ = tx.send(Event::Checked {
                version: version.ok(),
                latest: latest.map_err(|e| format!("{e:#}")),
                auto,
            });
            wake();
        });
    }

    pub(super) fn update_ytdlp(&mut self) {
        let Some(path) = self.backend.ytdlp_found() else {
            self.install_ytdlp();
            return;
        };
        if self.tools.job.is_some() {
            return;
        }
        self.tools.job = Some(Job::Updating);
        self.tools.said = None;
        let http = self.backend.http.clone();
        let (tx, wake) = self.send_tool();
        self.backend.runtime.spawn(async move {
            let result = crate::ytdlp::update(&path, &http).await.map_err(|e| format!("{e:#}"));
            let _ = tx.send(Event::Updated(result));
            wake();
        });
    }

    fn on_tool(&mut self, event: Event) {
        self.tools.job = None;
        match event {
            Event::Installed(Ok(path)) => {
                self.backend.send(Request::SetYtDlp { enabled: self.settings.use_ytdlp, path: Some(path.clone()) });
                self.toast("yt-dlp is installed", ToastKind::Info);
                self.settings.ytdlp_checked = unix_now();
                self.settings_dirty = Some(Instant::now());
                self.check_ytdlp(false);
            }
            Event::Installed(Err(error)) => {
                log::warn!("yt-dlp install: {error}");
                self.tools.said = Some((format!("Couldn't install yt-dlp: {error}"), true));
                self.toast("Couldn't install yt-dlp. Check the connection and try again", ToastKind::Error);
            }
            Event::Checked { version, latest, auto } => {
                self.tools.version = version.clone();
                self.settings.ytdlp_checked = unix_now();
                self.settings_dirty = Some(Instant::now());
                match latest {
                    Ok(latest) => {
                        let newer = version.as_deref().is_some_and(|v| crate::ytdlp::newer(&latest, v));
                        self.tools.latest = Some(latest.clone());
                        if newer && auto {
                            log::info!("yt-dlp {latest} is out: updating");
                            self.update_ytdlp();
                        } else if !newer && !auto {
                            self.tools.said = Some(("Up to date".into(), false));
                        }
                    }
                    Err(error) => {
                        log::info!("yt-dlp's newest version: {error}");
                        if !auto {
                            self.tools.said = Some(("Couldn't reach GitHub to check".into(), true));
                        }
                    }
                }
            }
            Event::Updated(result) => {
                match result {
                    Ok(said) => {
                        log::info!("yt-dlp -U: {said}");
                        if let Some(latest) = self.tools.latest.clone()
                            && (said.contains("Updated") || said.contains("up to date"))
                        {
                            self.tools.version = Some(latest);
                        }
                        self.tools.said = Some((said, false));
                    }
                    Err(error) => {
                        log::warn!("yt-dlp -U: {error}");
                        self.tools.said = Some((error, true));
                    }
                }
            }
        }
    }
}
