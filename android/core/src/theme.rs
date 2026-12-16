//! Colours, sizes, fonts and icons. YouTube Music is dark only, and so is
//! this: four dark looks to choose from, each near-black surfaces, light
//! text, and one colour for what is playing.

use std::sync::atomic::{AtomicU8, Ordering};

use ecolor::Color32;
use serde::{Deserialize, Serialize};

/// One look of the app.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Palette {
    pub bg: Color32,
    pub sidebar: Color32,
    pub player: Color32,
    pub surface: Color32,
    pub surface_hover: Color32,
    pub surface_active: Color32,
    pub popup: Color32,
    pub text: Color32,
    pub text_dim: Color32,
    pub text_faint: Color32,
    pub accent: Color32,
    /// The accent as text on dark surfaces: a little lighter, to read.
    pub accent_text: Color32,
    pub divider: Color32,
    /// The visualiser's second colour: the accent turns into it across.
    pub glow: Color32,
}

const fn rgb(hex: u32) -> Color32 {
    Color32::from_rgb((hex >> 16) as u8, (hex >> 8) as u8, hex as u8)
}

/// The looks on offer, in Settings' order.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum Theme {
    /// YouTube Music's own: black and red.
    #[default]
    Classic,
    /// Blue-black, with a blue that turns violet.
    Midnight,
    /// Plum, with cherry-blossom pink.
    Sakura,
    /// Green-black, with mint.
    Matcha,
    /// The colours of the artwork playing, as the full-window player has
    /// them.
    Artwork,
}

impl Theme {
    pub const ALL: [Theme; 5] = [Theme::Classic, Theme::Midnight, Theme::Sakura, Theme::Matcha, Theme::Artwork];

    pub fn name(self) -> &'static str {
        match self {
            Theme::Classic => "Classic",
            Theme::Midnight => "Midnight",
            Theme::Sakura => "Sakura",
            Theme::Matcha => "Matcha",
            Theme::Artwork => "Artwork",
        }
    }

    pub fn palette(self) -> Palette {
        match self {
            Theme::Artwork => *ARTWORK.read().unwrap_or_else(std::sync::PoisonError::into_inner),
            _ => PALETTES[self as usize],
        }
    }
}

const PALETTES: [Palette; 4] = [
    Palette {
        bg: rgb(0x0b0b0b),
        sidebar: rgb(0x030303),
        player: rgb(0x171717),
        surface: rgb(0x1d1d1d),
        surface_hover: rgb(0x292929),
        surface_active: rgb(0x333333),
        popup: rgb(0x212121),
        text: rgb(0xf1f1f1),
        text_dim: rgb(0xaaaaaa),
        text_faint: rgb(0x717171),
        accent: rgb(0xff0033),
        accent_text: rgb(0xff4d5e),
        divider: rgb(0x262626),
        glow: rgb(0xff6a8e),
    },
    Palette {
        bg: rgb(0x0a0d15),
        sidebar: rgb(0x05070d),
        player: rgb(0x131926),
        surface: rgb(0x172030),
        surface_hover: rgb(0x212b3e),
        surface_active: rgb(0x2a354b),
        popup: rgb(0x1a2333),
        text: rgb(0xeef2fa),
        text_dim: rgb(0x9ba7bd),
        text_faint: rgb(0x667189),
        accent: rgb(0x4c8dff),
        accent_text: rgb(0x7eaaff),
        divider: rgb(0x1f2839),
        glow: rgb(0xa47bff),
    },
    Palette {
        bg: rgb(0x110b0f),
        sidebar: rgb(0x0a0609),
        player: rgb(0x1c1319),
        surface: rgb(0x23171f),
        surface_hover: rgb(0x2f2029),
        surface_active: rgb(0x3a2934),
        popup: rgb(0x271a23),
        text: rgb(0xf8eef3),
        text_dim: rgb(0xbca6b1),
        text_faint: rgb(0x816c77),
        accent: rgb(0xff5c9d),
        accent_text: rgb(0xff8ab8),
        divider: rgb(0x2d1f28),
        glow: rgb(0xffb3d0),
    },
    Palette {
        bg: rgb(0x0a0f0c),
        sidebar: rgb(0x050906),
        player: rgb(0x131a16),
        surface: rgb(0x18211c),
        surface_hover: rgb(0x212c25),
        surface_active: rgb(0x2a372f),
        popup: rgb(0x1b251f),
        text: rgb(0xeef5f0),
        text_dim: rgb(0xa0b3a7),
        text_faint: rgb(0x6a7c71),
        accent: rgb(0x2fcf8a),
        accent_text: rgb(0x6be3b0),
        divider: rgb(0x1f2a23),
        glow: rgb(0x5ee0e6),
    },
];

static CURRENT: AtomicU8 = AtomicU8::new(0);

/// The Artwork look as it stands, made from the artwork playing.
static ARTWORK: std::sync::RwLock<Palette> = std::sync::RwLock::new(PALETTES[0]);

/// Takes on `theme`; `apply` then redoes egui's own colours.
pub fn set(theme: Theme) {
    CURRENT.store(theme as u8, Ordering::Relaxed);
}

/// The Artwork look, made from `seed`, the artwork's colour.
pub fn set_artwork(seed: Color32) {
    *ARTWORK.write().unwrap_or_else(std::sync::PoisonError::into_inner) = artwork_palette(seed);
}

/// `l`ightness, `c`hroma and `h`ue (radians) in OKLCh, with less chroma
/// where a screen cannot show that much.
fn lch(l: f32, c: f32, h: f32) -> Color32 {
    use ecolor::gamma_u8_from_linear_f32;
    let mut c = c.max(0.0);
    let mut rgb = linear_from_oklab([l, c * h.cos(), c * h.sin()]);
    while c > 0.0 && rgb.iter().any(|v| !(-1e-4..=1.0001).contains(v)) {
        c = (c - 0.004).max(0.0);
        rgb = linear_from_oklab([l, c * h.cos(), c * h.sin()]);
    }
    Color32::from_rgb(gamma_u8_from_linear_f32(rgb[0]), gamma_u8_from_linear_f32(rgb[1]), gamma_u8_from_linear_f32(rgb[2]))
}

/// A dark look in the colour of `seed`: surfaces faintly tinted with its
/// hue, the accent and its glow in it; from a grey cover, a quiet grey.
pub fn artwork_palette(seed: Color32) -> Palette {
    use ecolor::linear_f32_from_gamma_u8;
    let [_, a, b] = oklab([seed.r(), seed.g(), seed.b()].map(linear_f32_from_gamma_u8));
    let hue = b.atan2(a);
    // 0 for a grey cover, 1 for a colourful one.
    let vivid = ((a * a + b * b).sqrt() / 0.06).clamp(0.0, 1.0);
    let tint = 0.03 * vivid;
    let surface = |l: f32| lch(l, tint, hue);
    // Yellows and oranges are muddy dark: lighter.
    let warm = (1.2..2.2).contains(&hue);
    let accent_l = if warm { 0.80 } else { 0.70 } + 0.12 * (1.0 - vivid);
    Palette {
        bg: surface(0.150),
        // The sidebar, side panel and title bar: the page's own colour, so
        // the window reads as one wash of the artwork's, without seams.
        sidebar: surface(0.150),
        player: surface(0.205),
        surface: surface(0.232),
        surface_hover: surface(0.282),
        surface_active: surface(0.322),
        popup: surface(0.250),
        text: lch(0.955, 0.008 * vivid, hue),
        text_dim: lch(0.745, 0.03 * vivid, hue),
        text_faint: lch(0.555, 0.03 * vivid, hue),
        accent: lch(accent_l.min(0.86), 0.19 * vivid, hue),
        accent_text: lch(0.81, 0.14 * vivid, hue),
        divider: surface(0.268),
        glow: lch(0.82, 0.13 * vivid, hue + 0.6),
    }
}

/// The colour of a picture, from its pixels: the hue its colourful,
/// mid-light pixels share most. Grey when it has hardly any colour.
pub fn seed_of(pixels: impl Iterator<Item = [u8; 3]>) -> Color32 {
    use ecolor::linear_f32_from_gamma_u8;
    const BINS: usize = 24;
    // Weight, and weighted lightness, a and b, by hue.
    let mut bins = [[0f32; 4]; BINS];
    for pixel in pixels {
        let [l, a, b] = oklab(pixel.map(linear_f32_from_gamma_u8));
        let c = (a * a + b * b).sqrt();
        if c < 0.03 || !(0.2..=0.95).contains(&l) {
            continue;
        }
        let weight = c * (1.0 - (l - 0.62).abs());
        let turn = (b.atan2(a) + std::f32::consts::PI) / std::f32::consts::TAU;
        let bin = ((turn * BINS as f32) as usize).min(BINS - 1);
        for (slot, v) in bins[bin].iter_mut().zip([1.0, l, a, b]) {
            *slot += v * weight;
        }
    }
    let around = |i: usize| [(i + BINS - 1) % BINS, i, (i + 1) % BINS];
    let score = |i: usize| around(i).iter().map(|&j| bins[j][0]).sum::<f32>();
    let best = (0..BINS).max_by(|&x, &y| score(x).total_cmp(&score(y))).unwrap_or(0);
    let total = score(best);
    if total < 1.5 {
        return Color32::from_gray(150);
    }
    let mut sum = [0f32; 3];
    for j in around(best) {
        for k in 0..3 {
            sum[k] += bins[j][k + 1];
        }
    }
    let [l, a, b] = sum.map(|v| v / total);
    lch(l, (a * a + b * b).sqrt(), b.atan2(a))
}

pub fn current() -> Theme {
    Theme::ALL[usize::from(CURRENT.load(Ordering::Relaxed)).min(Theme::ALL.len() - 1)]
}

pub fn palette() -> Palette {
    current().palette()
}

pub fn bg() -> Color32 {
    palette().bg
}
pub fn sidebar() -> Color32 {
    palette().sidebar
}
pub fn player() -> Color32 {
    palette().player
}
pub fn surface() -> Color32 {
    palette().surface
}
pub fn surface_hover() -> Color32 {
    palette().surface_hover
}
pub fn surface_active() -> Color32 {
    palette().surface_active
}
pub fn popup() -> Color32 {
    palette().popup
}
pub fn text() -> Color32 {
    palette().text
}
pub fn text_dim() -> Color32 {
    palette().text_dim
}
pub fn text_faint() -> Color32 {
    palette().text_faint
}
pub fn accent() -> Color32 {
    palette().accent
}
pub fn accent_text() -> Color32 {
    palette().accent_text
}
pub fn divider() -> Color32 {
    palette().divider
}
pub fn glow() -> Color32 {
    palette().glow
}

/// A repaint after `delay`.
pub fn repaint_in(ctx: &crate::host::Ctx, delay: std::time::Duration) {
    ctx.request_repaint_after(delay);
}

/// The next frame of something that moves by itself.
pub fn next_frame(ctx: &crate::host::Ctx) {
    repaint_in(ctx, std::time::Duration::from_millis(33));
}

/// Eases out (fast, then settling): for things arriving.
pub fn ease_out(t: f32) -> f32 {
    1.0 - (1.0 - t.clamp(0.0, 1.0)).powi(3)
}

/// Eases in and out (slow, quicker, slow): for things that move and stop,
/// and for fading away gently.
pub fn ease_in_out(t: f32) -> f32 {
    let t = t.clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

/// Eases in and out over the first and last fifth, at an even pace between
/// (a fifth faster than going straight through): for fading out, so that no
/// part of the fade rushes, as the middle of [`ease_in_out`] does.
pub fn ease_even(t: f32) -> f32 {
    const EASE: f32 = 0.2;
    let t = t.clamp(0.0, 1.0);
    let top = 1.0 / (1.0 - EASE);
    if t < EASE {
        top * t * t / (2.0 * EASE)
    } else if t <= 1.0 - EASE {
        top * (t - EASE / 2.0)
    } else {
        1.0 - top * (1.0 - t) * (1.0 - t) / (2.0 * EASE)
    }
}

/// Linear sRGB to OKLab (Björn Ottosson's).
fn oklab([r, g, b]: [f32; 3]) -> [f32; 3] {
    let l = (0.412_221_47 * r + 0.536_332_55 * g + 0.051_445_99 * b).cbrt();
    let m = (0.211_903_5 * r + 0.680_699_5 * g + 0.107_396_96 * b).cbrt();
    let s = (0.088_302_46 * r + 0.281_718_85 * g + 0.629_978_7 * b).cbrt();
    [
        0.210_454_26 * l + 0.793_617_8 * m - 0.004_072_047 * s,
        1.977_998_5 * l - 2.428_592_2 * m + 0.450_593_7 * s,
        0.025_904_037 * l + 0.782_771_77 * m - 0.808_675_77 * s,
    ]
}

/// OKLab to linear sRGB, past 0 and 1 where it leaves what sRGB holds.
fn linear_from_oklab([l, a, b]: [f32; 3]) -> [f32; 3] {
    let lms = [
        l + 0.396_337_78 * a + 0.215_803_76 * b,
        l - 0.105_561_346 * a - 0.063_854_17 * b,
        l - 0.089_484_18 * a - 1.291_485_5 * b,
    ]
    .map(|v| v * v * v);
    let [l, m, s] = lms;
    [
        4.076_741_7 * l - 3.307_711_6 * m + 0.230_969_94 * s,
        -1.268_438 * l + 2.609_757_4 * m - 0.341_319_4 * s,
        -0.004_196_086_3 * l - 0.703_418_6 * m + 1.707_614_7 * s,
    ]
}
