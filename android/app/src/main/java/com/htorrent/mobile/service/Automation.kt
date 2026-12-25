// Modified for HTorrent by Skonester on 2026-12-24. Licensed under GPL-3.0; see android/DLORA-NOTICE.md.
// Torrents that arrive without the user: automatic RSS feeds and a watch folder, plus the Quick Settings tile.
// The feed, watch-folder and tile ideas come from Dlora (GPL-3.0, Amit Kumar and the Dlora contributors).
package com.htorrent.mobile.service

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.htorrent.mobile.MainActivity
import com.htorrent.mobile.R
import com.htorrent.mobile.core.FileNames
import com.htorrent.mobile.data.Downloads
import com.htorrent.mobile.data.NewDownload
import com.htorrent.mobile.data.Status
import com.htorrent.mobile.feeds.FeedItem
import com.htorrent.mobile.feeds.FeedStore
import com.htorrent.mobile.torrent.Magnets
import com.htorrent.mobile.torrent.NativeTorrent
import com.htorrent.mobile.torrent.TorrentPreview
import com.htorrent.mobile.torrent.Trackers
import com.htorrent.search.SearchHttp
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** Feeds and the watch folder, checked every few minutes in the background (only while either is set up) and when the app opens. */
object Automation {
    private const val TAG = "HTorrent"
    private const val JOB_ID = 4201
    private const val NOTIFY_ID = 8
    private val running = AtomicBoolean(false)

    /** Schedules (or cancels) the background check to match the settings. Cheap: call it after any change. */
    fun schedule(context: Context) {
        val js = context.getSystemService(JobScheduler::class.java) ?: return
        val s = Downloads.settings
        val needed = s.torrentsEnabled && (FeedStore(context).all().any { it.auto } || s.torrentWatchFolder.isNotBlank())
        if (!needed) { js.cancel(JOB_ID); return }
        val period = s.feedMinutes * 60_000L
        val network = if (s.feedWifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
        val pending = js.getPendingJob(JOB_ID)
        @Suppress("DEPRECATION")
        if (pending != null && pending.intervalMillis == period && pending.networkType == network) return
        runCatching {
            js.schedule(JobInfo.Builder(JOB_ID, ComponentName(context, AutomationJob::class.java))
                .setPeriodic(period).setRequiredNetworkType(network).setPersisted(true).build())
        }.onFailure { Log.w(TAG, "feed checks not scheduled: ${it.message}") }
    }

    /** The app came to the front: check what is due, in the background. */
    fun appOpened(context: Context) {
        val app = context.applicationContext
        Thread({ runChecks(app, onlyDue = true) }, "htorrent-automation").apply { isDaemon = true }.start()
    }

    /**
     * One round (blocking): new .torrent files in the watch folder, then the automatic feeds. [onlyDue] skips feeds
     * checked less than their interval ago. Returns the names of what was added.
     */
    fun runChecks(context: Context, onlyDue: Boolean = false): List<String> {
        if (!running.compareAndSet(false, true)) return emptyList()
        try {
            val s = Downloads.settings
            if (!s.torrentsEnabled) return emptyList()
            val added = mutableListOf<String>()
            s.torrentWatchFolder.takeIf { it.isNotBlank() }?.let { tree ->
                runCatching { WatchFolder.check(context, tree) { uri -> AutoAdd.add(context, uri.toString()) != null } }
                    .onSuccess { added += it }.onFailure { Log.w(TAG, "watch folder: ${it.message}") }
            }
            val store = FeedStore(context)
            val http = SearchHttp()
            val now = System.currentTimeMillis()
            // A few minutes' slack: the job's own timing drifts.
            val due = s.feedMinutes * 60_000L - 5 * 60_000L
            store.all().filter { it.auto && (!onlyDue || now - it.lastCheck >= due) }.forEach { feed ->
                added += store.check(http, feed) { item -> AutoAdd.add(context, item.link, item) != null }.map { it.title }
            }
            if (added.isNotEmpty()) notifyAdded(context, added)
            return added
        } finally { running.set(false) }
    }

    private fun notifyAdded(context: Context, names: List<String>) {
        if (!canNotify(context)) return
        val open = PendingIntent.getActivity(context, NOTIFY_ID, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, Notifier.CH_DONE)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(if (names.size == 1) "Added: ${names[0]}" else "Added ${names.size} downloads")
            .setContentText(if (names.size == 1) "From your feeds or watch folder" else names.joinToString(", "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(names.joinToString("\n")))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFY_ID, n) }
    }
}

/** Runs [Automation.runChecks] for the JobScheduler. */
class AutomationJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Downloads.init(applicationContext)
        Thread({
            try { Automation.runChecks(applicationContext) } finally { jobFinished(params, false) }
        }, "htorrent-automation").start()
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}

/** Adding without the Add Torrent window: every file, started right away (or queued for Wi-Fi), like the window's defaults. */
object AutoAdd {
    /**
     * Adds [link] (blocking: a magnet can take up to 100 seconds to find its files). Returns the new download's id, or
     * null when it is already in the list. A feed [item] that is plainly a file (a podcast episode) is downloaded as one.
     */
    fun add(context: Context, link: String, item: FeedItem? = null): Long? {
        val s = Downloads.settings
        val torrent = TorrentPreview.isTorrent(link) || item?.type?.contains("bittorrent", true) == true
        val plainFile = !torrent && item?.type?.isNotBlank() == true && (link.startsWith("https://", true) || link.startsWith("http://", true))
        if (plainFile) {
            if (Downloads.items.value.any { it.url == link }) return null
            return Downloads.add(NewDownload(url = link, fileName = item!!.title.takeIf { '.' in it.takeLast(6) } ?: FileNames.fromUrl(link),
                size = item.size, mime = item.type), startNow = true)
        }
        if (!s.torrentsEnabled) throw IOException("Torrents are off in Settings.")
        if (!NativeTorrent.available) throw IOException("This build doesn't include the torrent engine.")
        Magnets.infoHash(link)?.let { if (known(it)) return null }
        val extra = if (s.torrentPublicTrackers) (Trackers.PUBLIC + Trackers.listed(context)).distinct().take(60) else emptyList()
        val info = try { TorrentPreview.load(context, link, extra) } catch (e: IOException) {
            if (e.message?.contains("already", true) == true) return null
            throw e
        }
        if (known(info.infoHash)) return null
        val priorities = info.files.mapIndexed { i, f -> if (f.pad) 0 else info.priorities.getOrElse(i) { 4 }.takeIf { it > 0 } ?: 4 }
        return Downloads.addTorrent(info.copy(priorities = priorities), startNow = true)
    }

    private fun known(hash: String) = Downloads.items.value.any { it.torrent?.infoHash.equals(hash, true) }
}

/**
 * A folder the user picked (Android's folder picker, so no storage permission): new .torrent files there are added
 * and started. Files are remembered by their document id once added, so a file that failed (no network) is tried again.
 */
object WatchFolder {
    fun check(context: Context, tree: String, add: (Uri) -> Boolean): List<String> {
        val treeUri = Uri.parse(tree)
        val prefs = context.getSharedPreferences("watch_folder", Context.MODE_PRIVATE)
        val key = "seen_" + tree.hashCode()
        val seen = prefs.getStringSet(key, emptySet()).orEmpty()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        val found = ArrayList<Triple<String, String, Uri>>()
        context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1).orEmpty()
                if (name.endsWith(".torrent", ignoreCase = true) && id !in seen) found += Triple(id, name, DocumentsContract.buildDocumentUriUsingTree(treeUri, id))
            }
        }
        // true = added, false = already in the list; both are done with. A failure is tried again next time.
        val results = found.map { f -> f to runCatching { add(f.third) }.onFailure { Log.w("HTorrent", "watch folder ${f.second}: ${it.message}") }.getOrNull() }
        val done = results.filter { it.second != null }.map { it.first.first }
        if (done.isNotEmpty()) prefs.edit().putStringSet(key, (seen + done).take(2000).toSet()).apply()
        return results.filter { it.second == true }.map { it.first.second.removeSuffix(".torrent") }
    }
}

/** Quick Settings tile: shows how many downloads run; a tap pauses them all, or starts the paused ones. */
class HTorrentTile : TileService() {
    override fun onStartListening() = refresh()

    override fun onClick() {
        Downloads.init(applicationContext)
        if (busy() > 0) Downloads.pauseAll() else Downloads.startAll()
        refresh()
    }

    private fun busy() = Downloads.items.value.count { it.status == Status.DOWNLOADING || it.status == Status.QUEUED } + Downloads.seedingCount

    private fun refresh() {
        val tile = qsTile ?: return
        Downloads.init(applicationContext)
        val n = busy()
        tile.state = if (n > 0) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.app_name)
        tile.subtitle = if (n > 0) "$n running · tap to pause" else "Idle · tap to resume"
        tile.updateTile()
    }
}
