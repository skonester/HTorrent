// Portions adapted from Dlora (https://github.com/Amitk2108/dlora). Copyright (C) 2026 Amit Kumar and the Dlora contributors.
// Modified for HTorrent by Skonester on 2026-12-30. Licensed under GPL-3.0; see android/DLORA-NOTICE.md.
@file:OptIn(ExperimentalMaterial3Api::class)

package com.htorrent.mobile.ui

import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AddLink
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.htorrent.mobile.core.FileCategory
import com.htorrent.mobile.core.Format
import com.htorrent.mobile.core.tr
import com.htorrent.mobile.data.DownloadItem
import com.htorrent.mobile.data.Downloads
import com.htorrent.mobile.data.Status
import com.htorrent.mobile.torrent.TorrentEngine
import com.htorrent.mobile.torrent.TorrentInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * A torrent's own screen, like a desktop torrent client's detail pane: the numbers that matter at the top, a map of the
 * pieces, and Info, Files, Peers and Trackers tabs. Files can be skipped or put first while it downloads.
 */
@Composable
fun TorrentDetailsScreen(id: Long, snackbar: SnackbarHostState, onClose: () -> Unit, message: (String) -> Unit) {
    val context = LocalContext.current
    val items by Downloads.items.collectAsState()
    val item = items.firstOrNull { it.id == id }
    val info = item?.torrent
    if (item == null || info == null) { LaunchedEffect(Unit) { onClose() }; return }
    val engineId = TorrentEngine.jobId(id)
    var snap by remember { mutableStateOf<JSONObject?>(null) }
    var peers by remember { mutableStateOf(JSONArray()) }
    var tab by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    var limits by remember { mutableStateOf(false) }
    var addTrackers by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    BackHandler(onBack = onClose)

    // Live numbers while the engine has the torrent; otherwise the screen shows what the list remembers.
    LaunchedEffect(id, tab) {
        while (true) {
            snap = withContext(Dispatchers.IO) { TorrentEngine.snapshot(engineId) }
            if (tab == 2) peers = withContext(Dispatchers.IO) { TorrentEngine.peers(engineId) }
            delay(1000)
        }
    }
    val saveTorrent = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-bittorrent")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val bytes = Base64.decode(snap?.optString("metainfo")?.ifEmpty { null } ?: info.metainfo, Base64.DEFAULT)
            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("no stream")
        }.onSuccess { message("Torrent file saved") }.onFailure { message("Could not save the torrent file") }
    }

    val running = item.status == Status.DOWNLOADING || item.status == Status.QUEUED
    val seeding = item.status == Status.COMPLETE && info.seeding
    val live = snap

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(item.fileName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(tr("Torrent details"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, tr("Back")) } },
                actions = {
                    when {
                        seeding -> IconButton(onClick = { Downloads.stopSeeding(id); message("Seeding stopped") }) { Icon(Icons.Outlined.StopCircle, tr("Stop seeding")) }
                        running -> IconButton(onClick = { Downloads.pause(id) }) { Icon(Icons.Outlined.Pause, tr("Pause")) }
                        item.status == Status.FAILED -> IconButton(onClick = { Downloads.retry(id) }) { Icon(Icons.Outlined.PlayArrow, tr("Try again")) }
                        item.status != Status.COMPLETE -> IconButton(onClick = { Downloads.resume(id) }) { Icon(Icons.Outlined.PlayArrow, tr("Resume")) }
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, tr("More")) }
                        DropdownMenu(menu, { menu = false }) {
                            fun close() { menu = false }
                            DropdownMenuItem(text = { Text(tr("Copy magnet link")) }, leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) }, onClick = {
                                close(); copy(context, live?.optString("magnet")?.ifEmpty { null } ?: info.magnet()); message("Magnet link copied")
                            })
                            DropdownMenuItem(text = { Text(tr("Share magnet link")) }, leadingIcon = { Icon(Icons.Outlined.Share, null) }, onClick = {
                                close()
                                val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                                    .putExtra(android.content.Intent.EXTRA_SUBJECT, info.name)
                                    .putExtra(android.content.Intent.EXTRA_TEXT, live?.optString("magnet")?.ifEmpty { null } ?: info.magnet())
                                runCatching { context.startActivity(android.content.Intent.createChooser(send, null)) }
                            })
                            if (info.infoHash.isNotEmpty()) DropdownMenuItem(text = { Text(tr("Copy info hash")) }, leadingIcon = { Icon(Icons.Outlined.Fingerprint, null) },
                                onClick = { close(); copy(context, info.infoHash); message("Info hash copied") })
                            if (info.metainfo.isNotEmpty()) DropdownMenuItem(text = { Text(tr("Save .torrent file")) }, leadingIcon = { Icon(Icons.Outlined.Save, null) },
                                onClick = { close(); saveTorrent.launch(com.htorrent.mobile.core.FileNames.sanitize(info.name) + ".torrent") })
                            DropdownMenuItem(text = { Text(tr("Speed limits")) }, leadingIcon = { Icon(Icons.Outlined.Speed, null) }, onClick = { close(); limits = true })
                            DropdownMenuItem(text = { Text(tr("Add trackers")) }, leadingIcon = { Icon(Icons.Outlined.AddLink, null) }, onClick = { close(); addTrackers = true })
                            if (item.status != Status.COMPLETE) DropdownMenuItem(
                                text = { Text(tr("Download in order")) }, leadingIcon = { Icon(Icons.Outlined.SwapVert, null) },
                                trailingIcon = { Checkbox(info.sequential, onCheckedChange = null) },
                                onClick = { close(); Downloads.setTorrentSequential(id, !info.sequential) },
                            )
                            if (live != null) {
                                DropdownMenuItem(text = { Text(tr("Check files again")) }, leadingIcon = { Icon(Icons.Outlined.Verified, null) }, onClick = {
                                    close(); Downloads.torrentAction(id, "recheck") { ok -> message(if (ok) "Checking every piece again" else "Start the torrent first") }
                                })
                                DropdownMenuItem(text = { Text(tr("Ask for more peers now")) }, leadingIcon = { Icon(Icons.Outlined.Campaign, null) }, onClick = {
                                    close(); Downloads.torrentAction(id, "reannounce") { ok -> message(if (ok) "Asked the trackers and DHT for peers" else "Start the torrent first") }
                                })
                            }
                            DropdownMenuItem(text = { Text(tr("Remove")) }, leadingIcon = { Icon(Icons.Outlined.Delete, null) }, onClick = { close(); confirmRemove = true })
                        }
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Header(item, info, live)
            // The point of a finished torrent: its video, song or file, in the phone's own app for it.
            if (item.status == Status.COMPLETE && item.contentUri != null) Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val label = openLabel(item)
                Button(onClick = { open(context, item, message) }, modifier = Modifier.weight(1f)) {
                    Icon(if (label == "Play") Icons.Outlined.PlayArrow else Icons.AutoMirrored.Outlined.OpenInNew, null)
                    Spacer(Modifier.width(6.dp)); Text(tr(label))
                }
                FilledTonalButton(onClick = { share(context, item, message) }) { Icon(Icons.Outlined.Share, null); Spacer(Modifier.width(6.dp)); Text(tr("Share")) }
            }
            SecondaryTabRow(selectedTabIndex = tab) {
                val files = info.files.count { !it.pad }
                val peerCount = live?.optInt("connections") ?: 0
                val trackers = (live?.optJSONArray("tracker_status")?.length()) ?: info.trackers.size
                listOf("Info" to null, "Files" to files, "Peers" to peerCount, "Trackers" to trackers).forEachIndexed { i, (label, n) ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(if (n != null && n > 0) "${tr(label)} $n" else tr(label), maxLines = 1) })
                }
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when (tab) {
                    0 -> items(infoRows(item, info, live)) { (label, value) -> Line(label, value) }
                    1 -> {
                        val progress = live?.optJSONArray("files")
                        val real = info.files.withIndex().filter { !it.value.pad }
                        items(real, key = { it.index }) { (i, f) ->
                            val received = progress?.optJSONObject(i)?.optLong("received") ?: if (item.status == Status.COMPLETE) f.size else -1L
                            FileLine(f.path, f.size, received, info.priorities.getOrElse(i) { 4 }, editable = item.status != Status.COMPLETE,
                                onOpen = if (item.status == Status.COMPLETE && info.priorities.getOrElse(i) { 4 } > 0) ({ openFile(context, Downloads.savedFile(item, f), message) }) else null) { p ->
                                val next = info.priorities.toMutableList().also { list -> while (list.size < info.files.size) list += 4; list[i] = p }
                                if (next.withIndex().none { (j, v) -> v > 0 && !info.files[j].pad }) message("Keep at least one file")
                                else Downloads.setTorrentFiles(id, next)
                            }
                        }
                    }
                    2 -> {
                        if (live == null) item { Empty(tr("Peers show here while the torrent runs.")) }
                        else if (peers.length() == 0) item { Empty(tr("No peers connected yet.")) }
                        items((0 until peers.length()).mapNotNull { peers.optJSONObject(it) }) { p -> PeerLine(p) }
                    }
                    else -> {
                        val status = live?.optJSONArray("tracker_status")
                        if (status != null) items((0 until status.length()).mapNotNull { status.optJSONObject(it) }) { t -> TrackerLine(t) }
                        else {
                            if (info.trackers.isEmpty()) item { Empty(tr("No trackers. Peers are found through DHT.")) }
                            items(info.trackers) { url -> TrackerLine(JSONObject().put("url", url)) }
                        }
                        item { TextButton(onClick = { addTrackers = true }) { Text(tr("Add trackers")) } }
                    }
                }
            }
        }
    }

    if (limits) LimitsDialog(info.downloadLimitKB, info.uploadLimitKB, onDismiss = { limits = false }) { down, up ->
        Downloads.setTorrentLimits(id, down, up); limits = false; message("Speed limits saved")
    }
    if (addTrackers) TrackersDialog(onDismiss = { addTrackers = false }) { urls ->
        val n = Downloads.addTorrentTrackers(id, urls); addTrackers = false
        message(if (n > 0) "Trackers added" else "No new trackers (only http, https and udp work)")
    }
    if (confirmRemove) {
        var alsoFile by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(tr("Remove from the list?")) },
            text = {
                Column {
                    Text(item.fileName, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (item.status == Status.COMPLETE && item.contentUri != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(alsoFile, { alsoFile = it }); Text(tr("Also delete the downloaded file"))
                    } else if (item.status != Status.COMPLETE) Text(tr("What it downloaded so far is deleted."), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { confirmRemove = false; onClose(); Downloads.remove(id, alsoFile) }) { Text(tr("Remove")) } },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(tr("Cancel")) } },
        )
    }
}

/** What the engine says it is doing, in words. */
private fun stateLabel(item: DownloadItem, info: TorrentInfo, live: JSONObject?): String = when {
    live?.optString("state") == "checking" -> "Checking files"
    live?.optString("state") == "verifying" -> "Checking every piece"
    item.status == Status.COMPLETE && info.seeding -> "Seeding"
    item.status == Status.COMPLETE -> "Finished"
    item.status == Status.DOWNLOADING && (live?.optInt("connections") ?: 0) == 0 -> "Finding peers"
    item.status == Status.DOWNLOADING -> "Downloading"
    item.status == Status.QUEUED -> "Waiting"
    item.status == Status.PAUSED -> "Paused"
    item.status == Status.LATER -> "Download later"
    else -> "Failed"
}

@Composable
private fun Header(item: DownloadItem, info: TorrentInfo, live: JSONObject?) {
    val tint = categoryColor(FileCategory.of(info.files.maxByOrNull { it.size }?.path ?: item.fileName))
    val progress = if (item.status == Status.COMPLETE) 1f else item.progress
    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp))
        .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(88.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxSize(), color = tint, strokeWidth = 7.dp, trackColor = tint.copy(alpha = 0.18f))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(tr(stateLabel(item, info, live)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center, maxLines = 2)
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val down = live?.optLong("download_speed") ?: 0
                val up = live?.optLong("upload_speed") ?: info.uploadSpeed
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Stat("↓ " + Format.speed(down).ifEmpty { "0 B/s" }, tr("Download"), Modifier.weight(1f))
                    Stat("↑ " + Format.speed(up).ifEmpty { "0 B/s" }, tr("Upload"), Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val seeds = live?.optInt("seeds_connected") ?: info.seeds
                    val peers = live?.optInt("peers_connected") ?: (info.peers - info.seeds).coerceAtLeast(0)
                    Stat("$seeds · $peers", tr("Seeds · peers"), Modifier.weight(1f))
                    val eta = live?.optLong("eta", -1) ?: -1
                    if (item.status == Status.COMPLETE) Stat("%.2f".format(Locale.US, live?.optDouble("ratio") ?: info.ratio), tr("Ratio"), Modifier.weight(1f))
                    else Stat(Format.eta(eta).ifEmpty { "–" }, tr("Time left"), Modifier.weight(1f))
                }
            }
        }
        val map = live?.optJSONArray("piece_map")
        if (map != null && map.length() > 0) {
            Spacer(Modifier.height(12.dp))
            PieceMap(map, tint)
            Text("${live?.optInt("pieces_done")} of ${live?.optInt("piece_count")} pieces", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/** Which parts of the torrent are here: 100 slots, each as full as the share of its pieces downloaded. */
@Composable
private fun PieceMap(map: JSONArray, fill: Color) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    Canvas(Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(4.dp))) {
        drawRect(track)
        val n = map.length()
        val w = size.width / n
        for (i in 0 until n) {
            val v = map.optInt(i) / 100f
            if (v > 0f) drawRect(fill.copy(alpha = 0.3f + 0.7f * v), Offset(i * w, 0f), Size(w + 0.5f, size.height))
        }
    }
}

@Composable
private fun Stat(value: String, label: String, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)).padding(horizontal = 10.dp, vertical = 6.dp)) {
        Text(value, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

private fun infoRows(item: DownloadItem, info: TorrentInfo, live: JSONObject?): List<Pair<String, String>> {
    val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    fun limit(kb: Long) = if (kb > 0) "$kb KB/s" else tr("No limit")
    return listOfNotNull(
        "Status" to tr(stateLabel(item, info, live)),
        "Size" to "${Format.size(if (item.status == Status.COMPLETE) info.selectedSize else item.written)} of ${Format.size(info.selectedSize)}",
        "Files" to "${info.selectedFiles.size} of ${info.files.count { !it.pad }}",
        live?.let { "Downloaded (all time)" to Format.size(it.optLong("downloaded")) },
        "Uploaded" to Format.size(live?.optLong("uploaded") ?: info.uploaded),
        "Ratio" to "%.2f".format(Locale.US, live?.optDouble("ratio") ?: info.ratio),
        live?.let { "Swarm" to "${it.optInt("seeds_total", -1).takeIf { n -> n >= 0 } ?: "?"} seeds · ${it.optInt("peers_total", -1).takeIf { n -> n >= 0 } ?: "?"} peers" },
        live?.optDouble("availability")?.takeIf { it > 0 }?.let { "Availability" to "%.2f copies".format(Locale.US, it) },
        live?.takeIf { it.optInt("piece_count") > 0 }?.let { "Pieces" to "${it.optInt("piece_count")} × ${Format.size(it.optLong("piece_size"))}" },
        live?.optLong("active_seconds")?.takeIf { it > 0 }?.let { "Active for" to Format.eta(it) },
        "Download in order" to tr(if (info.sequential) "On" else "Off"),
        "Speed limits" to "↓ ${limit(info.downloadLimitKB)} · ↑ ${limit(info.uploadLimitKB)}",
        "Private" to tr(if (info.isPrivate) "Yes: only its own trackers" else "No"),
        info.infoHash.takeIf { it.isNotEmpty() }?.let { "Info hash" to it },
        "Added" to date.format(Date(item.addedAt)),
        item.finishedAt?.let { "Finished" to date.format(Date(it)) },
        item.savedPath?.let { "Saved to" to it },
        (live?.optString("error")?.ifEmpty { null } ?: item.error)?.let { "Problem" to it },
    ).map { (k, v) -> tr(k) to v }
}

@Composable
private fun Line(label: String, value: String) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 14.dp, vertical = 10.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Empty(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.fillMaxWidth().padding(24.dp), textAlign = TextAlign.Center)

private fun priorityName(p: Int) = when { p <= 0 -> "Skip"; p >= 6 -> "High"; else -> "Normal" }

@Composable
private fun FileLine(path: String, size: Long, received: Long, priority: Int, editable: Boolean, onOpen: (() -> Unit)?, onPriority: (Int) -> Unit) {
    val tint = categoryColor(FileCategory.of(path))
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow)
        .then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier).padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(11.dp)).background(tint.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            Icon(categoryIcon(FileCategory.of(path)), null, Modifier.size(20.dp), tint = tint)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            val skipped = priority <= 0
            Text(path.substringAfterLast('/'), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (skipped) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface)
            path.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(5.dp))
            val fraction = if (size > 0 && received >= 0) (received.toFloat() / size).coerceIn(0f, 1f) else 0f
            Row(verticalAlignment = Alignment.CenterVertically) {
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(3.dp)),
                    color = tint, trackColor = tint.copy(alpha = 0.15f))
                Spacer(Modifier.width(8.dp))
                Text(if (skipped) tr("Skipped") + " · ${Format.size(size)}" else if (received >= 0) "${(fraction * 100).toInt()}% · ${Format.size(size)}" else Format.size(size),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (editable) Box {
            TextButton(onClick = { menu = true }) { Text(tr(priorityName(priority))) }
            DropdownMenu(menu, { menu = false }) {
                listOf(7, 4, 0).forEach { p ->
                    DropdownMenuItem(text = { Text(tr(priorityName(p))) }, onClick = { menu = false; if (priorityName(p) != priorityName(priority)) onPriority(p) })
                }
            }
        } else if (onOpen != null) Icon(Icons.AutoMirrored.Outlined.OpenInNew, tr("Open"), Modifier.padding(horizontal = 12.dp).size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        else Spacer(Modifier.width(8.dp))
    }
}

@Composable
private fun PeerLine(p: JSONObject) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(p.optString("address"), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val flags = listOfNotNull(
                if (p.optBoolean("seed")) "seed" else null, if (p.optBoolean("encrypted")) "encrypted" else null,
                if (p.optBoolean("utp")) "µTP" else null, if (p.optBoolean("incoming")) "incoming" else null,
            )
            Text((listOf(p.optString("client").ifBlank { tr("Unknown client") }, "${(p.optDouble("progress") * 100).toInt()}%") + flags).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text("↓ " + Format.speed(p.optLong("download_speed")).ifEmpty { "0" }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text("↑ " + Format.speed(p.optLong("upload_speed")).ifEmpty { "0" }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
        }
    }
}

@Composable
private fun TrackerLine(t: JSONObject) {
    val url = t.optString("url")
    val working = t.optBoolean("working")
    val message = t.optString("message")
    val known = t.has("working")
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(when {
            !known -> MaterialTheme.colorScheme.outline
            working -> Color(0xFF2E7D32)
            message.isNotEmpty() -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.outline
        }))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(url.substringAfter("://").substringBefore('/').substringBefore(':'), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
            val detail = when {
                !known -> url
                t.optBoolean("updating") -> tr("Asking…")
                working -> listOfNotNull(tr("Working"), t.optInt("seeds", -1).takeIf { it >= 0 }?.let { "$it seeds" }, t.optInt("peers", -1).takeIf { it >= 0 }?.let { "$it peers" }).joinToString(" · ")
                message.isNotEmpty() -> message
                else -> tr("Not contacted yet")
            }
            Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Download and upload limits for one torrent, in KB/s (empty = no limit). */
@Composable
private fun LimitsDialog(downKB: Long, upKB: Long, onDismiss: () -> Unit, onSave: (down: Long, up: Long) -> Unit) {
    var down by remember { mutableStateOf(if (downKB > 0) downKB.toString() else "") }
    var up by remember { mutableStateOf(if (upKB > 0) upKB.toString() else "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Speed limits")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("For this torrent only. The app's own limits in Settings still apply."), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(down, { down = it.filter(Char::isDigit).take(7) }, label = { Text(tr("Download (KB/s)")) }, placeholder = { Text(tr("No limit")) }, singleLine = true)
                OutlinedTextField(up, { up = it.filter(Char::isDigit).take(7) }, label = { Text(tr("Upload (KB/s)")) }, placeholder = { Text(tr("No limit")) }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(down.toLongOrNull() ?: 0, up.toLongOrNull() ?: 0) }) { Text(tr("Save")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel")) } },
    )
}

@Composable
private fun TrackersDialog(onDismiss: () -> Unit, onAdd: (List<String>) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Add trackers")) },
        text = {
            OutlinedTextField(text, { text = it }, placeholder = { Text("udp://tracker.example.org:1337/announce") }, minLines = 3,
                supportingText = { Text(tr("One per line. Kept for this torrent.")) })
        },
        confirmButton = { TextButton(enabled = text.contains("://"), onClick = { onAdd(text.lines()) }) { Text(tr("Add")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel")) } },
    )
}
