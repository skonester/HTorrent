// Modified for HTorrent by Skonester on 2026-12-24. Licensed under GPL-3.0; see android/DLORA-NOTICE.md.
// Search sources from the Android app, which ported them from Dlora's torrent search (GPL-3.0, Amit Kumar and the Dlora
// contributors): the Internet Archive (free films, books, music and software; every item has a torrent) and Torznab
// indexers, the standard feed that Jackett and Prowlarr give for each indexer. Keep this file the same as the Android copy.
package com.htorrent.search

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.IOException
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID

internal class ArchiveProvider(private val http: SearchHttp) : TorrentProvider {
    override val name = NAME
    override val note = "free films, books, music"
    override val categories = mapOf(
        Category.ALL to "movies OR audio OR texts OR software OR image OR data",
        Category.MOVIES to "movies", Category.VIDEO to "movies", Category.TV to "movies",
        Category.AUDIO to "audio", Category.MUSIC to "audio", Category.BOOKS to "texts",
        Category.APPS to "software", Category.GAMES to "software", Category.OTHER to "image OR data",
    )

    override fun supports(query: TorrentQuery) = !query.content.isNullOrBlank()

    override fun search(query: TorrentQuery): ProviderResult =
        ProviderResult.Success(name, parse(http.get(url(query.content.orEmpty(), categories[query.category] ?: categories.getValue(Category.ALL), query.page))))

    fun parse(body: String): List<TorrentDescription> = Json.parse(body)["response"]["docs"].items().mapNotNull { d ->
        val id = d["identifier"].text()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val title = d["title"].let { t -> (t as? List<*>)?.firstOrNull().text() ?: t.text() }?.takeIf { it.isNotBlank() } ?: id
        TorrentDescription(
            provider = name, magnetUrl = null, title = title,
            size = d["item_size"].long()?.takeIf { it > 0 } ?: -1, seeds = -1, peers = -1,
            infoUrl = "https://archive.org/details/$id", hash = null,
            torrentUrl = "https://archive.org/download/$id/${id}_archive.torrent",
            date = d["publicdate"].text()?.takeIf { it.length >= 10 }?.let { runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(it.take(10))?.time }.getOrNull() },
            downloads = d["downloads"].long(),
        )
    }

    companion object {
        const val NAME = "Internet Archive"

        /**
         * Titles only (whole-text matches bury the film under popular items that mention it); lending-only items have
         * no torrent, so they are left out. The archive's own best-match order is kept.
         */
        fun url(query: String, mediatypes: String, page: Int = 1): String {
            val q = "title:($query) AND mediatype:($mediatypes) AND -access-restricted-item:true"
            return "https://archive.org/advancedsearch.php?q=" + urlEncode(q) +
                listOf("identifier", "title", "item_size", "downloads", "publicdate").joinToString("") { "&fl[]=$it" } +
                "&rows=60&page=$page&output=json"
        }
    }
}

/** An indexer the user added: a Torznab address (what Jackett and Prowlarr give for each indexer) and its API key. */
data class TorznabSource(val id: String = UUID.randomUUID().toString(), val name: String, val url: String, val apiKey: String = "")

class TorznabProvider(private val http: SearchHttp, val source: TorznabSource) : TorrentProvider {
    override val name = source.name
    override val note = "Torznab"
    // The standard Torznab categories (Newznab numbering).
    override val categories = mapOf(
        Category.ALL to "", Category.MOVIES to "2000", Category.VIDEO to "2000,5000", Category.TV to "5000", Category.ANIME to "5070",
        Category.AUDIO to "3000", Category.MUSIC to "3000", Category.APPS to "4000", Category.GAMES to "1000,4050",
        Category.BOOKS to "7000", Category.XXX to "6000", Category.OTHER to "8000",
    )

    override fun supports(query: TorrentQuery) = !query.content.isNullOrBlank() || !query.imdbId.isNullOrBlank()

    override fun search(query: TorrentQuery): ProviderResult =
        ProviderResult.Success(name, parse(http.get(url(source, query, categories[query.category].orEmpty())), name))

    companion object {
        /**
         * The address to search a Torznab source: its feed address plus `api?t=search`. Jackett gives ".../torznab/",
         * Prowlarr ".../1/"; an address already ending in "/api", or already holding the key, is kept as it is.
         */
        fun url(s: TorznabSource, query: TorrentQuery, cat: String = ""): String {
            val given = s.url.trim()
            val base = given.substringBefore('?').trimEnd('/')
            val uri = runCatching { URI(base) }.getOrNull()
            if (uri?.scheme?.lowercase() !in listOf("http", "https") || uri?.host.isNullOrEmpty()) throw IOException("Not a web address")
            val params = LinkedHashMap<String, String>()
            given.substringAfter('?', "").split('&').filter { '=' in it }.forEach {
                params[it.substringBefore('=')] = java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
            val imdb = query.imdbId?.takeIf { it.isNotBlank() }
            if (imdb != null && query.content.isNullOrBlank()) { params["t"] = "movie"; params["imdbid"] = imdb.removePrefix("tt") }
            else { params["t"] = "search"; params["q"] = query.content.orEmpty() }
            if (cat.isNotEmpty()) params["cat"] = cat
            if (s.apiKey.isNotBlank()) params["apikey"] = s.apiKey.trim()
            return (if (base.endsWith("/api")) base else "$base/api") + "?" + params.entries.joinToString("&") { "${it.key}=${urlEncode(it.value)}" }
        }

        /** A Torznab RSS answer. A magnet beats the .torrent address; an `<error>` answer becomes the source's error. */
        fun parse(xml: String, source: String): List<TorrentDescription> {
            val doc = Jsoup.parse(xml, "", Parser.xmlParser())
            doc.selectFirst("error")?.let { e -> throw IOException(e.attr("description").ifBlank { "error ${e.attr("code")}" }) }
            return doc.getElementsByTag("item").mapNotNull { item ->
                val attrs = item.getElementsByTag("torznab:attr").associate { it.attr("name") to it.attr("value") }
                val enclosure = item.getElementsByTag("enclosure").firstOrNull()?.attr("url")
                val link = item.field("link")
                val magnet = attrs["magneturl"]?.takeIf { it.startsWith("magnet:") } ?: link?.takeIf { it.startsWith("magnet:") }
                val torrent = enclosure?.takeIf { it.startsWith("http") } ?: link?.takeIf { it.startsWith("http") }
                if (magnet == null && torrent == null) return@mapNotNull null
                TorrentDescription(
                    provider = source, magnetUrl = magnet, title = item.field("title") ?: return@mapNotNull null,
                    size = (item.field("size") ?: attrs["size"])?.toLongOrNull() ?: -1,
                    seeds = attrs["seeders"]?.toIntOrNull() ?: -1, peers = attrs["peers"]?.toIntOrNull() ?: -1,
                    infoUrl = item.field("comments") ?: item.field("guid")?.takeIf { it.startsWith("http") },
                    hash = attrs["infohash"]?.uppercase()?.takeIf { it.length == 40 } ?: magnet?.let { hashFromMagnetUrl(it) }?.takeIf { it.length == 40 },
                    torrentUrl = if (magnet == null) torrent else null,
                    date = item.field("pubDate")?.let { runCatching { SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US).parse(it)?.time }.getOrNull() },
                )
            }
        }

        private fun Element.field(tag: String): String? = getElementsByTag(tag).firstOrNull()?.text()?.trim()?.takeIf { it.isNotEmpty() }
    }
}
