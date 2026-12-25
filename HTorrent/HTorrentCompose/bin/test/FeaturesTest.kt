import com.htorrent.engine.IpBlocklist
import com.htorrent.engine.Session
import com.htorrent.engine.Trackers
import com.htorrent.search.ArchiveProvider
import com.htorrent.search.SearchHttp
import com.htorrent.search.TorrentDescription
import com.htorrent.search.TorrentQuery
import com.htorrent.search.TorrentSearch
import com.htorrent.search.TorznabProvider
import com.htorrent.search.TorznabSource
import com.htorrent.search.defaultProviders
import java.io.IOException
import java.net.InetAddress
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What 2.0 brought over from the Android app: search sources, merged results, blocklists, extra trackers, seeding limits. */
class FeaturesTest {
    private val http = SearchHttp()

    @Test fun `internet archive items link to their torrent`() {
        val body = """{"response":{"numFound":2,"docs":[
            {"identifier":"night_of_the_living_dead","title":"Night of the Living Dead","item_size":"1234567","downloads":98765,"publicdate":"2004-03-01T00:00:00Z"},
            {"identifier":"x2","title":["First title","Second"]},{"title":"no id"}]}}"""
        val hits = ArchiveProvider(http).parse(body)
        assertEquals(2, hits.size)
        assertEquals("https://archive.org/download/night_of_the_living_dead/night_of_the_living_dead_archive.torrent", hits[0].link)
        assertTrue(hits[0].isResolved)
        assertEquals(98765L, hits[0].downloads)
        assertEquals("First title", hits[1].title)
    }

    @Test fun `torznab prefers magnets and reads attributes`() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:torznab="http://torznab.com/schemas/2015/feed"><channel>
            <item><title>Debian 12 DVD</title><link>https://jackett.local/dl/1.torrent</link><size>4000000000</size>
              <torznab:attr name="seeders" value="55"/>
              <torznab:attr name="magneturl" value="magnet:?xt=urn:btih:2c6b6858d61da9543d4231a71db4b1c9264b0685&amp;dn=Debian"/></item>
            <item><title>Only a file</title><enclosure url="https://jackett.local/dl/2.torrent" length="1" type="application/x-bittorrent"/></item>
            </channel></rss>"""
        val hits = TorznabProvider.parse(xml, "My Jackett")
        assertEquals("magnet:?xt=urn:btih:2c6b6858d61da9543d4231a71db4b1c9264b0685&dn=Debian", hits[0].link)
        assertEquals(55, hits[0].seeds)
        assertEquals("https://jackett.local/dl/2.torrent", hits[1].link)
        assertFailsWith<IOException> { TorznabProvider.parse("""<?xml version="1.0"?><error code="100" description="Invalid API key"/>""", "x") }
        val jackett = TorznabSource(name = "J", url = "http://192.168.1.10:9117/api/v2.0/indexers/all/results/torznab/", apiKey = " key ")
        assertEquals("http://192.168.1.10:9117/api/v2.0/indexers/all/results/torznab/api?t=search&q=big+buck&apikey=key",
            TorznabProvider.url(jackett, TorrentQuery(content = "big buck")))
    }

    @Test fun `the same torrent from two sources shows once`() {
        fun hit(provider: String, hash: String?, seeds: Int, link: String = "magnet:?xt=urn:btih:$hash") =
            TorrentDescription(provider, link, "T", 1, seeds, 0, hash = hash)
        val merged = TorrentSearch.merge(listOf(
            hit("PirateBay", "2C6B6858D61DA9543D4231A71DB4B1C9264B0685", 5),
            hit("Jackett", "2c6b6858d61da9543d4231a71db4b1c9264b0685", 50),
            hit("YTS", null, 1, "https://x/1.torrent"),
        ))
        assertEquals(2, merged.size)
        assertEquals(50, merged[0].seeds)
        assertEquals("PirateBay, Jackett", merged[0].provider)
    }

    @Test fun `torznab indexers join the sources and are saved`() {
        val mine = TorznabSource(name = "Mine", url = "https://idx.local/api", apiKey = "secret")
        TorrentSearch(defaultProviders(http, listOf(mine))).use { search ->
            val all = search.providers.map { it.name }.toSet()
            assertEquals(listOf("PirateBay", "YTS", "Nyaa", "1337x", "Internet Archive", "Mine"), search.providersFor(TorrentQuery(content = "ubuntu"), all).map { it.name })
        }
        val store = IndexerStore(Files.createTempDirectory("htorrent-torznab").resolve("torznab.properties"))
        store.save(listOf(mine))
        assertEquals(listOf(mine), store.load())
    }

    @Test fun `blocklists read common formats and block their ranges`() {
        val list = IpBlocklist.parse("""
            # comment
            Bad people:1.2.3.0-1.2.3.255
            010.000.000.000 - 010.255.255.255 , 000 , Private
            020.000.000.000 - 020.255.255.255 , 200 , Allowed
            5.5.5.0/24
            1.2.3.100-1.2.4.10
        """.trimIndent())
        assertEquals(3, list.size) // two overlapping ranges merged
        assertTrue(list.blocks(InetAddress.getByName("1.2.3.4")))
        assertTrue(list.blocks(InetAddress.getByName("1.2.4.10")))
        assertFalse(list.blocks(InetAddress.getByName("1.2.4.11")))
        assertTrue(list.blocks(InetAddress.getByName("10.20.30.40")))
        assertFalse(list.blocks(InetAddress.getByName("20.1.1.1")))
        assertTrue(list.blocks(InetAddress.getByName("5.5.5.200")))
        assertTrue(list.blocks(InetAddress.getByName("::ffff:5.5.5.1")))
        assertFalse(list.blocks(InetAddress.getByName("2001:db8::1")))
        assertNull(IpBlocklist.parseLine("300.1.1.1-300.1.1.2"))
        assertFalse(IpBlocklist.EMPTY.blocks(InetAddress.getByName("1.2.3.4")))
    }

    @Test fun `tracker lists keep only usable trackers`() {
        val text = "udp://tracker.example:1337/announce\n\n# comment\nhttps://t.example/announce\nwss://web.example\nnot a url\nudp://tracker.example:1337/announce"
        assertEquals(listOf("udp://tracker.example:1337/announce", "https://t.example/announce"), Trackers.parseList(text))
    }

    @Test fun `public torrents get extra trackers, private ones never do`() {
        Session(Files.createTempDirectory("htorrent-extra"), enableDiscovery = false).use { session ->
            session.extraTrackers = Trackers.PUBLIC
            val magnet = "magnet:?xt=urn:btih:" + "ab".repeat(20) + "&dn=X&tr=udp%3A%2F%2Fown.example%3A80%2Fannounce"
            val torrent = session.addMagnet(magnet, Files.createTempDirectory("htorrent-extra-out"), start = false)
            val tiers = torrent.announceTiers().flatten()
            assertEquals("udp://own.example:80/announce", tiers.first())
            assertTrue(tiers.containsAll(Trackers.PUBLIC))
            assertEquals(1, torrent.addTrackers(listOf("http://new.example/announce", "udp://own.example:80/announce", "wss://no")))
            assertTrue("http://new.example/announce" in torrent.magnetLink().let { java.net.URLDecoder.decode(it, Charsets.UTF_8) })
            // The same magnet again: its new trackers join the torrent already listed.
            session.addMagnet(magnet + "&tr=udp%3A%2F%2Fsecond.example%3A80%2Fannounce", Files.createTempDirectory("htorrent-extra-out2"), start = false)
            assertTrue("udp://second.example:80/announce" in torrent.userTrackers)
            assertEquals(1, session.all().size)
        }
    }

    @Test fun `settings keep the new torrent options`() {
        val folder = Files.createTempDirectory("htorrent-settings2")
        val store = SettingsStore(folder.resolve("settings.properties"))
        val expected = AppSettings(folder.resolve("downloads").toString(), listenPort = 45000, seedRatio = 1.5, seedMinutes = 120,
            publicTrackers = false, trackerListUrl = "https://example.org/trackers.txt", ipFilterUrl = "https://example.org/list.gz",
            watchFolder = folder.resolve("watch").toString())
        store.save(expected)
        assertEquals(expected, store.load(folder.resolve("unused")))
        // A first launch makes up a port to keep.
        val fresh = SettingsStore(folder.resolve("new.properties")).load(folder)
        assertTrue(fresh.listenPort in 20000..59999)
    }

    @Test fun `durations read naturally`() {
        assertEquals("5 min", formatDuration(300))
        assertEquals("2 h 5 min", formatDuration(7500))
        assertEquals("1 d 1 h", formatDuration(90000))
    }
}
