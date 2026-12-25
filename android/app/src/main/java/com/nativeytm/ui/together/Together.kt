package com.nativeytm.ui.together

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.ChatLine
import com.nativeytm.core.Core
import com.nativeytm.core.Peer
import com.nativeytm.core.Perms
import com.nativeytm.core.Session
import com.nativeytm.core.TogetherState
import com.nativeytm.core.json
import com.nativeytm.ui.Art
import com.nativeytm.ui.IconButton
import com.nativeytm.ui.Menu
import com.nativeytm.ui.Pill
import com.nativeytm.ui.Sheet
import com.nativeytm.ui.Switch
import com.nativeytm.ui.WriteBox
import com.nativeytm.ui.look
import com.nativeytm.ui.regular
import com.nativeytm.ui.semibold
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.json.encodeToJsonElement

/** A row of the people listening: room for a thumb on the cross at its end. */
private val PERSON = 44.dp

/** Listen together: the lobby, or the session with its people and chat, to fill the panel it is in. */
@Composable
fun TogetherPanel(modifier: Modifier = Modifier) {
    val state by Core.together.collectAsStateWithLifecycle()
    val session = state.session
    Box(modifier.fillMaxSize().aboveKeyboard()) {
        if (session == null) Lobby(state) else InSession(state, session)
    }
}

/** Kept clear of the keyboard, by as much as it covers: the panel may not reach the screen's foot. */
@Composable
private fun Modifier.aboveKeyboard(): Modifier {
    var under by remember { mutableIntStateOf(Int.MAX_VALUE) }
    val density = LocalDensity.current
    val covered = (WindowInsets.ime.getBottom(density) - under).coerceAtLeast(0)
    return onGloballyPositioned { under = it.findRootCoordinates().size.height - (it.positionInRoot().y.toInt() + it.size.height) }
        .padding(bottom = with(density) { covered.toDp() })
}

// ---- Before a session --------------------------------------------------------------------

/** No session: start one, or join from a link. */
@Composable
private fun Lobby(state: TogetherState) {
    if (!state.available) {
        Text("Unavailable in this build", Modifier.fillMaxWidth().padding(top = 28.dp), style = regular(13.0), color = look.textFaint, textAlign = TextAlign.Center)
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
        Spacer(Modifier.height(16.dp))
        // Who you'll be in the session: the picture (a tap picks another) and the name.
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            var typed by remember { mutableStateOf<TextFieldValue?>(null) }
            val name = typed ?: TextFieldValue(state.name)
            val pictures = state.pictures.filter { it.source != "discord" }
            val picture = pictures.firstOrNull { it.source == state.picture } ?: pictures.firstOrNull().takeIf { state.picture != "none" }
            val change = Modifier.clip(CircleShape).clickable(role = Role.Button, onClickLabel = "Change picture") {
                val sources = pictures.map { it.source } + "none"
                Core.send("TogetherPicture", sources[(sources.indexOf(picture?.source ?: "none") + 1) % sources.size])
            }.semantics { contentDescription = "Change picture" }
            Box(if (pictures.isEmpty()) Modifier else change, Alignment.Center) {
                Avatar(name.text.trim().ifEmpty { "Guest" }, picture?.url, 40.dp)
            }
            WriteBox(name, "Guest", Modifier.weight(1f), capitals = KeyboardCapitalization.Words) {
                val shorter = it.upTo(32)
                if (shorter.text != name.text) Core.send("TogetherName", shorter.text)
                typed = shorter
            }
        }
        // Starting one first: joining needs a link from someone else.
        Pill("Start a session", Modifier.align(Alignment.CenterHorizontally), R.drawable.ic_users, primary = true) { Core.send("TogetherStart") }
        var link by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
        val valid = isInvite(link.text)
        val join = { if (valid) Core.send("TogetherJoin", link.text) }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            WriteBox(link, "Invite link", Modifier.weight(1f), action = ImeAction.Go, capitals = KeyboardCapitalization.None, onDone = join) { link = it }
            Pill("Join", enabled = valid, onClick = join)
        }
        Spacer(Modifier.height(4.dp))
    }
}

/** At most [n] characters of it, none cut in half. */
private fun TextFieldValue.upTo(n: Int): TextFieldValue {
    if (text.length <= n) return this
    return copy(text = text.take(if (text[n - 1].isHighSurrogate()) n - 1 else n))
}

/** Whether there is a room in it (src/together/protocol.rs's `room_from_link`): a link to join, or the room alone. */
private fun isInvite(link: String): Boolean {
    val plain = link.trim().trimEnd('/')
    val tail = if (plain.startsWith("native-ytm://join/")) plain.removePrefix("native-ytm://join/") else plain.substringAfter("/j/")
    val room = tail.split('?', '#', '/').first()
    return room.length in 16..32 && room.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }
}

// ---- In one ------------------------------------------------------------------------------

@Composable
private fun InSession(state: TogetherState, session: Session) = Column(Modifier.fillMaxSize()) {
    Heading(state, session)
    // A song of the host's own files: there is nothing to play along with.
    val playing = session.queue.firstOrNull { it.current }?.track?.videoId
    if (!session.hosting && playing != null && !Regex("[A-Za-z0-9_-]{11}").matches(playing)) {
        Text("Local file, can't be shared", Modifier.padding(top = 6.dp), style = regular(12.0), color = look.textFaint)
    }
    Spacer(Modifier.height(10.dp))
    // Who is here: the host first, then in the order they came. Out of the
    // chat's way while writing.
    val writing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    if (!writing) {
        LazyColumn(Modifier.heightIn(max = PERSON * 4.5f)) {
            items(session.peers.sortedBy { !it.host }, key = { it.id }) { Person(it, it.id == session.you, session.hosting) }
        }
        Box(Modifier.padding(vertical = 6.dp).fillMaxWidth().height(1.dp).background(look.divider))
    }
    Chat(session, Modifier.weight(1f))
    Spacer(Modifier.height(8.dp))
    Writing(state.draft, session.connection == "Connected")
}

/** Whose session, and what can be done with it. */
@Composable
private fun Heading(state: TogetherState, session: Session) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    var permissions by remember { mutableStateOf(false) }
    Column(Modifier.weight(1f).padding(end = 8.dp), Arrangement.spacedBy(2.dp)) {
        Text(
            if (session.hosting) "Your session" else "Listening along with ${session.hostName}",
            style = semibold(15.0), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        val line = when {
            session.connection == "Connecting" -> "Connecting…"
            session.connection == "Reconnecting" -> "Reconnecting…"
            session.hostAway -> "${session.hostName} disconnected"
            else -> "${session.peers.size}/${session.most}"
        }
        Text(line, style = regular(12.0), color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    state.inviteUrl?.let { url ->
        val context = LocalContext.current
        IconButton(R.drawable.ic_copy, "Copy invite link", size = 18.dp, tint = look.textDim) { Core.send("CopyLink", url) }
        IconButton(R.drawable.ic_external_link, "Share invite link", size = 18.dp, tint = look.textDim) { share(context, url) }
    }
    if (session.hosting) IconButton(R.drawable.ic_settings, "Permissions", size = 18.dp, tint = look.textDim) { permissions = true }
    Pill(if (session.hosting) "End" else "Leave", Modifier.padding(start = 4.dp)) { Core.send("TogetherLeave") }
    if (permissions) Menu({ permissions = false }) { Permissions(session.perms, session.locked) }
}

private fun share(context: Context, url: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
    context.startActivity(Intent.createChooser(send, null))
}

/** What listeners may do, all of it at once, and whether new people may join. */
@Composable
private fun ColumnScope.Permissions(perms: Perms, locked: Boolean) {
    fun change(to: Perms) = Core.send("TogetherPerms", json.encodeToJsonElement(to))
    SwitchRow("Add songs", perms.add) { change(perms.copy(add = it)) }
    SwitchRow("Play, pause, skip and seek", perms.playback) { change(perms.copy(playback = it)) }
    SwitchRow("Play and remove queued songs", perms.queue) { change(perms.copy(queue = it)) }
    Separator()
    SwitchRow("Full control", perms.full) { change(Perms(it, it, it)) }
    Separator()
    SwitchRow("Let new people join", !locked) { Core.send("TogetherLock", !it) }
}

@Composable
private fun Separator() = Box(Modifier.padding(horizontal = 24.dp, vertical = 6.dp).fillMaxWidth().height(1.dp).background(look.divider))

/** A label and a switch across the row: a tap on either flips it. */
@Composable
private fun SwitchRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(horizontal = 24.dp, vertical = 13.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
) {
    Text(label, Modifier.weight(1f), style = regular(15.0), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Switch(on)
}

/** Picture, name, and how they're keeping up; for the host, a way to remove them. */
@Composable
private fun Person(peer: Peer, you: Boolean, hosting: Boolean) = Row(
    Modifier.fillMaxWidth().height(PERSON).padding(start = 5.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    Avatar(peer.name, safePicture(peer.avatar), 26.dp)
    Text(if (you) "${peer.name} (you)" else peer.name, Modifier.weight(1f), style = semibold(13.5), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    val kick = hosting && !peer.host
    Text(if (peer.host) "Host" else peer.status, Modifier.padding(end = if (kick) 0.dp else 8.dp), style = regular(11.5), color = look.textFaint, maxLines = 1)
    if (kick) IconButton(R.drawable.ic_x, "Remove ${peer.name}", size = 14.dp, tint = look.textDim) { Core.send("TogetherKick", peer.id) }
}

// ---- The chat ----------------------------------------------------------------------------

/** The newest at the foot, staying there as more come unless scrolled up. */
@Composable
private fun Chat(session: Session, modifier: Modifier) {
    val list = rememberLazyListState()
    val newest = session.chat.lastOrNull()?.id
    LaunchedEffect(newest) { if (list.firstVisibleItemIndex <= 2) list.scrollToItem(0) }
    LazyColumn(modifier.fillMaxWidth(), list, reverseLayout = true, verticalArrangement = Arrangement.Top) {
        val lines = session.chat.asReversed()
        itemsIndexed(lines, key = { _, line -> line.id }) { i, line -> Said(line, lines.getOrNull(i + 1)?.let(line::follows) == true, session.you) }
    }
}

/** Whether it goes under the same name as [above]: the same person's, within a few minutes (src/together/mod.rs). */
private fun ChatLine.follows(above: ChatLine) = from != null && from.id == above.from?.id && ts - above.ts < 7 * 60_000

/** A message; [under], it goes under the name of the one above. */
@Composable
private fun Said(line: ChatLine, under: Boolean, you: String?) {
    val from = line.from
    if (from == null) {
        // A note: someone came or went.
        Text(line.text, Modifier.fillMaxWidth().padding(vertical = 5.dp), style = regular(12.0), color = look.textFaint, textAlign = TextAlign.Center)
        return
    }
    if (under) {
        SelectionContainer(Modifier.padding(start = 32.dp, bottom = 3.dp)) { Text(line.text, style = regular(13.5), color = look.textDim) }
        return
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 3.dp), Arrangement.spacedBy(8.dp)) {
        Avatar(from.name, safePicture(from.avatar), 24.dp)
        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (from.id == you) "You" else from.name, Modifier.weight(1f, fill = false), style = semibold(13.0), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(clock(line.ts), style = regular(11.0), color = look.textFaint)
            }
            SelectionContainer { Text(line.text, style = regular(13.5), color = look.textDim) }
        }
    }
}

/** The box to write in. The engine keeps what is in it, for coming back to. */
@Composable
private fun Writing(draft: String, connected: Boolean) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    var text by remember { mutableStateOf(TextFieldValue(draft)) }
    val ready = connected && text.text.isNotBlank()
    val send = {
        if (ready) {
            Core.send("TogetherDraft", text.text)
            Core.send("TogetherSend")
            text = TextFieldValue()
        }
    }
    WriteBox(text, "Message", Modifier.weight(1f), action = ImeAction.Send, onDone = send) {
        val shorter = it.upTo(500)
        if (shorter.text != text.text) Core.send("TogetherDraft", shorter.text)
        text = shorter
    }
    IconButton(R.drawable.ic_send, "Send", size = 18.dp, tint = if (ready) look.text else look.textFaint, enabled = ready, onClick = send)
}

/** "14:05", in this phone's time. */
private fun clock(ts: Long): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(ts))

// ---- Pictures ----------------------------------------------------------------------------

/**
 * Where people's pictures may come from: Discord's and YouTube's own
 * servers. One from anywhere else would have the app fetch whatever
 * address someone in the room chose.
 */
private val PICTURE_HOSTS = listOf(
    "https://cdn.discordapp.com/", "https://yt3.ggpht.com/", "https://yt3.googleusercontent.com/", "https://lh3.googleusercontent.com/",
)

private fun safePicture(url: String?) = url?.takeIf { it.length <= 400 && PICTURE_HOSTS.any(it::startsWith) }

/** A person's picture in a circle: theirs, or their initial on a colour of their own. */
@Composable
private fun Avatar(name: String, url: String?, size: Dp) {
    if (url != null) return Art(url, Modifier.size(size), round = true, size = size)
    val colour = remember(name) {
        val hue = name.encodeToByteArray().fold(0u) { h, b -> h * 31u + (b.toInt() and 0xff).toUInt() } % 360u
        // The desktop's hues are of light, not of the screen's numbers.
        Color.hsv(hue.toFloat(), 0.45f, 0.55f, colorSpace = ColorSpaces.LinearSrgb)
    }
    Box(Modifier.size(size).background(colour, CircleShape), Alignment.Center) {
        val initial = if (name.isEmpty()) "?" else String(Character.toChars(name.codePointAt(0))).uppercase()
        Text(initial, style = semibold(size.value * 0.5), color = Color.White)
    }
}

// ---- An invite ---------------------------------------------------------------------------

/** "Join session?", for an invite opened from a link. */
@Composable
fun InviteDialog() {
    val together by Core.together.collectAsStateWithLifecycle()
    val cancel = { Core.send("TogetherAnswerInvite", false) }
    Sheet(if (together.session != null) "Switch sessions?" else "Join session?", cancel, buttons = {
        Pill("Cancel", onClick = cancel)
        Pill("Join", icon = R.drawable.ic_users, primary = true) { Core.send("TogetherAnswerInvite", true) }
    }) {}
}
