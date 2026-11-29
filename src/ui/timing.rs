//! Dev only (`NATIVE_YTM_TIMING`): how long the parts of a frame take, on
//! average, logged every five seconds. Costs nothing otherwise.

use std::collections::BTreeMap;
use std::sync::Mutex;
use std::time::{Duration, Instant};

static SPANS: Mutex<Option<(Instant, BTreeMap<&'static str, (Duration, u32)>)>> = Mutex::new(None);

pub fn on() -> bool {
    static ON: std::sync::OnceLock<bool> = std::sync::OnceLock::new();
    *ON.get_or_init(|| std::env::var_os("NATIVE_YTM_TIMING").is_some())
}

/// Runs `f`, adding its time to `name`'s.
pub fn span<R>(name: &'static str, f: impl FnOnce() -> R) -> R {
    if !on() {
        return f();
    }
    let start = Instant::now();
    let out = f();
    add(name, start.elapsed());
    out
}

/// Times until dropped, for a body that returns early.
pub struct Guard(&'static str, Instant);

impl Guard {
    pub fn new(name: &'static str) -> Self {
        Self(name, Instant::now())
    }
}

impl Drop for Guard {
    fn drop(&mut self) {
        if on() {
            add(self.0, self.1.elapsed());
        }
    }
}

fn add(name: &'static str, took: Duration) {
    let Ok(mut spans) = SPANS.lock() else {
        return;
    };
    let (since, map) = spans.get_or_insert_with(|| (Instant::now(), BTreeMap::new()));
    let entry = map.entry(name).or_default();
    entry.0 += took;
    entry.1 += 1;
    if since.elapsed() > Duration::from_secs(5) {
        let line: Vec<String> = map
            .iter()
            .map(|(name, (total, n))| format!("{name} {:.3} ms x{n}", total.as_secs_f64() * 1000.0 / f64::from((*n).max(1))))
            .collect();
        log::info!("frame timing: {}", line.join(" | "));
        map.clear();
        *since = Instant::now();
    }
}
