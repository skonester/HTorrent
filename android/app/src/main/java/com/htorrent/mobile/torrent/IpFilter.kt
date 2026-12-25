// Portions adapted from Dlora (https://github.com/Amitk2108/dlora). Copyright (C) 2026 Amit Kumar and the Dlora contributors.
// Modified for HTorrent by Skonester on 2026-12-24. Licensed under GPL-3.0; see android/DLORA-NOTICE.md.
package com.htorrent.mobile.torrent

import android.content.Context
import android.util.Log
import com.htorrent.mobile.data.Settings
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/**
 * An IP blocklist the user points to: peers in the listed ranges are never connected, and trackers there are skipped.
 * Reads the common formats: "name:1.2.3.4-1.2.3.255" (P2P/PeerGuardian), "1.2.3.4 - 1.2.3.255 , 000 , name" (eMule
 * .dat) and "1.2.3.0/24", plain or gzip/zip compressed. The parser is Dlora's (GPL-3.0, Amit Kumar and the Dlora
 * contributors); the list is kept in the app's storage and fetched again once a week.
 */
object IpFilter {
    private const val TAG = "HTorrent"
    /** More than the biggest common lists (level1 is about 230,000 ranges), within what the engine takes in one call. */
    const val MAX_RANGES = 400_000
    private const val MAX_DOWNLOAD = 48L * 1024 * 1024
    private const val MAX_TEXT = 160L * 1024 * 1024
    private const val WEEK_MS = 7 * 24 * 3600_000L

    private fun file(context: Context) = File(context.filesDir, "ipfilter.txt")

    /** One line of a blocklist as an IPv4 range (first, last), or null for comments, allowed ranges and other lines. */
    fun parseLine(raw: String): Pair<String, String>? {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) return null
        // eMule .dat: a level above 127 means "allowed".
        val parts = line.split(',')
        if (parts.size >= 2 && parts[1].trim().toIntOrNull()?.let { it > 127 } == true) return null
        val body = parts[0].substringAfterLast(':').trim()
        return when {
            '-' in body -> {
                val a = ip(body.substringBefore('-')) ?: return null
                val b = ip(body.substringAfter('-')) ?: return null
                if (value(a) <= value(b)) a to b else b to a
            }
            '/' in body -> cidr(body)
            else -> ip(body)?.let { it to it }
        }
    }

    fun parse(text: String): List<Pair<String, String>> = text.lineSequence().mapNotNull(::parseLine).toList()

    /** "a.b.c.d" without leading zeros (lists often pad them: 001.002.003.004), or null. */
    private fun ip(s: String): String? {
        val octets = s.trim().split('.')
        if (octets.size != 4) return null
        val n = octets.map { o -> o.takeIf { it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) }?.toInt()?.takeIf { it in 0..255 } ?: return null }
        return n.joinToString(".")
    }

    private fun value(ip: String): Long = ip.split('.').fold(0L) { acc, o -> (acc shl 8) or o.toLong() }

    private fun cidr(s: String): Pair<String, String>? {
        val base = ip(s.substringBefore('/')) ?: return null
        val bits = s.substringAfter('/').trim().toIntOrNull()?.takeIf { it in 0..32 } ?: return null
        val mask = if (bits == 0) 0L else (0xFFFFFFFFL shl (32 - bits)) and 0xFFFFFFFFL
        val first = value(base) and mask
        val last = first or (mask.inv() and 0xFFFFFFFFL)
        fun str(x: Long) = listOf(24, 16, 8, 0).joinToString(".") { ((x shr it) and 0xFF).toString() }
        return str(first) to str(last)
    }

    /** How many ranges the saved list holds. */
    fun count(context: Context): Int = runCatching { file(context).takeIf { it.exists() }?.useLines { it.count() } }.getOrNull() ?: 0

    /**
     * The engine request for the saved list, written by hand: org.json objects for a few hundred thousand ranges would
     * use far more memory. The addresses were checked by [parseLine], so they need no escaping.
     */
    fun request(context: Context): String {
        val out = StringBuilder("{\"action\":\"ip_filter\",\"ranges\":[")
        var first = true
        runCatching {
            file(context).takeIf { it.exists() }?.useLines { lines ->
                lines.take(MAX_RANGES).forEach { line ->
                    val a = line.substringBefore('-'); val b = line.substringAfter('-', "")
                    if (a.isEmpty() || b.isEmpty() || !a.all { it.isDigit() || it == '.' } || !b.all { it.isDigit() || it == '.' }) return@forEach
                    if (!first) out.append(',')
                    out.append("[\"").append(a).append("\",\"").append(b).append("\"]")
                    first = false
                }
            }
        }
        return out.append("]}").toString()
    }

    /**
     * Fetches the user's list (in the background) when it changed, when [force] is set, or once a week; then the open
     * engine session gets it. A blank address removes the list. [done] gets the number of ranges, or the error.
     */
    fun refresh(context: Context, settings: Settings, force: Boolean = false, done: (Result<Int>) -> Unit = {}) {
        val url = settings.torrentIpFilterUrl
        val saved = file(context)
        if (url.isBlank()) {
            if (saved.delete()) TorrentEngine.applyIpFilter()
            done(Result.success(0)); return
        }
        if (!force && saved.exists() && System.currentTimeMillis() - saved.lastModified() < WEEK_MS) { done(Result.success(count(context))); return }
        Thread({
            val result = runCatching { fetch(url, saved) }
            result.onSuccess { TorrentEngine.applyIpFilter() }.onFailure { Log.w(TAG, "IP blocklist not updated: ${it.message}") }
            done(result)
        }, "htorrent-ip-filter").apply { isDaemon = true }.start()
    }

    private fun fetch(address: String, target: File): Int {
        var url = URL(address)
        var found: HttpURLConnection? = null
        for (attempt in 0 until 6) {
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 20_000; conn.readTimeout = 60_000; conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "HTorrent/2.0")
            val code = conn.responseCode
            if (code in 200..299) { found = conn; break }
            val next = conn.getHeaderField("Location")
            conn.disconnect()
            if (code !in listOf(301, 302, 303, 307, 308) || next == null) throw IOException("The blocklist address answered $code.")
            url = URL(url, next)
            if (url.protocol != "http" && url.protocol != "https") throw IOException("The blocklist address redirected somewhere unsupported.")
        }
        val conn = found ?: throw IOException("The blocklist address redirected too many times.")
        try {
            if (conn.contentLengthLong > MAX_DOWNLOAD) throw IOException("The blocklist is too large.")
            val raw = Limited(conn.inputStream.buffered(), MAX_DOWNLOAD)
            raw.mark(4)
            val head = ByteArray(2).also { raw.read(it) }
            raw.reset()
            val text: InputStream = when {
                head[0] == 0x1f.toByte() && head[1] == 0x8b.toByte() -> Limited(GZIPInputStream(raw), MAX_TEXT)
                head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() ->
                    ZipInputStream(raw).also { z -> z.nextEntry ?: throw IOException("The blocklist archive is empty.") }.let { Limited(it, MAX_TEXT) }
                else -> raw
            }
            val temp = File(target.parentFile, target.name + ".tmp")
            var n = 0
            temp.bufferedWriter().use { out ->
                BufferedReader(text.reader()).useLines { lines ->
                    for (line in lines) {
                        val (a, b) = parseLine(line) ?: continue
                        out.write(a); out.write("-"); out.write(b); out.write("\n")
                        if (++n >= MAX_RANGES) break
                    }
                }
            }
            if (n == 0) { temp.delete(); throw IOException("No IP ranges found at that address.") }
            if (!temp.renameTo(target)) { target.delete(); if (!temp.renameTo(target)) throw IOException("Could not save the blocklist.") }
            return n
        } finally { conn.disconnect() }
    }

    /** Stops reading after [limit] bytes, so a huge or endless answer can't fill the phone. */
    private class Limited(input: InputStream, private val limit: Long) : java.io.FilterInputStream(input) {
        private var read = 0L
        private var marked = 0L
        override fun read(): Int = super.read().also { if (it >= 0) count(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count(it.toLong()) }
        override fun mark(readlimit: Int) { super.mark(readlimit); marked = read }
        override fun reset() { super.reset(); read = marked }
        private fun count(n: Long) { read += n; if (read > limit) throw IOException("The blocklist is too large.") }
    }
}
