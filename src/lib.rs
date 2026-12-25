//! Native YTM: a lightweight YouTube Music client for Windows, in the shape
//! of Spotifast. egui draws the interface; the InnerTube API gives the
//! catalogue; a Rust audio engine streams, decodes and plays.

pub mod api;
pub mod app;
pub mod backend;
pub mod cache;
pub mod changelog;
pub mod devices;
pub mod discord;
pub mod google_sign_in;
pub mod images;
pub mod kept_pages;
pub mod lastfm;
pub mod local;
pub mod lyrics;
pub mod lyrics_check;
pub mod model;
pub mod net;
pub mod overlay;
pub mod personal;
pub mod platform;
pub mod player;
pub mod queue;
pub mod readings;
pub mod settings;
pub mod stats;
pub mod stream;
pub mod theme;
pub mod together;
pub mod ui;
pub mod update;
pub mod visualiser;
pub mod watch;
#[cfg(windows)]
mod web_window;
pub mod ytdlp;
