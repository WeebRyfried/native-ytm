//! Artwork: fetched and decoded off the interface thread, kept on disk
//! between runs, and held as textures only while something draws them.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::mpsc::{Receiver, Sender, channel};
use std::time::{Duration, Instant};

use egui::{ColorImage, TextureHandle, TextureOptions};

use crate::api::model::sized_thumbnail;

/// Textures left undrawn this long may go once the textures held pass
/// BUDGET (they come back from the disk cache when drawn again)...
const IDLE: Duration = Duration::from_secs(30);
const BUDGET: usize = 48 * 1024 * 1024;
/// ...and any left undrawn this long go regardless.
const STALE: Duration = Duration::from_secs(300);

/// The sizes asked for: YouTube Music's own (60, 120, 226 and 544 px),
/// which Google keeps ready and sends in a tenth of a second, where any
/// other size is made on the spot (half a second, or seconds for a large
/// one, or not at all); then 1200 for the largest views.
const SIZES: [u32; 5] = [60, 120, 226, 544, 1200];

/// The size of YouTube Music's own the full-window views fall back on.
const USUAL: u32 = 544;

/// What the cache folder holds was fetched at these sizes; files from
/// other sizes are let go once (bump when the sizes change).
const SIZES_VERSION: &str = "sizes-v2";

/// The smallest of the sizes asked for that covers `px`.
fn snap(px: u32) -> u32 {
    SIZES.into_iter().find(|&size| size >= px).unwrap_or(SIZES[SIZES.len() - 1])
}

enum Entry {
    Loading,
    Ready {
        texture: TextureHandle,
        file: PathBuf,
        used: Instant,
        /// Its size in memory (and on the GPU).
        bytes: usize,
    },
    Failed(Instant),
    /// On disk only, for the media overlay, which reads the file itself.
    File(PathBuf),
}

struct Loaded {
    key: String,
    texture: Option<TextureHandle>,
    file: Option<PathBuf>,
}

pub struct Images {
    entries: HashMap<String, Entry>,
    tx: Sender<Loaded>,
    rx: Receiver<Loaded>,
    runtime: tokio::runtime::Handle,
    http: reqwest::Client,
    dir: PathBuf,
    permits: Arc<tokio::sync::Semaphore>,
    ctx: egui::Context,
    last_evict: Instant,
    /// Each backdrop's colour, for the Artwork look, by its key.
    seeds: Arc<parking_lot::Mutex<HashMap<String, egui::Color32>>>,
}

impl Images {
    pub fn new(
        ctx: egui::Context,
        runtime: tokio::runtime::Handle,
        http: reqwest::Client,
        dir: PathBuf,
    ) -> Self {
        let _ = std::fs::create_dir_all(&dir);
        // Artwork kept at the sizes asked for before would never be asked
        // for again.
        let marker = dir.join(SIZES_VERSION);
        if !marker.exists() {
            let freed = clear_cache(&dir);
            if freed > 0 {
                log::info!("artwork cache cleared for the new sizes ({:.1} MB)", freed as f64 / 1_048_576.0);
            }
            let _ = std::fs::write(&marker, b"");
        }
        let (tx, rx) = channel();
        Self {
            entries: HashMap::new(),
            tx,
            rx,
            runtime,
            http,
            dir,
            permits: Arc::new(tokio::sync::Semaphore::new(6)),
            ctx,
            last_evict: Instant::now(),
            seeds: Arc::default(),
        }
    }

    /// Artwork at about `px` pixels square, if it is ready; otherwise starts
    /// fetching it.
    pub fn get(&mut self, url: &str, px: u32) -> Option<TextureHandle> {
        let px = snap(px);
        let key = sized_key(url, px);
        let source = if url.starts_with("file:") { url.to_owned() } else { sized_source(url, px) };
        let fallback = fallback_for(url, &source, px);
        self.entry(key, source, px, Make::Texture, fallback)
    }

    /// The artwork at `px`, or while that loads, a smaller size already
    /// here, so a big view never flashes empty.
    pub fn get_or_smaller(&mut self, url: &str, px: u32) -> Option<TextureHandle> {
        let px = snap(px);
        if let Some(texture) = self.get(url, px) {
            return Some(texture);
        }
        // A large size can take seconds to be made: meanwhile YouTube
        // Music's own largest, which comes at once (where that is another
        // address, not the same picture fetched twice).
        if px > USUAL
            && sized_source(url, px) != sized_source(url, USUAL)
            && let Some(texture) = self.get(url, USUAL)
        {
            return Some(texture);
        }
        SIZES.into_iter().rev().filter(|&size| size < px).find_map(|size| match self.entries.get_mut(&sized_key(url, size)) {
            Some(Entry::Ready { texture, used, .. }) => {
                *used = Instant::now();
                Some(texture.clone())
            }
            _ => None,
        })
    }

    /// The artwork's colour, once its backdrop is made (which this asks
    /// for).
    pub fn seed(&mut self, url: &str) -> Option<egui::Color32> {
        let source = sized_thumbnail(url, 128);
        let key = format!("backdrop:{source}");
        if let Some(seed) = self.seeds.lock().get(&key) {
            return Some(*seed);
        }
        // Made before its colour was kept (or since forgotten): made again.
        if matches!(self.entries.get(&key), Some(Entry::Ready { .. })) {
            self.entries.remove(&key);
        }
        self.entry(key, source, 128, Make::Blurred, None);
        None
    }

    /// The artwork blurred to a wash of its colours, for a backdrop.
    pub fn backdrop(&mut self, url: &str) -> Option<TextureHandle> {
        let source = sized_thumbnail(url, 128);
        self.entry(format!("backdrop:{source}"), source, 128, Make::Blurred, None)
    }

    fn entry(&mut self, key: String, source: String, px: u32, make: Make, fallback: Option<String>) -> Option<TextureHandle> {
        match self.entries.get_mut(&key) {
            Some(Entry::Ready { texture, used, .. }) => {
                *used = Instant::now();
                Some(texture.clone())
            }
            Some(Entry::Loading | Entry::File(_)) => None,
            Some(Entry::Failed(at)) => {
                if at.elapsed() > Duration::from_secs(30) {
                    self.entries.remove(&key);
                }
                None
            }
            None => {
                self.entries.insert(key.clone(), Entry::Loading);
                self.fetch(key, source, px, make, fallback);
                None
            }
        }
    }

    /// The artwork's file on disk, for the Windows media overlay.
    /// No texture is made for it: the overlay reads the file.
    pub fn file(&mut self, url: &str, px: u32) -> Option<PathBuf> {
        // A picture on this PC is its own file.
        if let Some(path) = url.strip_prefix("file:") {
            return Some(PathBuf::from(path));
        }
        let px = snap(px);
        let source = sized_source(url, px);
        let fallback = fallback_for(url, &source, px);
        if let Some(Entry::Ready { file, .. }) = self.entries.get(&sized_key(url, px)) {
            return Some(file.clone());
        }
        let key = format!("file:{source}");
        match self.entries.get(&key) {
            Some(Entry::File(path)) => Some(path.clone()),
            Some(Entry::Loading) => None,
            Some(Entry::Failed(at)) => {
                if at.elapsed() > Duration::from_secs(30) {
                    self.entries.remove(&key);
                }
                None
            }
            _ => {
                let path = self.path_of(&source);
                if path.is_file() {
                    self.entries.insert(key, Entry::File(path.clone()));
                    return Some(path);
                }
                self.entries.insert(key.clone(), Entry::Loading);
                self.fetch(key, source, px, Make::FileOnly, fallback);
                None
            }
        }
    }

    fn path_of(&self, source: &str) -> PathBuf {
        // The file is the source image's, whatever is made of it.
        self.dir.join(format!("{:016x}.img", fnv(source)))
    }

    /// Fetches `source` (or reads it from disk); should that fail, `fallback`.
    fn fetch(&self, key: String, source: String, px: u32, make: Make, fallback: Option<String>) {
        let tx = self.tx.clone();
        let http = self.http.clone();
        let path = self.path_of(&source);
        let permits = self.permits.clone();
        let ctx = self.ctx.clone();
        let seeds = self.seeds.clone();
        self.runtime.spawn(async move {
            let local = source.strip_prefix("file:").map(PathBuf::from);
            let bytes = match local {
                // A picture on this PC (a song's own artwork) is read where
                // it is, never copied into the cache.
                Some(local) => tokio::fs::read(&local).await.ok(),
                None => match tokio::fs::read(&path).await {
                    Ok(bytes) => Some(bytes),
                    Err(_) => {
                        let _permit = permits.acquire().await.ok();
                        // Google makes a size it has not made before on the
                        // spot, and a large one can time out or fail: then
                        // the size YouTube Music itself shows, always ready.
                        // A video's full frame may not be there either: then
                        // the picture the listing gave.
                        let usual = fallback;
                        let wait = if usual.is_some() { Duration::from_secs(6) } else { Duration::from_secs(20) };
                        match download(&http, &source, wait).await {
                            Some(bytes) => {
                                crate::settings::write_atomic(&path, &bytes);
                                Some(bytes)
                            }
                            None => match usual {
                                Some(usual) => {
                                    log::info!("artwork at {px} px failed; using the size the listing gave");
                                    download(&http, &usual, Duration::from_secs(20)).await
                                }
                                None => None,
                            },
                        }
                    }
                },
            };
            let texture = match bytes {
                Some(_) if make == Make::FileOnly => {
                    let _ = tx.send(Loaded { key, texture: None, file: Some(path) });
                    return;
                }
                Some(bytes) => {
                    let name = key.clone();
                    let ctx = ctx.clone();
                    tokio::task::spawn_blocking(move || {
                        if make == Make::Blurred { decode_blurred(&ctx, &name, &bytes, &seeds) } else { decode(&ctx, &name, &bytes, px) }
                    })
                        .await
                        .ok()
                        .flatten()
                }
                None => None,
            };
            let file = texture.as_ref().map(|_| path);
            let _ = tx.send(Loaded { key, texture, file });
            ctx.request_repaint();
        });
    }

    /// Takes in what finished loading. Call once a frame.
    pub fn poll(&mut self) {
        while let Ok(loaded) = self.rx.try_recv() {
            let entry = match (loaded.texture, loaded.file) {
                (None, Some(file)) => Entry::File(file),
                (Some(texture), Some(file)) => Entry::Ready {
                    bytes: texture.size()[0] * texture.size()[1] * 4,
                    texture,
                    file,
                    used: Instant::now(),
                },
                _ => Entry::Failed(Instant::now()),
            };
            self.entries.insert(loaded.key, entry);
        }
        if self.last_evict.elapsed() > Duration::from_secs(10) {
            self.last_evict = Instant::now();
            self.evict();
        }
    }

    /// Drops textures nothing has drawn lately: the stale ones always, and
    /// the idle ones, oldest first, while the rest are over budget.
    fn evict(&mut self) {
        self.entries.retain(|_, entry| match entry {
            Entry::Ready { used, .. } => used.elapsed() < STALE,
            _ => true,
        });
        let mut total: usize = self
            .entries
            .values()
            .map(|e| match e {
                Entry::Ready { bytes, .. } => *bytes,
                _ => 0,
            })
            .sum();
        if total <= BUDGET {
            return;
        }
        let mut idle: Vec<(Instant, String, usize)> = self
            .entries
            .iter()
            .filter_map(|(key, e)| match e {
                Entry::Ready { used, bytes, .. } if used.elapsed() >= IDLE => Some((*used, key.clone(), *bytes)),
                _ => None,
            })
            .collect();
        idle.sort_by_key(|(used, _, _)| *used);
        for (_, key, bytes) in idle {
            if total <= BUDGET {
                break;
            }
            self.entries.remove(&key);
            total -= bytes;
        }
    }
}

/// What a fetch makes of the image.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Make {
    Texture,
    Blurred,
    FileOnly,
}

/// The key of artwork at a size. A picture on this PC, a video's frame and
/// some playlists' covers (a Recap's) have one address for every size, so
/// the size goes in the key: by the address alone, one shown first as a
/// small icon stayed that small, blurry, wherever else it showed.
fn sized_key(url: &str, px: u32) -> String {
    if url.starts_with("file:") { format!("{url}#{px}") } else { format!("{}#{px}", sized_source(url, px)) }
}

/// The address of artwork at about `px`: Google's at that size, and a
/// video's (i.ytimg.com) as its full 1280 by 720 frame once it shows larger
/// than a small icon. Listings give videos' thumbnails cut down (a 16:9
/// picture a few hundred pixels wide, sized by its `sqp`), which went
/// blurry in the bar's artwork and the full player.
fn sized_source(url: &str, px: u32) -> String {
    let sized = sized_thumbnail(url, px);
    if px > 160 && let Some(full) = video_frame(&sized) {
        return full;
    }
    sized
}

/// `https://i.ytimg.com/vi/<id>/…` (or `vi_webp`) → its full frame.
fn video_frame(url: &str) -> Option<String> {
    let rest = url.strip_prefix("https://i.ytimg.com/vi/").or_else(|| url.strip_prefix("https://i.ytimg.com/vi_webp/"))?;
    let id = rest.split('/').next()?;
    let valid = id.len() == 11 && id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_');
    valid.then(|| format!("https://i.ytimg.com/vi/{id}/hq720.jpg"))
}

/// What to fetch should `source` fail: for Google's artwork wanted larger
/// than YouTube Music shows it (544 px), that size; for a video's full
/// frame, the picture the listing gave.
fn fallback_for(original: &str, source: &str, px: u32) -> Option<String> {
    if original.starts_with("file:") {
        return None;
    }
    let google = source.contains("googleusercontent.com") || source.contains("ggpht.com");
    if google {
        return (px > USUAL).then(|| sized_thumbnail(source, USUAL)).filter(|usual| usual != source);
    }
    (source != original).then(|| original.to_owned())
}

async fn download(http: &reqwest::Client, url: &str, wait: Duration) -> Option<Vec<u8>> {
    let response = http
        .get(url)
        .timeout(wait)
        // JPEG or PNG, which the media overlay can show too.
        .header("Accept", "image/jpeg,image/png,*/*;q=0.5")
        .send()
        .await
        .ok()?;
    if !response.status().is_success() {
        return None;
    }
    response.bytes().await.ok().map(|b| b.to_vec())
}

fn decode(ctx: &egui::Context, name: &str, bytes: &[u8], px: u32) -> Option<TextureHandle> {
    let image = image::load_from_memory(bytes).ok()?;
    let (w, h) = (image.width(), image.height());
    // Down to the size drawn, keeping the shape; never up.
    let scale = (px as f32 / w.min(h).max(1) as f32).min(1.0);
    let image = if scale < 0.95 {
        image.resize(
            ((w as f32 * scale).round() as u32).max(1),
            ((h as f32 * scale).round() as u32).max(1),
            image::imageops::FilterType::CatmullRom,
        )
    } else {
        image
    };
    let rgba = image.to_rgba8();
    let size = [rgba.width() as usize, rgba.height() as usize];
    let color = ColorImage::from_rgba_unmultiplied(size, rgba.as_raw());
    Some(ctx.load_texture(name, color, TextureOptions::LINEAR))
}

/// The image shrunk to 32 by 32 and blurred: drawn stretched across a
/// window, the GPU's smoothing turns it into soft fields of its colours.
fn decode_blurred(ctx: &egui::Context, name: &str, bytes: &[u8], seeds: &parking_lot::Mutex<HashMap<String, egui::Color32>>) -> Option<TextureHandle> {
    const N: usize = 32;
    let image = image::load_from_memory(bytes).ok()?;
    let small = image
        .resize_exact(N as u32, N as u32, image::imageops::FilterType::Triangle)
        .to_rgb8();
    // Its colour, before the blur greys it.
    let seed = crate::theme::seed_of(small.pixels().map(|p| p.0));
    {
        let mut seeds = seeds.lock();
        if seeds.len() > 400 {
            seeds.clear();
        }
        seeds.insert(name.to_owned(), seed);
    }
    let mut pixels: Vec<[f32; 3]> = small
        .pixels()
        .map(|p| [f32::from(p[0]), f32::from(p[1]), f32::from(p[2])])
        .collect();
    // Three box blurs come close to a Gaussian.
    for _ in 0..3 {
        pixels = box_blur(&pixels, N, 4);
    }
    let mut rgba = Vec::with_capacity(N * N * 4);
    for [r, g, b] in pixels {
        // A little more colour, as blurring greys it.
        let mean = (r + g + b) / 3.0;
        let boost = |c: f32| (mean + (c - mean) * 1.35).clamp(0.0, 255.0) as u8;
        rgba.extend_from_slice(&[boost(r), boost(g), boost(b), 255]);
    }
    let color = ColorImage::from_rgba_unmultiplied([N, N], &rgba);
    Some(ctx.load_texture(name, color, TextureOptions::LINEAR))
}

fn box_blur(pixels: &[[f32; 3]], n: usize, radius: usize) -> Vec<[f32; 3]> {
    let pass = |input: &[[f32; 3]], horizontal: bool| -> Vec<[f32; 3]> {
        let mut out = vec![[0.0; 3]; n * n];
        for y in 0..n {
            for x in 0..n {
                let mut sum = [0.0f32; 3];
                let mut count = 0.0;
                for d in 0..=radius * 2 {
                    let offset = d as isize - radius as isize;
                    let (sx, sy) = if horizontal { (x as isize + offset, y as isize) } else { (x as isize, y as isize + offset) };
                    // Edges repeat, so the colours do not darken there.
                    let sx = sx.clamp(0, n as isize - 1) as usize;
                    let sy = sy.clamp(0, n as isize - 1) as usize;
                    let p = input[sy * n + sx];
                    for c in 0..3 {
                        sum[c] += p[c];
                    }
                    count += 1.0;
                }
                out[y * n + x] = [sum[0] / count, sum[1] / count, sum[2] / count];
            }
        }
        out
    };
    pass(&pass(pixels, true), false)
}

fn fnv(s: &str) -> u64 {
    let mut hash: u64 = 0xcbf2_9ce4_8422_2325;
    for b in s.bytes() {
        hash ^= u64::from(b);
        hash = hash.wrapping_mul(0x0100_0000_01b3);
    }
    hash
}

/// Clears the disk cache, for Settings.
pub fn clear_cache(dir: &Path) -> u64 {
    let mut freed = 0;
    if let Ok(entries) = std::fs::read_dir(dir) {
        for entry in entries.flatten() {
            if let Ok(meta) = entry.metadata() {
                freed += meta.len();
            }
            let _ = std::fs::remove_file(entry.path());
        }
    }
    freed
}

#[cfg(test)]
mod size_tests {
    use super::snap;

    #[test]
    fn sizes_snap_to_youtube_musics_own() {
        assert_eq!(snap(1), 60);
        assert_eq!(snap(56), 60);
        assert_eq!(snap(64), 120);
        assert_eq!(snap(200), 226);
        assert_eq!(snap(290), 544);
        assert_eq!(snap(544), 544);
        assert_eq!(snap(800), 1200);
        assert_eq!(snap(4000), 1200);
    }
}

#[cfg(test)]
mod video_frame_tests {
    use super::*;

    #[test]
    fn videos_get_their_full_frame_when_shown_large() {
        let listed = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hq720.jpg?sqp=-oaymwEKCNUGEN8DIABIWg&rs=AMzJL3n";
        assert_eq!(sized_source(listed, 512), "https://i.ytimg.com/vi/dQw4w9WgXcQ/hq720.jpg");
        assert_eq!(sized_source("https://i.ytimg.com/vi_webp/dQw4w9WgXcQ/mqdefault.webp", 512), "https://i.ytimg.com/vi/dQw4w9WgXcQ/hq720.jpg");
        // Small, the listing's own is plenty.
        assert_eq!(sized_source(listed, 96), listed);
        // And it is what to fall back on.
        assert_eq!(fallback_for(listed, &sized_source(listed, 512), 512).as_deref(), Some(listed));
        // A cover with one address is still kept apart at each size.
        let cover = "https://www.gstatic.com/music/listening_review/YEARLY_REVIEW_2024_544x544.png";
        assert_eq!(sized_source(cover, 60), sized_source(cover, 544));
        assert_ne!(sized_key(cover, 60), sized_key(cover, 544));
        assert_ne!(sized_key(listed, 226), sized_key(listed, 1200));
        // Not a video's: untouched.
        assert_eq!(video_frame("https://lh3.googleusercontent.com/abc=w120-h120"), None);
    }
}
