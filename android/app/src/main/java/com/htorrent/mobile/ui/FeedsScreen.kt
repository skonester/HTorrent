// Portions adapted from Dlora (https://github.com/Amitk2108/dlora). Copyright (C) 2026 Amit Kumar and the Dlora contributors.
// Modified for HTorrent by Skonester on 2026-12-24. Licensed under GPL-3.0; see android/DLORA-NOTICE.md.
@file:OptIn(ExperimentalMaterial3Api::class)

package com.htorrent.mobile.ui

import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.htorrent.mobile.UiState
import com.htorrent.mobile.core.Format
import com.htorrent.mobile.core.tr
import com.htorrent.mobile.data.Downloads
import com.htorrent.mobile.feeds.Feed
import com.htorrent.mobile.feeds.FeedItem
import com.htorrent.mobile.feeds.FeedStore
import com.htorrent.mobile.feeds.RssParser
import com.htorrent.mobile.service.Automation
import com.htorrent.mobile.torrent.TorrentPreview
import com.htorrent.search.SearchHttp

/**
 * RSS and Atom feeds (from Dlora): each feed lists its latest items, a tap opens one in the Add window, and an
 * automatic feed downloads new items matching its words by itself.
 */
@Composable
fun FeedsScreen(ui: UiState, snackbar: SnackbarHostState, onClose: () -> Unit) {
    val context = LocalContext.current
    val store = remember { FeedStore(context) }
    val settings = Downloads.settings
    val main = remember { Handler(Looper.getMainLooper()) }
    var version by remember { mutableIntStateOf(0) }
    val feeds = remember(version) { store.all() }
    var editing by remember { mutableStateOf<Feed?>(null) }
    var deleting by remember { mutableStateOf<Feed?>(null) }
    var open by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableIntStateOf(0) }
    var minutes by remember { mutableIntStateOf(settings.feedMinutes) }
    var wifiOnly by remember { mutableStateOf(settings.feedWifiOnly) }
    BackHandler(onBack = onClose)

    /** Reads feeds now (in the background). Automatic ones also download new matching items. */
    fun check(list: List<Feed>) {
        if (list.isEmpty()) return
        checking++
        Thread({
            val http = SearchHttp()
            var added = 0
            list.forEach { feed ->
                added += store.check(http, feed) { item ->
                    runCatching { com.htorrent.mobile.service.AutoAdd.add(context.applicationContext, item.link, item) != null }.getOrDefault(false)
                }.size
            }
            main.post {
                checking--; version++
                if (added > 0) ui.message = if (added == 1) "Added 1 new download" else "Added $added new downloads"
            }
        }, "htorrent-feeds").start()
    }

    LaunchedEffect(Unit) {
        // Opening the screen refreshes feeds not read in the last few minutes.
        check(store.all().filter { System.currentTimeMillis() - it.lastCheck > 5 * 60_000 })
    }

    fun open(item: FeedItem) {
        if (TorrentPreview.isTorrent(item.link) || item.type?.contains("bittorrent", true) == true || item.type.isNullOrBlank()) ui.addTorrent = item.link
        else ui.addText = item.link
        onClose()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(tr("Feeds"), fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, tr("Back")) } },
                actions = {
                    IconButton(onClick = { check(feeds) }, enabled = feeds.isNotEmpty() && checking == 0) { Icon(Icons.Outlined.Refresh, tr("Check now")) }
                    IconButton(onClick = { editing = Feed(url = "") }) { Icon(Icons.Outlined.Add, tr("Add feed")) }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (checking > 0) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(tr("Add a tracker's or site's RSS feed to see its newest torrents here. Turn on Automatic and new items that match its words download by themselves."),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(tr("Check automatic feeds every"), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(15 to "15 min", 30 to "30 min", 60 to "1 hour", 180 to "3 hours", 720 to "12 hours").forEach { (m, label) ->
                            FilterChip(selected = minutes == m, onClick = { minutes = m; settings.feedMinutes = m; Automation.schedule(context) }, label = { Text(tr(label)) })
                        }
                    }
                    Row(Modifier.fillMaxWidth().clickable { wifiOnly = !wifiOnly; settings.feedWifiOnly = wifiOnly; Automation.schedule(context) },
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("Only on Wi-Fi"), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        Switch(wifiOnly, onCheckedChange = { wifiOnly = it; settings.feedWifiOnly = it; Automation.schedule(context) })
                    }
                }
            }
            if (feeds.isEmpty()) item {
                Text(tr("No feeds yet. Tap + to add one."), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 24.dp))
            }
            items(feeds, key = { it.id }) { feed ->
                FeedCard(feed, store.items(feed.id).takeIf { open == feed.id }, open == feed.id,
                    onToggle = { open = if (open == feed.id) null else feed.id },
                    onAuto = { on -> store.put(feed.copy(auto = on)); version++; Automation.schedule(context) },
                    onEdit = { editing = feed }, onDelete = { deleting = feed }, onItem = ::open)
            }
        }
    }

    editing?.let { feed ->
        FeedDialog(feed, onDismiss = { editing = null }) { saved ->
            val isNew = feeds.none { it.id == saved.id }
            val changedUrl = feeds.firstOrNull { it.id == saved.id }?.url != saved.url
            // A new address starts over: its first check only remembers what is there, so old items aren't downloaded.
            store.put(if (changedUrl) saved.copy(lastCheck = 0, error = null) else saved)
            editing = null; version++
            Automation.schedule(context)
            if (isNew || changedUrl) store.all().firstOrNull { it.id == saved.id }?.let { check(listOf(it)) }
            ui.message = if (isNew) "Feed added" else "Feed saved"
        }
    }
    deleting?.let { feed ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(tr("Remove this feed?")) },
            text = { Text(feed.title) },
            confirmButton = { TextButton(onClick = { store.remove(feed.id); deleting = null; version++; Automation.schedule(context) }) { Text(tr("Remove")) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(tr("Cancel")) } },
        )
    }
}

@Composable
private fun FeedCard(
    feed: Feed, items: List<FeedItem>?, expanded: Boolean, onToggle: () -> Unit, onAuto: (Boolean) -> Unit,
    onEdit: () -> Unit, onDelete: () -> Unit, onItem: (FeedItem) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable(onClick = onToggle)) {
                    Text(feed.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val checked = if (feed.lastCheck > 0) "Checked " + DateUtils.getRelativeTimeSpanString(feed.lastCheck, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS) else "Not checked yet"
                    Text(feed.error?.let { "Couldn't read it: $it" } ?: checked, style = MaterialTheme.typography.bodySmall,
                        color = if (feed.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                    val words = listOfNotNull(feed.include.takeIf { it.isNotBlank() }?.let { "with: $it" }, feed.exclude.takeIf { it.isNotBlank() }?.let { "without: $it" })
                    if (words.isNotEmpty()) Text(words.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onToggle) { Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, tr(if (expanded) "Hide items" else "Show items")) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Automatic"), style = MaterialTheme.typography.labelLarge)
                Switch(feed.auto, onCheckedChange = onAuto, modifier = Modifier.padding(start = 8.dp))
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                    IconButton(onClick = onEdit) { Icon(Icons.Outlined.Edit, tr("Edit")) }
                    IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, tr("Remove")) }
                }
            }
            if (items != null) {
                HorizontalDivider(Modifier.padding(end = 12.dp, top = 4.dp))
                if (items.isEmpty()) Text(tr(if (feed.lastCheck > 0) "This feed has no items." else "Checking…"), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
                items.take(50).forEach { item ->
                    val match = RssParser.matches(item.title, feed.include, feed.exclude)
                    Column(Modifier.fillMaxWidth().clickable { onItem(item) }.padding(vertical = 6.dp, horizontal = 0.dp)) {
                        Text(item.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            color = if (match) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                        val meta = listOfNotNull(item.size?.let { Format.size(it) }, item.date.takeIf { it > 0 }?.let {
                            DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
                        }, if (!match) "doesn't match its words" else null)
                        if (meta.isNotEmpty()) Text(meta.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedDialog(feed: Feed, onDismiss: () -> Unit, onSave: (Feed) -> Unit) {
    var url by remember { mutableStateOf(feed.url) }
    var name by remember { mutableStateOf(feed.name) }
    var include by remember { mutableStateOf(feed.include) }
    var exclude by remember { mutableStateOf(feed.exclude) }
    var auto by remember { mutableStateOf(feed.auto) }
    val valid = url.trim().let { it.startsWith("https://", true) || it.startsWith("http://", true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(if (feed.url.isEmpty()) "Add feed" else "Edit feed")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(url, { url = it }, label = { Text(tr("Feed address")) }, singleLine = true, placeholder = { Text("https://…/rss") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), isError = url.isNotBlank() && !valid, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(name, { name = it }, label = { Text(tr("Name (optional)")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(include, { include = it }, label = { Text(tr("Title must have these words")) }, singleLine = true,
                    placeholder = { Text("1080p S02") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(exclude, { exclude = it }, label = { Text(tr("Skip titles with any of these")) }, singleLine = true,
                    placeholder = { Text("cam, hdts") }, modifier = Modifier.fillMaxWidth())
                Text(tr("Words match in any order and any case. For a pattern, write it between slashes, like /S0[1-3]E\\d+/."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth().clickable { auto = !auto }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("Automatic"), style = MaterialTheme.typography.bodyLarge)
                        Text(tr("New matching items download by themselves (at most 10 per check). Items already in the feed when you add it are skipped."),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(auto, onCheckedChange = { auto = it })
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                onSave(feed.copy(url = url.trim(), name = name.trim(), include = include.trim(), exclude = exclude.trim(), auto = auto))
            }) { Text(tr("Save")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel")) } },
    )
}
