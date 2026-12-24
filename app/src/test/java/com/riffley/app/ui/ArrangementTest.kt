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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The compact arrangement's read-only previews show only what will actually play. */
class ArrangementTest {
    private val bar = Timeline.barSeconds(100, 4)
    private fun bar() = bar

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
        // Going to no chord is a change too (the chord card's dash), so the D before it is not drawn as carrying on.
        assertEquals(listOf(0 to "G", 8 to "D", 10 to NO_CHORD, 12 to "D", 16 to "G"), chordMarks(chart, 20))
        // Bars past the take (the chord card stops there too) are not named.
        assertEquals(listOf(0 to "G", 8 to "D", 10 to NO_CHORD, 12 to "D"), chordMarks(chart, 16))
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

    @Test fun noChordAtTheStartIsNotAChange() {
        val g = Chord(7, ChordQuality.Major)
        val chart = ChordChart(4, listOf(ChordSpan(0, 4, null), ChordSpan(4, 4, g), ChordSpan(8, 4, null), ChordSpan(12, 4, null)))
        assertEquals(listOf(4 to "G", 8 to NO_CHORD), chordMarks(chart, 16))
    }

    // 100 wide strip, one chord change every `step` px; every name is 20 px wide.
    private fun plan(step: Float, count: Int, width: Float = 20f, strip: Float = 100f) =
        planChordStrip(List(count) { it * step }, List(count) { width }, strip, pad = 3f, gap = 2f)

    @Test fun everyChangeInViewKeepsItsTickWhetherOrNotItsNameFits() {
        for (step in listOf(40f, 25f, 20f, 10f, 4f, 1f)) {
            val count = (100 / step).toInt().coerceAtLeast(1)
            val placed = plan(step, count)
            assertEquals("step $step", (0 until count).toList(), placed.map { it.index })
            assertTrue(placed.all { it.tick })
        }
    }

    @Test fun aNameIsWrittenOnlyWhereAllOfItFitsBeforeTheNextChange() {
        // 20 px of name + 3 left + 2 right needs 25 px between ticks.
        assertTrue(plan(25f, 4).all { it.named })
        assertTrue(plan(24f, 4).dropLast(1).none { it.named })
        // The last change may use the rest of the strip, and a name that would be cut at the edge becomes a dot.
        val last = plan(30f, 4).last()
        assertEquals(false, last.named)
        assertEquals(10f, last.room, 0f)
        // Nothing overlaps: every written name ends before the next tick.
        for (step in listOf(40f, 30f, 25f, 12f)) {
            val placed = plan(step, (100 / step).toInt())
            for ((a, b) in placed.zipWithNext()) if (a.named) assertTrue(a.x + 3f + 20f <= b.x)
        }
    }

    @Test fun aLongNameFollowedByAShortOneNoLongerHidesTheShortOne() {
        // "Cmaj7" (40 px) is followed by "G" (8 px) 30 px later: the old rule wrote Cmaj7 and dropped G.
        val placed = planChordStrip(listOf(0f, 30f, 60f), listOf(40f, 8f, 8f), 100f, pad = 3f, gap = 2f)
        assertEquals(3, placed.size)
        assertEquals(listOf(false, true, true), placed.map { it.named })
    }

    @Test fun aChordThatBeganBeforeTheLeftEdgeIsNamedThereWithoutATick() {
        val placed = planChordStrip(listOf(-30f, 40f), listOf(20f, 20f), 100f, pad = 3f, gap = 2f)
        assertEquals(listOf(0, 1), placed.map { it.index })
        assertEquals(0f, placed[0].x, 0f)
        assertEquals(false, placed[0].tick)
        assertEquals(true, placed[0].named)
        // One that ended before the edge, and one starting past the right edge, are not drawn.
        val outside = planChordStrip(listOf(-80f, -10f, 100f, 130f), listOf(20f, 20f, 20f, 20f), 100f, pad = 3f, gap = 2f)
        assertEquals(listOf(1), outside.map { it.index })
    }

    // Chords at 0 and 40 px on a 100 px strip, the last one ending at endX; a view can scroll along it.
    private fun lastChord(offset: Float, endX: Float) = planChordStrip(
        listOf(0f - offset, 40f - offset), listOf(20f, 20f), 100f, pad = 3f, gap = 2f, endX = endX - offset)

    @Test fun theLastChordIsCarriedIntoAWindowThatBeginsInsideIt() {
        // The last chord runs 40 to 90; the window starts at 60, inside it: named at the left edge, no tick.
        val placed = lastChord(offset = 60f, endX = 90f)
        assertEquals(listOf(1), placed.map { it.index })
        assertEquals(0f, placed[0].x, 0f)
        assertEquals(false, placed[0].tick)
        assertEquals(true, placed[0].named)
    }

    @Test fun theLastChordStopsAtTheEndOfTheSong() {
        // The window crosses the ending: the chord is drawn up to it, and its name must fit before it.
        val crossing = lastChord(offset = 20f, endX = 90f)
        assertEquals(listOf(0, 1), crossing.map { it.index })
        assertEquals(50f, crossing[1].room, 0f)
        val tight = planChordStrip(listOf(40f), listOf(20f), 100f, pad = 3f, gap = 2f, endX = 60f)
        assertEquals(false, tight.single().named)
        assertEquals(20f, tight.single().room, 0f)
    }

    @Test fun nothingIsDrawnFromTheEndOfTheSongOnwards() {
        // Window starting exactly at the ending: the last chord has ended.
        assertEquals(emptyList<Int>(), lastChord(offset = 90f, endX = 90f).map { it.index })
        // Entirely beyond it.
        assertEquals(emptyList<Int>(), lastChord(offset = 200f, endX = 90f).map { it.index })
        assertEquals(emptyList<Int>(), lastChord(offset = 91f, endX = 90f).map { it.index })
        // Just before it: still there.
        assertEquals(listOf(1), lastChord(offset = 89f, endX = 90f).map { it.index })
    }

    @Test fun theStripEndsAtWhicheverIsShorterTheChartOrTheEffectiveSong() {
        val g = Chord(7, ChordQuality.Major)
        val d = Chord(2, ChordQuality.Major)
        val chart = ChordChart(4, listOf(ChordSpan(0, 8, g), ChordSpan(8, 8, d)))      // 16 beats
        // An effective cut of 3 bars (12 beats): D is retained up to beat 12 only.
        assertEquals(12, chordStripEnd(chart.totalBeats, songBars = 3, beatsPerBar = 4))
        assertEquals(listOf(0 to "G", 8 to "D"), chordMarks(chart, 12))
        // A chart shorter than the song (2 bars of chords, 4 bars of song): it ends with the chart.
        val short = ChordChart(4, listOf(ChordSpan(0, 4, g), ChordSpan(4, 4, d)))
        assertEquals(8, chordStripEnd(short.totalBeats, songBars = 4, beatsPerBar = 4))
        assertEquals(16, chordStripEnd(chart.totalBeats, songBars = 0, beatsPerBar = 4))
        assertEquals(16, chordStripEnd(chart.totalBeats, songBars = 8, beatsPerBar = 4))
        // At 10 px per beat: a view starting at beat 9 of the 12-beat cut still shows D, one at beat 12 shows nothing.
        fun plan(marks: List<Float>, start: Float, end: Int) = planChordStrip(
            marks.map { (it - start) * 10f }, marks.map { 20f }, 100f, 3f, 2f, (end - start) * 10f)
        assertEquals(listOf(1), plan(listOf(0f, 8f), 9f, 12).map { it.index })
        assertEquals(emptyList<Int>(), plan(listOf(0f, 8f), 12f, 12).map { it.index })
        assertEquals(emptyList<Int>(), plan(listOf(0f, 8f), 20f, 12).map { it.index })
        // The shorter chart (G at 0, D at 4, ending at 8) in a 16-beat song: nothing is drawn from beat 8,
        // although the song goes on.
        assertEquals(listOf(1), plan(listOf(0f, 4f), 7f, 8).map { it.index })
        assertEquals(emptyList<Int>(), plan(listOf(0f, 4f), 8f, 8).map { it.index })
        assertEquals(emptyList<Int>(), plan(listOf(0f, 4f), 12f, 8).map { it.index })
    }

    @Test fun chordStripTextNamesEveryChangeForAScreenReader() {
        val marks = listOf(0 to "G", 6 to "D", 10 to NO_CHORD, 12 to "Em")
        assertEquals("Chords: G at bar 1, D at bar 2 beat 3, no chord at bar 3 beat 3, Em at bar 4",
            chordStripDescription(marks, 4))
    }

    @Test fun onlyBarsThatPlayCanBePlayedFrom() {
        // 100 BPM in 4/4: 2.4 s bars.
        val can = { bar: Int, take: Double, songBars: Int -> seekableBar(bar, bar(), 100, take, songBars) }
        assertTrue(can(1, 8 * bar, 8))
        assertTrue(can(8, 8 * bar, 8))
        assertFalse(can(9, 8 * bar, 8))
        assertFalse(can(0, 8 * bar, 8))
        // No take: nowhere to play from.
        assertFalse(can(1, 0.0, 0))
    }

    @Test fun aFractionalTailOrAnEffectiveCutAddsNoDestination() {
        // The recording runs 0.4 s past 8 bars, so the ruler shows a ninth bar: it starts inside the recording,
        // but it is not a bar of the song (the cut is at bar 8).
        val long = 8 * bar + 0.4
        assertEquals(9, Timeline.barsFor(long, bar))
        assertFalse(seekableBar(9, bar, 100, long, songBars = 8))
        assertTrue(seekableBar(8, bar, 100, long, songBars = 8))
        // A take cut back to 4 bars: its uncut tail is on the ruler for cut editing, but not a destination.
        for (b in 1..4) assertTrue("bar $b", seekableBar(b, bar, 100, 8 * bar, songBars = 4))
        for (b in 5..9) assertFalse("bar $b", seekableBar(b, bar, 100, 8 * bar, songBars = 4))
        // A recording just short of a bar line: the next bar would start after the audio, and the beat snap would
        // send it to the start.
        val short = 8 * bar - 0.01
        assertFalse(seekableBar(9, bar, 100, short, songBars = 0))
        assertTrue(seekableBar(8, bar, 100, short, songBars = 0))
    }

    @Test fun barsBeyondTheGuitarWhereNotesContinueAreNotDestinations() {
        // The guitar is 8 bars. A piano line runs to bar 12 (window fit), and the ruler labels those bars.
        val window = LaneWindow.forSong(8 * bar, 12 * bar, 0.0, bar)
        assertEquals(12, Timeline.barsFor(window.fit, bar))
        val bars = Timeline.barsFor(window.fit, bar)
        val labels = window.rulerLabels(width = 1200, barSeconds = bar, bars = bars, target = 100, textWidth = 20)
        assertTrue(labels.any { it.bar > 8 })
        val tapAt = { label: RulerLabel -> window.rulerTap(label.left + 1f, labels, 100, bar) {
            seekableBar(it, bar, 100, 8 * bar, songBars = 8) } }
        for (label in labels) {
            if (label.bar <= 8) assertEquals(Timeline.barStart(label.bar, bar), tapAt(label)!!, 1e-9)
            else assertNull("bar ${label.bar}", tapAt(label))
        }
        // The same ruler still reaches every bar for drawing and for cut editing.
        assertEquals(12, labels.maxOf { it.bar })
    }

    @Test fun everyDestinationTheRulerOffersIsOneTheViewModelKeepsWhereItIs() {
        // setPlayFrom snaps to the nearest beat and wraps to the start past the end of the recording.
        for (take in listOf(8 * bar, 8 * bar + 0.4, 8 * bar - 0.01, 8 * bar + 2.3)) {
            for (songBars in listOf(0, 4, 8)) for (b in 1..12) {
                if (!seekableBar(b, bar, 100, take, songBars)) continue
                val start = Timeline.barStart(b, bar)
                assertEquals("take $take, bar $b", start, Timeline.snapToBeat(start, 100, take), 1e-6)
            }
        }
    }
}
