//! Native YTM's engine, for Android: the desktop app with its window taken
//! off. The catalogue, the queue, the player and everything the app does are
//! the same code; `bridge` tells the Compose interface how things stand and
//! takes its `Action`s, over `jni`.

pub mod api;
pub mod app;
pub mod audio;
pub mod backend;
pub mod cache;
pub mod devices;
pub mod changelog;
pub mod host;
pub mod images;
pub mod jni;
pub mod bridge;
pub mod kept_pages;
pub mod lastfm;
pub mod local;
pub mod lyric_view;
pub mod lyrics;
pub mod lyrics_check;
pub mod model;
pub mod net;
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
pub mod update;
pub mod visualiser;
pub mod watch;
pub mod ytdlp;
