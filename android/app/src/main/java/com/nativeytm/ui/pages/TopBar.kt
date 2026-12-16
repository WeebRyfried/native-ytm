package com.nativeytm.ui.pages

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.LibraryTab
import com.nativeytm.core.PageState
import com.nativeytm.core.Route
import com.nativeytm.core.SearchState
import com.nativeytm.core.UpdateState
import com.nativeytm.ui.Art
import com.nativeytm.ui.IconButton
import com.nativeytm.ui.ItemRow
import com.nativeytm.ui.Logo
import com.nativeytm.ui.Menu
import com.nativeytm.ui.MenuHeader
import com.nativeytm.ui.PAGE_MARGIN
import com.nativeytm.ui.black
import com.nativeytm.ui.bold
import com.nativeytm.ui.look
import com.nativeytm.ui.medium
import com.nativeytm.ui.regular
import com.nativeytm.ui.semibold
import com.nativeytm.ui.white
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val HEIGHT = 60.dp

/**
 * The bar above the page (src/ui/topbar.rs). On a phone the logo and the
 * name, or the way back; a search field that takes the whole width while in
 * use; Settings and the account. On a tablet, the desktop's bar.
 */
@Composable
fun TopBar(page: PageState, wide: Boolean, rail: Boolean = false) {
    val search by Core.search.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    var open by remember { mutableStateOf(false) }
    var text by rememberSaveable { mutableStateOf(search.input) }
    // The engine's word on what the box holds (a search opened from
    // elsewhere), but never over what is being typed.
    LaunchedEffect(search.input) { if (!open) text = search.input }
    // Typing settles for a moment before anything is asked.
    LaunchedEffect(text, open) {
        if (!open) return@LaunchedEffect
        delay(150)
        Core.send("SearchInput", text)
        Core.send("Suggest", text)
    }
    fun close(searched: Boolean = false) {
        if (!open) return
        open = false
        focus.clearFocus()
        // Put away unused away from the search page, or emptied: the last search stays the one in the box.
        if (!searched && (page.route !is Route.Search || text.isBlank())) text = search.query
        Core.send("SearchInput", text)
    }
    fun find(query: String) {
        if (query.isBlank()) return
        text = query.trim()
        close(searched = true)
        Core.send("Search", text)
    }
    LaunchedEffect(page.key) { close() }
    BackHandler(open) { close() }

    // Where the bar and the field are, for what hangs under them.
    var bar by remember { mutableStateOf(Offset.Zero) }
    var field by remember { mutableStateOf(0f to 0f) }
    // Over the page, which comes after it: the suggestions hang down there.
    Box(Modifier.fillMaxWidth().zIndex(1f).onPlaced { bar = it.positionInWindow() }) {
        Column(if (wide) Modifier else Modifier.glow()) {
            Row(Modifier.fillMaxWidth().height(HEIGHT).padding(horizontal = if (wide) 16.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (wide) {
                    IconButton(R.drawable.ic_arrow_left, "Back", tint = if (page.canGoBack) look.text else look.textFaint, enabled = page.canGoBack) { Core.send("Back") }
                    IconButton(R.drawable.ic_arrow_right, "Forward", tint = if (page.canGoForward) look.text else look.textFaint, enabled = page.canGoForward) { Core.send("Forward") }
                    Spacer(Modifier.width(12.dp))
                } else {
                    Aside(!open) { Leading(page, rail) }
                    Aside(open) { IconButton(R.drawable.ic_arrow_left, "Close the search") { close() } }
                }
                Box(Modifier.weight(1f).padding(end = if (open && !wide) 8.dp else 0.dp)) {
                    // The last search shows on its page; from any other, the box starts empty.
                    val searching = page.route is Route.Search
                    SearchField(
                        if (open || searching) text else "", open, if (open || wide) "Songs, albums, artists" else "Search",
                        Modifier.widthIn(max = if (wide) 560.dp else Dp.Unspecified).fillMaxWidth().onPlaced { field = it.positionInWindow().x to it.size.width.toFloat() },
                        onOpen = { if (!open && !searching) text = ""; open = true }, onChange = { text = it }, onSearch = { find(text) },
                    )
                }
                if (wide) States(page.online, Modifier.padding(horizontal = 12.dp))
                // On a phone Settings is in the account's menu, as in YouTube Music.
                Aside(wide || !open) {
                    if (wide) IconButton(R.drawable.ic_settings, "Settings", tint = if (page.route == Route.Settings) look.text else look.textDim) { Core.navigate(Route.Settings) }
                    Account()
                }
            }
            // A phone's bar has no room for these: under it, while there are any.
            if (!wide) States(page.online, Modifier.padding(start = PAGE_MARGIN, end = PAGE_MARGIN, bottom = 8.dp))
        }
        if (open) Hanging(bar.y, onAway = { close() }) {
            val under = if (wide) with(LocalDensity.current) { Modifier.padding(start = (field.first - bar.x).coerceAtLeast(0f).toDp()).width(field.second.toDp()) }
            else Modifier.padding(horizontal = 8.dp).fillMaxWidth()
            Suggestions(search, text, under, onSearch = { find(it) }, onClose = { close() })
        }
    }
}

/** The bar's ends on a phone, which make way for the search. */
@Composable
private fun RowScope.Aside(shown: Boolean, content: @Composable () -> Unit) =
    AnimatedVisibility(shown, enter = fadeIn(tween(120)) + expandHorizontally(tween(160)), exit = fadeOut(tween(90)) + shrinkHorizontally(tween(160))) {
        Row(verticalAlignment = Alignment.CenterVertically) { content() }
    }

/** The accent along the screen's top edge, behind the clock too, gone by the bar's middle (the desktop's title bar). */
@Composable
private fun Modifier.glow(): Modifier {
    val accent = look.accent
    val above = WindowInsets.statusBars
    val density = LocalDensity.current
    return drawBehind {
        val from = -above.getTop(density).toFloat()
        val to = 34.dp.toPx()
        drawRect(Brush.verticalGradient(listOf(accent.copy(alpha = 0.16f), Color.Transparent), from, to), Offset(0f, from), Size(size.width, to - from))
    }
}

/** The logo on the pages the foot of the screen leads to, the way back on any other: the search has the room. */
@Composable
private fun Leading(page: PageState, rail: Boolean) {
    val route = page.route
    val main = route == Route.Home || route == Route.Explore || route is Route.Library || route == Route.Stats
    if (!main && page.canGoBack) return IconButton(R.drawable.ic_arrow_left, "Back") { Core.send("Back") }
    // The rail beside has the logo.
    if (rail) return Spacer(Modifier.width(12.dp))
    Logo(Modifier.padding(start = 12.dp, end = 10.dp).size(28.dp).semantics { contentDescription = "Native YTM" })
}

// ---- The search ---------------------------------------------------------------------------

@Composable
private fun SearchField(text: String, open: Boolean, hint: String, modifier: Modifier, onOpen: () -> Unit, onChange: (String) -> Unit, onSearch: () -> Unit) {
    val focus = remember { FocusRequester() }
    // Only a tap opens it, never the focus a screen starts with: shut, the
    // field is off, and the tap is the box's.
    var tapped by remember { mutableStateOf(false) }
    LaunchedEffect(tapped) { if (tapped) focus.requestFocus() }
    LaunchedEffect(open) { if (!open) tapped = false }
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier.height(40.dp).clip(shape).background(if (open) look.popup else white(16))
            .then(if (open) Modifier.border(1.dp, white(60), shape) else Modifier)
            .clickable(remember { MutableInteractionSource() }, null) { if (open) focus.requestFocus() else tapped = true }
            .padding(start = if (open) 14.dp else 10.dp),
        Arrangement.spacedBy(if (open) 12.dp else 8.dp), Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_search), null, Modifier.size(20.dp), tint = look.textDim)
        BasicTextField(
            text, onChange,
            Modifier.weight(1f).focusRequester(focus).onFocusChanged { if (it.isFocused) onOpen() }.semantics { contentDescription = "Search" },
            enabled = open || tapped, textStyle = regular(15.0).copy(color = look.text), singleLine = true, cursorBrush = SolidColor(look.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions { onSearch() },
        ) { field ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (text.isEmpty()) Text(hint, style = regular(15.0), color = look.textFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                field()
            }
        }
        if (text.isNotEmpty() && open) IconButton(R.drawable.ic_x, "Clear", Modifier.size(40.dp), size = 18.dp, tint = look.textDim) { onChange(""); focus.requestFocus() }
        else Spacer(Modifier.width(0.dp))
    }
}

/**
 * What hangs under the bar, over the rest of the page, down to the keyboard;
 * a tap beside it puts it away. It takes no room itself. [y] is the bar's.
 */
@Composable
private fun Hanging(y: Float, onAway: () -> Unit, content: @Composable () -> Unit) {
    val window = LocalWindowInfo.current.containerSize
    val keyboard = WindowInsets.ime
    val density = LocalDensity.current
    Box(
        Modifier.layout { measurable, constraints ->
            val bar = HEIGHT.roundToPx()
            val typed = keyboard.getBottom(density)
            val page = if (constraints.hasBoundedHeight) constraints.maxHeight - bar else 0
            val height = maxOf(page, if (typed > 0) window.height - typed - y.roundToInt() - bar else 0, 0)
            val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth, height))
            layout(constraints.maxWidth, 0) { placeable.place(0, bar) }
        },
    ) {
        Box(Modifier.fillMaxSize().background(black(120)).clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close the search", onClick = onAway))
        content()
    }
}

/** Nothing typed yet: the searches made lately. Then what it may become, and what it finds. */
@Composable
private fun Suggestions(search: SearchState, text: String, modifier: Modifier, onSearch: (String) -> Unit, onClose: () -> Unit) {
    val found = search.suggestions
    val recent = text.isBlank()
    if (if (recent) search.recent.isEmpty() else found.queries.isEmpty() && found.items.isEmpty()) return
    val shape = RoundedCornerShape(8.dp)
    Column(
        modifier.padding(bottom = 8.dp).clip(shape).background(look.popup).border(1.dp, look.divider, shape)
            .verticalScroll(rememberScrollState()).padding(6.dp),
    ) {
        if (recent) {
            Row(Modifier.fillMaxWidth().padding(start = 10.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("Recent searches", style = semibold(13.0), color = look.textDim)
                Text(
                    "Clear",
                    Modifier.clip(RoundedCornerShape(6.dp)).clickable(role = Role.Button, onClickLabel = "Forget every recent search") { Core.send("ForgetSearches") }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    style = medium(13.0), color = look.textDim,
                )
            }
            for (query in search.recent.take(8)) QueryRow(R.drawable.ic_clock, query, onForget = { Core.send("ForgetSearch", query) }) { onSearch(query) }
            return@Column
        }
        for (query in found.queries.take(7)) QueryRow(R.drawable.ic_search, query) { onSearch(query) }
        if (found.items.isEmpty()) return@Column
        if (found.queries.isNotEmpty()) Box(Modifier.padding(vertical = 6.dp).fillMaxWidth().height(1.dp).background(look.divider))
        for (item in found.items.take(4)) ItemRow(item, Modifier.closing(dots = item.track != null, onClose))
    }
}

/** Puts the search away with the tap that opens what it found: not with one on the row's [dots], nor a long press, whose menu is the row's. */
@Composable
private fun Modifier.closing(dots: Boolean, onClose: () -> Unit): Modifier {
    val close by rememberUpdatedState(onClose)
    return pointerInput(dots) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val up = waitForUpOrCancellation(PointerEventPass.Initial) ?: return@awaitEachGesture
            val tapped = up.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis
            if (tapped && !(dots && down.position.x > size.width - 48.dp.toPx())) close()
        }
    }
}

@Composable
private fun QueryRow(@DrawableRes icon: Int, query: String, onForget: (() -> Unit)? = null, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(6.dp)).clickable(role = Role.Button, onClick = onClick).padding(start = 10.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Icon(painterResource(icon), null, Modifier.size(18.dp), tint = look.textDim)
    Text(query, Modifier.weight(1f), style = regular(14.5), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (onForget != null) IconButton(R.drawable.ic_x, "Forget $query", size = 16.dp, tint = look.textDim, onClick = onForget)
}

// ---- How things are, and whose ---------------------------------------------------------------

/**
 * A newer version, when one is out: a tap downloads it and starts Android's
 * installer. And "Offline", while there is no connection: it leads to the
 * downloads.
 */
@Composable
private fun States(online: Boolean, modifier: Modifier = Modifier) {
    val tools by Core.tools.collectAsStateWithLifecycle()
    val update = tools.update
    val newer = update.state == "available" || update.state == "downloading"
    AnimatedVisibility(newer || !online, enter = fadeIn(tween(300)) + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        Row(modifier, Arrangement.spacedBy(8.dp)) {
            if (newer) UpdateChip(update)
            if (!online) StateChip(R.drawable.ic_wifi_off, "Offline", white(16), look.text) { Core.navigate(Route.Library(LibraryTab.Cached)) }
        }
    }
}

@Composable
private fun UpdateChip(update: UpdateState) {
    val accent = look.accent
    val (icon, fill, tint) = Triple(R.drawable.ic_circle_arrow_down, accent.copy(alpha = 0.2f), look.accentText)
    if (update.state == "available") StateChip(icon, "Update to ${update.version.orEmpty()}", fill, tint) { Core.send("InstallUpdate") }
    else StateChip(icon, "Updating ${(update.progress * 100).roundToInt()}%", fill, tint, Modifier.drawBehind {
        drawRect(accent.copy(alpha = 0.35f), size = Size(size.width * update.progress.coerceIn(0f, 1f), size.height))
    })
}

@Composable
private fun StateChip(@DrawableRes icon: Int, text: String, fill: Color, tint: Color, done: Modifier = Modifier, onClick: (() -> Unit)? = null) = Row(
    Modifier.height(30.dp).clip(RoundedCornerShape(15.dp)).background(fill).then(done)
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).padding(start = 12.dp, end = 10.dp),
    Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
) {
    Icon(painterResource(icon), null, Modifier.size(16.dp), tint = tint)
    Text(text, style = medium(13.0), color = look.text, maxLines = 1)
}

@Composable
private fun Account() {
    val state by Core.account.collectAsStateWithLifecycle()
    val account = state.account
    var menu by remember { mutableStateOf(false) }
    val photo = account?.photo
    if (state.signedIn && photo != null) Box(
        Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button) { menu = true }.semantics { contentDescription = "Account" }, Alignment.Center,
    ) { Art(photo, Modifier.size(32.dp), round = true, size = 32.dp) }
    else IconButton(R.drawable.ic_circle_user, "Account", size = 24.dp) { menu = true }
    if (menu) Menu({ menu = false }, header = account?.let { { MenuHeader(it.name, it.handle.orEmpty(), it.photo, round = true) } }) {
        if (state.signedIn) {
            Entry(R.drawable.ic_history, "History") { Core.navigate(Route.Library(LibraryTab.History)) }
            Entry(R.drawable.ic_log_out, "Sign out") { Core.send("SignOut") }
        } else Entry(R.drawable.ic_log_in, "Sign in") { Core.send("OpenSignIn") }
        Entry(R.drawable.ic_settings, "Settings") { Core.navigate(Route.Settings) }
    }
}
