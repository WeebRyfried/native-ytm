package com.nativeytm.core

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonObject

/**
 * What the engine (core/src/api/model.rs, core/src/bridge.rs) tells, as it
 * tells it: its snake_case names are camelCase here, and its enums with
 * something in them ([Target], [Route]) are one object per case, the others
 * null.
 */
@OptIn(ExperimentalSerializationApi::class)
val json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
    encodeDefaults = true
    namingStrategy = object : JsonNamingStrategy {
        override fun serialNameForJson(descriptor: SerialDescriptor, elementIndex: Int, serialName: String) =
            // A case of a Rust enum ("Browse") keeps its name.
            if (serialName.first().isUpperCase()) serialName
            else JsonNamingStrategy.SnakeCase.serialNameForJson(descriptor, elementIndex, serialName)
    }
}

// ---- The catalogue ------------------------------------------------------------

/** A name that may lead somewhere (an artist, an album). */
@Serializable
data class Link(val name: String = "", val id: String? = null)

@Serializable
data class Track(
    val videoId: String = "",
    val title: String = "",
    val artists: List<Link> = emptyList(),
    val album: Link? = null,
    val duration: Int? = null,
    val thumbnail: String? = null,
    val explicit: Boolean = false,
    val video: Boolean = false,
    val setVideoId: String? = null,
    val extra: String? = null,
    val year: Int? = null,
    /** A song on this phone: its file. */
    val file: String? = null,
) {
    val isLocal get() = file != null
    val artistLine get() = if (artists.isEmpty()) extra.orEmpty() else artists.joinToString(", ") { it.name }
}

enum class Kind {
    Song, Video, Album, Artist, Playlist, Podcast, Episode, Profile, Category, Unknown;

    val label get() = if (this == Category || this == Unknown) "" else name

    /** Round artwork, as YouTube Music draws artists. */
    val round get() = this == Artist || this == Profile
}

/** Where an item leads: one of these is set. */
@Serializable
data class Target(
    val Watch: WatchTarget? = null,
    val WatchPlaylist: WatchPlaylistTarget? = null,
    val Browse: BrowseTarget? = null,
    val Search: SearchTarget? = null,
)

@Serializable
data class WatchTarget(val videoId: String, val playlistId: String? = null, val params: String? = null)

@Serializable
data class WatchPlaylistTarget(val playlistId: String, val params: String? = null)

@Serializable
data class BrowseTarget(val browseId: String, val params: String? = null)

@Serializable
data class SearchTarget(val query: String, val params: String? = null)

@Serializable
data class Item(
    val kind: Kind = Kind.Unknown,
    val title: String = "",
    val subtitle: String = "",
    val thumbnail: String? = null,
    val target: Target? = null,
    /** For songs and videos: what plays. */
    val track: Track? = null,
    /** A playlist or album's id, for playing it from a card. */
    val playPlaylist: String? = null,
    /** For category buttons: their colour, as ARGB. */
    val color: Long? = null,
)

enum class Layout { List, Carousel, Grid, Text, Card }

@Serializable
data class Section(
    val title: String = "",
    val strapline: String? = null,
    val layout: Layout = Layout.List,
    val items: List<Item> = emptyList(),
    val more: Target? = null,
    val text: String? = null,
    val continuation: String? = null,
)

@Serializable
data class Header(
    val title: String = "",
    val subtitle: String? = null,
    val secondSubtitle: String? = null,
    val description: String? = null,
    val thumbnail: String? = null,
    val author: Link? = null,
    val play: Target? = null,
    val shuffle: Target? = null,
    val radio: Target? = null,
    val playlistId: String? = null,
    val channelId: String? = null,
    val subscribed: Boolean? = null,
    val subscribers: String? = null,
    val saved: Boolean? = null,
    val editable: Boolean = false,
    val banner: Boolean = false,
)

@Serializable
data class Chip(val title: String = "", val target: Target = Target(), val selected: Boolean = false)

@Serializable
data class Page(
    val header: Header? = null,
    val tracks: List<Track> = emptyList(),
    val tracksContinuation: String? = null,
    val sections: List<Section> = emptyList(),
    val continuation: String? = null,
    val chips: List<Chip> = emptyList(),
)

// ---- Where the interface is ---------------------------------------------------

enum class LibraryTab(val label: String) {
    Playlists("Playlists"), Songs("Songs"), Albums("Albums"), Artists("Artists"),
    Subscriptions("Subscriptions"), History("History"), Cached("Downloads"), Device("On this phone"),
}

enum class SearchFilter(val label: String) {
    All("All"), Songs("Songs"), Videos("Videos"), Albums("Albums"), Artists("Artists"),
    CommunityPlaylists("Community playlists"), FeaturedPlaylists("Featured playlists"), Podcasts("Podcasts"),
}

enum class SideTab(val label: String) { UpNext("UP NEXT"), Lyrics("LYRICS"), Together("TOGETHER") }

/** A page. In JSON a plain name ("Home") or an object ({"Library":"Songs"}). */
sealed interface Route {
    data object Home : Route
    data object Explore : Route
    data class Library(val tab: LibraryTab) : Route
    data class Search(val query: String, val filter: SearchFilter = SearchFilter.All) : Route
    data class Browse(val browseId: String, val params: String? = null) : Route
    data object Settings : Route
    data class Artist(val name: String) : Route
    data class LocalAlbum(val key: String) : Route
    data object Stats : Route
}

// ---- The slices ----------------------------------------------------------------

@Serializable
data class Plays(val track: Long? = null, val artist: Long? = null)

@Serializable
data class Upgrade(
    /** "finding", "switching" (heard from [at] on), "done" or "unavailable". */
    val phase: String = "",
    val at: Double? = null,
    val from: String? = null,
    val to: String? = null,
    val reason: String? = null,
)

@Serializable
data class Coming(val uid: Long = 0, val token: Long? = null, val track: Track = Track())

/** A crossfade worked out: the song with [token] comes in [at] seconds into the one ending. */
@Serializable
data class Blend(val token: Long = 0, val at: Double = 0.0, val from: Double = 0.0, val overlap: Double = 0.0)

enum class Repeat { Off, All, One }
enum class Like { Liked, Disliked, Indifferent }

@Serializable
data class PlayerState(
    val track: Track? = null,
    /** As the settings would have it shown (in Latin letters, say). */
    val title: String? = null,
    val artist: String? = null,
    /** The queue entry playing, and the player's own number for it. */
    val uid: Long? = null,
    val token: Long = 0,
    val playing: Boolean = false,
    /** Loading: the play button turns. */
    val busy: Boolean = false,
    /** Sound is coming out. */
    val moving: Boolean = false,
    val duration: Double? = null,
    /** Where it is, while paused; while playing, [Core.position]. */
    val position: Double? = null,
    /** How much of it has downloaded, 0 to 1. */
    val downloaded: Float = 0f,
    val shuffle: Boolean = false,
    val repeat: Repeat = Repeat.Off,
    val like: Like? = null,
    val year: Int? = null,
    /** "Opus 256 kb/s". */
    val quality: String? = null,
    /** Why it is not at the better quality it could be. */
    val warning: String? = null,
    val upgrade: Upgrade? = null,
    val plays: Plays? = null,
    val coming: Coming? = null,
    val blend: Blend? = null,
    val fullView: Boolean = false,
    val fullTab: SideTab = SideTab.UpNext,
    /** The device the bar is connected to (Spotify's way), if not this one, and its kind. */
    val device: String? = null,
    val deviceKind: String = "computer",
    /** That device is away a moment. */
    val reconnecting: Boolean = false,
)

@Serializable
data class QueueEntry(val uid: Long = 0, val track: Track = Track())

@Serializable
data class QueueState(
    val entries: List<QueueEntry> = emptyList(),
    val current: Int? = null,
    val title: String? = null,
    val pending: Boolean = false,
    /** In a session: who added which entries, by uid. */
    val addedBy: Map<String, String> = emptyMap(),
)

/** An artist's numbers on Last.fm: the person's plays of them, and everyone's. */
@Serializable
data class ArtistStats(val plays: Long? = null, val listeners: Long? = null, val scrobbles: Long? = null)

/** [state] is "loading", "ready" or "failed". */
@Serializable
data class PageState(
    @Serializable(RouteSerializer::class) val route: Route = Route.Home,
    val key: String = "",
    val state: String = "loading",
    val error: String? = null,
    val page: Page? = null,
    val loadingMore: Boolean = false,
    val loadingTracks: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val online: Boolean = true,
    /** On an artist's page: their numbers on Last.fm, when connected. */
    val artistStats: ArtistStats? = null,
)

@Serializable
data class Suggestions(val `for`: String = "", val queries: List<String> = emptyList(), val items: List<Item> = emptyList())

@Serializable
data class SearchState(
    val input: String = "",
    val query: String = "",
    val filter: SearchFilter = SearchFilter.All,
    val state: String = "ready",
    val sections: List<Section>? = null,
    val error: String? = null,
    val more: Boolean = false,
    val loadingMore: Boolean = false,
    val suggestions: Suggestions = Suggestions(),
    val recent: List<String> = emptyList(),
    /** Songs on this phone that match. */
    val local: List<Track> = emptyList(),
)

@Serializable
data class Account(val name: String = "", val handle: String? = null, val photo: String? = null)

@Serializable
data class AccountState(
    val signedIn: Boolean = false,
    val account: Account? = null,
    val playlists: List<Item> = emptyList(),
    val online: Boolean = true,
)

@Serializable
data class SignInState(val error: String? = null, val busy: Boolean = false)

@Serializable
data class NamedPlaylist(val id: String = "", val title: String = "")

@Serializable
data class Release(
    val version: String = "",
    val date: String = "",
    val summary: String = "",
    /** Each a paragraph, its lead in **bold**. */
    val changes: List<String> = emptyList(),
)

@Serializable
data class WhatsNew(val releases: List<Release> = emptyList(), val afterUpdate: Boolean = false)

@Serializable
data class DialogsState(
    val signIn: SignInState? = null,
    /** "Save to playlist", for these songs. */
    val picker: List<Track>? = null,
    val newPlaylist: List<Track>? = null,
    val rename: NamedPlaylist? = null,
    val delete: NamedPlaylist? = null,
    val whatsNew: WhatsNew? = null,
    /** The room of a Listen together invite opened from a link. */
    val invite: String? = null,
)

@Serializable
data class Toast(val text: String = "", val kind: String = "Info")

@Serializable
data class Downloading(val track: Track = Track(), val progress: Float = 0f)

@Serializable
data class DownloadsState(val active: Downloading? = null, val waiting: Int = 0, val done: Int = 0, val failed: Int = 0)

@Serializable
data class CachedState(
    val saved: List<Track> = emptyList(),
    val kept: List<Track> = emptyList(),
    val savedBytes: Long = 0,
    val keptBytes: Long = 0,
)

@Serializable
data class LocalAlbum(
    val key: String = "",
    val title: String = "",
    val artist: String = "",
    val year: Int? = null,
    val art: String? = null,
    val songs: Int = 0,
    val seconds: Long = 0,
    val folder: String? = null,
)

@Serializable
data class LocalState(
    val folders: List<String> = emptyList(),
    val songs: List<Track> = emptyList(),
    val albums: List<LocalAlbum> = emptyList(),
    /** Files looked at so far, while scanning. */
    val scanning: Int? = null,
    val scanned: Boolean = false,
    val bytes: Long = 0,
)

@Serializable
data class LocalAlbumState(
    val key: String = "",
    val album: LocalAlbum? = null,
    val songs: List<Track> = emptyList(),
    val quality: String? = null,
    val more: List<LocalAlbum> = emptyList(),
    val scanned: Boolean = false,
)

@Serializable
data class ArtistInfo(
    val name: String = "",
    val url: String = "",
    val listeners: Long? = null,
    val scrobbles: Long? = null,
    val plays: Long? = null,
    val bio: String = "",
    val tags: List<String> = emptyList(),
    val similar: List<String> = emptyList(),
    /** [title, listeners] and [title, cover], as the engine pairs them. */
    val topTracks: List<JsonArray> = emptyList(),
    val albums: List<JsonArray> = emptyList(),
)

@Serializable
data class ArtistState(
    val name: String = "",
    val loading: Boolean = true,
    val songs: List<Track> = emptyList(),
    /** Whether there is a Last.fm account to ask with. */
    val connected: Boolean = false,
    val lastfm: ArtistInfo? = null,
    val error: String? = null,
    val youtube: Item? = null,
)

@Serializable
data class Ranked(
    val name: String = "",
    val by: String? = null,
    val plays: Long = 0,
    val art: String? = null,
    val track: Track? = null,
)

@Serializable
data class Summary(
    val plays: Long? = null,
    val seconds: Long? = null,
    val artists: Long? = null,
    val songs: Long? = null,
    val topArtists: List<Ranked> = emptyList(),
    val topSongs: List<Ranked> = emptyList(),
    val topAlbums: List<Ranked> = emptyList(),
    val bins: List<Int> = emptyList(),
    /** "Days", "Weeks" or "Months". */
    val bin: String = "Days",
    val since: Long? = null,
)

enum class StatsSource { App, LastFm }
enum class Period(val label: String) {
    Week("7 days"), Month("30 days"), Quarter("3 months"), HalfYear("6 months"), Year("12 months"), All("All time"),
}

@Serializable
data class Stale(val at: Long = 0, val trouble: String? = null)

@Serializable
data class StatsState(
    val source: StatsSource = StatsSource.App,
    val period: Period = Period.Month,
    val state: String = "loading",
    val summary: Summary? = null,
    val error: String? = null,
    val connected: Boolean = false,
    val stale: Stale? = null,
)

/** In bytes. */
@Serializable
data class Sizes(
    val downloads: Long = 0,
    val recent: Long = 0,
    val artwork: Long = 0,
    val local: Long = 0,
    val music: Long = 0,
    val lyrics: Long = 0,
    val other: Long = 0,
    val free: Long? = null,
)

@Serializable
data class StorageState(val sizes: Sizes? = null, val kept: Int = 0, val saved: Int = 0)

@Serializable
data class UpdateState(
    /** "idle", "checking", "up_to_date", "available", "downloading", "ready" or "failed". */
    val state: String = "idle",
    val version: String? = null,
    val summary: String? = null,
    val page: String? = null,
    val progress: Float = 0f,
    val error: String? = null,
)

@Serializable
data class Said(val text: String = "", val bad: Boolean = false)

@Serializable
data class YtDlpState(
    val found: Boolean = false,
    val version: String? = null,
    val latest: String? = null,
    /** "Installing", "Checking" or "Updating". */
    val job: String? = null,
    val said: Said? = null,
)

@Serializable
data class LastFmState(
    /** "Disconnected", "Authorising" or "Connected". */
    val status: String = "Disconnected",
    val user: String? = null,
    /** Scrobbles still to send. */
    val waiting: Int = 0,
    /** Whether Last.fm lets this key read (counts, charts): not without Pro, since December 2026. */
    val reads: Boolean = true,
)

@Serializable
data class ToolsState(
    val version: String = "",
    val update: UpdateState = UpdateState(),
    val ytdlp: YtDlpState = YtDlpState(),
    val lastfm: LastFmState = LastFmState(),
)

// ---- Listen together -----------------------------------------------------------

@Serializable
data class Peer(val id: String = "", val name: String = "", val avatar: String? = null, val host: Boolean = false, val status: String = "")

@Serializable
data class ChatFrom(val id: String = "", val name: String = "", val avatar: String? = null)

/** A message, or with nobody [from], a note ("Alex joined"). [ts] in Unix milliseconds. */
@Serializable
data class ChatLine(val id: String = "", val from: ChatFrom? = null, val text: String = "", val ts: Long = 0)

@Serializable
data class Perms(val add: Boolean = true, val playback: Boolean = true, val queue: Boolean = true) {
    val full get() = add && playback && queue
}

@Serializable
data class SharedEntry(val uid: Long = 0, val track: Track = Track(), val addedBy: String? = null, val current: Boolean = false)

@Serializable
data class Session(
    val room: String = "",
    val hosting: Boolean = false,
    /** "Connecting", "Connected" or "Reconnecting". */
    val connection: String = "Connecting",
    val you: String? = null,
    val peers: List<Peer> = emptyList(),
    val chat: List<ChatLine> = emptyList(),
    val locked: Boolean = false,
    val most: Int = 0,
    val hostAway: Boolean = false,
    val hostName: String = "",
    /** The host's Up Next (listening). */
    val queue: List<SharedEntry> = emptyList(),
    val perms: Perms = Perms(),
    val unread: Int = 0,
)

@Serializable
data class Picture(val source: String = "", val url: String = "")

// ---- Your devices -------------------------------------------------------------

@Serializable
data class DevicesState(
    val on: Boolean = false,
    val me: DeviceInfo = DeviceInfo(),
    val list: List<DeviceInfo> = emptyList(),
    /** The device the bar is connected to, to show and control, if another. */
    val connected: String? = null,
    /** With nothing here, one playing elsewhere: the bar offers to connect to it. */
    val suggested: String? = null,
)

/** Another device of the account, with what it plays: at [pos] seconds when this phone's clock said [at] (ms). */
@Serializable
data class DeviceInfo(
    val id: String = "",
    val name: String = "",
    val kind: String = "phone",
    val track: Track? = null,
    val playing: Boolean = false,
    val pos: Double = 0.0,
    val at: Long = 0,
    /** Out of reach a moment. */
    val away: Boolean = false,
) {
    fun position(now: Long): Double {
        val moved = if (playing && at > 0) (now - at).coerceAtLeast(0) / 1000.0 else 0.0
        val length = track?.duration?.toDouble()
        return (pos + moved).let { if (length != null) it.coerceAtMost(length) else it }
    }
}

@Serializable
data class TogetherState(
    val available: Boolean = false,
    val session: Session? = null,
    val name: String = "",
    val pictures: List<Picture> = emptyList(),
    val picture: String = "youtube",
    val inviteUrl: String? = null,
    val draft: String = "",
)

// ---- Lyrics --------------------------------------------------------------------

enum class Voice { First, Second, Third, Together;

    companion object {
        fun of(name: String) = entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: First
    }
}

/** A reading over the characters from [start] to [end] of its line. */
@Serializable
data class Ruby(val start: Int = 0, val end: Int = 0, val text: String = "")

/** A line made ready by core/src/lyric_view.rs. Times in seconds. */
@Serializable
data class LyricLine(
    val time: Double = 0.0,
    /** When it is over; the last never is. */
    val over: Double? = null,
    /** How long it takes to dim once over. */
    val fade: Float = 0.35f,
    /** Empty, with no [backing], for a break shown as three dots. */
    val text: String = "",
    /** Each [start, end, first character, character after the last]. */
    val words: List<List<Double>> = emptyList(),
    val backing: String = "",
    val backingWords: List<List<Double>> = emptyList(),
    val backingTime: Double = 0.0,
    val backingOver: Double? = null,
    val backingFade: Float = 0.35f,
    val translation: String? = null,
    /** "first", "second", "third" or "together". */
    val voice: String = "first",
    val readings: List<Ruby> = emptyList(),
) {
    val isBreak get() = text.isEmpty() && backing.isEmpty()
}

@Serializable
data class LyricSource(val provider: String = "", val timing: String = "", val choice: String = "", val chosen: Boolean = false)

@Serializable
data class LyricView(
    /** The lines with their times; empty for lyrics without. */
    val lines: List<LyricLine> = emptyList(),
    /** For lyrics without times: each [text, readings]. */
    val plain: List<JsonArray> = emptyList(),
    val footer: String? = null,
    val sources: List<LyricSource> = emptyList(),
)

@Serializable
data class LyricsState(
    val videoId: String? = null,
    /** "loading", "ready", "none" or "failed". */
    val state: String = "none",
    /** How far this song's lyrics are moved, in seconds: later when positive. */
    val offset: Double = 0.0,
    val view: LyricView? = null,
)

// ---- The look ------------------------------------------------------------------

/** The artwork playing blurred to 32 by 32, as hex RGBA. */
@Serializable
data class Wash(val url: String = "", val pixels: String = "")

/** One of the looks on offer, for its little picture in Settings. Colours are ARGB. */
@Serializable
data class LookSample(
    val theme: String = "",
    val name: String = "",
    val bg: Long = 0,
    val surface: Long = 0,
    val player: Long = 0,
    val text: Long = 0,
    val textDim: Long = 0,
    val accent: Long = 0,
    val glow: Long = 0,
)

/** The look as it stands: Classic's colours until the engine says. */
@Serializable
data class ThemeState(
    val theme: String = "Artwork",
    val wash: Wash? = null,
    val looks: List<LookSample> = emptyList(),
    val bg: Long = 0xff0b0b0b,
    val sidebar: Long = 0xff030303,
    val player: Long = 0xff171717,
    val surface: Long = 0xff1d1d1d,
    val surfaceHover: Long = 0xff292929,
    val surfaceActive: Long = 0xff333333,
    val popup: Long = 0xff212121,
    val text: Long = 0xfff1f1f1,
    val textDim: Long = 0xffaaaaaa,
    val textFaint: Long = 0xff717171,
    val accent: Long = 0xffff0033,
    val accentText: Long = 0xffff4d5e,
    val divider: Long = 0xff262626,
    val glow: Long = 0xffff6a8e,
)

/** Settings as the engine keeps them (core/src/settings.rs), changed field by field through [Core.setting]. */
typealias Settings = JsonObject
