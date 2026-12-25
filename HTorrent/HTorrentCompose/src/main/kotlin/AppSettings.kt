import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Properties

internal data class AppSettings(
    val downloadPath: String,
    val downloadLimitKiB: Long = 0,
    val uploadLimitKiB: Long = 0,
    val startNewTorrents: Boolean = true,
    val resumeOnLaunch: Boolean = true,
    /** The incoming peer port: picked at random once, then kept so router forwarding keeps working. 0 = random each launch. */
    val listenPort: Int = 0,
    /** Stop seeding a finished torrent at this upload ratio; 0 = keep seeding. */
    val seedRatio: Double = 0.0,
    /** Stop seeding after this many minutes; 0 = keep seeding. */
    val seedMinutes: Int = 0,
    /** Public torrents also announce to well-known public trackers (never private ones). */
    val publicTrackers: Boolean = true,
    /** A plain-text tracker list fetched once a day and added like the public trackers; blank = none. */
    val trackerListUrl: String = "",
    /** An IP blocklist (P2P, eMule .dat or CIDR; plain, gzip or zip) fetched once a week; blank = none. */
    val ipFilterUrl: String = "",
    /** New .torrent files saved in this folder are added by themselves; blank = off. */
    val watchFolder: String = "",
)

internal class SettingsStore(private val file: Path) {
    fun load(defaultDownloadPath: Path): AppSettings {
        val properties = Properties()
        if (Files.exists(file)) runCatching { Files.newInputStream(file).use(properties::load) }
        val path = properties.getProperty("downloadPath")?.takeIf { it.isNotBlank() }
            ?.takeIf { runCatching { Path.of(it) }.isSuccess } ?: defaultDownloadPath.toString()
        fun limit(key: String) = properties.getProperty(key)?.toLongOrNull()?.takeIf { it in 0..1_000_000_000 } ?: 0
        fun flag(key: String, default: Boolean = true) = properties.getProperty(key)?.toBooleanStrictOrNull() ?: default
        fun web(key: String) = properties.getProperty(key)?.trim()?.takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) } ?: ""
        val port = properties.getProperty("listenPort")?.toIntOrNull()?.takeIf { it == 0 || it in 1024..65535 }
            ?: (20000 + java.util.Random().nextInt(40000))
        return AppSettings(path, limit("downloadLimitKiB"), limit("uploadLimitKiB"),
            flag("startNewTorrents"), flag("resumeOnLaunch"), port,
            properties.getProperty("seedRatio")?.toDoubleOrNull()?.takeIf { it in 0.0..1000.0 } ?: 0.0,
            properties.getProperty("seedMinutes")?.toIntOrNull()?.takeIf { it in 0..525_600 } ?: 0,
            flag("publicTrackers"), web("trackerListUrl"), web("ipFilterUrl"),
            properties.getProperty("watchFolder")?.trim()?.takeIf { it.isNotEmpty() && runCatching { Path.of(it) }.isSuccess } ?: "")
    }

    fun save(settings: AppSettings) {
        val properties = Properties().apply {
            setProperty("downloadPath", settings.downloadPath)
            setProperty("downloadLimitKiB", settings.downloadLimitKiB.toString())
            setProperty("uploadLimitKiB", settings.uploadLimitKiB.toString())
            setProperty("startNewTorrents", settings.startNewTorrents.toString())
            setProperty("resumeOnLaunch", settings.resumeOnLaunch.toString())
            setProperty("listenPort", settings.listenPort.toString())
            setProperty("seedRatio", settings.seedRatio.toString())
            setProperty("seedMinutes", settings.seedMinutes.toString())
            setProperty("publicTrackers", settings.publicTrackers.toString())
            setProperty("trackerListUrl", settings.trackerListUrl)
            setProperty("ipFilterUrl", settings.ipFilterUrl)
            setProperty("watchFolder", settings.watchFolder)
        }
        Files.createDirectories(file.parent)
        val temporary = Files.createTempFile(file.parent, "settings", ".tmp")
        try {
            Files.newOutputStream(temporary).use { properties.store(it, "HTorrent settings") }
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}
