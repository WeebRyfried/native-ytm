//! The engine run on a PC with a pretend phone, to see what it tells the
//! interface: `cargo run --example probe -- DIR SECONDS JSON...` sends each
//! JSON message three seconds apart, writes each slice as it last stood to
//! DIR/slices, and says how loud what it played was.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::time::{Duration, Instant};

use nativeytm::{audio, bridge, host};

#[derive(Default)]
struct Phone {
    playing: AtomicBool,
    told: AtomicU64,
    dir: PathBuf,
    slices: parking_lot::Mutex<HashMap<String, usize>>,
}

impl host::Host for Phone {
    fn state(&self, slice: &str, json: &str) {
        self.told.fetch_add(1, Ordering::Relaxed);
        *self.slices.lock().entry(slice.to_owned()).or_default() += 1;
        let _ = std::fs::write(self.dir.join(format!("{slice}.json")), json);
    }

    fn call(&self, name: &str, arg: &str) -> Result<String, String> {
        match name {
            "audio" => self.playing.store(arg == "play", Ordering::SeqCst),
            "seal" | "unseal" => return Ok(arg.to_owned()),
            "free_space" => return Ok("1000000000".into()),
            "lyrics_check" => return Err("no web view here".into()),
            "background_thread" => {}
            _ => println!("call {name}: {}", arg.chars().take(160).collect::<String>()),
        }
        Ok(String::new())
    }
}

struct Log;
impl log::Log for Log {
    fn enabled(&self, m: &log::Metadata) -> bool {
        m.target().starts_with("nativeytm") && m.level() <= log::Level::Info
    }
    fn log(&self, r: &log::Record) {
        if self.enabled(r.metadata()) {
            println!("{} {}", r.level(), r.args());
        }
    }
    fn flush(&self) {}
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let dir = PathBuf::from(&args[0]);
    let secs: u64 = args[1].parse().expect("seconds");
    let slices = dir.join("slices");
    let (config, cache) = (dir.join("config"), dir.join("cache"));
    for d in [&slices, &config, &cache] {
        std::fs::create_dir_all(d).expect("folder");
    }
    let _ = log::set_logger(&Log);
    log::set_max_level(log::LevelFilter::Info);
    let phone = Arc::new(Phone { dir: slices, ..Phone::default() });
    host::set(phone.clone(), config, cache, dir.join("programs"));
    bridge::start();
    bridge::dispatch(r#"{"Visible":true}"#).expect("sent");
    let started = Instant::now();
    let mut sent = 0;
    let (mut heard, mut loudest, mut blocks) = (0.0f64, 0.0f32, 0u64);
    let mut block = [0.0f32; 960];
    while started.elapsed() < Duration::from_secs(secs) {
        if started.elapsed() > Duration::from_secs(3 * (sent as u64 + 1)) && sent + 2 < args.len() {
            println!("> {}", args[sent + 2]);
            if let Err(error) = bridge::dispatch(&args[sent + 2]) {
                println!("refused: {error}");
            }
            sent += 1;
        }
        if phone.playing.load(Ordering::SeqCst) {
            audio::render(&mut block);
            blocks += 1;
            for s in block {
                heard += f64::from(s * s);
                loudest = loudest.max(s.abs());
            }
        }
        std::thread::sleep(Duration::from_millis(10));
    }
    let rms = (heard / (blocks.max(1) * 960) as f64).sqrt();
    println!("position {:.1} s; played {blocks} blocks, rms {rms:.4}, peak {loudest:.3}", bridge::position());
    println!("told {} times: {:?}", phone.told.load(Ordering::Relaxed), phone.slices.lock());
}
