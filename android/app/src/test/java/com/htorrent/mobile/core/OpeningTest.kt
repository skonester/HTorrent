package com.htorrent.mobile.core

import com.htorrent.mobile.torrent.TorrentFileInfo
import com.htorrent.mobile.torrent.TorrentInfo
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which file of a finished torrent opens, and which of the phone's apps it is offered to. */
class OpeningTest {
    private fun torrent(vararg files: Pair<String, Long>, priorities: List<Int> = files.map { 4 }) =
        TorrentInfo("s", "Show", "a".repeat(40), "", files.mapIndexed { i, f -> TorrentFileInfo(i, f.first, f.second, false) }, priorities)

    @Test fun theVideoIsTheMainFile() {
        assertEquals("Show/film.mkv", torrent("Show/readme.nfo" to 1L, "Show/film.mkv" to 700L, "Show/extras.zip" to 900L, "Show/sample.mkv" to 20L).mainFile?.path)
        assertEquals("b.flac", torrent("cover.png" to 900L, "a.mp3" to 5L, "b.flac" to 50L).mainFile?.path)
        assertEquals("disc.iso", torrent("notes.txt" to 1L, "disc.iso" to 4000L).mainFile?.path)
        assertNull(torrent().mainFile)
    }

    @Test fun skippedFilesAreNeverTheMainFile() {
        assertEquals("two.mp4", torrent("one.mp4" to 900L, "two.mp4" to 100L, priorities = listOf(0, 4)).mainFile?.path)
    }

    @Test fun videosGoToTheVideoPlayer() {
        assertEquals("video/x-matroska", Opening.mimeType("film.mkv", "video/x-matroska"))
        // Not every phone knows every type, and some answer with one no player takes.
        assertEquals("video/*", Opening.mimeType("film.mkv", null))
        assertEquals("video/*", Opening.mimeType("film.AVI", "application/octet-stream"))
        assertEquals("video/*", Opening.mimeType("film.ts", "text/vnd.trolltech.linguist"))
        assertEquals("video/*", Opening.mimeType("film.m2ts", null))
        assertEquals("audio/*", Opening.mimeType("song.ogg", "application/ogg"))
        assertEquals("application/pdf", Opening.mimeType("book.pdf", "application/pdf; charset=binary"))
        assertEquals("*/*", Opening.mimeType("data.xyz", null))
    }

    @Test fun savedPlacesSurviveSaving() {
        val info = torrent("a.mkv" to 1L, "b.srt" to 1L).copy(saved = mapOf(0 to "content://media/external/downloads/5", 1 to "content://media/external/downloads/6"))
        assertEquals(info.saved, TorrentInfo.fromJson(JSONObject(info.toJson().toString())).saved)
        assertEquals(emptyMap<Int, String>(), TorrentInfo.fromJson(JSONObject("""{"source":"s","name":"n","infoHash":"x","metainfo":""}""")).saved)
    }

    @Test fun savedNames() {
        val info = torrent("Show/film.mkv" to 1L, "Show/film.srt" to 1L)
        assertEquals("film.mkv", info.savedName(info.files[0], alone = true))
        assertEquals("Show - film.srt", info.savedName(info.files[1], alone = false))
    }
}
