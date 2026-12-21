package com.riffley.app.data

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R01 correction round 1, the parts that run without the audio engine: what a recording is finished with while its
 * save is delayed (R01-A), whether chords fixed by hand survive bars being added (R01-C), and whether Undo puts the
 * bass back with them (R01-D). The audio join (R01-B) and overlap behaviour are tested natively on real samples.
 */
class ContinuationTest {
    private val rate = 48_000
    private val C = Chord(0, ChordQuality.Major)
    private val G = Chord(7, ChordQuality.Major)
    private val Am = Chord(9, ChordQuality.Minor)
    private val F = Chord(5, ChordQuality.Major)

    /** The settings as the screen has them: what changes while a save is delayed. */
    private class Live(var bpm: Int, var beatsPerBar: Int, var recordBars: Int)

    private fun startFor(live: Live, keepBars: Int) = TakeStart(
        bpm = live.bpm, beatsPerBar = live.beatsPerBar, sampleRate = rate, recordBars = live.recordBars,
        startFrame = TakeGrid.barLine(keepBars, TakeGrid.barFrames(live.beatsPerBar, live.bpm, rate)),
        keepUntil = TakeGrid.barLine(keepBars, TakeGrid.barFrames(live.beatsPerBar, live.bpm, rate)), keepBars = keepBars,
    )

    /** Records "eight bars then four more" at 120 BPM, delays the save, changes [change] meanwhile, finishes it; the cut. */
    private fun cutAfterDelayedSave(change: (Live) -> Unit): Pair<Long?, Long?> = runBlocking {
        val live = Live(bpm = 120, beatsPerBar = 4, recordBars = 4)
        val started = startFor(live, keepBars = 8)
        val full = started.startFrame + started.stopFrame            // 24 s: 8 bars + 4 at 120 BPM in 4/4
        assertEquals(24L * rate, full)
        val queue = SaveQueue(this, Dispatchers.IO)
        val saving = CountDownLatch(1)
        var captured: Long? = null
        var legacy: Long? = null
        val job = queue.launch(stillOpen = { true }, work = { saving.await(5, TimeUnit.SECONDS) }) {
            // The follow-up: what the app did after the save answered.
            captured = started.cutFor(FloatArray(0), 1024, full)
            // The candidate c5336b5: kept bars captured, but the grid and bars-to-record read live at this moment.
            legacy = TakeGrid.cutForNewTake(FloatArray(0), 1024, TakeGrid.barFrames(live.beatsPerBar, live.bpm, rate), full, live.recordBars, started.keepBars)
        }
        assertTrue(queue.busy) // the transport could already be idle here
        change(live)           // the player touches the settings while the save is still running
        saving.countDown()
        job.join()
        captured to legacy
    }

    @Test
    fun tempoChangedDuringSavingCannotHideTheNewBarsOrTheOldOnes() {
        val (captured, legacy) = cutAfterDelayedSave { it.bpm = 240 }
        // Before: twelve bars at 240 BPM is a 12 s cut of a 24 s take: the four new bars and four seconds of old are hidden.
        assertEquals(12L * rate, legacy)
        // Now: the recording's own tempo and settings: nothing to cut, the whole twelve bars.
        assertNull(captured)
    }

    @Test
    fun meterChangedDuringSavingCannotMoveTheCut() {
        val (captured, legacy) = cutAfterDelayedSave { it.beatsPerBar = 3 }
        assertNotNull(legacy)
        assertTrue("the live meter hid part of the take", legacy!! < 24L * rate)
        assertNull(captured)
    }

    @Test
    fun barsToRecordChangedDuringSavingCannotMoveTheCut() {
        val (captured, legacy) = cutAfterDelayedSave { it.recordBars = 2 }
        assertNotNull(legacy)
        assertTrue(legacy!! < 24L * rate)
        assertNull(captured)
        val (c2, _) = cutAfterDelayedSave { it.recordBars = 0 } // "until stopped" chosen meanwhile: still the asked-for bars
        assertNull(c2)
    }

    @Test
    fun allThreeChangedAtOnceStillFinishesOnTheRecordingsOwnSettings() {
        val (captured, _) = cutAfterDelayedSave { it.bpm = 200; it.beatsPerBar = 7; it.recordBars = 1 }
        assertNull(captured)
    }

    @Test
    fun theGridCannotChangeFromRecordUntilTheTakeIsFinished() {
        assertFalse(GridLock.locked(transportBusy = false, guitarFinishing = false))
        assertTrue(GridLock.locked(transportBusy = true, guitarFinishing = false))
        assertTrue("idle transport but the save and cut are still to come", GridLock.locked(transportBusy = false, guitarFinishing = true))
    }

    @Test
    fun aRetriedSaveFinishesOnTheSettingsTheTakeWasRecordedWith() {
        val live = Live(120, 4, 4)
        val started = startFor(live, keepBars = 0).copy(startFrame = 0, keepUntil = 0)
        val retry = started.asNewTake()
        live.bpm = 60; live.recordBars = 0
        val full = TakeGrid.barLine(4, started.barFrames)
        assertNull(retry.cutFor(FloatArray(0), 1024, full)) // four bars at 120 BPM is exactly four bars
        assertEquals(0L, retry.startFrame)
        assertEquals(0, retry.keepBars)
    }

    @Test
    fun stopFrameIsTheRecordingsOwnBars() {
        assertEquals(4L * 96_000, TakeStart(120, 4, rate, 4, 0, 0, 0).stopFrame)
        assertEquals(-1L, TakeStart(120, 4, rate, 0, 0, 0, 0).stopFrame)
        // Awkward tempo: 97 BPM in 3/4 is 89072.16 frames a bar; three bars round to 267216 as a whole.
        assertEquals(267_216L, TakeStart(97, 3, rate, 3, 0, 0, 0).stopFrame)
    }

    // ---- R01-C: chords fixed by hand ----

    private fun editedChart(bars: Int, bpm: Int, bpb: Int = 4): ChordChart {
        val beats = List(bars * bpb) { i -> listOf(C, G, Am, F)[(i / bpb) % 4] }
        return ChordChart.fromDetected(DetectedChords(beats, 0, false), bpb, bpm).setChord(bars - 2, F) // a hand change in bar bars-1
    }

    /** The detector's own version of [editedChart]: what it found before the player's change. */
    private fun heard(bars: Int, bpm: Int, bpb: Int = 4): ChordChart {
        val beats = List(bars * bpb) { i -> listOf(C, G, Am, F)[(i / bpb) % 4] }
        return ChordChart.fromDetected(DetectedChords(beats, 0, false), bpb, bpm)
    }

    @Test
    fun sixteenBarsAt120ThenSixtyIsRefusedBeforeRecordingStarts() {
        val chart = editedChart(16, 120)
        assertEquals(64, chart.totalBeats)
        // The song is now at 60 BPM: the take is 8 bars on the new grid; the chart's 64 beats no longer line up with it.
        val keptBars = TakeGrid.barsCovering(TakeGrid.barLine(16, TakeGrid.barFrames(4, 120, rate)), TakeGrid.barFrames(4, 60, rate))
        assertEquals(8, keptBars)
        val tempo = ChordContinuation.refusal(chart, heard(16, 120), 60, 4, keptBars)!!
        assertTrue(tempo, tempo.contains("120 BPM") && tempo.contains("60 BPM"))
        // Same tempo, same meter: fine.
        assertNull(ChordContinuation.refusal(chart, heard(16, 120), 120, 4, 16))
        // Another meter: refused, and the message says it is the time signature.
        val meter = ChordContinuation.refusal(chart, heard(16, 120), 120, 3, 21)!!
        assertTrue(meter, meter.contains("4/4") && meter.contains("3/4") && !meter.contains("BPM"))
        // A chart that was never fixed by hand is simply listened for again: never a reason to refuse.
        assertNull(ChordContinuation.refusal(chart.copy(edited = false), null, 60, 3, 8))
        assertNull(ChordContinuation.refusal(null, null, 60, 3, 8))
    }

    @Test
    fun aCutTakeCanBeContinuedOnlyIfNoChordAfterTheCutWasChangedByHand() {
        // editedChart's hand change is in bar 7: after a cut at bar 4, the new bars would record over it.
        val tail = ChordContinuation.refusal(editedChart(8, 100), heard(8, 100), 100, 4, 4)!!
        assertTrue(tail, tail.contains("bar 7") && tail.contains("after the cut") && !tail.contains("BPM"))
        // Changed only in bar 2 (kept): fine, the bars after the cut were the detector's.
        val early = heard(8, 100).setChord(1, F)
        assertNull(ChordContinuation.refusal(early, heard(8, 100), 100, 4, 4))
        // A take longer than the chart: the bars it doesn't cover have no chords of the player's to lose.
        assertNull(ChordContinuation.refusal(early, heard(8, 100), 100, 4, 9))
        // What the detector heard isn't known: whether the tail was changed can't be told, so it is refused.
        val unknown = ChordContinuation.refusal(early, null, 100, 4, 4)!!
        assertTrue(unknown, unknown.contains("can't tell") && unknown.contains("bars 5–8"))
    }

    @Test
    fun aChartSavedBeforeTheTempoWasKeptIsNeverTrustedEvenWithMatchingBars() {
        val legacy = editedChart(8, 0)
        assertEquals(0, legacy.bpm)
        // Eight bars against an eight-bar take proves nothing: it may have been fixed at another tempo.
        for (kept in listOf(4, 8, 16)) {
            val m = ChordContinuation.refusal(legacy, heard(8, 0), 90, 4, kept)!!
            assertTrue(m, m.contains("earlier version") && m.contains("Listen again"))
        }
    }

    @Test
    fun theProductionMergeKeepsEveryKeptBeatEvenWhenTheNewDetectionIsShorter() {
        val old = editedChart(16, 120)
        // The detector came back with fewer beats than the bars that stayed (48 of 64).
        val found = ChordChart.fromDetected(DetectedChords(List(48) { G }, 0, false), 4, 120)
        val merged = ChordChart.continued(old, 16, found)!!
        assertEquals(old.chordPerBeat(), merged.chordPerBeat().take(64))
        assertEquals(64, merged.totalBeats)
        assertTrue(merged.edited)
        assertEquals(4, merged.beatsPerBar)
        assertFalse(merged.confirmed)
    }

    @Test
    fun theCandidateMergeLostBeatsAndKeptTheOldMeter() {
        // The merge as c5336b5 had it (inline in findChordsNow), kept here to show what was wrong with it.
        val old = editedChart(16, 120)
        val found = ChordChart.fromDetected(DetectedChords(List(36) { G }, 0, false), 3, 60) // 3/4 now: 12 bars of 3 beats
        val oldBeats = old.chordPerBeat()
        val merged = found.chordPerBeat().mapIndexed { i, c -> if (i < oldBeats.size) oldBeats[i] else c }
        val candidate = old.copy(spans = ChordChart.spansFrom(merged, 3, old.spans.map { it.startBeat }.toSet()), confirmed = false)
        assertEquals(36, candidate.totalBeats)   // 28 of the 64 fixed beats silently gone
        assertEquals(4, candidate.beatsPerBar)   // and spans built in 3/4 under a chart that still says 4/4
        assertNull(ChordChart.continued(old, 16, found)) // now: refused (meters differ), the fixed chart untouched
    }

    @Test
    fun theProductionMergeTakesOnlyTheNewBarsFromTheDetectorAndKeepsFixedBars() {
        val old = editedChart(8, 90)
        val found = ChordChart.fromDetected(DetectedChords(List(12 * 4) { Am }, 0, false), 4, 90)
        val merged = ChordChart.continued(old, 8, found)!!
        assertEquals(12, merged.barCount)
        assertEquals(old.chordPerBeat(), merged.chordPerBeat().take(32))
        assertEquals(List(16) { Am }, merged.chordPerBeat().drop(32))
        assertEquals(old.spans, merged.spans.take(old.spans.size)) // the player's splits and fixes stay
        assertEquals(90, merged.bpm)
        assertTrue(merged.edited)
    }

    @Test
    fun theMergeNeverMixesMeters() {
        val old = editedChart(4, 90, bpb = 4)
        val threeFour = ChordChart.fromDetected(DetectedChords(List(18) { G }, 0, false), 3, 90)
        assertNull(ChordChart.continued(old, 4, threeFour))
        // When the meters agree the result carries that meter, whatever the old chart said about itself.
        val merged = ChordChart.continued(old, 4, ChordChart.fromDetected(DetectedChords(List(24) { G }, 0, false), 4, 90))!!
        assertEquals(4, merged.beatsPerBar)
        assertTrue(merged.spans.all { it.startBeat / 4 == (it.endBeat - 1) / 4 }) // no span crosses a bar line
    }

    @Test
    fun theChartKeepsItsTempoOnDiskAndReadsOldFiles() {
        val chart = editedChart(4, 133)
        assertEquals(133, ChordChart.decode(ChordChart.encode(chart))!!.bpm)
        assertEquals(chart, ChordChart.decode(ChordChart.encode(chart)))
        // A file saved before the tempo was kept, and one a later version might add to, both still open.
        assertEquals(0, ChordChart.decode("riffley-chords 1\n4 0 Major 1 0\n0 4 0 0 -1\n")!!.bpm)
        assertEquals(133, ChordChart.decode("riffley-chords 1\n4 0 Major 1 0 133 extra\n0 4 0 0 -1\n")!!.bpm)
    }

    // ---- R01-D: the bass that follows the chords ----

    private fun note(start: Double, midi: Int) = PlayedNote(start, start + 0.5, midi)
    private val original = listOf(note(0.0, 36), note(0.5, 43), note(1.0, 36))
    private val extended = original + listOf(note(1.5, 38), note(2.0, 45))

    private fun meter(written: List<PlayedNote>, partId: Long = 77L) = ChordMeta(bassPart = 2, detectedAt = 5L, written = written, bassPartId = partId)

    @Test
    fun theBassThatFollowedTheChordsIsRememberedBeforeBarsAreAdded() {
        val saved = BassContinuation.before(meter(original), listOf(PartIdentity(2, 77L, original)))
        assertEquals(FollowingBass(77L, original), saved)
        // A bass the player has played or edited since does not follow: nothing to put back later.
        assertNull(BassContinuation.before(meter(original), listOf(PartIdentity(2, 77L, extended))))
        assertNull(BassContinuation.before(ChordMeta(), listOf(PartIdentity(2, 77L, original))))
        assertNull(BassContinuation.before(meter(original, partId = 99L), listOf(PartIdentity(2, 77L, original))))
    }

    @Test
    fun undoPutsTheGeneratedBassBackAndTheLinkStaysConsistentAfterReopening() {
        val saved = FollowingBass(77L, original)
        // The continuation extended the bass: the track plays `extended` and the chart's memory says so.
        val afterContinuation = meter(extended)
        assertTrue(BassLink.follows(afterContinuation, listOf(PartIdentity(2, 77L, extended))))
        // Undo: the bass track gets the original notes, and the chart's memory (snapshot) is the original meta.
        val restored = BassContinuation.toRestore(saved, afterContinuation.written, PartIdentity(2, 77L, extended))
        assertEquals(original, restored)
        val snapshotMeta = meter(original)
        // Saved and reopened: the link and the notes agree, so the bass follows the chords again.
        val reopenedMeta = ChordMeta.decode(ChordMeta.encode(snapshotMeta))
        assertEquals(snapshotMeta, reopenedMeta)
        assertTrue(BassLink.follows(reopenedMeta, listOf(PartIdentity(2, 77L, restored!!))))
    }

    @Test
    fun aBassPerformanceEditedAfterTheContinuationIsProtectedFromUndo() {
        val saved = FollowingBass(77L, original)
        val handEdited = extended.dropLast(1) + note(2.0, 47) // the player changed the last note
        assertNull(BassContinuation.toRestore(saved, extended, PartIdentity(2, 77L, handEdited)))
        // Another track in that slot, or none: not touched.
        assertNull(BassContinuation.toRestore(saved, extended, PartIdentity(2, 5L, extended)))
        assertNull(BassContinuation.toRestore(saved, extended, null))
        // No bass followed the chords: nothing to restore.
        assertNull(BassContinuation.toRestore(null, extended, PartIdentity(2, 77L, extended)))
        // The continuation wrote nothing (chart memory empty): the track is not ours to change.
        assertNull(BassContinuation.toRestore(saved, emptyList(), PartIdentity(2, 77L, emptyList())))
    }
}
