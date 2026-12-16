package com.nativeytm.core

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer

/** The engine's own functions (core/src/jni.rs). */
object Native {
    interface Host {
        fun state(slice: String, json: String)
        fun call(name: String, arg: String): String?
    }

    init {
        System.loadLibrary("nativeytm")
    }

    @JvmStatic external fun start(host: Host, config: String, cache: String, programs: String, rate: Int, utcOffset: Int)
    @JvmStatic external fun dispatch(json: String): String?
    @JvmStatic external fun position(): Double
    @JvmStatic external fun herePosition(): Double
    @JvmStatic external fun online(online: Boolean)
    @JvmStatic external fun spectrum(out: FloatArray, playing: Boolean): Boolean
    @JvmStatic external fun render(out: FloatArray)
    /** As searches compare text: no case or marks, Japanese as it sounds. */
    @JvmStatic external fun loose(text: String): String
    @JvmStatic external fun eqCurve(gains: FloatArray, out: FloatArray)
}

/**
 * The engine, as the interface sees it: how things stand, in slices that
 * change by themselves, and [send] for what the person asks.
 */
object Core {
    private val flows = HashMap<String, Slice<*>>()

    private class Slice<T>(val serializer: KSerializer<T>, val flow: MutableStateFlow<T>) {
        fun take(text: String) {
            flow.value = json.decodeFromString(serializer, text)
        }
    }

    private inline fun <reified T> slice(name: String, initial: T): StateFlow<T> {
        val flow = MutableStateFlow(initial)
        flows[name] = Slice(serializer<T>(), flow)
        return flow
    }

    /** What the player bar shows: this device's music, or the one it is connected to. */
    val player = slice("player", PlayerState())

    /** What plays on this device itself, whatever the bar shows: for the notification. */
    val here = slice("here", PlayerState())
    val queue = slice("queue", QueueState())
    val page = slice("page", PageState())
    val search = slice("search", SearchState())
    val account = slice("account", AccountState())
    val dialogs = slice("dialogs", DialogsState())
    val toasts = slice("toasts", emptyList<Toast>())
    val theme = slice("theme", ThemeState())
    val lyrics = slice("lyrics", LyricsState())
    val downloads = slice("downloads", DownloadsState())
    val cached = slice("cached", CachedState())
    val local = slice("local", LocalState())
    val localAlbum = slice("local_album", LocalAlbumState())
    val artist = slice("artist", ArtistState())
    val stats = slice("stats", StatsState())
    val storage = slice("storage", StorageState())
    val tools = slice("tools", ToolsState())
    val together = slice("together", TogetherState())
    val devices = slice("devices", DevicesState())
    val settings = slice("settings", JsonObject(emptyMap()))

    /** Songs on this phone, by video id: "saved", "kept", "waiting", or how far a download is ("0.42"). */
    val marks = slice("marks", emptyMap<String, String>())

    /** The engine's word that a slice changed, on its own thread. */
    fun take(slice: String, text: String) {
        val into = flows[slice] ?: return
        try {
            into.take(text)
        } catch (error: Exception) {
            Log.e("native-ytm", "slice $slice: ${error.message}", error)
        }
    }

    /** Where the bar's song is, in seconds. Cheap: for every frame. */
    fun position(): Double = Native.position()

    /** Where the song playing on this device is. */
    fun herePosition(): Double = Native.herePosition()

    // ---- Asking ----------------------------------------------------------------

    /** An `Action` (or bridge.rs's `Ui`) that takes nothing: `send("Next")`. */
    fun send(action: String) = raw(JsonPrimitive(action))

    /** One that takes a value: `send("Seek", 12.0)`, `send("PlayTrack", track)`. */
    fun send(action: String, value: JsonElement) = raw(JsonObject(mapOf(action to value)))
    fun send(action: String, value: String) = send(action, JsonPrimitive(value))
    fun send(action: String, value: Number) = send(action, JsonPrimitive(value))
    fun send(action: String, value: Boolean) = send(action, JsonPrimitive(value))
    fun send(action: String, value: Track) = send(action, json.encodeToJsonElement(value))
    fun send(action: String, value: List<Track>) = send(action, json.encodeToJsonElement(value))
    fun send(action: String, value: Target) = send(action, value.toJson())
    fun send(action: String, value: Route) = send(action, RouteSerializer.toJson(value))
    fun send(action: String, value: Enum<*>) = send(action, JsonPrimitive(value.name))

    /** An action for this device itself, not the one the bar is connected to: `sendHere("TogglePlay")`. */
    fun sendHere(action: String) = raw(JsonObject(mapOf("Here" to JsonPrimitive(action))))
    fun sendHere(action: String, value: JsonElement) = raw(JsonObject(mapOf("Here" to JsonObject(mapOf(action to value)))))
    fun sendHere(action: String, value: Number) = sendHere(action, JsonPrimitive(value))

    /** One that takes several without names: `sendAll("SavePlaylist", id, true)`. */
    fun sendAll(action: String, vararg values: Any?) = send(action, JsonArray(values.map(::element)))

    /** One that takes several by name: `send("PlayPlaylist", "playlist_id" to id, "shuffle" to true, "title" to null)`. */
    fun send(action: String, vararg fields: Pair<String, Any?>) =
        send(action, JsonObject(fields.associate { (name, value) -> name to element(value) }))

    private fun raw(message: JsonElement) {
        Native.dispatch(message.toString())?.let { Log.e("native-ytm", "refused: $it") }
    }

    private fun element(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is String -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Enum<*> -> JsonPrimitive(value.name)
        is Track -> json.encodeToJsonElement(value)
        is Target -> value.toJson()
        is Route -> RouteSerializer.toJson(value)
        is Perms -> json.encodeToJsonElement(value)
        is List<*> -> JsonArray(value.map(::element))
        else -> error("cannot send a ${value::class}")
    }

    // ---- The usual ones --------------------------------------------------------

    fun navigate(route: Route) = send("Navigate", route)
    fun browse(id: String, params: String? = null) = send("Open", Target(Browse = BrowseTarget(id, params)))

    /** Plays [tracks] as the queue from [start], which came from [title]. */
    fun playTracks(tracks: List<Track>, start: Int, title: String? = null, playlistId: String? = null, continuation: String? = null) = send(
        "PlayTracks",
        "tracks" to tracks,
        "start" to start,
        "source" to JsonObject(
            mapOf(
                "playlist_id" to element(playlistId),
                "continuation" to element(continuation),
                "watch" to JsonPrimitive(false),
                "title" to element(title),
            ),
        ),
    )

    fun playWatch(videoId: String? = null, playlistId: String? = null, params: String? = null, title: String? = null) =
        send("PlayWatch", "video_id" to videoId, "playlist_id" to playlistId, "params" to params, "title" to title)

    /** Changes settings: every other one stays as it is. */
    fun setting(vararg changes: Pair<String, Any?>) {
        val now = settings.value
        if (now.isEmpty()) return
        send("ApplySettings", JsonObject(now + changes.associate { (name, value) -> name to element(value) }))
    }
}

/** Rust's enums take only the case that is set. */
fun Target.toJson(): JsonElement {
    val all = json.encodeToJsonElement(this).jsonObject
    return JsonObject(all.filterValues { it !is JsonNull }.entries.take(1).associate { it.key to it.value })
}

fun Settings.bool(name: String, otherwise: Boolean = false) = (this[name] as? JsonPrimitive)?.booleanOrNull ?: otherwise
fun Settings.text(name: String, otherwise: String = "") = (this[name] as? JsonPrimitive)?.contentOrNull ?: otherwise
fun Settings.number(name: String, otherwise: Float = 0f) = (this[name] as? JsonPrimitive)?.floatOrNull ?: otherwise
fun Settings.floats(name: String) = (this[name] as? JsonArray)?.map { it.jsonPrimitive.floatOrNull ?: 0f }.orEmpty()
fun Settings.strings(name: String) = (this[name] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()

object RouteSerializer : KSerializer<Route> {
    override val descriptor: SerialDescriptor = JsonElement.serializer().descriptor

    fun toJson(route: Route): JsonElement = when (route) {
        Route.Home, Route.Explore, Route.Settings, Route.Stats -> JsonPrimitive(route.toString())
        is Route.Library -> one("Library", JsonPrimitive(route.tab.name))
        is Route.Search -> one("Search", fields("query" to route.query, "filter" to route.filter.name))
        is Route.Browse -> one("Browse", fields("browse_id" to route.browseId, "params" to route.params))
        is Route.Artist -> one("Artist", JsonPrimitive(route.name))
        is Route.LocalAlbum -> one("LocalAlbum", JsonPrimitive(route.key))
    }

    private fun one(name: String, value: JsonElement) = JsonObject(mapOf(name to value))
    private fun fields(vararg pairs: Pair<String, String?>) =
        JsonObject(pairs.associate { (k, v) -> k to (v?.let(::JsonPrimitive) ?: JsonNull) })

    private fun of(element: JsonElement): Route {
        if (element is JsonPrimitive) return when (element.content) {
            "Explore" -> Route.Explore
            "Settings" -> Route.Settings
            "Stats" -> Route.Stats
            else -> Route.Home
        }
        val (name, value) = element.jsonObject.entries.first()
        fun field(key: String) = value.jsonObject[key]?.jsonPrimitive?.contentOrNull
        return when (name) {
            "Library" -> Route.Library(LibraryTab.valueOf(value.jsonPrimitive.content))
            "Search" -> Route.Search(field("query").orEmpty(), SearchFilter.valueOf(field("filter") ?: "All"))
            "Browse" -> Route.Browse(field("browse_id").orEmpty(), field("params"))
            "Artist" -> Route.Artist(value.jsonPrimitive.content)
            "LocalAlbum" -> Route.LocalAlbum(value.jsonPrimitive.content)
            else -> Route.Home
        }
    }

    override fun deserialize(decoder: Decoder) = of((decoder as JsonDecoder).decodeJsonElement())
    override fun serialize(encoder: Encoder, value: Route) = (encoder as JsonEncoder).encodeJsonElement(toJson(value))
}
