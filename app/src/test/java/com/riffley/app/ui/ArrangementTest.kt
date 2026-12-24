package com.riffley.app.ui

import com.riffley.app.audio.Transport
import com.riffley.app.data.Chord
import com.riffley.app.data.ChordChart
import com.riffley.app.data.ChordQuality
import com.riffley.app.data.ChordSpan
import com.riffley.app.data.DrumFinder
import com.riffley.app.data.DrumPiece
import com.riffley.app.data.Groove
import com.riffley.app.data.GrooveHit
import com.riffley.app.data.Timeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The compact arrangement's read-only previews show only what will actually play. */
class ArrangementTest {
    private val bar = Timeline.barSeconds(100, 4)

    @Test fun drumLoopsFollowTheSongBarsFromBarOne() {
        assertEquals(listOf(0..1, 2..3, 4..5, 6..7), drumLoops(8))
        // An odd length ends with half a loop, as the engine cuts it.
        assertEquals(listOf(0..1, 2..3, 4..4), drumLoops(5))
        assertEquals(emptyList<IntRange>(), drumLoops(0))
        assertEquals(emptyList<IntRange>(), drumLoops(-1))
    }

    @Test fun drumLoopsCoverExactlyTheBarsThatGetHits() {
        // A groove with a hit on every 16th of both bars: every bar it reaches gets hits.
        val groove = Groove(1, "rock", 100, 1, 1, List(Groove.STEPS) { GrooveHit(it, 0f, DrumPiece.Kick, 100) })
        for (songBars in listOf(1, 2, 3, 7, 8, 16)) {
            val hits = DrumFinder.hits(groove, 100, songBars)
            val barsHit = (0 until hits.size / 3).map { (hits[it * 3] / bar + 1e-4).toInt() }.toSortedSet()
            val barsDrawn = drumLoops(songBars).flatMap { it.toList() }.toSortedSet()
            assertEquals("song of $songBars bars", barsHit, barsDrawn)
        }
    }

    @Test fun chordMarksNameEachChangeOnceAndStopAtTheTakesEnd() {
        val g = Chord(7, ChordQuality.Major)
        val d = Chord(2, ChordQuality.Major)
        val chart = ChordChart(
            beatsPerBar = 4,
            spans = listOf(
                ChordSpan(0, 4, g), ChordSpan(4, 4, g), ChordSpan(8, 2, d), ChordSpan(10, 2, null),
                ChordSpan(12, 4, d), ChordSpan(16, 4, g),
            ),
        )
        assertEquals(listOf(0 to "G", 8 to "D", 12 to "D", 16 to "G"), chordMarks(chart, 20))
        // Bars past the take (the chord card stops there too) are not named.
        assertEquals(listOf(0 to "G", 8 to "D", 12 to "D"), chordMarks(chart, 16))
        assertEquals(emptyList<Pair<Int, String>>(), chordMarks(chart, 0))
    }

    @Test fun everyRowUsesOneWindow() {
        val window = LaneWindow.forSong(8 * bar, 0.0, 0.0, bar).transform(4f, 0.5f)
        val state = RecorderUiState(take = TakeUi(seconds = 8 * bar, peaks = FloatArray(10)))
        // An open editor keeps the zoom it set; otherwise the rows show the whole song.
        assertSame(window, arrangementWindow(state, window, editing = true))
        val overview = arrangementWindow(state, window, editing = false)
        assertEquals(1f, overview.zoom)
        assertEquals(0.0, overview.start, 0.0)
        assertEquals(window.fit, overview.span, 1e-9)
        // A guitar take being recorded grows in the same view for the ruler, the lane and every other row.
        val live = state.copy(take = TakeUi(seconds = 3.0, live = true), transport = Transport.Recording)
        val growing = arrangementWindow(live, window, editing = true)
        assertEquals(16.0, growing.span, 1e-9)
        assertTrue(growing.x(3.0, 160f) == 30f)
    }

    @Test fun playheadIsTheSongPositionOnlyWhilePlaying() {
        val idle = RecorderUiState(playFromSeconds = 4.0, positionSeconds = 9.0)
        assertEquals(4.0, playheadSeconds(idle), 0.0)
        assertEquals(9.0, playheadSeconds(idle.copy(transport = Transport.Playing)), 0.0)
    }
}
