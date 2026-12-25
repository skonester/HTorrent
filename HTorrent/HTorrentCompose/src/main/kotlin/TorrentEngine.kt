// Portions adapted from Dlora (https://github.com/Amitk2108/dlora). Copyright (C) 2026 Amit Kumar and the Dlora contributors.
// Modified for HTorrent by Skonester on 2026-12-24. Licensed under GPL-3.0; see android/DLORA-NOTICE.md.
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.htorrent.engine.HttpApi
import com.htorrent.engine.IpBlocklist
import com.htorrent.engine.Session
import com.htorrent.engine.TorrentSnapshot
import com.htorrent.engine.TorrentStatus
import com.htorrent.engine.Trackers
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

internal data class TorrentRow(val id: String, val name: String, val progress: Double = 0.0,
    val downSpeed: Long = 0, val upSpeed: Long = 0, val status: String = "Queued", val peers: Int = 0,
    val downloaded: Long = 0, val uploaded: Long = 0, val output: String = "", val ratio: Double = 0.0, val seededSeconds: Long = 0)
internal data class TorrentFileDetail(val index: Int, val path: String, val size: Long, val selected: Boolean)
/** A tracker and how its last announce went (empty until it was asked). */
internal data class TrackerDetail(val url: String, val status: String, val extra: Boolean)
internal data class TorrentDetail(val id: String, val files: List<TorrentFileDetail>,
    val trackers: List<TrackerDetail>, val peers: List<String>, val metadataReady: Boolean, val isPrivate: Boolean = false)

internal class TorrentEngine(initialDownloadPath: Path) : AutoCloseable {
    private val itemsState = mutableStateListOf<TorrentRow>()
    val items: List<TorrentRow> get() = itemsState
    private val home = Path.of(System.getProperty("user.home"), ".htorrent")
    private val settingsStore = SettingsStore(home.resolve("settings.properties"))
    var settings by mutableStateOf(settingsStore.load(initialDownloadPath)); private set
    var downloadPath by mutableStateOf(settings.downloadPath); private set
    var engineStatus by mutableStateOf("Starting engine"); private set
    var detail by mutableStateOf<TorrentDetail?>(null); private set
    /** What the tracker list and the blocklist hold, for the Settings window. */
    var listStatus by mutableStateOf(""); private set
    private val worker = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "htorrent-ui-bridge").apply { isDaemon = true } }
    // Fetching lists can take a while: never on the worker that serves the window.
    private val fetcher = Executors.newSingleThreadExecutor { task -> Thread(task, "htorrent-lists").apply { isDaemon = true } }
    private var session: Session? = null
    private var api: HttpApi? = null
    private val player = StreamPlayer()
    private var last = emptyMap<String, TorrentSnapshot>()
    private var lastTime = System.nanoTime()
    private val started = AtomicBoolean(false)
    @Volatile private var inspectedId: String? = null
    @Volatile private var closed = false
    private val trackerListFile = home.resolve("tracker-list.txt")
    private val blocklistFile = home.resolve("ipfilter.txt")
    private val watchSeenFile = home.resolve("watch-seen.txt")
    @Volatile private var listed = emptyList<String>()
    /** A short message for the status bar (copied, fetch failed...), shown for a few seconds over the engine line. */
    @Volatile private var notice: Pair<String, Long>? = null
    private fun notice(text: String) { notice = text to System.currentTimeMillis() + 6000; SwingUtilities.invokeLater { engineStatus = text } }

    /** Called after Compose applies the snapshot that created this engine's observable state. */
    fun start() {
        if (closed || !started.compareAndSet(false, true)) return
        worker.execute {
            try {
                Files.createDirectories(Path.of(downloadPath))
                // Keep the port picked on first launch (the store makes one up when the file has none).
                runCatching { settingsStore.save(settings) }
                session = Session(home.resolve("session"), settings.listenPort)
                listed = readTrackerList()
                apply(session!!, settings)
                session!!.restore(startRunning = settings.resumeOnLaunch)
                api = HttpApi(session!!, { Path.of(downloadPath) })
                fetcher.execute { loadBlocklist() }
            } catch (e: Exception) { showError(e) }
        }
        worker.scheduleWithFixedDelay({
            if (!closed) runCatching { refresh() }.onFailure {
                CrashLog.record("torrent refresh", it)
                SwingUtilities.invokeLater { engineStatus = "Error refreshing torrents: ${it.message ?: it.javaClass.simpleName}" }
            }
        }, 0, 1, TimeUnit.SECONDS)
        worker.scheduleWithFixedDelay({ if (!closed) runCatching { scanWatchFolder() }.onFailure { CrashLog.record("watch folder", it) } }, 5, 30, TimeUnit.SECONDS)
        // The tracker list once a day and the blocklist once a week, checked hourly.
        worker.scheduleWithFixedDelay({ if (!closed) refreshLists(force = false) }, 20, 3600, TimeUnit.SECONDS)
    }

    private fun apply(active: Session, value: AppSettings) {
        active.downloadLimiter.bytesPerSecond = value.downloadLimitKiB * 1024
        active.uploadLimiter.bytesPerSecond = value.uploadLimitKiB * 1024
        active.seedRatio = value.seedRatio
        active.seedMinutes = value.seedMinutes
        active.extraTrackers = if (value.publicTrackers) (Trackers.PUBLIC + listed).distinct() else emptyList()
    }

    fun setDownloadPath(path: Path) {
        updateSettings(settings.copy(downloadPath = path.toAbsolutePath().normalize().toString()))
    }
    fun updateSettings(value: AppSettings) = perform { active ->
        val path = Path.of(value.downloadPath).toAbsolutePath().normalize()
        require(value.downloadLimitKiB in 0..1_000_000_000 && value.uploadLimitKiB in 0..1_000_000_000)
        Files.createDirectories(path)
        val saved = value.copy(downloadPath = path.toString())
        val before = settings
        settingsStore.save(saved)
        apply(active, saved)
        SwingUtilities.invokeLater { settings = saved; downloadPath = saved.downloadPath }
        if (saved.trackerListUrl != before.trackerListUrl || saved.ipFilterUrl != before.ipFilterUrl) refreshLists(force = true, value = saved)
        if (saved.listenPort != before.listenPort) notice("The new port is used after HTorrent restarts")
    }

    // ---- Tracker list and blocklist ----

    private fun readTrackerList(): List<String> = runCatching { if (Files.exists(trackerListFile)) Trackers.parseList(Files.readString(trackerListFile)) else emptyList() }.getOrDefault(emptyList())

    private fun loadBlocklist() {
        val active = session ?: return
        val list = if (settings.ipFilterUrl.isBlank()) IpBlocklist.EMPTY else runCatching { IpBlocklist.load(blocklistFile) }.getOrDefault(IpBlocklist.EMPTY)
        active.blocklist = list
        updateListStatus()
    }

    private fun updateListStatus() {
        val text = listOfNotNull(
            if (settings.publicTrackers) "${(Trackers.PUBLIC + listed).distinct().size} extra trackers for public torrents" else null,
            session?.blocklist?.size?.takeIf { it > 0 }?.let { "$it blocked address ranges" },
        ).joinToString(" · ")
        SwingUtilities.invokeLater { listStatus = text }
    }

    /** Fetches the tracker list (daily) and the blocklist (weekly) when due, or now when [force] is set. */
    private fun refreshLists(force: Boolean, value: AppSettings = settings) {
        if (closed) return
        fetcher.execute {
            val day = 24 * 3600_000L
            fun stale(file: Path, age: Long) = force || !Files.exists(file) || System.currentTimeMillis() - Files.getLastModifiedTime(file).toMillis() > age
            try {
                if (value.trackerListUrl.isBlank()) Files.deleteIfExists(trackerListFile)
                else if (stale(trackerListFile, day)) {
                    val text = fetchText(value.trackerListUrl, 512 * 1024)
                    val parsed = Trackers.parseList(text)
                    if (parsed.isEmpty()) throw IOException("No trackers found at ${value.trackerListUrl}")
                    Files.createDirectories(home)
                    Files.writeString(trackerListFile, parsed.joinToString("\n"))
                }
                listed = readTrackerList()
                worker.execute { session?.let { apply(it, settings) }; updateListStatus() }
            } catch (e: Exception) {
                CrashLog.record("tracker list", e)
                notice("Could not fetch the tracker list: ${e.message}")
            }
            try {
                if (value.ipFilterUrl.isBlank()) Files.deleteIfExists(blocklistFile)
                else if (stale(blocklistFile, 7 * day)) IpBlocklist.download(value.ipFilterUrl, blocklistFile)
                loadBlocklist()
            } catch (e: Exception) {
                CrashLog.record("blocklist", e)
                notice("Could not fetch the IP blocklist: ${e.message}")
            }
        }
    }

    // ---- Watch folder ----

    /** Adds .torrent files that appeared in the watch folder since the last look (at most 50 at a time). */
    private fun scanWatchFolder() {
        val folder = settings.watchFolder.takeIf { it.isNotBlank() }?.let { Path.of(it) } ?: return
        if (!Files.isDirectory(folder)) return
        val seen = if (Files.exists(watchSeenFile)) Files.readAllLines(watchSeenFile).toMutableSet() else mutableSetOf()
        val fresh = Files.list(folder).use { files ->
            files.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".torrent", ignoreCase = true) }
                .map { it.toAbsolutePath().normalize() }
                .filter { "$it|${Files.getLastModifiedTime(it).toMillis()}" !in seen }.limit(50).toList()
        }
        if (fresh.isEmpty()) return
        val active = session ?: return
        val output = Path.of(downloadPath)
        for (file in fresh) {
            // A file still being written (a browser download) is left for the next look.
            if (System.currentTimeMillis() - Files.getLastModifiedTime(file).toMillis() < 3000) continue
            runCatching {
                require(Files.size(file) <= 32 * 1024 * 1024) { "Torrent file is too large" }
                active.addTorrent(Files.readAllBytes(file), output, settings.startNewTorrents)
            }.onFailure { CrashLog.record("watch folder ${file.fileName}", it) }
            seen += "$file|${Files.getLastModifiedTime(file).toMillis()}"
        }
        Files.createDirectories(home)
        Files.write(watchSeenFile, seen.toList().takeLast(5000))
    }

    // ---- Adding ----

    fun addTorrentFile(file: File) { val output = Path.of(downloadPath); val start = settings.startNewTorrents
        perform { require(file.length() <= 32 * 1024 * 1024); it.addTorrent(file.readBytes(), output, start) } }
    fun addMagnet(link: String) { val output = Path.of(downloadPath); val start = settings.startNewTorrents
        perform { it.addMagnet(link, output, start) } }

    /** A magnet link, or a web address of a .torrent file (search results from the Internet Archive and Torznab indexers). */
    fun addLink(link: String) {
        val text = link.trim()
        if (text.startsWith("magnet:", ignoreCase = true)) { addMagnet(text); return }
        val output = Path.of(downloadPath); val start = settings.startNewTorrents
        fetcher.execute {
            try {
                when (val got = fetchTorrent(text)) {
                    is String -> addMagnet(got)
                    is ByteArray -> perform { it.addTorrent(got, output, start) }
                }
            } catch (e: Exception) { showError(e) }
        }
    }

    /** The .torrent file at [url] (ByteArray), or the magnet link it redirects to (String). */
    private fun fetchTorrent(url: String): Any {
        var current = URL(url)
        repeat(6) {
            require(current.protocol == "http" || current.protocol == "https") { "Only web addresses can be added" }
            val c = current.openConnection() as HttpURLConnection
            c.connectTimeout = 15_000; c.readTimeout = 30_000; c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", com.htorrent.search.SearchHttp.USER_AGENT)
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val next = c.getHeaderField("Location") ?: throw IOException("The torrent link answered HTTP $code")
                    if (next.startsWith("magnet:", ignoreCase = true)) return next
                    current = URL(current, next)
                    return@repeat
                }
                if (code !in 200..299) throw IOException("The torrent link answered HTTP $code")
                val bytes = c.inputStream.use { it.readNBytes(32 * 1024 * 1024 + 1) }
                if (bytes.size > 32 * 1024 * 1024) throw IOException("The torrent file is too large")
                if (bytes.isEmpty() || bytes[0] != 'd'.code.toByte()) throw IOException("That link isn't a .torrent file")
                return bytes
            } finally { c.disconnect() }
        }
        throw IOException("The torrent link redirected too many times")
    }

    private fun fetchText(url: String, limit: Int): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "HTorrent/2.0")
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { String(it.readNBytes(limit), Charsets.UTF_8) }
        } finally { c.disconnect() }
    }

    // ---- Torrent actions ----

    fun startAll(): Unit = perform { it.all().forEach { torrent -> startTorrent(torrent) }; it.save() }
    fun pauseAll() = perform { it.all().forEach { torrent -> torrent.pause() }; it.save() }
    fun stopAll() = perform { it.all().forEach { torrent -> torrent.pause(stopped = true) }; it.save() }
    fun start(id: String): Unit = perform { session -> session.get(id)?.let(::startTorrent); session.save() }
    // Starting a torrent that already reached its seeding limit means: keep seeding it until it is paused.
    private fun startTorrent(torrent: com.htorrent.engine.ManagedTorrent) { torrent.ignoreSeedLimit = torrent.seedLimitReached(); torrent.start() }
    fun pause(id: String) = perform { it.get(id)?.pause(); it.save() }
    fun stop(id: String) = perform { it.get(id)?.pause(stopped = true); it.save() }
    fun remove(id: String) = perform { it.remove(id) }
    fun reannounce(id: String) = perform { it.get(id)?.reannounce() }
    fun addTrackers(id: String, text: String, done: (Int) -> Unit) = perform { session ->
        val n = session.get(id)?.addTrackers(text.split(Regex("\\s+")).filter { it.isNotBlank() }) ?: 0
        if (n > 0) session.save()
        SwingUtilities.invokeLater { done(n) }
    }
    fun copyMagnet(id: String) = perform { session ->
        val link = session.get(id)?.magnetLink() ?: return@perform
        SwingUtilities.invokeLater {
            java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(link), null)
            notice("Magnet link copied")
        }
    }
    fun openDownloadFolder(id: String) = perform { session ->
        val output = session.get(id)?.output ?: return@perform
        Files.createDirectories(output)
        java.awt.Desktop.getDesktop().open(output.toFile())
    }
    fun inspect(id: String?) {
        inspectedId = id
        if (!closed) worker.execute { session?.let(::refreshDetail) }
    }
    fun selectFile(id: String, index: Int, selected: Boolean) = perform { session ->
        val torrent = session.get(id) ?: return@perform
        val metadata = torrent.metadata ?: return@perform
        require(index in metadata.files.indices && !metadata.files[index].padding)
        val files = torrent.onlyFiles?.toMutableSet() ?: metadata.files.indices.filter { !metadata.files[it].padding }.toMutableSet()
        if (selected) files += index else files -= index
        torrent.selectFiles(files)
    }
    fun streamFile(id: String, index: Int) = perform { session ->
        val torrent = session.get(id) ?: return@perform
        val file = torrent.metadata?.files?.getOrNull(index) ?: return@perform
        require(!file.padding)
        val port = api?.port ?: error("Stream server is not ready")
        player.open("http://127.0.0.1:$port/torrents/$id/stream/$index", file.path.last())
    }
    fun recheck(id: String) = perform { it.get(id)?.recheck() }
    fun removeAll() = perform { it.all().forEach { torrent -> it.remove(torrent.id) } }
    private fun perform(action: (Session) -> Unit) {
        if (closed) return
        worker.execute {
            try { action(session ?: error("Torrent engine failed to start")); refresh() }
            catch (e: Exception) { showError(e) }
        }
    }
    private fun showError(e: Exception) = SwingUtilities.invokeLater {
        CrashLog.record("torrent engine", e)
        engineStatus = "Error: ${e.message ?: e.javaClass.simpleName}"
        javax.swing.JOptionPane.showMessageDialog(null, engineStatus, "HTorrent", javax.swing.JOptionPane.ERROR_MESSAGE)
    }
    private fun refresh() {
        val active = session ?: return
        val snapshots = active.snapshots()
        val now = System.nanoTime()
        val seconds = ((now - lastTime) / 1_000_000_000.0).coerceAtLeast(0.001)
        val rows = snapshots.map { item ->
            val previous = last[item.id]
            val running = item.status in listOf(TorrentStatus.DOWNLOADING, TorrentStatus.SEEDING, TorrentStatus.FINISHED)
            TorrentRow(item.id, item.name, item.progress,
                if (running && previous != null) ((item.downloaded - previous.downloaded).coerceAtLeast(0) / seconds).toLong() else 0,
                if (running && previous != null) ((item.uploaded - previous.uploaded).coerceAtLeast(0) / seconds).toLong() else 0,
                if (item.error != null) "Error: ${item.error}" else item.status.name.lowercase().replaceFirstChar { it.uppercase() }, item.peers,
                item.downloaded, item.uploaded, item.output, item.ratio, item.seededSeconds)
        }
        last = snapshots.associateBy { it.id }; lastTime = now
        val blocked = active.blocklist.size.takeIf { it > 0 }?.let { " | Blocklist: $it ranges" } ?: ""
        val text = "DHT: ${active.dht?.nodeCount ?: 0} nodes | Port: ${active.port}$blocked"
        val shown = notice?.takeIf { it.second > System.currentTimeMillis() }?.first ?: text
        SwingUtilities.invokeLater { if (!closed) { itemsState.clear(); itemsState.addAll(rows); engineStatus = shown } }
        refreshDetail(active)
    }
    private fun refreshDetail(active: Session) {
        val torrent = inspectedId?.let(active::get)
        val metadata = torrent?.metadata
        val selected = torrent?.onlyFiles
        val value = torrent?.let { managed ->
            val own = (managed.trackerTiers.flatten() + managed.userTrackers).distinct()
            TorrentDetail(managed.id,
                metadata?.files?.mapIndexedNotNull { index, file ->
                    if (file.padding) null else TorrentFileDetail(index, file.path.joinToString("/"), file.length, selected == null || index in selected)
                }.orEmpty(),
                managed.announceTiers().flatten().distinct().map { url -> TrackerDetail(url, managed.trackerState[url].orEmpty(), url !in own) },
                managed.connections.values.map { "${it.address.hostString}:${it.address.port}  (${it.source})" }.sorted(),
                metadata != null, metadata?.private == true)
        }
        SwingUtilities.invokeLater { if (!closed) detail = value }
    }
    override fun close() {
        closed = true
        player.close()
        fetcher.shutdownNow()
        worker.execute { api?.close(); session?.close() }
        worker.shutdown()
        worker.awaitTermination(5, TimeUnit.SECONDS)
    }
}
