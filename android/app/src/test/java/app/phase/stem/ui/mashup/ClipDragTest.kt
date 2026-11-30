package app.phase.stem.ui.mashup

import app.phase.stem.audio.DeckState
import app.phase.stem.audio.MashupState
import org.junit.Assert.assertEquals
import org.junit.Test

class ClipDragTest {
    private val len = 200f
    // A at 120 BPM, B at 100 BPM (synced up to 120 → ratio 1.2).
    private val m = MashupState(
        "id", "t",
        listOf(DeckState("a", "A", 120f, 0.1f), DeckState("b", "B", 100f, 0.37f, startBeats = 8)),
    )
    private val p = m.beatPeriod

    private fun startOf(s: MashupState, i: Int) = s.clipOf(i, s.decks[i], len).first
    private fun with(i: Int, d: DeckState) = m.copy(decks = m.decks.mapIndexed { k, x -> if (k == i) d else x })

    @Test fun moveSnapsToBeats() {
        val d = m.dragResult(1, m.decks[1], len, 1, 2.6f * p, Snap.BEAT)
        assertEquals(m.decks[1].startBeats + 3, d.startBeats)
        assertEquals(startOf(m, 1) + 3 * p, startOf(with(1, d), 1), 1e-4f)
    }

    @Test fun moveSnapsToBars() {
        val d = m.dragResult(1, m.decks[1], len, 1, -5.1f * p, Snap.BAR)
        assertEquals(startOf(m, 1) - 4 * p, startOf(with(1, d), 1), 1e-4f)
    }

    @Test fun freeMoveIsExact() {
        val d = m.dragResult(1, m.decks[1], len, 1, 0.123f, Snap.FREE)
        assertEquals(startOf(m, 1) + 0.123f, startOf(with(1, d), 1), 1e-3f)
    }

    @Test fun trimStartKeepsAudioInPlace() {
        for (snap in Snap.entries) {
            val d0 = m.decks[1]
            val ratio = m.ratio(d0)
            val d = m.dragResult(1, d0, len, 2, 3.3f * p, snap)
            val s = with(1, d)
            // Song time under any timeline point must not change.
            val t = startOf(s, 1) + 0.5f
            val before = d0.trimIn + (t - startOf(m, 1)) * ratio
            val after = d.trimIn + (t - startOf(s, 1)) * ratio
            assertEquals("snap $snap", before, after, 2e-3f)
        }
    }

    @Test fun trimStartCannotGoBeforeSongStart() {
        val d = m.dragResult(1, m.decks[1], len, 2, -10f * p, Snap.BEAT)
        assertEquals(0f, d.trimIn, 1e-4f)
    }

    @Test fun trimEndSnapsAndClamps() {
        val d0 = m.decks[0]
        val d = m.dragResult(0, d0, len, 3, -4.2f * p, Snap.BEAT)
        assertEquals(len - 4 * p * m.ratio(d0), d.trimOut, 1e-3f)
        val back = m.dragResult(0, d, len, 3, 100f, Snap.BEAT)
        assertEquals(0f, back.trimOut, 0f) // dragged past the end = play to the end
    }
}
