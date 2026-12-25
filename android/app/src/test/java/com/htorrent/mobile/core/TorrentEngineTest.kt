package com.htorrent.mobile.core

import com.htorrent.mobile.torrent.Magnets
import com.htorrent.mobile.torrent.TorrentEngine
import com.htorrent.mobile.torrent.TorrentFileInfo
import com.htorrent.mobile.torrent.TorrentInfo
import com.htorrent.mobile.torrent.TorrentPreview
import com.htorrent.mobile.torrent.Trackers
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class TorrentEngineTest {
    private val hash = "2c6b6858d61da9543d4231a71db4b1c9264b0685"

    @Test fun listensOnThePhonesOwnAddresses() {
        val addresses = listOf("192.168.1.20", "127.0.0.1", "fe80::1", "2001:db8::5", "192.168.1.20", "224.0.0.1").map { InetAddress.getByName(it) }
        assertEquals("192.168.1.20:40000,[2001:db8:0:0:0:0:0:5]:40000", TorrentEngine.listenString(addresses, 40000))
        // No usable address (or none could be read): every interface, as before.
        assertEquals("0.0.0.0:40000,[::]:40000", TorrentEngine.listenString(emptyList(), 40000))
        assertEquals("0.0.0.0:7,[::]:7", TorrentEngine.listenString(listOf(InetAddress.getByName("127.0.0.1")), 7))
    }

    @Test fun publicTorrentsGetExtraTrackersPrivateOnesNever() {
        val own = listOf("udp://own.example:80", "wss://webtorrent.example", Trackers.PUBLIC[0])
        val listed = listOf("https://listed.example/announce")
        val public = Trackers.combine(own, isPrivate = false, addPublic = true, listed = listed)
        assertEquals("udp://own.example:80", public.first())
        assertTrue(public.containsAll(Trackers.PUBLIC + listed))
        assertEquals(public.distinct(), public)
        assertFalse(public.any { it.startsWith("wss://") })
        assertEquals(listOf("udp://own.example:80", Trackers.PUBLIC[0]), Trackers.combine(own, isPrivate = true, addPublic = true, listed = listed))
        assertEquals(listOf("udp://own.example:80", Trackers.PUBLIC[0]), Trackers.combine(own, isPrivate = false, addPublic = false, listed = listed))
        // The engine refuses more than 128; the torrent's own trackers come first and are kept.
        val many = Trackers.combine(List(150) { "udp://t$it.example:80" }, isPrivate = false, addPublic = true, listed = emptyList())
        assertEquals(128, many.size)
        assertEquals("udp://t0.example:80", many.first())
    }

    @Test fun readsTrackerLists() {
        assertEquals(listOf("udp://a.example:1/announce", "https://b.example/announce"),
            Trackers.parse(listOf(" udp://a.example:1/announce ", "", "# comment://x", "https://b.example/announce", "udp://a.example:1/announce", "junk")))
    }

    @Test fun magnetHashesInHexBase32AndV2() {
        assertEquals(hash, Magnets.infoHash("magnet:?xt=urn:btih:${hash.uppercase()}&dn=x"))
        assertEquals(hash, Magnets.infoHash("magnet:?dn=x&xt=urn:btih:FRVWQWGWDWUVIPKCGGTR3NFRZETEWBUF"))
        val v2 = "a".repeat(64)
        assertEquals(v2, Magnets.infoHash("magnet:?xt=urn:btmh:1220$v2"))
        assertNull(Magnets.infoHash("magnet:?xt=urn:btih:nothex0000000000000000000000000000000000"))
        assertNull(Magnets.infoHash("https://example.org/a.torrent"))
        assertNull(Magnets.infoHash(null))
    }

    @Test fun magnetTrackersAndLookupTrackers() {
        val magnet = "magnet:?xt=urn:btih:$hash&dn=Ubuntu&tr=udp%3A%2F%2Fone.example%3A80&tr=https%3A%2F%2Ftwo.example%2Fannounce"
        assertEquals(listOf("udp://one.example:80", "https://two.example/announce"), Magnets.trackers(magnet))
        val more = TorrentPreview.withTrackers(magnet, listOf("udp://one.example:80", "udp://three.example:6969"))
        assertEquals(listOf("udp://one.example:80", "https://two.example/announce", "udp://three.example:6969"), Magnets.trackers(more))
    }

    @Test fun torrentChoicesSurviveSaving() {
        val info = TorrentInfo(
            source = "magnet:?xt=urn:btih:$hash", name = "Show S01", infoHash = hash, metainfo = "ZDQ6aW5mb2Vl",
            files = listOf(TorrentFileInfo(0, "Show/e1.mkv", 100, false), TorrentFileInfo(1, ".pad/1", 5, true), TorrentFileInfo(2, "Show/e2.mkv", 200, false)),
            priorities = listOf(7, 0, 0), trackers = listOf("udp://own.example:80"), isPrivate = true, sequential = true,
            downloadLimitKB = 500, uploadLimitKB = 50, seeding = true, uploaded = 1234, ratio = 0.5,
        )
        val back = TorrentInfo.fromJson(JSONObject(info.toJson().toString()))
        assertEquals(info.copy(peers = 0, seeds = 0, uploadSpeed = 0), back)
        assertEquals(100L, back.selectedSize)
        assertEquals(listOf("Show/e1.mkv"), back.selectedFiles.map { it.path })
        // Lists saved by older versions have none of the new fields.
        val old = TorrentInfo.fromJson(JSONObject("""{"source":"s","name":"n","infoHash":"$hash","metainfo":"","files":[],"priorities":[],"trackers":[]}"""))
        assertFalse(old.sequential || old.seeding || old.isPrivate)
        assertEquals(0L, old.downloadLimitKB)
    }

    @Test fun liveNumbersComeFromTheSnapshot() {
        val info = TorrentInfo("s", "n", hash, "", emptyList(), emptyList(), uploaded = 10, ratio = 0.1)
        val snap = JSONObject().put("peers", 9).put("seeds", 4).put("seeds_total", 120).put("peers_total", 30)
            .put("upload_speed", 2048).put("uploaded", 4096).put("ratio", 1.25)
        val live = info.withStats(snap)
        assertEquals(listOf(9, 4, 120, 30), listOf(live.peers, live.seeds, live.seedsTotal, live.peersTotal))
        assertEquals(2048L, live.uploadSpeed); assertEquals(4096L, live.uploaded); assertEquals(1.25, live.ratio, 0.0)
        // A snapshot without upload numbers keeps the last known ones.
        assertEquals(10L, info.withStats(JSONObject()).uploaded)
    }

    @Test fun sharedMagnetsNameTheTorrentAndItsTrackers() {
        val info = TorrentInfo("s", "Big Buck Bunny", hash, "", emptyList(), emptyList(), trackers = listOf("udp://own.example:80"))
        val magnet = info.magnet()
        assertEquals(hash, Magnets.infoHash(magnet))
        assertTrue(magnet.contains("&dn=Big+Buck+Bunny"))
        assertEquals(listOf("udp://own.example:80"), Magnets.trackers(magnet))
        assertTrue(info.copy(infoHash = "b".repeat(64)).magnet().startsWith("magnet:?xt=urn:btmh:1220" + "b".repeat(64)))
    }
}
