import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/** Where HTorrent keeps its settings, torrent list and logs: `%APPDATA%\HTorrent`. */
internal object DataFolder {
    /** Smoke tests point HTORRENT_HOME at a folder of their own. */
    private val trial = System.getenv("HTORRENT_HOME")?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
    val home: Path = trial ?: Path.of(System.getProperty("user.home"))
    val path: Path = (System.getenv("APPDATA")?.takeIf { trial == null && it.isNotBlank() }?.let { Path.of(it) }
        ?: home.resolve("AppData").resolve("Roaming")).resolve("HTorrent")
    /** Used up to 2.0.0. */
    val old: Path = home.resolve(".htorrent")

    /** Moves the folder of an older version to its new place, unless there is something there already. */
    fun adopt(from: Path, to: Path) {
        if (!Files.isDirectory(from)) return
        if (Files.exists(to) && Files.list(to).use { it.findAny().isPresent }) return
        val lock = from.resolve("instance.lock")
        if (Files.exists(lock)) FileChannel.open(lock, StandardOpenOption.WRITE).use { channel ->
            val held = channel.tryLock() ?: error("An older HTorrent is still running. Close it, then open HTorrent again.")
            held.release()
        }
        Files.createDirectories(to.parent)
        Files.deleteIfExists(to)
        if (runCatching { Files.move(from, to) }.isSuccess) return
        // On another drive: a copy that is complete before it gets the final name. The old folder stays.
        val part = to.resolveSibling("${to.fileName}.part")
        try {
            part.toFile().deleteRecursively()
            check(from.toFile().copyRecursively(part.toFile(), overwrite = true))
            Files.move(part, to)
        } catch (error: Exception) {
            part.toFile().deleteRecursively()
            throw IllegalStateException("Could not move HTorrent's settings from $from to $to: ${error.message}", error)
        }
    }
}
