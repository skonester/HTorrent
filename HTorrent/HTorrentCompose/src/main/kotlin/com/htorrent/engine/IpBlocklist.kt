// Modified for HTorrent by Skonester on 2026-12-24. Licensed under GPL-3.0; see android/DLORA-NOTICE.md.
// IP blocklists: the same formats and parser as the Android app, which took them from Dlora (GPL-3.0, Amit Kumar and
// the Dlora contributors): "name:1.2.3.4-1.2.3.255" (P2P), "1.2.3.4 - 1.2.3.255 , 000 , name" (eMule .dat), "1.2.3.0/24".
package com.htorrent.engine

import java.io.BufferedReader
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/** IPv4 ranges that peers may not come from. Lookups are a binary search over merged, sorted ranges. */
class IpBlocklist private constructor(private val starts: LongArray, private val ends: LongArray) {
    val size: Int get() = starts.size

    fun blocks(address: InetAddress?): Boolean {
        val bytes = when (address) {
            is Inet4Address -> address.address
            // An IPv4-mapped IPv6 address (::ffff:a.b.c.d).
            is Inet6Address -> address.address.takeIf { b -> (0 until 10).all { b[it] == 0.toByte() } && b[10] == 0xff.toByte() && b[11] == 0xff.toByte() }?.copyOfRange(12, 16)
            else -> null
        } ?: return false
        if (starts.isEmpty()) return false
        val v = bytes.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xff) }
        var lo = 0; var hi = starts.size - 1; var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (starts[mid] <= v) { found = mid; lo = mid + 1 } else hi = mid - 1
        }
        return found >= 0 && ends[found] >= v
    }

    companion object {
        val EMPTY = IpBlocklist(LongArray(0), LongArray(0))
        const val MAX_RANGES = 1_000_000
        private const val MAX_DOWNLOAD = 64L * 1024 * 1024
        private const val MAX_TEXT = 256L * 1024 * 1024

        /** One line as an IPv4 range (first, last), or null for comments, allowed ranges and lines that don't parse. */
        fun parseLine(raw: String): Pair<Long, Long>? {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) return null
            val parts = line.split(',')
            // eMule .dat: a level above 127 means "allowed".
            if (parts.size >= 2 && parts[1].trim().toIntOrNull()?.let { it > 127 } == true) return null
            val body = parts[0].substringAfterLast(':').trim()
            return when {
                '-' in body -> {
                    val a = ip(body.substringBefore('-')) ?: return null
                    val b = ip(body.substringAfter('-')) ?: return null
                    minOf(a, b) to maxOf(a, b)
                }
                '/' in body -> {
                    val base = ip(body.substringBefore('/')) ?: return null
                    val bits = body.substringAfter('/').trim().toIntOrNull()?.takeIf { it in 0..32 } ?: return null
                    val mask = if (bits == 0) 0L else (0xFFFFFFFFL shl (32 - bits)) and 0xFFFFFFFFL
                    val first = base and mask
                    first to (first or (mask.inv() and 0xFFFFFFFFL))
                }
                else -> ip(body)?.let { it to it }
            }
        }

        private fun ip(s: String): Long? {
            val octets = s.trim().split('.')
            if (octets.size != 4) return null
            return octets.fold(0L) { acc, o ->
                val n = o.takeIf { it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) }?.toInt()?.takeIf { it in 0..255 } ?: return null
                (acc shl 8) or n.toLong()
            }
        }

        fun of(ranges: List<Pair<Long, Long>>): IpBlocklist {
            if (ranges.isEmpty()) return EMPTY
            val sorted = ranges.sortedBy { it.first }
            val starts = ArrayList<Long>(); val ends = ArrayList<Long>()
            for ((a, b) in sorted) {
                if (starts.isNotEmpty() && a <= ends.last() + 1) ends[ends.size - 1] = maxOf(ends.last(), b)
                else { starts += a; ends += b }
            }
            return IpBlocklist(starts.toLongArray(), ends.toLongArray())
        }

        fun parse(text: String): IpBlocklist = of(text.lineSequence().mapNotNull(::parseLine).take(MAX_RANGES).toList())

        /** A list saved by [download]; empty when there is none. */
        fun load(file: Path): IpBlocklist =
            if (!Files.exists(file)) EMPTY else Files.newBufferedReader(file).use { r -> of(r.lineSequence().mapNotNull(::parseLine).take(MAX_RANGES).toList()) }

        /** Fetches a list (plain, gzip or zip) and saves its ranges to [target]. Returns how many there are. */
        fun download(address: String, target: Path): Int {
            var url = URL(address)
            var found: HttpURLConnection? = null
            for (attempt in 0 until 6) {
                require(url.protocol == "http" || url.protocol == "https") { "The blocklist address must start with http:// or https://" }
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 20_000; conn.readTimeout = 60_000; conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", "HTorrent/2.0")
                val code = conn.responseCode
                if (code in 200..299) { found = conn; break }
                val next = conn.getHeaderField("Location")
                conn.disconnect()
                if (code !in listOf(301, 302, 303, 307, 308) || next == null) throw IOException("The blocklist address answered HTTP $code")
                url = URL(url, next)
            }
            val conn = found ?: throw IOException("The blocklist address redirected too many times")
            try {
                if (conn.contentLengthLong > MAX_DOWNLOAD) throw IOException("The blocklist is too large")
                val raw = Limited(conn.inputStream.buffered(), MAX_DOWNLOAD)
                raw.mark(4)
                val head = ByteArray(2).also { raw.read(it) }
                raw.reset()
                val text: InputStream = when {
                    head[0] == 0x1f.toByte() && head[1] == 0x8b.toByte() -> Limited(GZIPInputStream(raw), MAX_TEXT)
                    head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() ->
                        Limited(ZipInputStream(raw).also { z -> z.nextEntry ?: throw IOException("The blocklist archive is empty") }, MAX_TEXT)
                    else -> raw
                }
                Files.createDirectories(target.toAbsolutePath().parent)
                val temp = Files.createTempFile(target.toAbsolutePath().parent, "ipfilter", ".tmp")
                try {
                    var n = 0
                    Files.newBufferedWriter(temp).use { out ->
                        BufferedReader(text.reader()).useLines { lines ->
                            for (line in lines) {
                                val (a, b) = parseLine(line) ?: continue
                                out.write(format(a)); out.write("-"); out.write(format(b)); out.newLine()
                                if (++n >= MAX_RANGES) break
                            }
                        }
                    }
                    if (n == 0) throw IOException("No IP ranges found at that address")
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
                    return n
                } finally { Files.deleteIfExists(temp) }
            } finally { conn.disconnect() }
        }

        private fun format(v: Long) = listOf(24, 16, 8, 0).joinToString(".") { ((v shr it) and 0xff).toString() }
    }

    /** Stops after [limit] bytes, so a huge or endless answer can't fill the disk. */
    private class Limited(input: InputStream, private val limit: Long) : FilterInputStream(input) {
        private var read = 0L
        private var marked = 0L
        override fun read(): Int = super.read().also { if (it >= 0) count(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count(it.toLong()) }
        override fun mark(readlimit: Int) { super.mark(readlimit); marked = read }
        override fun reset() { super.reset(); read = marked }
        private fun count(n: Long) { read += n; if (read > limit) throw IOException("The blocklist is too large") }
    }
}
