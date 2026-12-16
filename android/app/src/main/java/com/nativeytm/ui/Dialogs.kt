package com.nativeytm.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.Item
import com.nativeytm.core.NamedPlaylist
import com.nativeytm.core.Release
import com.nativeytm.core.Track
import com.nativeytm.core.WhatsNew
import com.nativeytm.ui.together.InviteDialog

/** Whatever dialogs [com.nativeytm.core.Core.dialogs] says are open, over everything (src/ui/dialogs.rs). */
@Composable
fun Dialogs() {
    val dialogs by Core.dialogs.collectAsStateWithLifecycle()
    dialogs.signIn?.let { SignIn(it) }
    dialogs.picker?.let { Picker(it) }
    dialogs.newPlaylist?.let { NewPlaylist(it) }
    dialogs.rename?.let { Rename(it) }
    dialogs.delete?.let { Delete(it) }
    dialogs.whatsNew?.let { News(it) }
    if (dialogs.invite != null) InviteDialog()
}

// ---- A box to write in ------------------------------------------------------------------

private val boxShape = RoundedCornerShape(6.dp)

/** One line to write in, as the desktop's: [hint] while it is empty, [onDone] with the keyboard's own button. */
@Composable
internal fun WriteBox(
    value: TextFieldValue,
    hint: String,
    modifier: Modifier = Modifier,
    style: TextStyle = regular(15.0),
    action: ImeAction = ImeAction.Done,
    capitals: KeyboardCapitalization = KeyboardCapitalization.Sentences,
    onDone: () -> Unit = {},
    onChange: (TextFieldValue) -> Unit,
) = BasicTextField(
    value, onChange,
    modifier.clip(boxShape).background(look.surface).padding(horizontal = 12.dp, vertical = 12.dp),
    textStyle = style.copy(color = look.text),
    singleLine = true,
    cursorBrush = SolidColor(look.text),
    keyboardOptions = KeyboardOptions(capitalization = capitals, imeAction = action),
    keyboardActions = KeyboardActions { onDone() },
    decorationBox = { field -> Hinted(hint.takeIf { value.text.isEmpty() }, style, field) },
)

/** [field], with [hint] in its place. */
@Composable
internal fun Hinted(hint: String?, style: TextStyle, field: @Composable () -> Unit) = Box {
    if (hint != null) Text(hint, style = style, color = look.textFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    field()
}

// ---- Playlists --------------------------------------------------------------------------

/** "Save to playlist", for these songs. */
@Composable
private fun Picker(tracks: List<Track>) {
    val account by Core.account.collectAsStateWithLifecycle()
    val close = { Core.send("ClosePicker") }
    Sheet("Save to playlist", close, buttons = { Pill("Close", onClick = close) }) {
        Pill("New playlist", icon = R.drawable.ic_plus) {
            Core.send("NewPlaylist", tracks)
            close()
        }
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.heightIn(max = 380.dp)) {
            if (account.playlists.isEmpty()) item { Spinner(size = 20.dp) }
            items(account.playlists.filter { item -> item.target?.Browse?.browseId.let { it != null && it != "VLLM" && it != "VLSE" } }) { PickerRow(it, tracks) }
        }
    }
}

@Composable
private fun PickerRow(item: Item, tracks: List<Track>) = Row(
    Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(6.dp))
        .clickable(role = Role.Button) {
            Core.send("AddToPlaylist", "playlist_id" to item.target?.Browse?.browseId, "title" to item.title, "tracks" to tracks)
        }
        .padding(horizontal = 6.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Art(item.thumbnail, Modifier.size(40.dp), size = 40.dp)
    Column(Modifier.weight(1f), Arrangement.spacedBy(1.dp)) {
        Text(item.title, style = medium(14.5), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(item.subtitle, style = regular(12.5), color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A new one of the account's, with [tracks] in it. */
@Composable
private fun NewPlaylist(tracks: List<Track>) {
    var title by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val close = { Core.send("CloseNewPlaylist") }
    val create = { Core.send("CreatePlaylist", "title" to title.text, "tracks" to tracks) }
    Sheet("New playlist", close, buttons = {
        Pill("Cancel", onClick = close)
        Pill("Create", primary = true, onClick = create)
    }) {
        WriteBox(title, "Title", focused(), onDone = create) { title = it }
        Spacer(Modifier.height(6.dp))
        Text("Private: only you can see it.", style = regular(12.5), color = look.textFaint)
    }
}

/** One of the account's own, renamed: its name chosen, as a rename box does. */
@Composable
private fun Rename(playlist: NamedPlaylist) {
    var title by rememberSaveable(playlist.id, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(playlist.title, TextRange(0, playlist.title.length)))
    }
    val ready = title.text.isNotBlank()
    val close = { Core.send("CloseRename") }
    val rename = { if (ready) Core.send("RenamePlaylist", "playlist_id" to playlist.id, "title" to title.text) }
    Sheet("Rename playlist", close, buttons = {
        Pill("Cancel", onClick = close)
        Pill("Rename", primary = ready, enabled = ready, onClick = rename)
    }) { WriteBox(title, "Title", focused(), onDone = rename) { title = it } }
}

/** Deleting one of the account's own, once sure. */
@Composable
private fun Delete(playlist: NamedPlaylist) {
    val close = { Core.send("CloseDelete") }
    Sheet("Delete playlist?", close, buttons = {
        Pill("Cancel", onClick = close)
        Pill("Delete", icon = R.drawable.ic_trash_2, primary = true) {
            Core.send("DeletePlaylist", "playlist_id" to playlist.id, "title" to playlist.title)
        }
    }) {
        Text(
            "“${playlist.title}” goes from your YouTube Music account, on every device. This cannot be undone.",
            style = regular(14.0), color = look.textDim,
        )
    }
}

/** For the box a dialog opens on: the keyboard comes up with it. */
@Composable
private fun focused(): Modifier {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    return Modifier.fillMaxWidth().focusRequester(focus)
}

// ---- What is new ------------------------------------------------------------------------

/** What changed: after an update, in each version since the one before; from Settings, in every version. */
@Composable
private fun News(news: WhatsNew) {
    val tools by Core.tools.collectAsStateWithLifecycle()
    val close = { Core.send("CloseWhatsNew") }
    Sheet("What's new", close, buttons = {
        Pill("Every release", icon = R.drawable.ic_external_link) { Core.send("OpenUrl", "https://github.com/WeebRyfried/native-ytm/releases") }
        Pill("Done", primary = true, onClick = close)
    }) {
        if (news.afterUpdate) {
            Text("Native YTM has been updated to ${tools.version}.", style = regular(14.0), color = look.textDim)
            Spacer(Modifier.height(12.dp))
        }
        LazyColumn(Modifier.heightIn(max = 520.dp)) {
            itemsIndexed(news.releases) { n, release ->
                if (n > 0) Box(Modifier.padding(top = 14.dp, bottom = 16.dp).fillMaxWidth().height(1.dp).background(look.divider))
                ReleaseNotes(release)
            }
        }
    }
}

@Composable
private fun ReleaseNotes(release: Release) = Column {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(release.version, style = semibold(13.5), color = look.accentText)
        Text(release.date, style = regular(12.5), color = look.textFaint)
    }
    Spacer(Modifier.height(4.dp))
    Text(release.summary, style = semibold(16.0), color = look.text)
    Spacer(Modifier.height(8.dp))
    for (change in release.changes) Row(Modifier.padding(bottom = 6.dp)) {
        val faint = look.textFaint
        Canvas(Modifier.size(16.dp, 20.dp)) { drawCircle(faint, 2.2.dp.toPx(), Offset(4.dp.toPx(), size.height / 2)) }
        val lead = semibold(14.0).toSpanStyle().merge(SpanStyle(color = look.text))
        Text(
            // Its lead between ** and **.
            buildAnnotatedString { change.split("**").forEachIndexed { i, piece -> if (i % 2 == 1) withStyle(lead) { append(piece) } else append(piece) } },
            style = regular(14.0).copy(lineHeight = 20.sp), color = look.textDim,
        )
    }
}
