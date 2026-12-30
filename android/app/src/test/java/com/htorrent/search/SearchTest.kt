package com.htorrent.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Reads sample answers from each search source. The Windows app has the same samples in app_tests.blood. */
class SearchTest {
    private val http = SearchHttp()

    @Test fun piratebayParsesStringNumbersAndSkipsTheEmptyResultMarker() {
        val body = """[{"id":"59191690","name":"Ubuntu 22.04 LTS","info_hash":"2C6B6858D61DA9543D4231A71DB4B1C9264B0685","leechers":"1","seeders":"31","size":"3654957056","imdb":""}]"""
        val torrent = PirateBayProvider(http).parse(body).single()
        assertEquals("Ubuntu 22.04 LTS", torrent.title)
        assertEquals(3654957056, torrent.size)
        assertEquals(31, torrent.seeds)
        assertNull(torrent.imdbId)
        assertTrue(torrent.magnetUrl!!.startsWith("magnet:?xt=urn:btih:2C6B6858D61DA9543D4231A71DB4B1C9264B0685&dn=Ubuntu+22.04+LTS&tr="))
        val empty = """[{"id":"0","name":"No results returned","info_hash":"0000000000000000000000000000000000000000","leechers":"0","seeders":"0","size":"0"}]"""
        assertTrue(PirateBayProvider(http).parse(empty).isEmpty())
    }

    @Test fun ytsExpandsEachMovieIntoItsTorrents() {
        val body = """{"status":"ok","data":{"movie_count":8,"limit":1,"page_number":1,"movies":[{"id":59406,"url":"https://yts.gg/movies/x","imdb_code":"tt30849138","title_long":"Matrix: Generation (2024)",
            "torrents":[{"url":"https://yts.gg/torrent/download/A","hash":"ABCDEF0123456789ABCDEF0123456789ABCDEF01","quality":"1080p","type":"web","seeds":12,"peers":3,"size_bytes":1234}]}]}}"""
        val result = YtsProvider(http).parse(body)
        assertEquals("Matrix: Generation (2024) 1080p web", result.torrents.single().title)
        assertTrue(result.hasMoreResults)
    }

    @Test fun nyaaReadsTableRows() {
        val html = """<table class="torrent-list"><tbody><tr class="default">
            <td><a href="/?c=6_1" title="Software - Applications"><img src="x.png"></a></td>
            <td colspan="2"><a href="/view/96659#comments" class="comments">3</a><a href="/view/96659" title="Koha Live CD">Koha Live CD</a></td>
            <td class="text-center"><a href="/download/96659.torrent"></a><a href="magnet:?xt=urn:btih:45008e48c8800b7d7643337b2e70a634e4c69f6a&amp;dn=Koha"></a></td>
            <td class="text-center">624.0 MiB</td><td class="text-center">2009-11-03 07:03</td>
            <td class="text-center">7</td><td class="text-center">2</td><td class="text-center">0</td>
            </tr></tbody></table>"""
        val torrent = NyaaProvider(http).parse(html).torrents.single()
        assertEquals("Koha Live CD", torrent.title)
        assertEquals(7, torrent.seeds)
        assertEquals("45008E48C8800B7D7643337B2E70A634E4C69F6A", torrent.hash)
    }

    @Test fun x1337RowsNeedResolution() {
        val html = """<table class="table-list"><tbody><tr>
            <td class="coll-1 name"><a href="/sub/1/0/" class="icon"></a><a href="/torrent/123/Some-Movie/">Some Movie</a></td>
            <td class="coll-2 seeds">40</td><td class="coll-3 leeches">4</td><td class="coll-date">Jan. 1st</td>
            <td class="coll-4 size mob-uploader">1.5 GB<span class="seeds">40</span></td></tr></tbody></table>"""
        val result = X1337Provider(http).parse(html)
        assertTrue(result.requiresResolution)
        assertFalse(result.torrents.single().isResolved)
        assertEquals((1.5 * 1024 * 1024 * 1024).toLong(), result.torrents.single().size)
    }

    @Test fun internetArchiveItemsLinkToTheirTorrent() {
        val body = """{"response":{"numFound":2,"docs":[
            {"identifier":"night_of_the_living_dead","title":"Night of the Living Dead","item_size":"1234567","downloads":98765,"publicdate":"2004-03-01T00:00:00Z"},
            {"identifier":"x2","title":["First title","Second"]},{"title":"no id"}]}}"""
        val hits = ArchiveProvider(http).parse(body)
        assertEquals(2, hits.size)
        val first = hits[0]
        assertEquals("https://archive.org/download/night_of_the_living_dead/night_of_the_living_dead_archive.torrent", first.link)
        assertTrue(first.isResolved)
        assertEquals(1234567L, first.size); assertEquals(98765L, first.downloads); assertEquals(-1, first.seeds)
        assertTrue(first.date!! > 0)
        assertEquals("First title", hits[1].title)
        val url = ArchiveProvider.url("living dead", "movies")
        assertTrue(url.startsWith("https://archive.org/advancedsearch.php?q=title%3A%28living+dead%29+AND+mediatype%3A%28movies%29"))
        assertTrue(url.contains("&output=json"))
    }

    @Test fun torznabPrefersMagnetsAndReadsAttributes() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:torznab="http://torznab.com/schemas/2015/feed"><channel>
            <item><title>Debian 12 DVD</title><link>https://jackett.local/dl/1.torrent</link><size>4000000000</size>
              <pubDate>Mon, 10 Jun 2024 12:00:00 +0000</pubDate><enclosure url="https://jackett.local/dl/1.torrent" length="1" type="application/x-bittorrent"/>
              <torznab:attr name="seeders" value="55"/><torznab:attr name="peers" value="60"/>
              <torznab:attr name="magneturl" value="magnet:?xt=urn:btih:2c6b6858d61da9543d4231a71db4b1c9264b0685&amp;dn=Debian"/></item>
            <item><title>Only a file</title><enclosure url="https://jackett.local/dl/2.torrent" length="1" type="application/x-bittorrent"/>
              <torznab:attr name="infohash" value="45008e48c8800b7d7643337b2e70a634e4c69f6a"/></item>
            <item><title>Nothing to download</title></item>
            </channel></rss>"""
        val hits = TorznabProvider.parse(xml, "My Jackett")
        assertEquals(2, hits.size)
        assertEquals("magnet:?xt=urn:btih:2c6b6858d61da9543d4231a71db4b1c9264b0685&dn=Debian", hits[0].link)
        assertEquals(55, hits[0].seeds); assertEquals(60, hits[0].peers); assertEquals(4000000000L, hits[0].size)
        assertEquals("2C6B6858D61DA9543D4231A71DB4B1C9264B0685", hits[0].hash)
        assertTrue(hits[0].date!! > 0)
        assertEquals("https://jackett.local/dl/2.torrent", hits[1].link)
        assertEquals("45008E48C8800B7D7643337B2E70A634E4C69F6A", hits[1].hash)
        assertEquals(-1, hits[1].seeds)
    }

    @Test(expected = IOException::class) fun torznabErrorsBecomeTheSourcesError() {
        TorznabProvider.parse("""<?xml version="1.0"?><error code="100" description="Invalid API key"/>""", "x")
    }

    @Test fun torznabAddressesForJackettAndProwlarr() {
        val jackett = TorznabSource(name = "J", url = "http://192.168.1.10:9117/api/v2.0/indexers/all/results/torznab/", apiKey = " key ")
        assertEquals("http://192.168.1.10:9117/api/v2.0/indexers/all/results/torznab/api?t=search&q=big+buck&apikey=key",
            TorznabProvider.url(jackett, TorrentQuery(content = "big buck")))
        val prowlarr = TorznabSource(name = "P", url = "https://prowlarr.local/1/api?apikey=abc")
        assertEquals("https://prowlarr.local/1/api?apikey=abc&t=search&q=x&cat=2000", TorznabProvider.url(prowlarr, TorrentQuery(content = "x"), "2000"))
        assertEquals("https://prowlarr.local/1/api?apikey=abc&t=movie&imdbid=0944947", TorznabProvider.url(prowlarr, TorrentQuery(imdbId = "tt0944947")))
    }

    @Test(expected = IOException::class) fun torznabNeedsAWebAddress() {
        TorznabProvider.url(TorznabSource(name = "x", url = "ftp://nope"), TorrentQuery(content = "x"))
    }

    @Test fun theSameTorrentFromTwoSourcesShowsOnce() {
        fun hit(provider: String, hash: String?, seeds: Int, link: String = "magnet:?xt=urn:btih:$hash") =
            TorrentDescription(provider, link, "T", 1, seeds, 0, hash = hash)
        val merged = TorrentSearch.merge(listOf(
            hit("PirateBay", "2C6B6858D61DA9543D4231A71DB4B1C9264B0685", 5),
            hit("Jackett", "2c6b6858d61da9543d4231a71db4b1c9264b0685", 50),
            hit("YTS", null, 1, "https://x/1.torrent"),
            hit("PirateBay", "2C6B6858D61DA9543D4231A71DB4B1C9264B0685", 3),
        ))
        assertEquals(2, merged.size)
        assertEquals(50, merged[0].seeds)
        assertEquals("PirateBay, Jackett", merged[0].provider)
        assertEquals("YTS", merged[1].provider)
    }

    @Test fun providerSelectionHonoursTogglesCategoriesAndQueryKind() {
        TorrentSearch(defaultProviders(http, listOf(TorznabSource(name = "Mine", url = "https://idx.local/api")))).use { search ->
            val all = search.providers.map { it.name }.toSet()
            fun names(query: TorrentQuery) = search.providersFor(query, all).map { it.name }
            assertEquals(listOf("PirateBay", "YTS", "Nyaa", "1337x", "Internet Archive", "Mine"), names(TorrentQuery(content = "ubuntu")))
            assertEquals(listOf("YTS", "EZTV", "Mine"), names(TorrentQuery(imdbId = "tt0944947")))
            assertEquals(listOf("Nyaa", "Mine"), names(TorrentQuery(content = "x", category = Category.ANIME)))
            assertEquals(listOf("Internet Archive"), search.providersFor(TorrentQuery(content = "x", category = Category.BOOKS), setOf("Internet Archive", "YTS")).map { it.name })
        }
    }

    @Test fun fileSizesParse() {
        assertEquals(1024L, parseFileSize("1 KiB"))
        assertEquals(1536L * 1024, parseFileSize("1.5 MB"))
        assertNull(parseFileSize("big"))
    }
}
