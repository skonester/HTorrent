package com.htorrent.mobile.torrent

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.htorrent.mobile.core.Job
import com.htorrent.mobile.data.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** Reading a torrent's files before anything is downloaded. */
object TorrentPreview {
    private const val MAX_METADATA = 8 * 1024 * 1024

    /** A magnet link, a link to a .torrent file, or a .torrent file from the phone (content:// or file://). */
    fun isTorrent(source: String): Boolean {
        val s = source.trim()
        return s.startsWith("magnet:?", ignoreCase = true) || s.startsWith("content://") ||
            s.substringBefore('?').substringBefore('#').endsWith(".torrent", ignoreCase = true)
    }

    /** A download the browser started that is a .torrent file, judged by its address, its name or its type. */
    fun isTorrentDownload(url: String, fileName: String?, mime: String?): Boolean =
        isTorrent(url) || fileName?.trim()?.endsWith(".torrent", ignoreCase = true) == true ||
            mime?.substringBefore(';')?.trim().equals("application/x-bittorrent", ignoreCase = true)

    /**
     * The trackers the engine can use. It refuses a whole list containing anything else, and many torrents also list
     * WebTorrent (wss://) trackers, so those are left out instead of failing the download.
     */
    fun usableTrackers(trackers: List<String>): List<String> =
        trackers.filter { (it.startsWith("https://") || it.startsWith("http://") || it.startsWith("udp://")) && it.length <= 4096 }.take(128)

    /** Peers and trackers so far, so a slow lookup shows what it's waiting for. */
    private fun lookupStatus(snap: JSONObject): String {
        val listed = snap.optJSONArray("tracker_status") ?: JSONArray()
        val trackers = (0 until listed.length()).map { listed.getJSONObject(it) }.filter { usableTrackers(listOf(it.optString("url"))).isNotEmpty() }
        val problem = trackers.firstNotNullOfOrNull { it.optString("message").ifEmpty { null } }
        return "Peers: ${snap.optInt("peers")} · Trackers answering: ${trackers.count { it.optBoolean("working") }} of ${trackers.size}" +
            if (problem != null) " · $problem" else ""
    }

    /** [magnet] with [extra] trackers added (as tr= parameters) for the lookup. */
    fun withTrackers(magnet: String, extra: List<String>): String {
        val have = Magnets.trackers(magnet).toSet()
        return magnet + extra.filter { it !in have }.joinToString("") { "&tr=" + java.net.URLEncoder.encode(it, "UTF-8") }
    }

    /**
     * The torrent's name and files; never downloads its content. Runs in the app's shared engine session, so the DHT
     * table from earlier lookups helps. [extraTrackers] help a magnet with few or dead trackers find peers sooner; they
     * are not kept as the torrent's own. [cancelled] stops a slow magnet lookup; [onStatus] reports how it's going.
     */
    fun load(
        context: Context, source: String, extraTrackers: List<String> = emptyList(),
        cancelled: () -> Boolean = { false }, onStatus: (String) -> Unit = {},
    ): TorrentInfo {
        val s = source.trim()
        val magnet = s.startsWith("magnet:?", ignoreCase = true)
        val metainfo = if (magnet) "" else try {
            Base64.encodeToString(read(context, s), Base64.NO_WRAP)
        } catch (r: MagnetRedirect) {
            return load(context, r.magnet, extraTrackers, cancelled, onStatus)
        }
        val lookup = if (magnet && extraTrackers.isNotEmpty()) withTrackers(s, extraTrackers) else s
        val id = "preview_" + UUID.randomUUID().toString().replace("-", "")
        TorrentEngine.previewStarted()
        try {
            var snap = try {
                TorrentEngine.call(JSONObject().put("action", "add").put("id", id).put("preview", true)
                    .put("source", if (magnet) lookup else "").put("metainfo", metainfo))
            } catch (e: IOException) {
                // The same torrent is already running or seeding in this session.
                if (e.message?.contains("already", ignoreCase = true) == true) throw IOException("This torrent is already in your downloads.")
                throw e
            }
            val deadline = System.currentTimeMillis() + 100_000
            while (snap.optString("state") != "preview") {
                if (cancelled()) throw IOException("Cancelled.")
                if (snap.optString("state") == "failed") throw IOException(snap.optString("error"))
                if (System.currentTimeMillis() > deadline) throw IOException("Couldn't find the torrent's files. Check the link or try again later. (${lookupStatus(snap)})")
                Thread.sleep(250)
                snap = TorrentEngine.call(JSONObject().put("action", "status").put("id", id))
                onStatus(lookupStatus(snap))
            }
            val info = TorrentInfo.fromSnapshot(if (magnet) s else "", snap)
            if (!magnet) return info
            val own = Magnets.trackers(s).toSet()
            return info.copy(trackers = info.trackers.filter { it in own || it !in extraTrackers })
        } finally {
            runCatching { TorrentEngine.call(JSONObject().put("action", "remove").put("id", id)) }
            File(TorrentEngine.stateDir, "preview-$id").deleteRecursively()
            TorrentEngine.previewEnded()
        }
    }

    private fun read(context: Context, source: String): ByteArray {
        val input: InputStream = when {
            source.startsWith("content://") || source.startsWith("file://") ->
                context.contentResolver.openInputStream(Uri.parse(source)) ?: throw IOException("Can't open the .torrent file.")
            source.startsWith("https://", true) || source.startsWith("http://", true) -> openWeb(context, source)
            else -> File(source).inputStream()
        }
        input.use {
            val bytes = it.readNBytesCompat(MAX_METADATA + 1)
            if (bytes.size > MAX_METADATA) throw IOException("This .torrent file is too large.")
            if (bytes.isEmpty() || bytes[0] != 'd'.code.toByte()) throw IOException("This isn't a .torrent file.")
            return bytes
        }
    }

    /**
     * Fetches a .torrent the way the built-in browser would, so links on sites you're signed in to work. Redirects are
     * followed here because Android won't cross between http and https, and so each site only gets its own cookies.
     */
    private fun openWeb(context: Context, source: String): InputStream {
        var url = URL(source)
        repeat(6) {
            val c = url.openConnection() as HttpURLConnection
            c.connectTimeout = 20_000; c.readTimeout = 30_000; c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", android.webkit.WebSettings.getDefaultUserAgent(context))
            android.webkit.CookieManager.getInstance().getCookie(url.toString())?.let { c.setRequestProperty("Cookie", it) }
            when (val code = c.responseCode) {
                in 200..299 -> return c.inputStream
                301, 302, 303, 307, 308 -> {
                    val next = c.getHeaderField("Location") ?: throw IOException("The torrent link answered $code.")
                    // Some sites redirect a .torrent link to its magnet link.
                    if (next.startsWith("magnet:", true)) throw MagnetRedirect(next)
                    url = URL(url, next)
                    if (url.protocol != "http" && url.protocol != "https") throw IOException("The torrent link redirected somewhere unsupported.")
                }
                else -> throw IOException("The torrent link answered $code.")
            }
        }
        throw IOException("The torrent link redirected too many times.")
    }

    /** A .torrent link that redirected to a magnet link: the add window opens the magnet instead. */
    class MagnetRedirect(val magnet: String) : IOException("The link leads to a magnet link.")

    private fun InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16384)
        while (out.size() < limit) {
            val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
}

/** What a running torrent reports to the download list. Called from the engine's watcher thread. */
interface TorrentListener {
    /** Downloading: the engine's latest snapshot. */
    fun progress(snap: JSONObject)
    /** Every selected file was downloaded and checked; [folder] holds them under the torrent's own paths. */
    fun finished(folder: File, files: List<TorrentFileInfo>, seeding: Boolean)
    /** Finished and sharing: the engine's latest snapshot. */
    fun seeding(snap: JSONObject)
    /** Not sharing any more (the ratio or time limit was reached, or seeding is off). */
    fun seedingEnded()
    fun failed(message: String)
}

/**
 * Downloads one torrent in the shared engine session. Pausing keeps it in the session with a checkpoint; after the
 * session closed, the next start adds it again from that checkpoint (pieces are checked again if it's missing).
 * With seeding on, a finished torrent keeps sharing from the app's storage until the limits in the settings.
 *
 * [seedOnly] starts a finished torrent seeding again (after the app restarted): its files were already saved.
 */
class TorrentJob(
    private val context: Context,
    downloadId: Long,
    private val info: TorrentInfo,
    private val folder: File,
    /** Where versions before the shared session kept this torrent's checkpoint. */
    private val legacyState: File?,
    private val settings: Settings,
    private val seedOnly: Boolean,
    private val listener: TorrentListener,
) : Job {
    val id = TorrentEngine.jobId(downloadId)
    @Volatile private var stopped = false
    @Volatile private var finished = seedOnly

    override fun start() {
        Thread({ setup() }, "htorrent-torrent-start").start()
    }

    private fun request(action: String) = JSONObject().put("action", action).put("id", id)

    /** Everything the engine needs to run this torrent, from its own choices and the current settings. */
    private fun options(r: JSONObject): JSONObject = r
        .put("priorities", JSONArray(info.priorities))
        .put("trackers", JSONArray(Trackers.forTorrent(context, settings, info)))
        .put("seed", seedOnly || settings.torrentSeed)
        .put("ratio_limit", settings.torrentSeedRatio.toDouble())
        .put("seed_seconds", (settings.torrentSeedMinutes * 60).coerceAtLeast(0))
        .put("download_limit", kb(info.downloadLimitKB))
        .put("upload_limit", kb(info.uploadLimitKB))
        .put("max_connections", settings.torrentConnections)
        .put("max_uploads", 8)
        .put("sequential", info.sequential)

    private fun setup() {
        try {
            folder.mkdirs()
            TorrentEngine.use { s ->
                if (TorrentEngine.has(id)) s.call(options(request("configure")))
                else {
                    migrateCheckpoint()
                    s.call(options(request("add").put("preview", false).put("source", info.source)
                        .put("metainfo", info.metainfo).put("destination", folder.canonicalPath)))
                }
                if (!stopped) s.call(request("resume"))
            }
            if (!stopped) TorrentEngine.watch(id, ::onSnapshot)
        } catch (e: Exception) {
            if (!stopped) { stopped = true; listener.failed(e.message ?: "The torrent failed.") }
        }
    }

    /** Versions before the shared session kept one engine folder per torrent: carry its checkpoint over once. */
    private fun migrateCheckpoint() {
        val old = legacyState?.let { File(it, "torrent-payload.resume") }?.takeIf { it.exists() } ?: return
        val target = File(TorrentEngine.stateDir, "torrent-$id.resume")
        TorrentEngine.stateDir.mkdirs()
        if (!target.exists()) runCatching { old.copyTo(target) }
        legacyState.deleteRecursively()
    }

    private fun onSnapshot(snap: JSONObject) {
        if (stopped) return
        val state = snap.optString("state")
        if (state == "failed") {
            stopped = true
            TorrentEngine.unwatch(id)
            TorrentEngine.action(id, "pause")
            listener.failed(snap.optString("error").ifEmpty { "The torrent failed." })
            return
        }
        // Seeding again after a restart, but pieces are missing (files changed): stop rather than download it again unseen.
        if (seedOnly && state == "downloading" && snap.optLong("received") < snap.optLong("wanted_size")) {
            stopped = true; TorrentEngine.unwatch(id); TorrentEngine.action(id, "pause"); listener.seedingEnded(); return
        }
        if (!finished) {
            if (!snap.optBoolean("payload_complete")) { listener.progress(snap); return }
            finished = true
            listener.finished(folder, info.selectedFiles, seeding = state == "seeding")
        }
        when (state) {
            "seeding" -> listener.seeding(snap)
            // The engine stops a finished torrent itself: at once without seeding, else at the ratio or time limit.
            "complete" -> { stopped = true; TorrentEngine.unwatch(id); listener.seedingEnded() }
        }
    }

    override fun pause() {
        stopped = true
        TorrentEngine.unwatch(id)
        Thread({ TorrentEngine.action(id, "pause") }, "htorrent-torrent-pause").start()
    }

    companion object {
        fun kb(kb: Long): Int = (kb * 1024).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    }
}
