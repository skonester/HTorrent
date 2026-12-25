// Android version of the desktop app's search API (HTorrent/HTorrentCompose/src/main/kotlin/com/htorrent/search/TorrentSearch.kt):
// the same models and TorrentSearch, with SearchHttp on HttpURLConnection because Android has no java.net.http.
// Json.kt and Providers.kt are unchanged copies of the desktop files; Sources.kt adds the Internet Archive and Torznab.
// Kotlin/JVM adaptation of TorrentSearch-Kotlin's search API (TorrentSearch, TorrentProvider, models).
// Copyright (c) 2020 Andrew Carlson. Licensed under MIT.
// merge() is adapted from Dlora (https://github.com/Amitk2108/dlora). Copyright (C) 2026 Amit Kumar and the Dlora contributors.
// Modified for HTorrent by Skonester on 2026-12-24. Licensed under GPL-3.0; see android/DLORA-NOTICE.md.
package com.htorrent.search

import java.io.IOException
import java.net.CookieManager
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

enum class Category { ALL, AUDIO, VIDEO, OTHER, MOVIES, XXX, GAMES, TV, MUSIC, APPS, BOOKS, ANIME }

data class TorrentQuery(
    val content: String? = null,
    val category: Category = Category.ALL,
    val imdbId: String? = null,
    val page: Int = 1,
    val limit: Int = -1,
) {
    init { require(page > 0) { "Search query page must be greater than zero." } }
}

data class TorrentDescription(
    val provider: String,
    val magnetUrl: String?,
    val title: String,
    val size: Long,
    val seeds: Int,
    val peers: Int,
    val imdbId: String? = null,
    val infoUrl: String? = null,
    val hash: String?,
    /** A .torrent address, for sources that give one instead of a magnet link (the Internet Archive, some Torznab indexers). */
    val torrentUrl: String? = null,
    /** When the source published it (milliseconds), when it says. */
    val date: Long? = null,
    /** Internet Archive: how many times the item was downloaded (it has no seed count; the archive seeds itself). */
    val downloads: Long? = null,
) {
    val isResolved: Boolean get() = !magnetUrl.isNullOrBlank() || !torrentUrl.isNullOrBlank()
    /** What to open in the Add Torrent window. */
    val link: String? get() = magnetUrl?.takeIf { it.isNotBlank() } ?: torrentUrl?.takeIf { it.isNotBlank() }
}

sealed class ProviderResult {
    abstract val providerName: String
    data class Success(
        override val providerName: String,
        val torrents: List<TorrentDescription>,
        val page: Int = 1,
        val pageSize: Int = torrents.size,
        val totalTorrents: Int = torrents.size,
        val requiresResolution: Boolean = false,
    ) : ProviderResult() {
        val hasMoreResults: Boolean get() = totalTorrents > 0 && page * pageSize < totalTorrents
    }
    data class Error(override val providerName: String, val message: String) : ProviderResult()
}

interface TorrentProvider {
    val name: String
    /** Provider category ids; a query in a category missing here skips this provider. */
    val categories: Map<Category, String>
    val enabledByDefault: Boolean get() = true
    /** Short hint shown next to the provider toggle. */
    val note: String get() = ""
    /** False when the query lacks what this provider needs (text or an IMDb id). */
    fun supports(query: TorrentQuery): Boolean
    fun search(query: TorrentQuery): ProviderResult
    /** Fetch the magnet link for results from providers that only list info pages. */
    fun resolve(torrent: TorrentDescription): TorrentDescription = torrent
}

class HttpStatusException(val status: Int, url: String) : IOException("HTTP $status from ${URI(url).host}")

/** GET requests for the providers: redirects followed (also between http and https), cookies kept per search session. */
class SearchHttp(private val userAgent: String = USER_AGENT) {
    private val cookies = CookieManager()

    fun get(url: String): String {
        var current = url
        repeat(6) {
            val uri = URI(current)
            val c = URL(current).openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 10_000; c.readTimeout = 20_000
                c.setRequestProperty("User-Agent", userAgent)
                c.setRequestProperty("Accept", "application/json, application/xml, text/html;q=0.9, */*;q=0.8")
                synchronized(cookies) { cookies.get(uri, emptyMap()) }.forEach { (k, v) -> if (v.isNotEmpty()) c.setRequestProperty(k, v.joinToString("; ")) }
                val status = c.responseCode
                val headers = c.headerFields.entries.mapNotNull { (k, v) -> k?.let { it to v } }.toMap()
                synchronized(cookies) { runCatching { cookies.put(uri, headers) } }
                if (status in 300..399) {
                    val next = c.getHeaderField("Location") ?: throw HttpStatusException(status, current)
                    current = URL(URL(current), next).toString()
                    if (!current.startsWith("http", ignoreCase = true)) throw IOException("Redirected away from the web from ${uri.host}")
                    return@repeat
                }
                val stream = if (status in 200..299) c.inputStream else { c.errorStream?.close(); throw HttpStatusException(status, current) }
                stream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(16384)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        if (out.size() > MAX_BODY) throw IOException("Response too large from ${uri.host}")
                    }
                    return out.toString("UTF-8")
                }
            } finally { c.disconnect() }
        }
        throw IOException("Too many redirects from ${URI(url).host}")
    }

    companion object {
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:98.0) Gecko/20100101 Firefox/98.0"
        private const val MAX_BODY = 8 * 1024 * 1024
    }
}

class TorrentSearch(
    val providers: List<TorrentProvider> = defaultProviders(SearchHttp()),
) : AutoCloseable {
    private val pool: ExecutorService = Executors.newFixedThreadPool(providers.size.coerceIn(1, 8)) { task ->
        Thread(task, "htorrent-search").apply { isDaemon = true }
    }

    /** Providers from [enabled] that can answer [query] in its category. */
    fun providersFor(query: TorrentQuery, enabled: Set<String>): List<TorrentProvider> = providers.filter { provider ->
        provider.name in enabled && provider.supports(query) &&
            (query.category == Category.ALL || provider.categories.containsKey(query.category))
    }

    /** Queries each provider in parallel; [onResult] is called once per provider from a worker thread. */
    fun search(query: TorrentQuery, providers: List<TorrentProvider>, onResult: (ProviderResult) -> Unit): List<Future<*>> =
        providers.map { provider ->
            pool.submit {
                val result = try { provider.search(query) }
                catch (e: InterruptedException) { return@submit }
                catch (e: Throwable) { ProviderResult.Error(provider.name, e.message ?: e.javaClass.simpleName) }
                onResult(result)
            }
        }

    /** Blocking; returns [torrent] with its magnet link filled in when the provider can find one. */
    fun resolve(torrent: TorrentDescription): TorrentDescription =
        if (torrent.isResolved) torrent else providers.firstOrNull { it.name == torrent.provider.substringBefore(", ") }?.resolve(torrent) ?: torrent

    override fun close() { pool.shutdownNow() }

    companion object {
        /**
         * The same torrent found by several sources shows once: the copy with the most seeds, naming every source.
         * Order is kept (first appearance). From Dlora's search.
         */
        fun merge(hits: List<TorrentDescription>): List<TorrentDescription> {
            val byKey = LinkedHashMap<String, TorrentDescription>()
            for (h in hits) {
                val key = h.hash?.uppercase()?.takeIf { it.length == 40 } ?: h.link ?: h.infoUrl ?: (h.provider + h.title)
                val old = byKey[key]
                byKey[key] = if (old == null) h else {
                    val best = if (h.seeds > old.seeds) h else old
                    best.copy(provider = (old.provider.split(", ") + h.provider).distinct().joinToString(", "))
                }
            }
            return byKey.values.toList()
        }
    }
}

/** The desktop app's providers, then the Internet Archive, then the user's Torznab indexers (Jackett, Prowlarr…). */
fun defaultProviders(http: SearchHttp, torznab: List<TorznabSource> = emptyList()): List<TorrentProvider> = listOf(
    PirateBayProvider(http),
    YtsProvider(http),
    EztvProvider(http),
    NyaaProvider(http),
    X1337Provider(http),
    ArchiveProvider(http),
) + torznab.map { TorznabProvider(http, it) }

// Upstream's tracker list is mostly offline now; these are the commonly working public trackers.
internal val trackers = listOf(
    "udp://tracker.opentrackr.org:1337/announce",
    "udp://open.stealth.si:80/announce",
    "udp://tracker.torrent.eu.org:451/announce",
    "udp://exodus.desync.com:6969/announce",
    "udp://open.demonii.com:1337/announce",
    "udp://explodie.org:6969/announce",
    "udp://tracker.openbittorrent.com:6969/announce",
)

// URLEncoder.encode(String, Charset) needs Android 13; the charset-name overload works everywhere.
internal fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")
internal fun pathEncode(value: String): String = urlEncode(value).replace("+", "%20")

internal fun formatMagnet(infoHash: String, name: String): String =
    "magnet:?xt=urn:btih:$infoHash&dn=${urlEncode(name)}" + trackers.joinToString("") { "&tr=${urlEncode(it)}" }

internal fun hashFromMagnetUrl(magnetUrl: String): String = magnetUrl.substringAfter("xt=urn:btih:").substringBefore('&').uppercase()

/** Parses sizes like "1.4 GiB" or "700 MB" (both treated as binary units, as upstream does). */
internal fun parseFileSize(text: String): Long? {
    val parts = text.trim().split(Regex("\\s+"))
    if (parts.size != 2) return null
    val value = parts[0].replace(",", "").toDoubleOrNull() ?: return null
    val power = when (parts[1].uppercase()) { "B", "BYTES" -> 0; "KB", "KIB" -> 1; "MB", "MIB" -> 2; "GB", "GIB" -> 3; "TB", "TIB" -> 4; else -> return null }
    return (value * Math.pow(1024.0, power.toDouble())).toLong()
}
