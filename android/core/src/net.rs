//! Whether the internet is there, as Android knows it.
//!
//! Asked when a request fails in a way that may mean the connection went,
//! and then every few seconds until it is back. While all is well nothing
//! runs.

use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

use parking_lot::{Condvar, Mutex};

/// How often to look again while offline.
const RECHECK: Duration = Duration::from_secs(3);

type Kick = Arc<(Mutex<bool>, Condvar)>;
static WATCH: Mutex<Option<Kick>> = Mutex::new(None);

/// Android said the connection came or went: the watch looks again.
pub fn changed() {
    if let Some(kick) = &*WATCH.lock() {
        *kick.0.lock() = true;
        kick.1.notify_one();
    }
}

pub struct Network {
    online: Arc<AtomicBool>,
    kick: Arc<(Mutex<bool>, Condvar)>,
}

impl Network {
    /// Starts watching; `wake` runs whenever the answer changes.
    pub fn start(wake: Arc<dyn Fn() + Send + Sync>) -> Self {
        let online = Arc::new(AtomicBool::new(true));
        let kick = Arc::new((Mutex::new(true), Condvar::new()));
        let (flag, signal) = (online.clone(), kick.clone());
        let spawned = std::thread::Builder::new().name("network".into()).spawn(move || {
            loop {
                let now = internet().unwrap_or(true);
                if flag.swap(now, Ordering::SeqCst) != now {
                    log::info!("{}", if now { "back online" } else { "offline" });
                    wake();
                }
                let (lock, condvar) = &*signal;
                let mut kicked = lock.lock();
                if !*kicked {
                    if now {
                        condvar.wait(&mut kicked);
                    } else {
                        condvar.wait_for(&mut kicked, RECHECK);
                    }
                }
                *kicked = false;
            }
        });
        if let Err(error) = spawned {
            log::warn!("no network watch: {error}");
        }
        *WATCH.lock() = Some(kick.clone());
        Self { online, kick }
    }

    pub fn online(&self) -> bool {
        self.online.load(Ordering::SeqCst)
    }

    /// Looks now, on this thread, and has the watch look again until the
    /// connection is back. For a request that just failed.
    pub fn check_now(&self) -> bool {
        let now = internet().unwrap_or(true);
        self.online.store(now, Ordering::SeqCst);
        let (lock, condvar) = &*self.kick;
        *lock.lock() = true;
        condvar.notify_one();
        now
    }
}

/// Whether an error from a request says the network could not be reached,
/// rather than that the server answered no.
pub fn unreachable(error: &str) -> bool {
    let error = error.to_ascii_lowercase();
    ["error sending request", "dns", "connect", "timed out", "unreachable", "no route", "network"]
        .iter()
        .any(|word| error.contains(word))
}

/// Whether Android sees internet, as its connectivity service last said.
/// `NATIVE_YTM_OFFLINE` says no, to try the offline paths (dev).
fn internet() -> Option<bool> {
    if std::env::var_os("NATIVE_YTM_OFFLINE").is_some() {
        return Some(false);
    }
    Some(crate::host::ONLINE.load(Ordering::SeqCst))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tells_network_errors_from_refusals() {
        assert!(unreachable("browse request: error sending request"));
        assert!(unreachable("dns error: no such host is known"));
        assert!(!unreachable("browse: HTTP 403 Forbidden: The caller does not have permission"));
    }
}
