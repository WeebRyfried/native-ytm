package com.nativeytm.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.Route
import com.nativeytm.core.SearchFilter
import com.nativeytm.ui.Failed
import com.nativeytm.ui.Loading
import com.nativeytm.ui.LocalRows
import com.nativeytm.ui.Pill
import com.nativeytm.ui.look
import com.nativeytm.ui.regular
import com.nativeytm.ui.songs

private val chips = ChipsPlace()

/** How many of this phone's songs show before the rest are asked for. */
private const val FEW = 4

@Composable
fun SearchPage() {
    val search by Core.search.collectAsStateWithLifecycle()
    val online = LocalRows.current.online
    val query = search.query.trim()
    // Songs on this phone come first, for a search of everything or of songs.
    val local = if (query.isNotEmpty() && (search.filter == SearchFilter.All || search.filter == SearchFilter.Songs)) search.local else emptyList()
    val keys = rememberKeys(local, "local")
    var open by rememberSaveable(query) { mutableStateOf(false) }
    val list = rememberLazyListState()
    NearEnd(list, search.more, search.loadingMore, search.sections?.sumOf { it.items.size }) {
        if (search.more && !search.loadingMore && Core.page.value.route is Route.Search) Core.send("SearchMore")
    }
    PageList(list) { width ->
        gap(4.dp)
        item("filters") { PageChips(SearchFilter.entries, search.filter, { it.label }, chips) { Core.send("SetSearchFilter", it) } }
        gap(20.dp)
        if (local.isNotEmpty()) {
            // On a phone the words take the line, and the button goes under the songs.
            val roomy = width >= 480.dp
            val toggle: (@Composable () -> Unit)? = if (local.size <= FEW) null else {
                { Pill(if (open) "Show fewer" else "Show all ${local.size}") { open = !open } }
            }
            item("local") { FromDevice(local.size, toggle.takeIf { roomy }) }
            val source = Source("“$query” on this phone")
            val shown = if (open) local else local.take(FEW)
            // Any of them plays them all, from there.
            trackList(shown, keys, source, all = local)
            if (!roomy && toggle != null) item("local more") { Box(Inset.padding(top = 10.dp)) { toggle() } }
            gap(28.dp)
        }
        val sections = search.sections
        when {
            sections != null -> {
                if (sections.isEmpty() && local.isEmpty()) item("nothing") { Nothing("No results for “${search.query}”", Modifier.padding(top = 32.dp)) }
                sections.forEachIndexed { i, section ->
                    section(section, "section$i", width)
                    gap(20.dp)
                }
                if (search.loadingMore) item("more") { Loading() }
            }
            search.state != "failed" -> item("loading") { Loading() }
            online -> item("failed") { Failed(trouble(search.error.orEmpty())) { Core.send("Search", search.query) } }
            local.isEmpty() -> item("offline") { OfflineNote() }
        }
    }
}

/** The songs on this phone matching a search, before YouTube Music's: a few, and the rest a tap away. */
@Composable
private fun FromDevice(count: Int, toggle: (@Composable () -> Unit)?) = Row(
    Inset.fillMaxWidth().padding(bottom = 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    Icon(painterResource(R.drawable.ic_smartphone), null, Modifier.size(20.dp), tint = look.text)
    Heading("From your device")
    Text(songs(count), Modifier.weight(1f), style = regular(14.0), color = look.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
    toggle?.invoke()
}
