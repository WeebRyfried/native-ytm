//! The phone's audio output, in the shape the player knows from the desktop
//! app (fastframe-audio). Android keeps the device: an `AudioTrack` on a
//! thread of its own asks [`render`] for each block, moves between the
//! speaker, headphones and Bluetooth by itself, and stops asking while
//! paused.

use std::sync::Arc;
use std::sync::atomic::{AtomicU32, Ordering};

use parking_lot::Mutex;

/// What fills the output with sound. It runs on the audio thread.
pub trait Render: Send + 'static {
    fn configure(&mut self, sample_rate: u32, channels: u16);
    fn render(&mut self, out: &mut [f32]);
}

static RENDERER: Mutex<Option<Arc<Mutex<dyn Render>>>> = Mutex::new(None);
/// The rate the phone mixes at, told before the app starts.
pub static RATE: AtomicU32 = AtomicU32::new(48_000);
pub const CHANNELS: u16 = 2;

/// Fills `out` (interleaved stereo) with what plays, or silence.
pub fn render(out: &mut [f32]) {
    let renderer = RENDERER.lock().clone();
    match renderer {
        Some(renderer) => renderer.lock().render(out),
        None => out.fill(0.0),
    }
}

pub struct Output<R: Render> {
    renderer: Arc<Mutex<R>>,
    rate: u32,
    paused: bool,
}

impl<R: Render> Output<R> {
    pub fn open(mut renderer: R) -> Result<Self, String> {
        let rate = RATE.load(Ordering::Relaxed);
        renderer.configure(rate, CHANNELS);
        let renderer = Arc::new(Mutex::new(renderer));
        *RENDERER.lock() = Some(renderer.clone() as Arc<Mutex<dyn Render>>);
        crate::host::call("audio", "play")?;
        Ok(Self { renderer, rate, paused: false })
    }

    pub fn sample_rate(&self) -> u32 {
        self.rate
    }

    pub fn channels(&self) -> u16 {
        CHANNELS
    }

    pub fn is_paused(&self) -> bool {
        self.paused
    }

    pub fn pause(&mut self) {
        if !self.paused {
            self.paused = true;
            crate::host::tell("audio", "pause");
        }
    }

    pub fn resume(&mut self) {
        if self.paused {
            self.paused = false;
            crate::host::tell("audio", "play");
        }
    }
}

impl<R: Render> Drop for Output<R> {
    fn drop(&mut self) {
        let mut slot = RENDERER.lock();
        let ours = self.renderer.clone() as Arc<Mutex<dyn Render>>;
        if slot.as_ref().is_some_and(|r| Arc::ptr_eq(r, &ours)) {
            *slot = None;
        }
        crate::host::tell("audio", "pause");
    }
}
