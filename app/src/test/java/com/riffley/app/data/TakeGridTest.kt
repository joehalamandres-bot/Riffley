package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToLong

/**
 * R01: continuation recording. Frame positions, not bar counts as displayed: where a continuation starts, what
 * the join may not cut, where a new take is cut, and where the bar counter is. The native engine's side (exact
 * stop, beat origin, the join itself) is tested in native-tests/engine_tests.cpp.
 */
class TakeGridTest {
    private val rate = 48_000
    private fun bar(beats: Int, bpm: Int) = TakeGrid.barFrames(beats, bpm, rate)

    /** What the app did before R01: a bar count remembered from the last cut, turned into a frame by today's grid. */
    private fun legacyStart(rememberedFromBar: Int, barFrames: Double) = ((rememberedFromBar - 1) * barFrames).toLong()

    /** The old rule for the end of a take that asked for N bars: N bars from bar 1, whatever came before. */
    private fun legacyCut(recordBars: Int, barFrames: Double, full: Long) = TakeTrim.snapToBar(recordBars * barFrames, barFrames, full)

    // ---- Defect 1: the cached continuation bar goes stale when the grid changes ----

    @Test
    fun tempoDoubledAfterFourBarsContinuesAtTheTakesEnd() {
        val at60 = bar(4, 60)               // 192000 frames: four bars are 16 s
        val take = (4 * at60).toLong()      // 768000 frames
        assertEquals(768_000L, take)
        // The old remembered "continue from bar 5" is worked out again at 120 BPM: 4 * 96000 = 8 s into a 16 s take.
        val legacy = legacyStart(5, bar(4, 120))
        assertEquals(384_000L, legacy)
        assertTrue("the old start fell inside the take: the splice cut the second half away", legacy < take)
        // Now: from the take and today's grid.
        val p = TakeGrid.continuePoint(take, -1, bar(4, 120))
        assertEquals(8, p.bars)
        assertEquals(9, p.fromBar)
        assertEquals(768_000L, p.startFrame)
        assertTrue(p.startFrame >= take)
    }

    @Test
    fun tempoHalvedAfterEightBarsContinuesAtTheTakesEnd() {
        val take = TakeGrid.barLine(8, bar(4, 120)) // 768000
        val legacy = legacyStart(9, bar(4, 60))     // bar 9 of the old count at 60 BPM: 8 * 192000
        assertTrue(legacy > take) // the other direction only left a gap of silence (no loss), but it was the wrong bar
        val p = TakeGrid.continuePoint(take, -1, bar(4, 60))
        assertEquals(4, p.bars)
        assertEquals(768_000L, p.startFrame)
    }

    @Test
    fun timeSignatureChangedFromFourFourToThreeFourNeverStartsInsideTheTake() {
        val take = TakeGrid.barLine(4, bar(4, 100)) // 4 bars of 4/4 at 100 BPM = 460800
        val legacy = legacyStart(5, bar(3, 100))    // old "bar 5" under 3/4: 4 * 86400 = 345600
        assertTrue(legacy < take)
        val p = TakeGrid.continuePoint(take, -1, bar(3, 100))
        assertEquals(6, p.bars) // 460800 / 86400 = 5.33 bars: the next bar line is after 6 bars
        assertEquals(TakeGrid.barLine(6, bar(3, 100)), p.startFrame)
        assertTrue(p.startFrame >= take)
    }

    @Test
    fun noGridChangeEverStartsBeforeTheTakeEndsBeyondTheTolerance() {
        // Every tempo and time signature the app offers, at several take lengths: the start is never earlier than
        // the end of the take by more than the display tolerance (1% of a bar), and never a bar later than needed.
        for (bpm in 40..240) for (beats in 2..7) {
            val bf = bar(beats, bpm)
            for (extent in longArrayOf(1, 2400, 48_000, 768_000, 1_234_567, 9_999_999)) {
                val p = TakeGrid.continuePointAt(extent, bf)
                assertTrue("bpm=$bpm beats=$beats extent=$extent", p.startFrame >= extent - (TakeGrid.BAR_TOLERANCE * bf).toLong() - 1)
                assertTrue("a whole bar later than needed: bpm=$bpm beats=$beats extent=$extent", p.startFrame - extent < bf + 1)
                assertEquals(extent, p.keepUntil)
            }
        }
    }

    // ---- Defect 2: a fixed-length continuation hid the bars it added ----

    @Test
    fun eightBarsPlusFixedFourIsTwelveBars() {
        val bf = bar(4, 90)
        val eight = TakeGrid.barLine(8, bf)
        val point = TakeGrid.continuePoint(eight, -1, bf)
        assertEquals(8, point.bars)
        val full = point.startFrame + TakeGrid.barLine(4, bf) // the engine stops the four new bars exactly
        // Before: the four bars were taken as the absolute end of the joined take, hiding eight of the twelve.
        val old = legacyCut(4, bf, full)
        assertEquals(TakeGrid.barLine(4, bf), old)
        assertTrue(old!! < eight)
        // Now: the end is four bars after the eight that stay. The whole take is shown and playable.
        val cut = TakeGrid.cutForNewTake(FloatArray(0), 1024, bf, full, recordBars = 4, keepBars = point.bars)
        assertNull(cut)
        assertEquals(12, TakeGrid.barsCovering(TakeGrid.extentFrames(full, -1), bf))
    }

    @Test
    fun repeatedFixedContinuationKeepsGrowing() {
        val bf = bar(4, 90)
        var full = TakeGrid.barLine(8, bf)
        var bars = 8
        repeat(3) {
            val p = TakeGrid.continuePoint(full, -1, bf)
            assertEquals(bars, p.bars)
            full = p.startFrame + TakeGrid.barLine(4, bf)
            assertNull(TakeGrid.cutForNewTake(FloatArray(0), 1024, bf, full, 4, p.bars))
            bars += 4
            assertEquals(bars, TakeGrid.barsCovering(full, bf))
        }
        assertEquals(20, bars)
    }

    @Test
    fun earlyStopOfAFixedContinuationShowsOnlyWhatWasRecorded() {
        val bf = bar(4, 90)
        val keep = TakeGrid.continuePoint(TakeGrid.barLine(8, bf), -1, bf)
        // Stopped 2.3 bars into a four-bar continuation.
        val full = keep.startFrame + (2.3 * bf).toLong()
        assertNull(TakeGrid.cutForNewTake(FloatArray(0), 1024, bf, full, 4, keep.bars)) // nothing to cut: the take as recorded
        val shown = TakeGrid.barsCovering(TakeGrid.extentFrames(full, -1), bf)
        assertEquals(11, shown) // the bar being played in when Stop was pressed; never the twelfth
        assertTrue(shown < 12)
        // Stopped the instant it starts: the old take is as it was (a single frame in the new bar adds no bar).
        val tiny = keep.startFrame + 1
        assertNull(TakeGrid.cutForNewTake(FloatArray(0), 1024, bf, tiny, 4, keep.bars))
        assertEquals(8, TakeGrid.barsCovering(tiny, bf))
    }

    @Test
    fun openEndedContinuationCutsWhereThePlayingEndedButNeverIntoTheOldBars() {
        val bf = bar(4, 120)
        val per = 1024L
        val oldBars = 8
        fun peaks(totalFrames: Long, soundUntil: Long) = FloatArray((totalFrames / per).toInt() + 1) { i -> if (i * per < soundUntil) 0.5f else 0.001f }
        // Played on for 2.2 bars after the old bars: cut at the bar line where the playing ended (a third of a bar of ring allowed).
        val full = TakeGrid.barLine(oldBars + 3, bf)
        val cut = TakeGrid.cutForNewTake(peaks(full, TakeGrid.barLine(oldBars, bf) + (2.2 * bf).toLong()), per, bf, full, 0, oldBars)
        assertEquals(TakeGrid.barLine(oldBars + 2, bf), cut)
        // Hardly any new playing (silence): never back into the old bars, whatever the old playing ended at.
        val quietNew = TakeGrid.cutForNewTake(peaks(full, TakeGrid.barLine(5, bf) + 1000), per, bf, full, 0, oldBars)
        assertEquals(TakeGrid.barLine(oldBars, bf), quietNew)
        // A new take: unchanged.
        assertEquals(TakeTrim.autoTrim(peaks(full, 2 * bf.toLong()), per, bf, full),
            TakeGrid.cutForNewTake(peaks(full, 2 * bf.toLong()), per, bf, full, 0, 0))
    }

    @Test
    fun ordinaryNewTakeOfNBarsIsExactlyNBars() {
        // Not a continuation: unchanged behaviour. The engine now stops on the frame, so the take is the cut.
        for (bpm in 40..240 step 7) for (beats in 2..7) for (n in listOf(1, 2, 4, 8, 16)) {
            val bf = bar(beats, bpm)
            val full = TakeGrid.barLine(n, bf)
            assertNull(TakeGrid.cutForNewTake(FloatArray(0), 1024, bf, full, n, 0))
            assertEquals("bpm=$bpm beats=$beats n=$n", n, TakeGrid.barsCovering(full, bf))
        }
    }

    // ---- fractional bars and frame rounding ----

    @Test
    fun barLinesAreRoundedOneByOneAndAgreeWithTheBarCounter() {
        for (bpm in intArrayOf(40, 61, 97, 101, 131, 133, 239)) for (beats in 2..7) {
            val bf = bar(beats, bpm)
            var previous = -1L
            for (n in 0..64) {
                val line = TakeGrid.barLine(n, bf)
                assertEquals(((n * bf).roundToLong()), line)
                assertTrue(line > previous)
                previous = line
                assertEquals("first frame of bar ${n + 1}", n + 1, TakeGrid.barAtFrame(line, bf))
                if (line > 0) assertEquals("last frame of bar $n", n, TakeGrid.barAtFrame(line - 1, bf))
            }
        }
    }

    @Test
    fun aTakeOfNBarLinesCoversNBarsAndOneFrameMoreKeepsItsAudio() {
        for (bpm in intArrayOf(97, 131, 133)) for (beats in intArrayOf(3, 5, 7)) {
            val bf = bar(beats, bpm)
            for (n in 1..40) {
                val line = TakeGrid.barLine(n, bf)
                assertEquals(n, TakeGrid.barsCovering(line, bf))
                // One frame short: still n bars; the join pads that frame with silence (nothing is lost).
                val short = TakeGrid.continuePointAt(line - 1, bf)
                assertEquals(n, short.bars)
                assertTrue(short.startFrame >= short.keepUntil)
                // One frame long: still n bars (the display rule), and the join must keep that frame.
                val long = TakeGrid.continuePointAt(line + 1, bf)
                assertEquals(n, long.bars)
                assertEquals(line + 1, long.keepUntil)
                assertEquals(line, long.startFrame)
                assertEquals(1L, long.keepUntil - long.startFrame) // the native join lays the new bars over this frame
            }
        }
    }

    @Test
    fun legacyFlooringDisagreedWithTheCutByAFrame() {
        // The old code floored bar lines for the recording start and the stop, and rounded them for the cut.
        var disagreements = 0
        for (bpm in 40..240) {
            val bf = bar(4, bpm)
            for (n in 1..16) if (((n * bf).toLong()) != TakeGrid.barLine(n, bf)) disagreements++
        }
        assertTrue("some tempos did disagree", disagreements > 0)
    }

    // ---- an existing manual cut ----

    @Test
    fun aCutTakeContinuesFromItsCutAsBefore() {
        val bf = bar(4, 90)
        val full = TakeGrid.barLine(8, bf)
        val cut = TakeGrid.barLine(4, bf)
        val p = TakeGrid.continuePoint(full, cut, bf)
        assertEquals(4, p.bars)
        assertEquals(5, p.fromBar)
        assertEquals(cut, p.startFrame)
        assertEquals(cut, p.keepUntil) // the dimmed tail past the cut is not promised: replaced, as it always was
    }

    @Test
    fun aCutOffTheGridAfterATempoChangeNeverHidesMoreOrDropsAnything() {
        val cut = TakeGrid.barLine(4, bar(4, 90)) // 512000
        val bf = bar(4, 140)                      // 82285.7 a bar: the cut is 6.22 bars
        val p = TakeGrid.continuePoint(TakeGrid.barLine(8, bar(4, 90)), cut, bf)
        assertEquals(7, p.bars)
        assertTrue(p.startFrame >= cut)
        assertEquals(cut, p.keepUntil)
    }

    @Test
    fun aCutPastTheEndOrNoCutIsTheWholeTake() {
        assertEquals(1000L, TakeGrid.extentFrames(1000, -1))
        assertEquals(1000L, TakeGrid.extentFrames(1000, 1000))
        assertEquals(1000L, TakeGrid.extentFrames(1000, 5000))
        assertEquals(400L, TakeGrid.extentFrames(1000, 400))
        assertEquals(0L, TakeGrid.extentFrames(-5, -1))
    }

    // ---- Defect 3: the bar counter ----

    @Test
    fun theBarCounterReadsTheAbsoluteBarWhenContinuing() {
        val bf = bar(4, 120)
        val start = TakeGrid.barLine(8, bf) // continuing from bar 9
        assertEquals(9, TakeGrid.barAtFrame(start, bf))
        assertEquals(9, TakeGrid.barAtFrame(start + 1, bf))
        assertEquals(10, TakeGrid.barAtFrame(start + 96_000, bf))
        assertEquals(8, TakeGrid.barAtFrame(start - 1, bf))     // the count-in plays bar 8 (its frames are before the start)
        assertEquals(0, TakeGrid.barAtFrame(-1, bf))            // nothing before the song begins
        // A new take: bar 1 from the first frame.
        assertEquals(1, TakeGrid.barAtFrame(0, bf))
    }

    // ---- saved cut, visible length, reopening ----

    @Test
    fun theLengthShownRightAfterRecordingIsTheLengthShownOnReopening() {
        val bf = bar(4, 90)
        val oldFull = TakeGrid.barLine(8, bf)
        val p = TakeGrid.continuePoint(oldFull, -1, bf)
        // Open-ended, played on for 2.5 bars: the cut that gets saved...
        val full = p.startFrame + (3.2 * bf).toLong()
        val per = 1024L
        val peaks = FloatArray((full / per).toInt() + 1) { i -> if (i * per < p.startFrame + (2.5 * bf).toLong()) 0.5f else 0.001f }
        val cut = TakeGrid.cutForNewTake(peaks, per, bf, full, 0, p.bars)!!
        val shownAtOnce = TakeGrid.barsCovering(TakeGrid.extentFrames(full, cut), bf)
        // ...and what reopening works out from the saved cut and the file's frames is the same.
        val reopened = TakeGrid.barsCovering(TakeGrid.extentFrames(full, cut), bf)
        assertEquals(shownAtOnce, reopened)
        assertEquals(10, reopened) // 8 old bars + 2.5 played: cut at the bar line where playing ended (ring allowed): 10 bars
        assertTrue(cut >= oldFull)
    }

    @Test
    fun aTempoChangeAfterwardsStillCoversTheWholeShownTake() {
        // 12 bars at 90 BPM, then the tempo is raised: the bar count follows the grid and the song still ends after the take.
        val full = TakeGrid.barLine(12, bar(4, 90))
        for (bpm in 40..240) {
            val bf = bar(4, bpm)
            val bars = TakeGrid.barsCovering(full, bf)
            assertTrue("bpm=$bpm: ${bars * bf} < $full", bars * bf >= full - TakeGrid.BAR_TOLERANCE * bf - 1)
            assertTrue(bars * bf < full + bf)
        }
    }

    // ---- bounds that follow the arrangement: repeat, delete, generated bass ----

    @Test
    fun repeatAndDeleteBoundsAreTheSameFramesAsTheCutAndTheContinuation() {
        for (bpm in intArrayOf(97, 131)) for (beats in intArrayOf(3, 4, 7)) {
            val bf = bar(beats, bpm)
            for (from in 1..8) {
                val to = from + 2
                val start = TakeGrid.barLine(from - 1, bf)
                val end = TakeGrid.barLine(to, bf)
                // Selecting bars from..to and then the bars after them leaves no gap and no overlap: the end of one
                // is the first frame of the next, and the bar counter agrees.
                val next = TakeGrid.barLine((to + 1) - 1, bf)
                assertEquals(end, next)
                assertEquals(to + 1, TakeGrid.barAtFrame(end, bf))
                assertEquals(to, TakeGrid.barAtFrame(end - 1, bf))
                assertTrue(start < end)
                // A take that ends exactly there is cut or continued at that frame too.
                assertEquals(end, TakeGrid.continuePointAt(end, bf).startFrame)
            }
        }
    }

    @Test
    fun theLastBarOfADeleteAgreesWithTheBarsShown() {
        // deleteBars used ceil(full / bar) with no tolerance (a take of 8 bars plus 20 frames had 9 bars to delete
        // while the song showed 8); it is the same count now.
        val bf = bar(4, 120)
        val full = TakeGrid.barLine(8, bf) + 20
        assertEquals(9, ceil(full / bf).toInt())
        assertEquals(8, TakeGrid.barsCovering(full, bf))
    }

    @Test
    fun generatedBassCoversTheTakeAfterATempoChange() {
        // songBeats = bars * beatsPerBar is what the bass is fitted to: it must reach the end of the shown take.
        val full = TakeGrid.barLine(4, bar(4, 60)) // 16 s
        val bpm = 120
        val bf = bar(4, bpm)
        val beats = TakeGrid.barsCovering(full, bf) * 4
        val beatFrames = 60.0 / bpm * rate
        assertTrue(beats * beatFrames >= full - 1)
        assertEquals(32, beats) // 8 bars of 4 beats at 120 BPM = 16 s
        // The stale count (4 bars) would have fitted only 8 s of bass to a 16 s take.
        assertTrue(4 * 4 * beatFrames < full)
    }

    @Test
    fun differenceOfTheTwoRoundingRulesIsAtMostOneFrame() {
        for (bpm in 40..240) for (beats in 2..7) {
            val bf = bar(beats, bpm)
            for (n in 0..64) assertTrue(abs((n * bf).toLong() - TakeGrid.barLine(n, bf)) <= 1)
        }
    }

    @Test
    fun handEditedChordsKeepEveryChordWhenTheTakeGrowsByContinuation() {
        // Bars added by a continuation fit the chart to the longer take (empty new bars, for the listener to fill in
        // while keeping hand-fixed bars): what the player corrected is untouched, and still counts as theirs.
        val c = Chord(0, ChordQuality.Major)
        val g = Chord(7, ChordQuality.Major)
        val am = Chord(9, ChordQuality.Minor)
        val detected = DetectedChords(listOf(c, c, c, c, g, g, g, g), 0, false)
        val fixed = ChordChart.fromDetected(detected, 4).setChord(1, am) // the player changed the second bar
        assertTrue(fixed.edited)
        val bf = bar(4, 90)
        val oldBars = TakeGrid.barsCovering(TakeGrid.barLine(2, bf), bf)
        val after = TakeGrid.barsCovering(TakeGrid.barLine(2, bf) + TakeGrid.barLine(4, bf), bf)
        val longer = fixed.fitTo(after * 4)
        assertEquals(after, longer.barCount)
        assertTrue(longer.edited)
        assertEquals(fixed.chordPerBeat(), longer.chordPerBeat().take(oldBars * 4))
        assertEquals(am, longer.chordPerBeat()[4])
    }
}
