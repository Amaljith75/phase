package app.phase.stem

import app.phase.stem.audio.PlayQueue
import app.phase.stem.data.TrackEntity
import app.phase.stem.ui.playlist.matching
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueTest {
    private val ids = (0 until 10).map { "t$it" }

    @Test fun inOrderStartsAtTheTappedSong() {
        val q = PlayQueue(ids = ids).reordered(4)
        assertEquals((0 until 10).toList(), q.order)
        assertEquals(4, q.currentIndex)
    }

    @Test fun shufflePlaysTappedSongFirstThenEveryOtherOnce() {
        val q = PlayQueue(ids = ids, shuffle = true).reordered(7)
        assertEquals(0, q.pos)
        assertEquals(7, q.currentIndex)
        assertEquals((0 until 10).toSet(), q.order.toSet())
        assertEquals(10, q.order.size)
    }

    @Test fun turningShuffleOffKeepsTheCurrentSong() {
        val shuffled = PlayQueue(ids = ids, shuffle = true).reordered(3).copy(pos = 5)
        val cur = shuffled.currentIndex!!
        val plain = shuffled.copy(shuffle = false).reordered(cur)
        assertEquals(cur, plain.currentIndex)
    }

    @Test fun emptyQueue() {
        val q = PlayQueue().reordered(0)
        assertEquals(null, q.currentIndex)
    }

    @Test fun searchMatchesTitleArtistAlbumAllWords() {
        fun t(id: String, title: String, artist: String?, album: String?) = TrackEntity(
            id = id, title = title, artist = artist, album = album, durationMs = 1000,
            sourceFileName = "$id.mp3", mimeType = null, hasArtwork = false, importedAt = 0, sampleRate = 44100,
        )
        val lib = listOf(
            t("a", "Netru Ponavai", "Anirudh Ravichander", "Jailer 2"),
            t("b", "Hukum", "Anirudh Ravichander", "Jailer"),
            t("c", "Blinding Lights", "The Weeknd", null),
        )
        assertEquals(listOf("a", "b"), lib.matching("anirudh").map { it.id })
        assertEquals(listOf("a"), lib.matching("  anirudh   netru ").map { it.id })
        assertEquals(listOf("c"), lib.matching("WEEKND").map { it.id })
        assertEquals(listOf("a"), lib.matching("jailer 2").map { it.id })
        assertTrue(lib.matching("zzz").isEmpty())
        assertEquals(3, lib.matching("").size)
    }
}
