// Modified for HTorrent by Skonester on 2026-12-24. Licensed under GPL-3.0; see android/DLORA-NOTICE.md.
// RSS and Atom feeds with automatic downloads, ported from Dlora (GPL-3.0, Amit Kumar and the Dlora contributors).
// Parsing uses jsoup's XML parser (already used by search), which never fetches DOCTYPEs or external entities.
package com.htorrent.mobile.feeds

import android.content.Context
import com.htorrent.search.SearchHttp
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID

data class Feed(
    val id: String = UUID.randomUUID().toString(),
    val url: String,
    val name: String = "",
    /** Words that must all be in the title, or "/regex/". Blank = everything. */
    val include: String = "",
    /** Any of these words in the title skips the item. */
    val exclude: String = "",
    /** New matching items start downloading by themselves. */
    val auto: Boolean = false,
    val lastCheck: Long = 0,
    val error: String? = null,
) {
    val title: String get() = name.ifBlank { url.substringAfter("://").substringBefore('/') }
}

/** One entry of a feed. [link] is what gets downloaded: a magnet link, a .torrent address or a file. */
data class FeedItem(val id: String, val title: String, val link: String, val date: Long, val size: Long?, val type: String? = null)

/** RSS 2.0 and Atom, including the torrent fields many trackers add (magnet link, size, info-hash). */
object RssParser {
    fun parse(xml: String): Pair<String?, List<FeedItem>> {
        val doc = Jsoup.parse(xml.trim(), "", Parser.xmlParser())
        val atom = doc.children().firstOrNull()?.tagName().equals("feed", true)
        val root = doc.children().firstOrNull() ?: return null to emptyList()
        val channel = if (atom) root else root.children().firstOrNull { it.tagName().equals("channel", true) } ?: root
        val title = channel.child("title")?.text()?.trim()?.takeIf { it.isNotEmpty() }
        val entries = doc.getElementsByTag(if (atom) "entry" else "item")
        val items = entries.mapNotNull { e ->
            val name = e.child("title")?.text()?.trim().orEmpty()
            val link = if (atom) {
                val links = e.childrenNamed("link")
                (links.firstOrNull { it.attr("rel") == "enclosure" } ?: links.firstOrNull { it.attr("href").startsWith("magnet:") } ?: links.firstOrNull())
                    ?.attr("href").orEmpty()
            } else {
                e.child("torrent:magnetURI")?.text()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: e.child("enclosure")?.attr("url")?.takeIf { it.isNotBlank() }
                    ?: e.child("link")?.text()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: e.child("torrent:infoHash")?.text()?.trim()?.takeIf { it.length == 40 }?.let { "magnet:?xt=urn:btih:$it" }
                    ?: ""
            }.trim()
            if (link.isBlank()) return@mapNotNull null
            val size = e.child("torrent:contentLength")?.text()?.trim()?.toLongOrNull()
                ?: e.child("contentLength")?.text()?.trim()?.toLongOrNull()
                ?: e.child("nyaa:size")?.text()?.let(::parseSize)
                ?: e.child("enclosure")?.attr("length")?.toLongOrNull()?.takeIf { it > 0 }
            val date = date((e.child(if (atom) "updated" else "pubDate") ?: e.child("published"))?.text())
            val id = e.child(if (atom) "id" else "guid")?.text()?.trim().takeUnless { it.isNullOrBlank() } ?: link
            // The enclosure's type says whether a link is a torrent or a plain file (a podcast episode).
            val type = (if (atom) e.childrenNamed("link").firstOrNull { it.attr("href").trim() == link }?.attr("type")
                else e.child("enclosure")?.takeIf { it.attr("url").trim() == link }?.attr("type"))?.trim()?.takeIf { it.isNotEmpty() }
            FeedItem(id, name.ifBlank { link }, link, date, size, type)
        }
        return title to items
    }

    /** [include]: all words must appear (any case), or a /regex/. [exclude]: any word appearing skips it. */
    fun matches(title: String, include: String, exclude: String): Boolean {
        val inc = include.trim()
        val ok = when {
            inc.isEmpty() -> true
            inc.length > 2 && inc.startsWith('/') && inc.endsWith('/') ->
                runCatching { Regex(inc.substring(1, inc.length - 1), RegexOption.IGNORE_CASE).containsMatchIn(title) }.getOrDefault(false)
            else -> inc.split(Regex("\\s+")).all { title.contains(it, ignoreCase = true) }
        }
        return ok && exclude.split(Regex("[\\s,]+")).filter { it.isNotBlank() }.none { title.contains(it, ignoreCase = true) }
    }

    /** "1.4 GiB", "700 MB" (Nyaa's size field). */
    private fun parseSize(text: String): Long? {
        val m = Regex("([\\d.,]+)\\s*([KMGT]?i?B)", RegexOption.IGNORE_CASE).find(text.trim()) ?: return null
        val v = m.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        val power = "BKMGT".indexOf(m.groupValues[2].first().uppercaseChar()).takeIf { it >= 0 } ?: return null
        return (v * Math.pow(1024.0, power.toDouble())).toLong()
    }

    private fun date(s: String?): Long {
        val t = s?.trim().orEmpty()
        if (t.isEmpty()) return 0
        return listOf("EEE, dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm:ss zzz", "EEE, dd MMM yyyy HH:mm Z", "yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX")
            .firstNotNullOfOrNull { p -> runCatching { SimpleDateFormat(p, Locale.US).parse(t)?.time }.getOrNull() } ?: 0
    }

    private fun Element.childrenNamed(tag: String): List<Element> = children().filter { it.tagName().equals(tag, true) }
    private fun Element.child(tag: String): Element? = childrenNamed(tag).firstOrNull()
}

/** The user's feeds and which items each has already offered. */
class FeedStore(context: Context) {
    private val prefs = context.getSharedPreferences("feeds", Context.MODE_PRIVATE)

    fun all(): List<Feed> = runCatching {
        val a = JSONArray(prefs.getString("feeds", "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Feed(o.getString("id"), o.getString("url"), o.optString("name"), o.optString("include"), o.optString("exclude"),
                o.optBoolean("auto"), o.optLong("lastCheck"), o.optString("error").ifBlank { null })
        }
    }.getOrDefault(emptyList())

    private fun save(list: List<Feed>) = prefs.edit().putString("feeds", JSONArray(list.map { f ->
        JSONObject().put("id", f.id).put("url", f.url).put("name", f.name).put("include", f.include).put("exclude", f.exclude)
            .put("auto", f.auto).put("lastCheck", f.lastCheck).put("error", f.error.orEmpty())
    }).toString()).apply()

    /** Adds or replaces a feed, keeping its place in the list. */
    @Synchronized fun put(feed: Feed) {
        val list = all()
        save(if (list.any { it.id == feed.id }) list.map { if (it.id == feed.id) feed else it } else list + feed)
    }

    @Synchronized fun remove(id: String) {
        save(all().filter { it.id != id })
        prefs.edit().remove("seen_$id").remove("items_$id").apply()
    }

    fun seen(id: String): Set<String> = prefs.getStringSet("seen_$id", emptySet()).orEmpty()

    /** The items from the feed's last check, newest first, for the feed screen. */
    fun items(id: String): List<FeedItem> = runCatching {
        val a = JSONArray(prefs.getString("items_$id", "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            FeedItem(o.getString("id"), o.getString("title"), o.getString("link"), o.optLong("date"), o.optLong("size", -1).takeIf { it >= 0 },
                o.optString("type").ifBlank { null })
        }
    }.getOrDefault(emptyList())

    private fun remember(id: String, items: List<FeedItem>, newlySeen: List<String>, seen: Set<String>) = prefs.edit()
        // At most the latest 500 per feed: enough that a busy feed's older items aren't offered again.
        .putStringSet("seen_$id", (newlySeen + seen).distinct().take(500).toSet())
        .putString("items_$id", JSONArray(items.take(100).map { i ->
            JSONObject().put("id", i.id).put("title", i.title).put("link", i.link).put("date", i.date).put("size", i.size ?: -1).put("type", i.type.orEmpty())
        }).toString())
        .apply()

    fun fetch(http: SearchHttp, feed: Feed): Pair<String?, List<FeedItem>> = RssParser.parse(http.get(feed.url))

    /**
     * Reads [feed] and hands new matching items to [add] when the feed is automatic. The first check only remembers
     * what is there already, so adding a feed doesn't download its whole history. Returns the items that were added.
     */
    // Not synchronized: the fetch and the adds can take minutes, and the feed screen saves on the main thread. Two
    // checks at once can only offer an item twice, and adding a download that is already in the list does nothing.
    fun check(http: SearchHttp, feed: Feed, add: (FeedItem) -> Boolean): List<FeedItem> {
        val current = all().firstOrNull { it.id == feed.id } ?: return emptyList()
        val result = runCatching { fetch(http, current) }
        val (title, items) = result.getOrElse {
            finish(current) { it.copy(lastCheck = System.currentTimeMillis(), error = result.exceptionOrNull()?.let { e -> e.message ?: e.javaClass.simpleName }) }
            return emptyList()
        }
        val seen = seen(feed.id)
        val wanted = if (current.lastCheck > 0 && current.auto) items.filter { it.id !in seen && RssParser.matches(it.title, current.include, current.exclude) } else emptyList()
        // A busy feed can't start dozens of downloads at once: the rest wait for the next check.
        val later = wanted.drop(MAX_PER_CHECK).map { it.id }.toSet()
        val added = wanted.take(MAX_PER_CHECK).filter { runCatching { add(it) }.getOrDefault(false) }
        finish(current) {
            remember(feed.id, items, items.map { it.id }.filter { it !in later }, seen)
            it.copy(lastCheck = System.currentTimeMillis(), error = null, name = it.name.ifBlank { title.orEmpty() })
        }
        return added
    }

    /** Saves a check's result on the feed as it is now (it may have been edited meanwhile), unless its address changed or it was removed. */
    @Synchronized private fun finish(checked: Feed, change: (Feed) -> Feed) {
        val latest = all().firstOrNull { it.id == checked.id } ?: return
        if (latest.url != checked.url) return
        put(change(latest))
    }

    companion object {
        const val MAX_PER_CHECK = 10
    }
}
