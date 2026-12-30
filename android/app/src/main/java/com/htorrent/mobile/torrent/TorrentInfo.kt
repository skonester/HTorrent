package com.htorrent.mobile.torrent

import org.json.JSONArray
import org.json.JSONObject

data class TorrentFileInfo(val index: Int, val path: String, val size: Long, val pad: Boolean)

/** A torrent's files and the choices made for it, plus what the engine last reported while it ran. */
data class TorrentInfo(
    val source: String,
    val name: String,
    val infoHash: String,
    /** The .torrent file's bytes, base64 (from the preview), so a download never needs the original file again. */
    val metainfo: String,
    val files: List<TorrentFileInfo>,
    /** Per file: 0 = skip, 4 = normal, 7 = high (the engine's libtorrent priorities). */
    val priorities: List<Int>,
    /** The torrent's own trackers, plus any the user added or merged in from the same torrent added again. */
    val trackers: List<String> = emptyList(),
    /** Private torrents (private trackers) never get extra trackers, DHT or peer exchange. */
    val isPrivate: Boolean = false,
    /** Download pieces in order, so a video can be watched from the start while it downloads. */
    val sequential: Boolean = false,
    /** This torrent's own limits in KB/s; 0 = only the app's limits. */
    val downloadLimitKB: Long = 0,
    val uploadLimitKB: Long = 0,
    /** Finished and still sharing from the app's storage. */
    val seeding: Boolean = false,
    val peers: Int = 0,
    val seeds: Int = 0,
    val seedsTotal: Int = -1,
    val peersTotal: Int = -1,
    val uploadSpeed: Long = 0,
    val uploaded: Long = 0,
    val ratio: Double = 0.0,
    /** Where each finished file was saved, by the file's index: a content address the phone's other apps can open. */
    val saved: Map<Int, String> = emptyMap(),
) {
    /** What the torrent is about, for one-tap opening: its largest video, or else its largest song or file. */
    val mainFile: TorrentFileInfo? get() = selectedFiles.let { it.getOrNull(com.htorrent.mobile.core.Opening.main(it.map { f -> f.path to f.size })) }

    /** What a file is called once it is saved: a torrent with several files puts its own name in front. */
    fun savedName(file: TorrentFileInfo, alone: Boolean): String {
        val base = file.path.substringAfterLast('/')
        return if (alone) base else com.htorrent.mobile.core.FileNames.sanitize("$name - $base")
    }

    val selectedSize: Long get() = files.filterIndexed { i, f -> !f.pad && priorities.getOrElse(i) { 4 } > 0 }.sumOf { it.size }
    val selectedFiles: List<TorrentFileInfo> get() = files.filterIndexed { i, f -> !f.pad && priorities.getOrElse(i) { 4 } > 0 }

    /** A magnet link for sharing: the hash, the name and the trackers. */
    fun magnet(): String {
        fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
        // A v2-only torrent has a 64-character SHA-256 hash, which magnets carry as a multihash (btmh, 0x12 0x20).
        val xt = if (infoHash.length == 64) "urn:btmh:1220$infoHash" else "urn:btih:$infoHash"
        return "magnet:?xt=$xt" + (if (name.isNotEmpty()) "&dn=${enc(name)}" else "") +
            trackers.take(20).joinToString("") { "&tr=${enc(it)}" }
    }

    /** The swarm and upload numbers from an engine snapshot, for the list and the notification. */
    fun withStats(s: JSONObject): TorrentInfo = copy(
        peers = s.optInt("peers"), seeds = s.optInt("seeds"), seedsTotal = s.optInt("seeds_total", -1), peersTotal = s.optInt("peers_total", -1),
        uploadSpeed = s.optLong("upload_speed"), uploaded = s.optLong("uploaded", uploaded), ratio = s.optDouble("ratio", ratio),
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("source", source); put("name", name); put("infoHash", infoHash); put("metainfo", metainfo)
        put("files", JSONArray().apply { files.forEach { put(JSONObject().put("index", it.index).put("path", it.path).put("size", it.size).put("pad", it.pad)) } })
        put("priorities", JSONArray(priorities)); put("trackers", JSONArray(trackers))
        put("private", isPrivate); put("sequential", sequential); put("downloadLimitKB", downloadLimitKB); put("uploadLimitKB", uploadLimitKB)
        put("seeding", seeding); put("uploaded", uploaded); put("ratio", ratio)
        if (saved.isNotEmpty()) put("saved", JSONObject().apply { saved.forEach { (i, uri) -> put(i.toString(), uri) } })
    }

    companion object {
        fun fromJson(o: JSONObject): TorrentInfo {
            val f = o.optJSONArray("files") ?: JSONArray()
            val p = o.optJSONArray("priorities") ?: JSONArray()
            val t = o.optJSONArray("trackers") ?: JSONArray()
            return TorrentInfo(
                source = o.optString("source"), name = o.optString("name"), infoHash = o.optString("infoHash"), metainfo = o.optString("metainfo"),
                files = (0 until f.length()).map { i -> f.getJSONObject(i).let { TorrentFileInfo(it.getInt("index"), it.getString("path"), it.getLong("size"), it.optBoolean("pad")) } },
                priorities = (0 until p.length()).map { p.getInt(it) },
                trackers = (0 until t.length()).map { t.getString(it) },
                isPrivate = o.optBoolean("private"), sequential = o.optBoolean("sequential"),
                downloadLimitKB = o.optLong("downloadLimitKB"), uploadLimitKB = o.optLong("uploadLimitKB"),
                seeding = o.optBoolean("seeding"), uploaded = o.optLong("uploaded"), ratio = o.optDouble("ratio", 0.0),
                saved = o.optJSONObject("saved")?.let { s -> s.keys().asSequence().mapNotNull { k -> k.toIntOrNull()?.let { it to s.getString(k) } }.toMap() } ?: emptyMap(),
            )
        }

        /** The engine's snapshot of a torrent whose metadata is known. */
        fun fromSnapshot(source: String, s: JSONObject): TorrentInfo {
            val f = s.optJSONArray("files") ?: JSONArray()
            val files = (0 until f.length()).map { i -> f.getJSONObject(i).let { TorrentFileInfo(it.getInt("index"), it.getString("path"), it.getLong("size"), it.optBoolean("pad")) } }
            val t = s.optJSONArray("trackers") ?: JSONArray()
            val v1 = s.optString("info_hash_v1")
            return TorrentInfo(
                source = source, name = s.optString("name").ifEmpty { "Torrent" }, infoHash = v1.ifEmpty { s.optString("info_hash_v2") },
                metainfo = s.optString("metainfo"), files = files, priorities = files.map { if (it.pad) 0 else 4 },
                trackers = (0 until t.length()).map { t.getString(it) }, isPrivate = s.optBoolean("private"),
            )
        }
    }
}
