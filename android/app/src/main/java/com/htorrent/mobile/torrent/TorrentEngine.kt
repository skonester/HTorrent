// Portions adapted from Dlora (https://github.com/Amitk2108/dlora). Copyright (C) 2026 Amit Kumar and the Dlora contributors.
// Modified for HTorrent by Skonester on 2026-12-24. Licensed under GPL-3.0; see android/DLORA-NOTICE.md.
package com.htorrent.mobile.torrent

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.util.Log
import com.htorrent.mobile.data.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * One engine session for every torrent in the app (previews, downloads and seeding), instead of one per torrent:
 * the DHT table stays warm between magnet lookups, peers and connections are shared, and finished torrents can
 * keep seeding. The session opens on first use and closes after a few idle minutes to save battery.
 *
 * Running torrents are watched: once a second the engine's list is read and each watched torrent gets its snapshot.
 */
object TorrentEngine {
    private const val TAG = "HTorrent"
    private const val IDLE_CLOSE_MS = 3 * 60_000L

    private lateinit var app: Context
    private lateinit var settings: Settings
    private var session: TorrentSession? = null
    private val watchers = ConcurrentHashMap<String, (JSONObject) -> Unit>()
    private var poller: Thread? = null
    @Volatile private var lastUse = 0L
    @Volatile private var previews = 0
    private var lastListen = ""
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    val available: Boolean get() = NativeTorrent.available

    fun init(context: Context, settings: Settings) {
        if (::app.isInitialized) return
        app = context.applicationContext
        this.settings = settings
    }

    /** Where the engine keeps its checkpoints (resume data) and task manifests. */
    val stateDir: File get() = File(app.filesDir, "torrent-engine")

    /** The engine task for a download in the list. */
    fun jobId(downloadId: Long) = "t$downloadId"

    /** Runs [block] with the session, opening it if needed. Holding the lock keeps the idle close from racing a start. */
    @Synchronized fun <T> use(block: (TorrentSession) -> T): T {
        lastUse = System.currentTimeMillis()
        return block(open())
    }

    fun call(request: JSONObject): JSONObject = use { it.call(request) }

    /** Runs [block] only if the session is open: pausing or changing a torrent never starts the engine just for that. */
    @Synchronized fun <T> ifOpen(block: (TorrentSession) -> T): T? = session?.let(block)

    /** Changes a task in the open session (limits, trackers, files, sequential); a task that isn't there reads them when it starts. */
    fun configure(id: String, changes: JSONObject) {
        runCatching { ifOpen { s -> if (has(id)) s.call(changes.put("action", "configure").put("id", id)) } }
            .onFailure { Log.w(TAG, "torrent $id not changed: ${it.message}") }
    }

    /** recheck, reannounce or pause for a task in the open session. False when it isn't running. */
    fun action(id: String, action: String): Boolean =
        runCatching { ifOpen { s -> s.call(JSONObject().put("action", action).put("id", id)) } != null }.getOrDefault(false)

    /** Takes a task out of the engine for good: its checkpoint and manifest go too. Its files stay. */
    fun forget(id: String) {
        unwatch(id)
        runCatching { ifOpen { s -> if (has(id)) s.call(JSONObject().put("action", "remove").put("id", id)) } }
        File(stateDir, "torrent-$id.resume").delete()
        File(stateDir, "torrent-$id.json").delete()
    }

    /** True when the engine has this task (running, paused or seeding) in the open session. */
    @Synchronized fun has(id: String): Boolean =
        session?.let { s -> runCatching { s.call(JSONObject().put("action", "status").put("id", id)) }.isSuccess } ?: false

    /** The task's latest snapshot, or null when the session is closed or the task isn't in it. */
    fun snapshot(id: String): JSONObject? = synchronized(this) { session }?.let { s ->
        runCatching { s.call(JSONObject().put("action", "status").put("id", id)) }.getOrNull()
    }

    /** The connected peers of a task (at most 300), or an empty list. */
    fun peers(id: String): JSONArray = synchronized(this) { session }?.let { s ->
        runCatching { s.call(JSONObject().put("action", "peers").put("id", id)).optJSONArray("peers") }.getOrNull()
    } ?: JSONArray()

    fun watch(id: String, onSnapshot: (JSONObject) -> Unit) {
        watchers[id] = onSnapshot
        startPoller()
    }

    fun unwatch(id: String) { watchers.remove(id) }

    /** A metadata preview is running: don't close the session under it. */
    @Synchronized fun previewStarted() { previews++; lastUse = System.currentTimeMillis(); startPoller() }
    @Synchronized fun previewEnded() { previews = (previews - 1).coerceAtLeast(0); lastUse = System.currentTimeMillis() }

    private fun open(): TorrentSession {
        session?.let { return it }
        lastListen = listenInterfaces()
        Log.i(TAG, "torrent engine listening on $lastListen")
        val config = JSONObject()
            .put("dht", settings.torrentDht)
            .put("listen", lastListen)
            .put("encryption", settings.torrentEncryption)
            .put("port_forwarding", settings.torrentPortForwarding)
        val s = TorrentSession(stateDir, config)
        session = s
        runCatching { s.call(limits()) }
        if (settings.torrentIpFilterUrl.isNotBlank()) blockIps(s)
        watchNetwork()
        Trackers.refresh(app, settings)
        IpFilter.refresh(app, settings)
        startPoller()
        return s
    }

    private fun blockIps(s: TorrentSession) {
        runCatching { s.call(IpFilter.request(app)) }
            .onSuccess { Log.i(TAG, "IP blocklist: ${it.optInt("blocked")} ranges") }
            .onFailure { Log.w(TAG, "IP blocklist not applied: ${it.message}") }
    }

    /** The IP blocklist changed (or was removed): the open session gets it now, a closed one when it opens. */
    @Synchronized fun applyIpFilter() { session?.let(::blockIps) }

    private fun limits() = JSONObject().put("action", "settings")
        .put("download_limit", (settings.speedLimitKB * 1024).coerceIn(0, Int.MAX_VALUE.toLong()))
        .put("upload_limit", (settings.torrentUploadLimitKB * 1024).coerceIn(0, Int.MAX_VALUE.toLong()))

    /** The torrent settings changed: apply them to the open session right away (a closed one reads them when it opens). */
    @Synchronized fun applySettings() {
        val s = session ?: return
        runCatching {
            s.call(limits().put("dht", settings.torrentDht).put("encryption", settings.torrentEncryption)
                .put("port_forwarding", settings.torrentPortForwarding))
        }.onFailure { Log.w(TAG, "torrent settings not applied: ${it.message}") }
    }

    // The poller clears [poller] in the same locked step in which it decides to stop, so a session opened right
    // then always starts a new one.
    private fun startPoller() = synchronized(this) {
        if (poller != null) return@synchronized
        poller = Thread({
            try { poll() } finally { synchronized(this) { if (poller === Thread.currentThread()) poller = null } }
        }, "htorrent-torrents").apply { isDaemon = true; start() }
    }

    private fun poll() {
        while (true) {
            try { Thread.sleep(1000) } catch (_: InterruptedException) { return }
            val s = synchronized(this) { session ?: run { poller = null; null } } ?: return
            if (watchers.isEmpty()) {
                // Nothing running or seeding: close the session after a while (paused tasks keep their checkpoints).
                val closed = synchronized(this) {
                    if (watchers.isEmpty() && previews == 0 && System.currentTimeMillis() - lastUse > IDLE_CLOSE_MS) { close(); poller = null; true } else false
                }
                if (closed) return
                continue
            }
            lastUse = System.currentTimeMillis()
            val jobs = runCatching { s.call(JSONObject().put("action", "list")).optJSONArray("jobs") }.getOrNull() ?: continue
            for (i in 0 until jobs.length()) {
                val job = jobs.optJSONObject(i) ?: continue
                watchers[job.optString("id")]?.let { cb -> runCatching { cb(job) }.onFailure { Log.w(TAG, "torrent update failed", it) } }
            }
        }
    }

    /** Saves every checkpoint and closes the session. */
    @Synchronized fun close() {
        val s = session ?: return
        runCatching { s.call(JSONObject().put("action", "flush")) }
        s.close()
        session = null
        networkCallback?.let { cb -> runCatching { app.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } }
        networkCallback = null
        Log.i(TAG, "torrent engine closed")
    }

    /**
     * Where the session listens. Since Android 11 apps may not list network interfaces the way libtorrent does,
     * so "0.0.0.0" can leave it without a usable socket (no peers, every tracker skipped). The phone's own addresses
     * on its current networks work; "0.0.0.0" stays as the fallback. (Found by Dlora, whose torrent code does the same.)
     */
    private fun listenInterfaces(): String {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val addresses = runCatching {
            @Suppress("DEPRECATION")
            cm.allNetworks.mapNotNull { cm.getLinkProperties(it) }.flatMap { it.linkAddresses }.map { it.address }
        }.getOrDefault(emptyList())
        return listenString(addresses, settings.torrentPort)
    }

    /** A new Wi-Fi or mobile address: listen on it, or torrents stop the moment the phone changes network. */
    private fun watchNetwork() {
        if (networkCallback != null) return
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = relisten()
            override fun onLost(network: Network) = relisten()
        }
        runCatching { cm.registerDefaultNetworkCallback(callback) }.onSuccess { networkCallback = callback }
    }

    private fun relisten() = synchronized(this) {
        val s = session ?: return@synchronized
        val now = listenInterfaces()
        if (now == lastListen) return@synchronized
        lastListen = now
        Log.i(TAG, "torrent engine listening on $now")
        runCatching { s.call(JSONObject().put("action", "settings").put("listen", now)) }
            .onFailure { Log.w(TAG, "could not listen on $now: ${it.message}") }
    }

    /** libtorrent's listen_interfaces for these addresses (pure, unit-tested). */
    fun listenString(addresses: List<InetAddress>, port: Int): String {
        val usable = addresses.filter { !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isAnyLocalAddress && !it.isMulticastAddress }
        val list = usable.map { if (it is Inet6Address) "[${it.hostAddress?.substringBefore('%')}]:$port" else "${it.hostAddress}:$port" }.distinct()
        return list.joinToString(",").ifEmpty { "0.0.0.0:$port,[::]:$port" }
    }
}

/** Extra trackers for public torrents: well-known public ones, plus a list the user can point to. */
object Trackers {
    /** The commonly working public trackers (the same list as the desktop app's search). */
    val PUBLIC = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://open.demonii.com:1337/announce",
        "udp://explodie.org:6969/announce",
        "udp://tracker.openbittorrent.com:6969/announce",
    )
    private const val MAX_LIST = 512 * 1024

    private fun listFile(context: Context) = File(context.filesDir, "tracker-list.txt")

    fun listed(context: Context): List<String> =
        runCatching { listFile(context).takeIf { it.exists() }?.readLines() }.getOrNull().orEmpty().let(::parse)

    /** Tracker addresses in a text (one per line; blank lines and comments are skipped). */
    fun parse(lines: List<String>): List<String> = lines.map { it.trim() }.filter { it.contains("://") && !it.startsWith("#") }.distinct()

    /**
     * The trackers a torrent runs with: its own first, then (for public torrents, when the setting is on) the public
     * ones and the user's list. Only what the engine accepts (http, https, udp; at most 128).
     */
    fun combine(own: List<String>, isPrivate: Boolean, addPublic: Boolean, listed: List<String>): List<String> {
        val extra = if (isPrivate || !addPublic) emptyList() else PUBLIC + listed
        return TorrentPreview.usableTrackers((own + extra).map { it.trim() }.distinct())
    }

    fun forTorrent(context: Context, settings: Settings, info: TorrentInfo): List<String> =
        combine(info.trackers, info.isPrivate, settings.torrentPublicTrackers, if (settings.torrentPublicTrackers) listed(context) else emptyList())

    /** Fetches the user's tracker list again when it is more than a day old (in the background). */
    fun refresh(context: Context, settings: Settings, force: Boolean = false) {
        val url = settings.torrentTrackerListUrl
        val file = listFile(context)
        if (!url.startsWith("https://", true) && !url.startsWith("http://", true)) { file.delete(); return }
        if (!force && file.exists() && System.currentTimeMillis() - file.lastModified() < 24 * 3600_000L) return
        Thread({
            runCatching {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 15_000; c.readTimeout = 20_000
                try {
                    if (c.responseCode !in 200..299) return@runCatching
                    val text = c.inputStream.use { String(it.readNBytesCompat(MAX_LIST)) }
                    file.writeText(parse(text.lines()).joinToString("\n"))
                } finally { c.disconnect() }
            }
        }, "htorrent-tracker-list").apply { isDaemon = true }.start()
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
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

/** Reading magnet links without the engine. */
object Magnets {
    /** A magnet link's info-hash as lower-case hex (magnets carry it as 40 hex or 32 base32 characters), or null. */
    fun infoHash(magnet: String?): String? {
        if (magnet == null || !magnet.startsWith("magnet:", true)) return null
        Regex("(?i)xt=urn:btmh:1220([0-9a-f]{64})").find(magnet)?.let { return it.groupValues[1].lowercase() }
        val v = Regex("(?i)xt=urn:btih:([a-z0-9]+)").find(magnet)?.groupValues?.get(1) ?: return null
        return when (v.length) {
            40 -> v.lowercase().takeIf { s -> s.all { it in "0123456789abcdef" } }
            32 -> base32ToHex(v.uppercase())
            else -> null
        }
    }

    /** The trackers (tr=) named in a magnet link. */
    fun trackers(magnet: String): List<String> =
        magnet.substringAfter('?', "").split('&').filter { it.startsWith("tr=", true) }
            .mapNotNull { runCatching { java.net.URLDecoder.decode(it.substring(3), "UTF-8") }.getOrNull() }.filter { it.contains("://") }

    private fun base32ToHex(s: String): String? {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        var bits = 0L; var count = 0
        val out = StringBuilder()
        for (c in s) {
            val v = alphabet.indexOf(c).takeIf { it >= 0 } ?: return null
            bits = (bits shl 5) or v.toLong(); count += 5
            while (count >= 4) { count -= 4; out.append("0123456789abcdef"[((bits shr count) and 15).toInt()]) }
        }
        return out.toString().takeIf { it.length == 40 }
    }
}
