//! What stands where the desktop's window and Windows stood: a clock that
//! wakes the app's loop when something asks for it, and the way out to
//! Android (links, the clipboard, the keystore, a web view for a check).

use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicI32};
use std::sync::{Arc, OnceLock};
use std::time::{Duration, Instant};

use parking_lot::{Condvar, Mutex};

/// Android's side, over JNI (or a test's).
pub trait Host: Send + Sync {
    /// A part of the app's state changed: its name, and all of it as JSON.
    fn state(&self, slice: &str, json: &str);
    /// Does something only Android can, and waits for its answer. Never
    /// from the app's own loop for anything that waits for a person.
    fn call(&self, name: &str, arg: &str) -> Result<String, String>;
}

static HOST: OnceLock<Arc<dyn Host>> = OnceLock::new();
static DIRS: OnceLock<(PathBuf, PathBuf)> = OnceLock::new();
/// Where Android unpacked the app's own programs (Python, QuickJS).
static PROGRAMS: OnceLock<PathBuf> = OnceLock::new();

pub static ONLINE: AtomicBool = AtomicBool::new(true);
/// Minutes the phone's clock is ahead of UTC.
pub static UTC_OFFSET: AtomicI32 = AtomicI32::new(0);

pub fn set(host: Arc<dyn Host>, config: PathBuf, cache: PathBuf, programs: PathBuf) {
    let _ = HOST.set(host);
    let _ = DIRS.set((config, cache));
    let _ = PROGRAMS.set(programs);
}

pub fn dirs() -> (PathBuf, PathBuf) {
    DIRS.get().cloned().unwrap_or_else(|| {
        let base = std::env::temp_dir().join("native-ytm-android");
        (base.join("config"), base.join("cache"))
    })
}

pub fn programs() -> Option<&'static PathBuf> {
    PROGRAMS.get()
}

pub fn state(slice: &str, json: &str) {
    if let Some(host) = HOST.get() {
        host.state(slice, json);
    }
}

pub fn call(name: &str, arg: &str) -> Result<String, String> {
    HOST.get().ok_or_else(|| "no host".to_owned())?.call(name, arg)
}

/// The same, where no answer is wanted.
pub fn tell(name: &str, arg: &str) {
    if let Err(error) = call(name, arg) {
        log::warn!("{name}: {error}");
    }
}

#[derive(Default)]
struct Due {
    woken: bool,
    at: Option<Instant>,
}

/// Wakes the app's loop: now, or after a while. Any thread may hold one.
#[derive(Clone, Default)]
pub struct Ctx(Arc<(Mutex<Due>, Condvar)>);

/// What the desktop app's parts call the same thing.
pub type Waker = Ctx;

impl Ctx {
    pub fn wake(&self) {
        self.0.0.lock().woken = true;
        self.0.1.notify_all();
    }

    pub fn request_repaint(&self) {
        self.wake();
    }

    pub fn request_repaint_after(&self, delay: Duration) {
        let at = Instant::now() + delay;
        let mut due = self.0.0.lock();
        if due.at.is_none_or(|was| at < was) {
            due.at = Some(at);
            self.0.1.notify_all();
        }
    }

    pub fn copy_text(&self, text: String) {
        tell("copy", &text);
    }

    /// Waits until woken, until something is due, or at most `most`.
    pub fn wait(&self, most: Duration) {
        let end = Instant::now() + most;
        let mut due = self.0.0.lock();
        loop {
            let now = Instant::now();
            let until = due.at.map_or(end, |at| at.min(end));
            if due.woken || now >= until {
                due.woken = false;
                if due.at.is_some_and(|at| at <= now) {
                    due.at = None;
                }
                return;
            }
            self.0.1.wait_until(&mut due, until);
        }
    }
}
