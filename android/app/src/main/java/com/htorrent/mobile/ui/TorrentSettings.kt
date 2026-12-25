package com.htorrent.mobile.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.htorrent.mobile.core.tr
import com.htorrent.mobile.data.Downloads
import com.htorrent.mobile.service.Automation
import com.htorrent.mobile.torrent.IpFilter
import com.htorrent.mobile.torrent.Trackers
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableIntStateOf
import java.util.Locale

/** Settings → Torrents: peers, privacy, seeding, trackers and automatic adds. Changes reach running torrents right away. */
@Composable
fun TorrentSettings(onFeeds: () -> Unit, message: (String) -> Unit) {
    val s = Downloads.settings
    val context = LocalContext.current
    var blocklist by remember { mutableStateOf(s.torrentIpFilterUrl) }
    var blocked by remember { mutableIntStateOf(IpFilter.count(context)) }
    var watch by remember { mutableStateOf(s.torrentWatchFolder) }
    val main = remember { Handler(Looper.getMainLooper()) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // Keep access after the phone restarts; the old folder's access is let go.
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        s.torrentWatchFolder.takeIf { it.isNotBlank() && it != uri.toString() }?.let { old ->
            runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(old), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        watch = uri.toString(); s.torrentWatchFolder = watch
        Automation.schedule(context); Automation.appOpened(context)
        message("Watching the folder for new .torrent files")
    }
    var on by remember { mutableStateOf(s.torrentsEnabled) }
    var dht by remember { mutableStateOf(s.torrentDht) }
    var forwarding by remember { mutableStateOf(s.torrentPortForwarding) }
    var encryption by remember { mutableStateOf(s.torrentEncryption) }
    var connections by remember { mutableFloatStateOf(s.torrentConnections.toFloat()) }
    var upload by remember { mutableStateOf(if (s.torrentUploadLimitKB > 0) s.torrentUploadLimitKB.toString() else "") }
    var seed by remember { mutableStateOf(s.torrentSeed) }
    var ratio by remember { mutableStateOf(s.torrentSeedRatio.takeIf { it > 0 }?.let { "%.2f".format(Locale.US, it).trimEnd('0').trimEnd('.') } ?: "") }
    var minutes by remember { mutableStateOf(s.torrentSeedMinutes.takeIf { it > 0 }?.toString() ?: "") }
    var publicTrackers by remember { mutableStateOf(s.torrentPublicTrackers) }
    var listUrl by remember { mutableStateOf(s.torrentTrackerListUrl) }

    Section("Torrents")
    Toggle("Torrents on", "Peers and trackers can see your IP address.", on) { on = it; s.torrentsEnabled = it; Automation.schedule(context) }
    Toggle("Find peers without trackers (DHT)", "Most magnet links need it. Private torrents never use it.", dht) {
        dht = it; s.torrentDht = it; Downloads.applyTorrentSettings()
    }
    Toggle("Port forwarding (UPnP, NAT-PMP)", "Asks your router to let other peers connect to this phone. More peers on home Wi-Fi.", forwarding) {
        forwarding = it; s.torrentPortForwarding = it; Downloads.applyTorrentSettings()
    }
    Text(tr("Encryption"), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("prefer" to "Prefer encrypted", "require" to "Encrypted only", "off" to "Off").forEach { (value, label) ->
            FilterChip(selected = encryption == value, onClick = { encryption = value; s.torrentEncryption = value; Downloads.applyTorrentSettings() }, label = { Text(tr(label)) })
        }
    }
    Hint(when (encryption) {
        "require" -> "Only encrypted peers. Hides torrent traffic from simple network filters, but finds fewer peers."
        "off" -> "No encryption. Some networks slow down or block plain torrent traffic."
        else -> "Encrypted when the other peer can; plain otherwise. The best mix of privacy and peers."
    })
    Text("Connections per torrent: ${connections.toInt()}", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
    Slider(connections, { connections = it }, valueRange = 10f..300f, steps = 28, onValueChangeFinished = {
        s.torrentConnections = connections.toInt(); Downloads.applyTorrentSettings()
    })
    OutlinedTextField(
        upload, { v -> upload = v.filter { it.isDigit() }.take(7); s.torrentUploadLimitKB = upload.toLongOrNull() ?: 0; Downloads.applyTorrentSettings() },
        label = { Text(tr("Upload limit (KB/s, empty = no limit)")) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    )

    Toggle("Keep seeding after downloading", "Shares finished torrents with other peers while HTorrent is open. Uses data and battery, and keeps a copy in the app's storage until seeding stops.", seed) {
        seed = it; s.torrentSeed = it
        if (!it) { Downloads.stopAllSeeding(); message("Seeding stopped") }
        Downloads.applyTorrentSettings()
    }
    if (seed) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(ratio, { v ->
                ratio = v.filter { it.isDigit() || it == '.' }.take(5)
                s.torrentSeedRatio = ratio.toFloatOrNull() ?: 0f; Downloads.applyTorrentSettings()
            }, label = { Text(tr("Stop at ratio")) }, placeholder = { Text(tr("No limit")) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
            OutlinedTextField(minutes, { v ->
                minutes = v.filter { it.isDigit() }.take(5)
                s.torrentSeedMinutes = minutes.toIntOrNull() ?: 0; Downloads.applyTorrentSettings()
            }, label = { Text(tr("Stop after (minutes)")) }, placeholder = { Text(tr("No limit")) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
        }
        Hint("Ratio 1 means you uploaded as much as you downloaded. Seeding stops at whichever limit comes first, and when you choose Stop seeding.")
    }

    Toggle("Add public trackers", "Public torrents also ask well-known public trackers for peers. Private torrents never get them.", publicTrackers) {
        publicTrackers = it; s.torrentPublicTrackers = it; Downloads.applyTorrentSettings(trackers = true)
    }
    if (publicTrackers) {
        OutlinedTextField(listUrl, { v ->
            listUrl = v.trim()
            if (listUrl.isEmpty() || listUrl.startsWith("https://", true) || listUrl.startsWith("http://", true)) {
                s.torrentTrackerListUrl = listUrl
            }
        }, label = { Text(tr("Tracker list address (optional)")) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            placeholder = { Text("https://…/trackers_best.txt") })
        Hint("A plain-text list with one tracker per line, fetched again once a day, for example ngosang/trackerslist on GitHub.")
        androidx.compose.material3.TextButton(onClick = {
            Trackers.refresh(context, s, force = true)
            Downloads.applyTorrentSettings(trackers = true)
            message(if (s.torrentTrackerListUrl.isEmpty()) "Tracker list off" else "Fetching the tracker list")
        }) { Text(tr(if (listUrl.isEmpty()) "Apply" else "Update tracker list now")) }
    }

    Text(tr("IP blocklist"), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
    OutlinedTextField(blocklist, { blocklist = it.trim() }, label = { Text(tr("Blocklist address (optional)")) }, singleLine = true,
        modifier = Modifier.fillMaxWidth(), placeholder = { Text("https://…/blocklist.gz") },
        isError = blocklist.isNotEmpty() && !blocklist.startsWith("https://", true) && !blocklist.startsWith("http://", true))
    Hint(if (blocked > 0) "$blocked address ranges blocked. The list is fetched again once a week." else
        "Peers in the listed address ranges are never connected. P2P, eMule .dat and CIDR lists work, plain or gzip/zip compressed.")
    androidx.compose.material3.TextButton(onClick = {
        val url = blocklist
        if (url.isNotEmpty() && !url.startsWith("https://", true) && !url.startsWith("http://", true)) { message("Enter a web address"); return@TextButton }
        s.torrentIpFilterUrl = url
        if (url.isNotEmpty()) message("Fetching the blocklist")
        IpFilter.refresh(context, s, force = true) { result ->
            main.post {
                blocked = IpFilter.count(context)
                message(result.fold({ n -> if (url.isEmpty()) "Blocklist removed" else "Blocklist: $n ranges" }, { "Couldn't fetch the blocklist: ${it.message}" }))
            }
        }
    }) { Text(tr(if (blocklist.isEmpty()) "Remove blocklist" else "Use this blocklist")) }

    Section("Automatic downloads")
    Text(tr("Watch folder"), style = MaterialTheme.typography.bodyLarge)
    Hint(if (watch.isBlank()) "New .torrent files saved in a folder you choose start downloading by themselves, with all their files."
        else "Watching ${Uri.parse(watch).lastPathSegment?.substringAfter(':')?.ifEmpty { null } ?: "a folder"}. New .torrent files there start by themselves (checked every ${s.feedMinutes} minutes and when you open HTorrent).")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.TextButton(onClick = { pickFolder.launch(null) }) { Text(tr(if (watch.isBlank()) "Choose folder" else "Change folder")) }
        if (watch.isNotBlank()) androidx.compose.material3.TextButton(onClick = {
            runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(watch), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            watch = ""; s.torrentWatchFolder = ""; Automation.schedule(context); message("Stopped watching the folder")
        }) { Text(tr("Stop watching")) }
    }
    Text(tr("RSS feeds"), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
    Hint("Follow a site's or tracker's feed: see its newest torrents, and let new items that match your words download by themselves.")
    androidx.compose.material3.TextButton(onClick = onFeeds) { Text(tr("Open feeds")) }
}
