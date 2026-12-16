package com.nativeytm.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.Kind
import com.nativeytm.core.LibraryTab
import com.nativeytm.core.Route
import com.nativeytm.core.Toast
import com.nativeytm.ui.pages.BrowsePage
import com.nativeytm.ui.pages.LastFmArtistPage
import com.nativeytm.ui.pages.LibraryPage
import com.nativeytm.ui.pages.LocalAlbumPage
import com.nativeytm.ui.pages.SearchPage
import com.nativeytm.ui.pages.TopBar
import com.nativeytm.ui.player.NowPlaying
import com.nativeytm.ui.player.PlayerBar
import com.nativeytm.ui.player.SidePanel
import com.nativeytm.ui.settings.SettingsPage
import com.nativeytm.ui.stats.StatsPage

/** Wide enough for the desktop's shape: the sidebar, the page, the panel beside it. */
private val WIDE = 840.dp

/** Wide enough for the destinations down the side rather than along the foot: a tablet held upright. */
private val RAIL = 600.dp

private class Destination(val icon: Int, val name: String, val route: Route, val here: (Route) -> Boolean)

private val destinations = listOf(
    Destination(R.drawable.ic_house, "Home", Route.Home) { it == Route.Home },
    Destination(R.drawable.ic_compass, "Explore", Route.Explore) { it == Route.Explore },
    Destination(R.drawable.ic_library, "Library", Route.Library(LibraryTab.Playlists)) { it is Route.Library },
    Destination(R.drawable.ic_chart, "Stats", Route.Stats) { it == Route.Stats },
)

/**
 * The app (src/ui/mod.rs): on a phone, the page under the top bar, with the
 * player bar and the destinations at the foot; on a tablet, the desktop's
 * window. The full player rises over it all.
 */
@Composable
fun Shell() {
    val player by Core.player.collectAsStateWithLifecycle()
    val page by Core.page.collectAsStateWithLifecycle()
    val devices by Core.devices.collectAsStateWithLifecycle()
    BackHandler(player.fullView || page.canGoBack) { if (player.fullView) Core.send("FullView", false) else Core.send("Back") }
    BoxWithConstraints(Modifier.fillMaxSize().background(look.bg)) {
        val wide = maxWidth >= WIDE
        val rail = !wide && maxWidth >= RAIL
        if (look.washed) Backdrop(Modifier.fillMaxSize())
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.weight(1f).statusBarsPadding()) {
                if (wide) Sidebar(page.route)
                if (rail) Rail(page.route)
                Column(Modifier.weight(1f).imePadding()) {
                    TopBar(page, wide, rail)
                    Pages(page.route, page.key, Modifier.weight(1f))
                }
                if (wide) SidePanel()
            }
            Column(Modifier.background(if (look.washed) look.player.copy(alpha = 0.55f) else look.player)) {
                if (player.track != null || player.device != null || devices.suggested != null) PlayerBar(wide)
                if (wide || rail) Spacer(Modifier.navigationBarsPadding()) else BottomBar(page.route)
            }
        }
        // Over it all, rising into place as on the desktop.
        AnimatedVisibility(
            player.fullView && player.track != null,
            enter = fadeIn(tween(220)) + slideInVertically(tween(260)) { it / 6 },
            exit = fadeOut(tween(180)) + slideOutVertically(tween(220)) { it / 6 },
        ) { NowPlaying(wide) }
        Dialogs()
        Toasts(Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun Pages(route: Route, key: String, modifier: Modifier) {
    // Each page keeps where it was scrolled to, for coming back.
    val kept = rememberSaveableStateHolder()
    Crossfade(route to key, modifier, tween(180), label = "page") { (shown, at) ->
        kept.SaveableStateProvider(at.ifEmpty { "home" }) {
            when (shown) {
                is Route.Search -> SearchPage()
                is Route.Library -> LibraryPage(shown.tab, at)
                is Route.Artist -> LastFmArtistPage(shown.name)
                is Route.LocalAlbum -> LocalAlbumPage(shown.key)
                Route.Settings -> SettingsPage()
                Route.Stats -> StatsPage()
                else -> BrowsePage(shown, at)
            }
        }
    }
}

@Composable
private fun BottomBar(route: Route) = Row(
    Modifier.fillMaxWidth().navigationBarsPadding().height(58.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    for (to in destinations) {
        val here = to.here(route)
        val tint = if (here) look.text else look.textDim
        Column(
            Modifier.weight(1f).fillMaxHeight().clickable(role = Role.Tab) { Core.navigate(to.route) }.semantics { selected = here },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            Icon(painterResource(to.icon), null, Modifier.size(22.dp), tint = tint)
            Text(to.name, style = if (here) semibold(11.0) else medium(11.0), color = tint)
        }
    }
}

/** The destinations down the side, under the logo (Material's navigation rail). */
@Composable
private fun Rail(route: Route) = Column(
    Modifier.width(88.dp).fillMaxHeight().background(look.panel(look.sidebar)),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(6.dp),
) {
    Box(Modifier.height(60.dp), contentAlignment = Alignment.Center) { Logo(Modifier.size(30.dp)) }
    Spacer(Modifier.height(6.dp))
    for (to in destinations) {
        val here = to.here(route)
        val tint = if (here) look.text else look.textDim
        Column(
            Modifier.width(80.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Tab) { Core.navigate(to.route) }
                .semantics { selected = here }.padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(Modifier.size(56.dp, 32.dp).background(if (here) white(24) else Color.Transparent, RoundedCornerShape(16.dp)), Alignment.Center) {
                Icon(painterResource(to.icon), null, Modifier.size(22.dp), tint = tint)
            }
            Text(to.name, style = if (here) semibold(12.0) else medium(12.0), color = tint)
        }
    }
}

@Composable
private fun Sidebar(route: Route) {
    val account by Core.account.collectAsStateWithLifecycle()
    Column(Modifier.width(232.dp).fillMaxHeight().background(look.panel(look.sidebar)).padding(horizontal = 12.dp)) {
        Row(Modifier.height(60.dp).padding(start = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Logo(Modifier.size(28.dp))
            Text("Native YTM", style = bold(17.0), color = look.text)
        }
        for (to in destinations) {
            val here = to.here(route)
            Row(
                Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(8.dp)).background(if (here) white(24) else Color.Transparent)
                    .clickable(role = Role.Tab) { Core.navigate(to.route) }.padding(start = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(to.icon), null, Modifier.size(22.dp), tint = look.text)
                Text(to.name, style = if (here) semibold(15.0) else medium(15.0), color = look.text)
            }
        }
        Box(Modifier.padding(horizontal = 8.dp, vertical = 11.dp).fillMaxWidth().height(1.dp).background(look.divider))
        if (!account.signedIn) {
            Pill("Sign in", Modifier.padding(8.dp), R.drawable.ic_log_in) { Core.send("OpenSignIn") }
            return@Column
        }
        Pill("New playlist", Modifier.padding(start = 4.dp, bottom = 10.dp), R.drawable.ic_plus) { Core.send("NewPlaylist", emptyList()) }
        val liked = Route.Browse("VLLM")
        LazyColumn(Modifier.weight(1f)) {
            item { PlaylistRow("Liked music", "Auto playlist", null, route == liked, liked = true) { Core.navigate(liked) } }
            items(account.playlists.filter { it.target?.Browse?.browseId.let { id -> id != null && id != "VLLM" && (it.kind == Kind.Playlist || id.startsWith("VL")) } }) { item ->
                val to = item.target!!.Browse!!.let { Route.Browse(it.browseId, it.params) }
                PlaylistRow(item.title, item.subtitle, item.thumbnail, route == to) { Core.navigate(to) }
            }
        }
    }
}

/** One of the account's playlists, as the sidebar lists them. */
@Composable
fun PlaylistRow(title: String, line: String, art: String?, here: Boolean, liked: Boolean = false, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(8.dp)).background(if (here) white(24) else Color.Transparent)
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 6.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    if (liked) Box(Modifier.size(36.dp).background(Color(0xff6a3de8), RoundedCornerShape(4.dp)), contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_thumbs_up_fill), null, Modifier.size(18.dp), tint = Color.White)
    } else Art(art, Modifier.size(36.dp), size = 36.dp)
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(title, style = medium(14.0), color = look.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(line, style = regular(12.5), color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** What just happened, over the player bar for a few seconds. */
@Composable
private fun Toasts(modifier: Modifier) {
    val toasts by Core.toasts.collectAsStateWithLifecycle()
    Column(modifier.navigationBarsPadding().padding(bottom = 148.dp, start = 24.dp, end = 24.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        for (toast in toasts) ToastCard(toast)
    }
}

@Composable
private fun ToastCard(toast: Toast) = Text(
    toast.text,
    Modifier.background(if (toast.kind == "Error") Color(0xff5c1a1f) else look.surfaceHover, RoundedCornerShape(8.dp)).padding(horizontal = 16.dp, vertical = 10.dp),
    style = regular(14.0), color = look.text,
)
