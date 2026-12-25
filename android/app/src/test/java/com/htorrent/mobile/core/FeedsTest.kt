// Portions adapted from Dlora (https://github.com/Amitk2108/dlora). Copyright (C) 2026 Amit Kumar and the Dlora contributors.
// Modified for HTorrent by Skonester on 2026-12-24. Licensed under GPL-3.0; see android/DLORA-NOTICE.md.
package com.htorrent.mobile.core

import com.htorrent.mobile.feeds.RssParser
import com.htorrent.mobile.torrent.IpFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedsTest {
    @Test fun readsBlocklistFormats() {
        assertEquals("1.2.3.4" to "1.2.3.255", IpFilter.parseLine("Some Range:1.2.3.4-1.2.3.255"))
        assertEquals("1.2.3.4" to "1.2.3.5", IpFilter.parseLine("name:with:colons:1.2.3.4-1.2.3.5"))
        // eMule .dat: padded octets, level 0-127 blocks, above 127 allows.
        assertEquals("1.2.3.0" to "1.2.3.255", IpFilter.parseLine("001.002.003.000 - 001.002.003.255 , 000 , Some ISP"))
        assertNull(IpFilter.parseLine("001.002.003.000 - 001.002.003.255 , 200 , Allowed"))
        assertEquals("10.0.0.0" to "10.255.255.255", IpFilter.parseLine("10.0.0.0/8"))
        assertEquals("8.8.8.8" to "8.8.8.8", IpFilter.parseLine("8.8.8.8/32"))
        assertEquals("9.9.9.9" to "9.9.9.9", IpFilter.parseLine("9.9.9.9"))
        // A reversed range is turned around rather than dropped.
        assertEquals("5.5.5.1" to "5.5.5.9", IpFilter.parseLine("x:5.5.5.9-5.5.5.1"))
        listOf("", "# comment", "// comment", "1.2.3", "300.1.1.1-300.1.1.2", "1.2.3.4/40", "a.b.c.d").forEach { assertNull(it, IpFilter.parseLine(it)) }
        assertEquals(2, IpFilter.parse("# list\nA:1.1.1.1-1.1.1.2\n\nB:2.2.2.2-2.2.2.3\n").size)
    }

    @Test fun readsRssWithTorrentFields() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:torrent="http://xmlns.ezrss.it/0.1/">
              <channel>
                <title>Example tracker</title>
                <item>
                  <title>Show S01E02 1080p</title>
                  <guid>ep-2</guid>
                  <pubDate>Tue, 03 Dec 2024 10:00:00 +0000</pubDate>
                  <torrent:magnetURI><![CDATA[magnet:?xt=urn:btih:2c6b6858d61da9543d4231a71db4b1c9264b0685&dn=Show]]></torrent:magnetURI>
                  <torrent:contentLength>1073741824</torrent:contentLength>
                  <enclosure url="https://example.org/ep2.torrent" length="1234" type="application/x-bittorrent"/>
                </item>
                <item>
                  <title>Podcast episode</title>
                  <enclosure url="https://example.org/ep.mp3" length="5000" type="audio/mpeg"/>
                </item>
                <item><title>No link</title></item>
              </channel>
            </rss>"""
        val (title, items) = RssParser.parse(xml)
        assertEquals("Example tracker", title)
        assertEquals(2, items.size)
        val ep = items[0]
        assertEquals("ep-2", ep.id)
        assertTrue(ep.link.startsWith("magnet:?xt=urn:btih:2c6b"))
        assertEquals(1073741824L, ep.size)
        assertTrue(ep.date > 0)
        assertEquals("https://example.org/ep.mp3", items[1].link)
        assertEquals("audio/mpeg", items[1].type)
        // No guid: the link identifies the item.
        assertEquals("https://example.org/ep.mp3", items[1].id)
    }

    @Test fun readsAtom() {
        val xml = """<feed xmlns="http://www.w3.org/2005/Atom">
              <title>Atom feed</title>
              <entry>
                <title>Release 1.0</title><id>urn:1</id><updated>2024-12-03T10:00:00Z</updated>
                <link rel="alternate" href="https://example.org/page"/>
                <link rel="enclosure" href="https://example.org/r.torrent" type="application/x-bittorrent"/>
              </entry>
            </feed>"""
        val (title, items) = RssParser.parse(xml)
        assertEquals("Atom feed", title)
        assertEquals("https://example.org/r.torrent", items.single().link)
        assertEquals("application/x-bittorrent", items.single().type)
        assertEquals("urn:1", items.single().id)
        assertTrue(items.single().date > 0)
    }

    @Test fun matchesWordsAndPatterns() {
        assertTrue(RssParser.matches("Show.S02E05.1080p.WEB", "1080p s02", ""))
        assertFalse(RssParser.matches("Show.S02E05.720p.WEB", "1080p s02", ""))
        assertTrue(RssParser.matches("Show.S02E05.1080p", "/S0[1-3]E\\d+/", ""))
        assertFalse(RssParser.matches("Show.S04E05.1080p", "/S0[1-3]E\\d+/", ""))
        assertFalse(RssParser.matches("Movie 2024 HDTS", "", "cam, hdts"))
        assertTrue(RssParser.matches("Anything", "", ""))
        // A broken pattern matches nothing instead of failing the check.
        assertFalse(RssParser.matches("Anything", "/[unclosed/", ""))
    }
}
