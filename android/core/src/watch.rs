//! Watching the folders of music: Android's media store says when a song is
//! added, changed or deleted, and the folders are looked through again.

use std::sync::Arc;

use parking_lot::Mutex;

type Changed = Arc<dyn Fn() + Send + Sync>;
static WATCH: Mutex<Option<Changed>> = Mutex::new(None);

/// The media store changed.
pub fn changed() {
    let watch = WATCH.lock().clone();
    if let Some(changed) = watch {
        changed();
    }
}

pub struct FolderWatch;

impl FolderWatch {
    pub fn start(folders: &[String], changed: Changed) -> Option<Self> {
        if folders.is_empty() {
            return None;
        }
        *WATCH.lock() = Some(changed);
        Some(Self)
    }
}

impl Drop for FolderWatch {
    fn drop(&mut self) {
        *WATCH.lock() = None;
    }
}
