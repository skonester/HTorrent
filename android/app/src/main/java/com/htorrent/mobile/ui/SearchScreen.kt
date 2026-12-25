@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.htorrent.mobile.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.RssFeed
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.htorrent.mobile.UiState
import com.htorrent.mobile.core.Format
import com.htorrent.mobile.core.tr
import com.htorrent.search.Category
import com.htorrent.search.ProviderResult
import com.htorrent.search.SearchHttp
import com.htorrent.search.TorrentDescription
import com.htorrent.search.TorrentQuery
import com.htorrent.search.TorrentSearch
import com.htorrent.search.TorznabSource
import com.htorrent.search.defaultProviders
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Future

/** Which search sources are on, and the Torznab indexers the user added (kept on this phone only). */
class SearchPrefs(context: Context) {
    private val p = context.getSharedPreferences("torrent_search", Context.MODE_PRIVATE)

    fun enabled(defaults: Set<String>): Set<String> = p.getStringSet("enabled", null) ?: defaults
    fun setEnabled(names: Set<String>) = p.edit().putStringSet("enabled", names).apply()

    fun torznab(): List<TorznabSource> = runCatching {
        val a = JSONArray(p.getString("torznab", "[]"))
        List(a.length()) { i -> a.getJSONObject(i).let { TorznabSource(it.getString("id"), it.getString("name"), it.getString("url"), it.optString("key")) } }
    }.getOrDefault(emptyList())

    fun saveTorznab(list: List<TorznabSource>) = p.edit().putString("torznab", JSONArray(list.map {
        JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("key", it.apiKey)
    }).toString()).apply()
}

private enum class Sort(val label: String) { SEEDS("Most seeds"), SIZE("Largest"), NEWEST("Newest"), SOURCE("Source order") }

private val categories = listOf(
    Category.ALL to "All", Category.MOVIES to "Movies", Category.TV to "TV", Category.MUSIC to "Music",
    Category.GAMES to "Games", Category.APPS to "Apps", Category.BOOKS to "Books", Category.ANIME to "Anime",
)

/**
 * Torrent search, like the desktop app's Search window: every switched-on source is asked at once, results arrive as
 * each one answers, and the same torrent from several sources shows once. A result opens the Add Torrent window.
 */
@Composable
fun SearchScreen(ui: UiState) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val prefs = remember { SearchPrefs(context) }
    var torznab by remember { mutableStateOf(prefs.torznab()) }
    val search = remember(torznab) { TorrentSearch(defaultProviders(SearchHttp(), torznab)) }
    DisposableEffect(search) { onDispose { search.close() } }
    val defaults = remember(search) { search.providers.filter { it.enabledByDefault }.map { it.name }.toSet() }
    var enabled by remember(search) { mutableStateOf(prefs.enabled(defaults)) }

    var query by rememberSaveable { mutableStateOf("") }
    var category by remember { mutableStateOf(Category.ALL) }
    var sort by remember { mutableStateOf(Sort.SEEDS) }
    val results = remember { mutableStateListOf<TorrentDescription>() }
    /** Per source: null while it is still answering, else its count or its error. */
    val status = remember { mutableStateMapOf<String, String?>() }
    val failed = remember { mutableStateMapOf<String, String>() }
    var generation by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(emptyList<Future<*>>()) }
    var showSources by remember { mutableStateOf(false) }
    var resolving by remember { mutableStateOf(false) }
    val main = remember { Handler(Looper.getMainLooper()) }

    fun start() {
        val text = query.trim()
        if (text.isEmpty()) return
        focus.clearFocus()
        running.forEach { it.cancel(true) }
        val mine = ++generation
        results.clear(); status.clear(); failed.clear()
        // "tt0944947" is an IMDb id: YTS, EZTV and Torznab indexers look it up directly.
        val q = if (Regex("(?i)tt\\d{5,9}").matches(text)) TorrentQuery(imdbId = text.lowercase(), category = category) else TorrentQuery(content = text, category = category)
        val providers = search.providersFor(q, enabled)
        if (providers.isEmpty()) { ui.message = "No source can search this. Turn on more sources or try another category."; return }
        providers.forEach { status[it.name] = null }
        running = search.search(q, providers) { r ->
            main.post {
                if (mine != generation) return@post
                when (r) {
                    is ProviderResult.Success -> { results.addAll(r.torrents); status[r.providerName] = "${r.torrents.size}" }
                    is ProviderResult.Error -> { status[r.providerName] = "failed"; failed[r.providerName] = r.message }
                }
            }
        }
    }

    fun open(hit: TorrentDescription) {
        if (hit.isResolved) { ui.addTorrent = hit.link; return }
        // 1337x lists only info pages: its magnet link is on the result's own page.
        resolving = true
        Thread({
            val found = runCatching { search.resolve(hit) }.getOrNull()
            main.post {
                resolving = false
                if (found?.link != null) ui.addTorrent = found.link else ui.message = "Couldn't get this torrent's magnet link."
            }
        }, "htorrent-search-resolve").start()
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(tr("Search torrents"), fontWeight = FontWeight.SemiBold) },
            actions = {
                IconButton(onClick = { ui.feedsOpen = true }) { Icon(Icons.Outlined.RssFeed, tr("Feeds")) }
                IconButton(onClick = { showSources = true }) { Icon(Icons.Outlined.Tune, tr("Sources")) }
            },
        )
        OutlinedTextField(
            query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            placeholder = { Text(tr("Name, or an IMDb id like tt0944947")) },
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, tr("Clear")) } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { start() }),
        )
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            categories.forEach { (c, label) ->
                FilterChip(selected = category == c, onClick = { category = c; if (results.isNotEmpty() || status.isNotEmpty()) start() }, label = { Text(tr(label)) })
            }
        }
        if (status.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            status.entries.sortedBy { it.key }.forEach { (name, s) ->
                AssistChip(onClick = { failed[name]?.let { ui.message = "$name: $it" } }, label = {
                    Text(when (s) { null -> "$name …"; "failed" -> "$name ✕"; else -> "$name $s" }, style = MaterialTheme.typography.labelMedium)
                })
            }
        }
        if (status.values.any { it == null } || resolving) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        val shown = remember(generation, results.size, sort) {
            val merged = TorrentSearch.merge(results.toList())
            when (sort) {
                Sort.SEEDS -> merged.sortedByDescending { if (it.seeds >= 0) it.seeds.toLong() else (it.downloads ?: -1) / 1000 }
                Sort.SIZE -> merged.sortedByDescending { it.size }
                Sort.NEWEST -> merged.sortedByDescending { it.date ?: 0 }
                Sort.SOURCE -> merged
            }
        }
        if (shown.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${shown.size} " + tr("results"), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = 4.dp))
            Sort.entries.forEach { s -> FilterChip(selected = sort == s, onClick = { sort = s }, label = { Text(tr(s.label)) }) }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (shown.isEmpty() && status.isEmpty()) item {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(tr("Search the sources switched on under Sources (top right) all at once: the same as the desktop app, plus the Internet Archive and your own Jackett or Prowlarr indexers."),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(tr("Tap a result to see its files before anything downloads. Only download what you have the right to."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (shown.isEmpty() && status.isNotEmpty() && status.values.none { it == null }) item {
                Text(tr("Nothing found. Try fewer words, another category, or more sources."), Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(shown, key = { (it.hash ?: it.link ?: it.infoUrl ?: it.title) + it.provider }) { hit ->
                ResultRow(hit, onClick = { open(hit) }, onLongClick = {
                    (hit.link ?: hit.infoUrl)?.let { copy(context, it); ui.message = "Link copied" }
                })
                HorizontalDivider()
            }
        }
    }

    if (showSources) SourcesDialog(search, enabled, torznab, onEnabled = { enabled = it; prefs.setEnabled(it) },
        onTorznab = { list -> prefs.saveTorznab(list); torznab = list }, onDismiss = { showSources = false })
}

@Composable
private fun ResultRow(hit: TorrentDescription, onClick: () -> Unit, onLongClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(hit.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(3.dp))
        val parts = listOfNotNull(
            hit.size.takeIf { it > 0 }?.let { Format.size(it) },
            hit.seeds.takeIf { it >= 0 }?.let { "$it seeds" },
            hit.peers.takeIf { it >= 0 }?.let { "$it peers" },
            hit.downloads?.let { "$it downloads" },
            hit.date?.let { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it)) },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = if ((hit.seeds) == 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(hit.provider, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun SourcesDialog(
    search: TorrentSearch, enabled: Set<String>, torznab: List<TorznabSource>,
    onEnabled: (Set<String>) -> Unit, onTorznab: (List<TorznabSource>) -> Unit, onDismiss: () -> Unit,
) {
    var adding by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Search sources")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                search.providers.forEach { p ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name)
                            if (p.note.isNotEmpty()) Text(tr(p.note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (torznab.any { it.name == p.name }) IconButton(onClick = { onTorznab(torznab.filter { it.name != p.name }) }) { Icon(Icons.Outlined.Delete, tr("Remove")) }
                        Switch(p.name in enabled, { on -> onEnabled(if (on) enabled + p.name else enabled - p.name) })
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(tr("Add your own indexers from Jackett or Prowlarr: copy an indexer's Torznab feed address and its API key."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { adding = true }) { Text(tr("Add Torznab source")) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Close")) } },
    )
    if (adding) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        var key by remember { mutableStateOf("") }
        val taken = name.trim() in search.providers.map { it.name }
        val ok = name.isNotBlank() && !taken && (url.trim().startsWith("http://", true) || url.trim().startsWith("https://", true))
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(tr("Add Torznab source")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it.take(40) }, label = { Text(tr("Name")) }, singleLine = true,
                        isError = taken, supportingText = if (taken) ({ Text(tr("A source with this name exists.")) }) else null)
                    OutlinedTextField(url, { url = it }, label = { Text(tr("Torznab feed address")) }, singleLine = true,
                        placeholder = { Text("http://192.168.1.10:9117/api/v2.0/indexers/all/results/torznab/") })
                    OutlinedTextField(key, { key = it }, label = { Text(tr("API key")) }, singleLine = true)
                    Text(tr("The address and key stay on this phone and are sent only to that address."), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(enabled = ok, onClick = {
                    val source = TorznabSource(name = name.trim(), url = url.trim(), apiKey = key.trim())
                    onTorznab(torznab + source); onEnabled(enabled + source.name); adding = false
                }) { Text(tr("Add")) }
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text(tr("Cancel")) } },
        )
    }
}
