//! The interface's own state types: where it is, what it is waiting for,
//! and what a click asks the app to do.

use crate::api::model::*;
use crate::api::music::{Filter, Rating};
use crate::queue::Source;
use crate::settings::Settings;

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Route {
    Home,
    Explore,
    Library(LibraryTab),
    Search { query: String, filter: Filter },
    Browse {
        browse_id: String,
        params: Option<String>,
    },
    Settings,
    /// An artist's page made from Last.fm's, with their songs on this PC.
    Artist(String),
    /// An album of the music on this PC, by its key (artist and name).
    LocalAlbum(String),
    /// The person's listening stats.
    Stats,
}

impl Route {
    /// The page cache's key.
    pub fn key(&self) -> String {
        match self {
            Route::Home => "home".into(),
            Route::Explore => "explore".into(),
            Route::Library(tab) => format!("library:{}", tab.browse_id()),
            Route::Search { query, filter } => format!("search:{filter:?}:{query}"),
            Route::Browse { browse_id, params } => {
                format!("browse:{browse_id}:{}", params.as_deref().unwrap_or(""))
            }
            Route::Settings => "settings".into(),
            Route::Artist(name) => format!("artist:{}", name.to_lowercase()),
            Route::LocalAlbum(key) => format!("localalbum:{key}"),
            Route::Stats => "stats".into(),
        }
    }

    /// The browse request behind a route, if it has one.
    pub fn browse(&self) -> Option<(String, Option<String>)> {
        match self {
            Route::Home => Some(("FEmusic_home".into(), None)),
            Route::Explore => Some(("FEmusic_explore".into(), None)),
            Route::Library(LibraryTab::Cached | LibraryTab::Device) => None,
            Route::Library(tab) => Some((tab.browse_id().into(), None)),
            Route::Browse { browse_id, params } => Some((browse_id.clone(), params.clone())),
            _ => None,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum LibraryTab {
    Playlists,
    Songs,
    Albums,
    Artists,
    Subscriptions,
    History,
    /// Songs on this PC, for listening offline.
    Cached,
    /// The songs in the person's own folders.
    Device,
}

impl LibraryTab {
    pub const ALL: [LibraryTab; 8] = [
        LibraryTab::Playlists,
        LibraryTab::Songs,
        LibraryTab::Albums,
        LibraryTab::Artists,
        LibraryTab::Subscriptions,
        LibraryTab::History,
        LibraryTab::Cached,
        LibraryTab::Device,
    ];

    pub fn label(self) -> &'static str {
        match self {
            LibraryTab::Playlists => "Playlists",
            LibraryTab::Songs => "Songs",
            LibraryTab::Albums => "Albums",
            LibraryTab::Artists => "Artists",
            LibraryTab::Subscriptions => "Subscriptions",
            LibraryTab::History => "History",
            LibraryTab::Cached => "Cached",
            LibraryTab::Device => "On this PC",
        }
    }

    pub fn browse_id(self) -> &'static str {
        match self {
            LibraryTab::Playlists => "FEmusic_liked_playlists",
            LibraryTab::Songs => "FEmusic_liked_videos",
            LibraryTab::Albums => "FEmusic_liked_albums",
            LibraryTab::Artists => "FEmusic_library_corpus_track_artists",
            LibraryTab::Subscriptions => "FEmusic_library_corpus_artists",
            LibraryTab::History => "FEmusic_history",
            LibraryTab::Cached => "",
            LibraryTab::Device => "local",
        }
    }
}

pub enum Loadable<T> {
    Loading,
    Ready(T),
    Failed(String),
}

impl<T> Loadable<T> {
    pub fn ready(&self) -> Option<&T> {
        match self {
            Loadable::Ready(value) => Some(value),
            _ => None,
        }
    }

    pub fn ready_mut(&mut self) -> Option<&mut T> {
        match self {
            Loadable::Ready(value) => Some(value),
            _ => None,
        }
    }
}

pub struct PageState {
    pub data: Loadable<Page>,
    pub loading_more: bool,
    pub loading_tracks: bool,
    /// Filter for a long playlist's songs.
    pub filter: String,
}

impl PageState {
    pub fn loading() -> Self {
        Self {
            data: Loadable::Loading,
            loading_more: false,
            loading_tracks: false,
            filter: String::new(),
        }
    }

    /// A page kept from last time, shown while the fresh one loads: none of
    /// its "more" is asked for until then, its tokens being old.
    pub fn kept(page: Page) -> Self {
        Self {
            data: Loadable::Ready(page),
            loading_more: true,
            loading_tracks: true,
            filter: String::new(),
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SideTab {
    UpNext,
    Lyrics,
    /// Listen together: who is listening, and the chat.
    Together,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ToastKind {
    Info,
    Error,
}

pub struct Toast {
    pub text: String,
    pub kind: ToastKind,
    pub born: std::time::Instant,
    pub until: std::time::Instant,
}

/// What a view asks for. Views push these while drawing; the app applies
/// them after the frame is drawn.
#[derive(Clone, Debug)]
pub enum Action {
    Navigate(Route),
    Back,
    Forward,
    Refresh,
    /// Wherever a target leads: a page, a search, or playback.
    Open(Target),
    /// Play songs already listed, starting at one, as the queue.
    PlayTracks {
        tracks: Vec<Track>,
        start: usize,
        source: Source,
    },
    /// Play one song, followed by its radio.
    PlayTrack(Track),
    /// An album's or playlist's songs, next or at the end of the queue.
    QueuePlaylist {
        playlist_id: String,
        title: String,
        next: bool,
    },
    /// Find a song on YouTube Music by its names and play it, with its
    /// radio: only one by the artist, when given.
    PlaySong {
        query: String,
        artist: Option<String>,
    },
    /// Ask YouTube Music for the queue: a playlist, a mix, a radio.
    PlayWatch {
        video_id: Option<String>,
        playlist_id: Option<String>,
        params: Option<String>,
        title: Option<String>,
    },
    /// Play a playlist's songs from the start, in full, shuffled or not.
    PlayPlaylist {
        playlist_id: String,
        shuffle: bool,
        title: Option<String>,
    },
    StartRadio(Track),
    /// The pointer rests on a song: find its stream meanwhile.
    Prewarm(Track),
    PlayNext(Vec<Track>),
    AddToQueue(Vec<Track>),
    PlayQueueEntry(u64),
    RemoveFromQueue(u64),
    MoveInQueue(usize, usize),
    ClearQueue,
    TogglePlay,
    Next,
    Previous,
    Seek(f64),
    SeekBy(f64),
    SetVolume(f32),
    ToggleMute,
    ToggleShuffle,
    /// The visualiser on or off, how it draws, and what it follows.
    SetVisualiser {
        on: bool,
        mode: crate::visualiser::Mode,
        focus: crate::visualiser::Focus,
    },
    SetShuffle(bool),
    CycleRepeat,
    Rate(String, Rating),
    SavePlaylist(String, bool),
    Subscribe(String, bool),
    /// Opens "Save to playlist" for these songs.
    PickPlaylist(Vec<Track>),
    AddToPlaylist {
        playlist_id: String,
        title: String,
        tracks: Vec<Track>,
    },
    RemoveFromPlaylist {
        playlist_id: String,
        track: Track,
    },
    CreatePlaylist {
        title: String,
        tracks: Vec<Track>,
    },
    /// Asks for a playlist's new name, or whether to delete it.
    OpenRenamePlaylist {
        playlist_id: String,
        title: String,
    },
    OpenDeletePlaylist {
        playlist_id: String,
        title: String,
    },
    RenamePlaylist {
        playlist_id: String,
        title: String,
    },
    DeletePlaylist {
        playlist_id: String,
        title: String,
    },
    LoadMore(String),
    LoadMoreTracks(String),
    SearchMore,
    Search(String),
    /// Forgets one of the recent searches, or all of them.
    ForgetSearch(String),
    ForgetSearches,
    /// Moves the song's synced lyrics later (or earlier, negative), in
    /// seconds; or back to their own timing.
    NudgeLyrics {
        video_id: String,
        by: f32,
    },
    ResetLyrics(String),
    /// Shows the song's lyrics from another source (`Lyrics::choice`), or
    /// the first found again.
    ChooseLyrics {
        video_id: String,
        choice: Option<String>,
    },
    /// These lines of the song's lyrics wanted in English (they have no
    /// translation of their own).
    TranslateLyrics {
        video_id: String,
        lines: Vec<String>,
    },
    SetSearchFilter(Filter),
    Suggest(String),
    ShowSidePanel(SideTab),
    ToggleSidePanel,
    /// The full-window player, or back.
    ToggleFullView,
    /// The full player's tabs put away (the artwork alone), or back.
    ToggleFullArtOnly,
    /// The full-window player filling the screen, or back.
    ToggleFullscreen,
    /// Opens the folder picker to add a folder of music.
    AddLocalFolder,
    /// Adds a folder of music (one dropped on the window).
    AddLocalFolderPath(String),
    RemoveLocalFolder(String),
    /// Looks through the folders of music again.
    RescanLocal,
    /// Opens Explorer at a file.
    ShowInFolder(String),
    CheckForUpdates,
    /// Downloads the update found and restarts into it.
    InstallUpdate,
    /// Starts Last.fm's authorisation with the API account typed in.
    LastFmConnect,
    LastFmDisconnect,
    ToggleSidebar,
    /// Starts the app with Windows, into the tray, or no longer.
    SetAutostart(bool),
    /// Shows the stats from this source over this stretch.
    ShowStats {
        source: crate::stats::Source,
        period: crate::stats::Period,
    },
    /// Asks for the stats showing again, now.
    RefreshStats,
    OpenSignIn,
    SignIn(String),
    /// On Google's own page, in a window of the app's.
    SignInWithGoogle,
    /// The sign-in from a browser, through yt-dlp: the one chosen in
    /// Settings, or `browser` for this once; `auto` keeps quiet unless it
    /// works.
    SignInFromBrowser { browser: Option<String>, auto: bool },
    /// The first start's question: sign in from the browser by itself?
    AnswerBrowserSignIn(bool),
    InstallYtDlp,
    CheckYtDlp,
    UpdateYtDlp,
    /// The offer to install yt-dlp, put away for good.
    HideYtDlpPrompt,
    /// The better stream, looked for again (or switched to at once, when
    /// it was found but could not join mid-song).
    RetryQuality,
    /// The lyrics, asked of every source again.
    RetryLyrics,
    SignOut,
    ApplySettings(Box<Settings>),
    CopyLink(String),
    OpenUrl(String),
    /// What changed in each version, over the window.
    ShowWhatsNew,
    ClearImageCache,
    /// Deletes the lyrics kept on disk.
    ClearLyricsCache,
    /// Deletes the songs kept from plays.
    ClearSongCache,
    /// Downloads songs for offline listening.
    SaveOffline(Vec<Track>),
    /// Downloads a whole playlist or album, more than its page has loaded.
    SaveOfflinePlaylist {
        playlist_id: String,
        title: String,
    },
    /// No longer downloaded.
    RemoveOffline(Vec<String>),
    /// Stops the downloads waiting and the one under way.
    CancelDownloads,
    /// Deletes every downloaded song.
    ClearDownloads,
    ShowWindow,
    Quit,
    /// Listen together: opens a session, as its host.
    TogetherStart,
    /// Joins a session from an invite (a link, or the room alone).
    TogetherJoin(String),
    /// The invite opened from a link: join it, or not.
    TogetherAnswerInvite(bool),
    /// Leaves the session (the host ends it).
    TogetherLeave,
    /// Sends what the chat box holds.
    TogetherSend,
    /// The host removes someone, by their id in the room.
    TogetherKick(String),
    /// The host lets no one else in, or lets them in again.
    TogetherLock(bool),
    /// The picture shown in sessions: "youtube", "discord" or "none".
    TogetherPicture(String),
    /// Links from Discord join without asking, or not.
    TogetherAutoJoin(bool),
    /// The host: what listeners may do.
    TogetherPerms(crate::together::protocol::Perms),
    /// A listener moves a song in the host's queue (by its entry id there)
    /// to just before another (none: after the last shown).
    TogetherMove(u64, Option<u64>),
    /// A command for another of the account's devices, by its id.
    DeviceControl(String, crate::devices::Cmd),
    /// The player bar to another of the account's devices (by id), to show
    /// and control what plays there; this one's own id: back here.
    Connect(String),
    /// The player bar back to this device; the other plays on.
    Disconnect,
    /// The bar's music moved to this device (by id; this one's own: here).
    MoveTo(String),
    /// Seeing and controlling the account's other devices, on or off.
    SetDevices(bool),
}

impl Action {
    /// Whether this changes what plays or where: while listening along, the
    /// host decides that.
    pub fn changes_playback(&self) -> bool {
        matches!(
            self,
            Action::PlayTracks { .. }
                | Action::PlayTrack(_)
                | Action::PlaySong { .. }
                | Action::PlayWatch { .. }
                | Action::PlayPlaylist { .. }
                | Action::StartRadio(_)
                | Action::PlayNext(_)
                | Action::AddToQueue(_)
                | Action::PlayQueueEntry(_)
                | Action::RemoveFromQueue(_)
                | Action::MoveInQueue(..)
                | Action::ClearQueue
                | Action::TogglePlay
                | Action::Next
                | Action::Previous
                | Action::Seek(_)
                | Action::SeekBy(_)
                | Action::ToggleShuffle
                | Action::SetShuffle(_)
                | Action::CycleRepeat
        )
    }
}
