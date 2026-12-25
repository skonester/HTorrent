// Portions adapted from Dlora (https://github.com/Amitk2108/dlora). Copyright (C) 2026 Amit Kumar and the Dlora contributors.
// Modified for HTorrent by Skonester on 2026-12-24. Licensed under GPL-3.0; see android/DLORA-NOTICE.md.
@file:OptIn(ExperimentalMaterial3Api::class)

package com.htorrent.mobile.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.htorrent.mobile.core.Format
import com.htorrent.mobile.core.tr
import com.htorrent.mobile.data.Downloads
import com.htorrent.mobile.data.Status
import com.htorrent.mobile.torrent.Magnets
import com.htorrent.mobile.torrent.NativeTorrent
import com.htorrent.mobile.torrent.TorrentInfo
import com.htorrent.mobile.torrent.TorrentPreview
import com.htorrent.mobile.torrent.Trackers

/** Add Torrent: reads the torrent's files first (nothing is downloaded), then the files to download are chosen. */
@Composable
fun TorrentSheet(source: String, onDone: (String?) -> Unit) {
    val context = LocalContext.current
    val settings = Downloads.settings
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var enabled by remember { mutableStateOf(settings.torrentsEnabled) }
    var info by remember { mutableStateOf<TorrentInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var lookup by remember { mutableStateOf("") }
    val chosen = remember { mutableStateListOf<Boolean>() }
    var cancelled by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("") }
    var sequential by remember { mutableStateOf(false) }
    /** The same magnet is already in the list (downloading, paused or seeding): no lookup needed. */
    var already by remember { mutableStateOf(false) }

    fun show(found: TorrentInfo) {
        info = found; chosen.clear(); chosen.addAll(found.files.mapIndexed { i, f -> !f.pad && found.priorities.getOrElse(i) { 4 } > 0 })
        sequential = found.sequential
    }

    LaunchedEffect(enabled) {
        if (!enabled || info != null || loading || !NativeTorrent.available) return@LaunchedEffect
        val hash = Magnets.infoHash(source)
        Downloads.items.value.firstOrNull {
            hash != null && it.torrent?.infoHash.equals(hash, true) && (it.status != Status.COMPLETE || it.torrent?.seeding == true)
        }?.torrent?.let { t ->
            already = true
            show(t.copy(trackers = (t.trackers + Magnets.trackers(source)).distinct()))
            return@LaunchedEffect
        }
        loading = true; error = null
        val extra = if (settings.torrentPublicTrackers) (Trackers.PUBLIC + Trackers.listed(context)).distinct().take(60) else emptyList()
        Thread({
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            val result = runCatching { TorrentPreview.load(context, source, extra, { cancelled }) { text -> main.post { lookup = text } } }
            main.post {
                loading = false
                result.onSuccess { show(it) }.onFailure { error = it.message ?: "Couldn't read this torrent." }
            }
        }, "htorrent-torrent-preview").start()
    }
    DisposableEffect(Unit) { onDispose { cancelled = true } }

    fun add(startNow: Boolean) {
        val found = info ?: return
        val priorities = found.files.mapIndexed { i, f ->
            if (f.pad || !chosen.getOrElse(i) { false }) 0 else found.priorities.getOrElse(i) { 4 }.takeIf { it > 0 } ?: 4
        }
        if (priorities.none { it > 0 }) { error = "Choose at least one file."; return }
        val id = Downloads.addTorrent(found.copy(priorities = priorities, sequential = sequential), startNow && !already)
        if (already) {
            Downloads.setTorrentFiles(id, priorities)
            Downloads.setTorrentSequential(id, sequential)
        }
        onDone(if (already) "Already in your downloads" else if (startNow) "Torrent started" else "Torrent kept for later")
    }

    ModalBottomSheet(onDismissRequest = { onDone(null) }, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("Add Torrent"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Torrents on"))
                    Text(tr("Peers and trackers can see your IP address."), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = enabled, onCheckedChange = { enabled = it; settings.torrentsEnabled = it })
            }
            when {
                !NativeTorrent.available -> Text(tr("This version of the app doesn't include the torrent engine."), color = MaterialTheme.colorScheme.error)
                !enabled -> Text(tr("Turn on torrents to see this torrent's files."), color = MaterialTheme.colorScheme.onSurfaceVariant)
                loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.padding(4.dp)); Spacer(Modifier.width(8.dp))
                    Column {
                        Text(tr(if (source.startsWith("magnet:", true)) "Asking peers for the torrent's files…" else "Reading the torrent…"))
                        if (lookup.isNotEmpty()) Text(lookup, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            info?.let { found ->
                Text(found.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val real = found.files.withIndex().filter { !it.value.pad }
                val selected = real.filter { chosen.getOrElse(it.index) { false } }.sumOf { it.value.size }
                Text("${real.size} files · selected ${Format.size(selected)}", style = MaterialTheme.typography.bodySmall)
                if (already) Text(tr("This torrent is already in your downloads. Your choices here change it."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                if (found.isPrivate) Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Lock, null, Modifier.padding(end = 6.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(tr("Private torrent: only its own trackers are used (no DHT or extra trackers)."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (real.size > 1) {
                    // Long lists (a season, an album): type part of a name ("mkv", "S01") to see just those files;
                    // "Select all" then picks or drops only what is shown.
                    if (real.size > 5) OutlinedTextField(filter, { filter = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(tr("Filter files")) }, leadingIcon = { Icon(Icons.Outlined.Search, null) })
                    val shown = filter.trim().let { f -> if (f.isEmpty()) real else real.filter { it.value.path.contains(f, ignoreCase = true) } }
                    val allShown = shown.isNotEmpty() && shown.all { chosen.getOrElse(it.index) { false } }
                    Row(Modifier.fillMaxWidth().toggleable(allShown) { on -> shown.forEach { if (it.index < chosen.size) chosen[it.index] = on } },
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(allShown, onCheckedChange = null)
                        Text(tr(if (filter.isBlank()) "Select all" else "Select all shown"), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelLarge)
                    }
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                        items(shown, key = { it.index }) { (i, f) ->
                            Row(Modifier.fillMaxWidth().toggleable(chosen.getOrElse(i) { false }) { v -> if (i < chosen.size) chosen[i] = v }.padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(chosen.getOrElse(i) { false }, onCheckedChange = null)
                                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                    Text(f.path.substringAfterLast('/'), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                    val folder = f.path.substringBeforeLast('/', "")
                                    Text(if (folder.isEmpty()) Format.size(f.size) else "${Format.size(f.size)} · $folder", maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().toggleable(sequential) { sequential = it }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("Download in order"))
                        Text(tr("Start watching a video from the beginning while it downloads. Can be slower."),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(sequential, onCheckedChange = null)
                }
                Text(tr(if (settings.torrentSeed) "Every piece is checked. Finished files go to your Downloads folder, and HTorrent keeps sharing (seeding) until the limits in Settings."
                    else "Every piece is checked. Finished files go to your Downloads folder. Seeding is off (Settings → Torrents)."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 16.dp)) {
                TextButton(onClick = { onDone(null) }) { Text(tr("Cancel")) }
                Spacer(Modifier.weight(1f))
                if (!already) OutlinedButton(onClick = { add(false) }, enabled = info != null) { Text(tr("Later")) }
                Button(onClick = { add(true) }, enabled = info != null) { Text(tr(if (already) "Save" else "Download")) }
            }
        }
    }
}
