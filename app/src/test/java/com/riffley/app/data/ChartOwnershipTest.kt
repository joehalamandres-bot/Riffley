package com.riffley.app.data

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R01 correction round 2: who owns which bars of the chord chart when bars are added to a take (C1), Listen again
 * and Undo (C2), Repeat and Delete on another grid (C3), older charts and the wording (C4), and the grid a retried
 * save's chords are found on (A).
 *
 * The ViewModel can't run here (it needs Android), so [Song] below plays its part: each method is the ViewModel's
 * method of the same name reduced to what it does with the chart, calling the same production decisions
 * ([ChordFollowUp], [ChordJobs], [ChartArrangement], [ChordContinuation]) in the same order, and [TakeFinish.run]
 * drives the order a finished take goes through (Undo step, reload, cut, chords) exactly as in the app.
 */
class ChartOwnershipTest {
    private val C = Chord(0, ChordQuality.Major)
    private val G = Chord(7, ChordQuality.Major)
    private val Am = Chord(9, ChordQuality.Minor)
    private val F = Chord(5, ChordQuality.Major)
    private val Dm = Chord(2, ChordQuality.Minor)
    private val E = Chord(4, ChordQuality.Major)

    private fun chart(perBar: List<Chord?>, bpm: Int, bpb: Int = 4): ChordChart =
        ChordChart.fromDetected(DetectedChords(perBar.flatMap { c -> List(bpb) { c } }, 0, false), bpb, bpm)

    /** The app's chart state and the steps a guitar take goes through, as the ViewModel has them. */
    private inner class Song(var chart: ChordChart?, var detected: ChordChart?, var bpm: Int = 120, var bpb: Int = 4) {
        var songBars = chart?.barCount ?: 0
        val jobs = ChordJobs()
        var takeFinishing = false
        var undoChart: ChordChart? = null
        var undoSteps = 0
        var ticket = 0L

        // RiffleyViewModel.applyTrim (the chart part): the take's length changed.
        fun applyTrim(bars: Int) {
            songBars = bars
            when (val next = ChordFollowUp.afterLength(chart, songBars, bpb, jobs.busy || takeFinishing)) {
                ChordFollowUp.Length.Keep -> Unit
                is ChordFollowUp.Length.Fit -> chart = next.chart
                ChordFollowUp.Length.Listen -> findChordsNow(ChordRequest.Follow(bpm, bpb))
            }
        }

        // RiffleyViewModel.findChordsNow, up to the detector.
        fun findChordsNow(r: ChordRequest) {
            ticket = jobs.start(r)
        }

        // RiffleyViewModel.findChordsNow, once the detector has answered [found] for [forTicket].
        fun answer(found: ChordChart?, forTicket: Long = ticket): Boolean {
            val request = jobs.running ?: return false
            if (!jobs.finish(forTicket)) return false
            // Heard on a grid the song no longer has (only a take's own chords may be): never applied.
            if (!ChordFollowUp.onSongGrid(request, bpm, bpb)) return true
            val out = ChordFollowUp.outcome(request, found, chart, songBars * bpb) ?: return true
            if (found != null) detected = found
            else if (out.heardBeats >= 0) detected = ChordFollowUp.keepHeard(detected, out.heardBeats, out.chart?.totalBeats ?: 0)
            out.undoChart?.let { undoChart = it; undoSteps++ }
            chart = out.chart
            return true
        }

        // RiffleyViewModel.updateSettings (the chord part): the tempo or the time signature changed.
        fun setGrid(newBpm: Int, newBpb: Int) {
            bpm = newBpm
            bpb = newBpb
            settingsChanged()
        }

        // RiffleyViewModel.updateSettings (the chord part), for any change that re-hears the take: tempo, time
        // signature, tuning, detune or capo (the last three leave the grid as it is).
        fun settingsChanged() {
            val again = ChordFollowUp.restartOnSettings(jobs.running, bpm, bpb)
            if (again != null) findChordsNow(again)
            else if (chart == null || !chart!!.edited) findChordsNow(ChordRequest.Follow(bpm, bpb))
        }

        /** Record pressed to continue from [keepBars] bars: refused, or the original chart and boundary captured. */
        fun record(keepBars: Int): ChordRequest.Continued? {
            if (ChordContinuation.refusal(chart, detected, bpm, bpb, keepBars) != null) return null
            return ChordRequest.Continued(bpm, bpb, chart, keepBars)
        }

        /** The save answered: TakeFinish runs the follow-up in the app's order; the take now has [fullBars] bars. */
        fun finish(request: ChordRequest, fullBars: Int, cutBars: Int?) = runBlocking {
            takeFinishing = true
            TakeFinish.run(TakePlan.of(true, guitar = true, part = -1, continueFrom = 1), guitar = true, part = -1, hasHum = false, ops = object : TakeFinishOps {
                override suspend fun reloadTake() = applyTrim(fullBars) // the new take's cut is reset: the whole take plays
                override fun showTakeAsBefore() = Unit
                override fun pushUndo() { undoChart = chart; undoSteps++ }
                override fun autoTrim() { if (cutBars != null) applyTrim(cutBars) }
                override fun findChords() = findChordsNow(request)
                override fun analyseHum() = Unit
                override fun releaseHum() = Unit
                override fun applyMutes() = Unit
            })
            takeFinishing = false // settleTake
        }
    }

    // ---- C1: chords of the bars that stayed, and of the new ones ----

    @Test
    fun trimmedEightBarsContinuedWithNewHarmonyGetTheNewChordsAndKeepTheFixedOnes() {
        // Eight bars recorded, chords fixed by hand in bar 2; the guitar is then cut to four bars.
        val heard = chart(listOf(C, G, Am, F, C, G, Am, F), 120)
        val fixed = heard.setChord(1, E) // bar 2: G -> E by hand
        val song = Song(fixed, heard)
        song.applyTrim(4)
        assertEquals(fixed, song.chart) // a cut never shortens the chart
        // Continue: four bars of different harmony recorded from bar 5.
        val request = song.record(keepBars = 4)!!
        song.finish(request, fullBars = 8, cutBars = null)
        song.answer(chart(listOf(C, G, Am, F, Dm, Dm, E, E), 120))
        val result = song.chart!!.chordPerBeat().chunked(4).map { it.first() }
        assertEquals(listOf(C, E, Am, F, Dm, Dm, E, E), result) // fixed bar 2 kept; bars 5-8 as heard now
        assertTrue(song.chart!!.edited)
        assertEquals(120, song.chart!!.bpm)
        // Undo brings the whole original chart back, bars 5-8 and all.
        assertEquals(fixed, song.undoChart)
        // Before: the merge kept every old beat, so bars 5-8 kept the old harmony.
        val candidate = legacyMerge(fixed, chart(listOf(C, G, Am, F, Dm, Dm, E, E), 120))
        assertEquals(listOf(C, E, Am, F, C, G, Am, F), candidate.chordPerBeat().chunked(4).map { it.first() })
    }

    @Test
    fun paddingAddedWhileTheTakeReloadsNeverOwnsTheNewBars() {
        // Eight bars with a fixed chord, four bars added (no cut): the reload makes the take twelve bars long.
        val heard = chart(listOf(C, G, Am, F, C, G, Am, F), 90)
        val fixed = heard.setChord(6, Dm)
        val song = Song(fixed, heard, bpm = 90)
        val request = song.record(keepBars = 8)!!
        song.finish(request, fullBars = 12, cutBars = null)
        // Reloading the longer take did not pad the chart: the take's own chord work decides it.
        assertEquals(fixed, song.chart)
        song.answer(chart(listOf(C, G, Am, F, C, G, Am, F, Dm, Dm, E, E), 90))
        assertEquals(listOf(C, G, Am, F, C, G, Dm, F, Dm, Dm, E, E), song.chart!!.chordPerBeat().chunked(4).map { it.first() })
        // Before: the reload padded the chart with four empty bars, and the merge gave them precedence.
        val padded = fixed.fitTo(12 * 4)
        val candidate = legacyMerge(padded, chart(listOf(C, G, Am, F, C, G, Am, F, Dm, Dm, E, E), 90))
        assertEquals(listOf<Chord?>(null, null, null, null), candidate.chordPerBeat().chunked(4).map { it.first() }.drop(8))
    }

    @Test
    fun aDetectionThatFailsLeavesTheNewBarsEmptyNeverTheHiddenTailsChords() {
        val heard = chart(listOf(C, G, Am, F, C, G, Am, F), 120)
        val fixed = heard.setChord(0, E)
        val song = Song(fixed, heard)
        song.applyTrim(4)
        song.finish(song.record(4)!!, fullBars = 8, cutBars = null)
        song.answer(null)
        assertEquals(listOf(E, G, Am, F, null, null, null, null), song.chart!!.chordPerBeat().chunked(4).map { it.first() })
        assertEquals(1, song.undoSteps) // only the take's own step
        // What the detector heard there went with the old audio: the empty new bars don't read as the player's changes
        // when bars are added again later, and the old audio's sound isn't learned as theirs.
        assertEquals(listOf(C, G, Am, F, null, null, null, null), song.detected!!.chordPerBeat().chunked(4).map { it.first() })
        assertNull(ChordContinuation.refusal(song.chart, song.detected, 120, 4, 8))
        assertNull(ChordContinuation.refusal(song.chart, song.detected, 120, 4, 6))
    }

    @Test
    fun theMergeKeepsThePlayersSplitsInTheBarsThatStay() {
        val heard = chart(listOf(C, G, Am, F), 100)
        val fixed = heard.split(1).let { it.setChord(2, Dm) } // bar 2 split in two, second half Dm
        val merged = ChordChart.continued(fixed, 4, chart(listOf(C, G, Am, F, E, E), 100))!!
        assertEquals(fixed.spans, merged.spans.take(fixed.spans.size))
        assertEquals(listOf(E, E), merged.chordPerBeat().drop(16).chunked(4).map { it.first() })
    }

    @Test
    fun handChangesAfterTheCutAreRefusedBeforeRecordingWithTheBarsNamed() {
        val heard = chart(listOf(C, G, Am, F, C, G, Am, F), 120)
        val song = Song(heard.setChord(5, Dm), heard) // bar 6, after a cut at 4
        song.applyTrim(4)
        assertNull(song.record(4))
        val m = ChordContinuation.refusal(song.chart, heard, 120, 4, 4)!!
        assertTrue(m, m.contains("bar 6") && m.contains("bars 5–8") && m.contains("after the cut"))
        // Merely confirming the detector's chords is not a change by hand: the tail can still be recorded over.
        assertNull(ChordContinuation.refusal(heard.confirm(), heard, 120, 4, 4))
    }

    // ---- C2: Listen again, Undo, and answers that arrive late ----

    @Test
    fun listenAgainMakesItsUndoStepOnlyWhenTheNewChartGoesIn() {
        val fixed = chart(listOf(C, G), 100).setChord(0, F)
        val song = Song(fixed, chart(listOf(C, G), 100), bpm = 100)
        song.findChordsNow(ChordRequest.ListenAgain(100, 4))
        assertEquals(0, song.undoSteps) // nothing on the Undo list while the detector works
        song.answer(chart(listOf(Am, Am), 100))
        assertEquals(1, song.undoSteps)
        assertEquals(fixed, song.undoChart)
        assertEquals(ChordFollowUp.UNDO_LABEL, "Undo Listen again")
    }

    @Test
    fun aFailedListenAgainUsesUpNoUndoStep() {
        val fixed = chart(listOf(C, G), 100).setChord(0, F)
        val song = Song(fixed, null, bpm = 100)
        song.findChordsNow(ChordRequest.ListenAgain(100, 4))
        song.answer(null)
        assertEquals(0, song.undoSteps)
        assertEquals(fixed, song.chart)
    }

    @Test
    fun undoDuringListenAgainDropsTheLateAnswerSoTheFixedChordsStay() {
        val fixed = chart(listOf(C, G), 100).setChord(0, F)
        val song = Song(fixed, null, bpm = 100)
        song.findChordsNow(ChordRequest.ListenAgain(100, 4))
        val late = song.ticket
        // Undo pressed (a chart step): the detection is set aside and the stop is reported.
        assertTrue(song.jobs.onUndo(touchesChart = true) is ChordRequest.ListenAgain)
        assertFalse(song.jobs.busy)
        // The detector answers afterwards: dropped.
        assertFalse(song.jobs.finish(late))
        assertEquals(fixed, song.chart)
        assertEquals(0, song.undoSteps)
        // Before: the Undo step was pushed at once, Undo consumed it with the chart unchanged, and the answer then
        // replaced the fixed chords with nothing left to bring them back.
        var candidateSteps = 1
        candidateSteps-- // Undo
        val candidateChart = chart(listOf(Am, Am), 100) // the late answer, applied unconditionally
        assertEquals(0, candidateSteps)
        assertFalse(candidateChart == fixed)
    }

    @Test
    fun undoOfAStepThatDoesntTouchTheChartLeavesTheDetectionRunning() {
        val song = Song(chart(listOf(C), 100), null, bpm = 100)
        song.findChordsNow(ChordRequest.Follow(100, 4))
        assertNull(song.jobs.onUndo(touchesChart = false))
        assertTrue(song.jobs.busy)
        assertTrue(song.answer(chart(listOf(G), 100)))
        assertEquals(G, song.chart!!.spans[0].chord)
    }

    @Test
    fun aNewerDetectionMakesTheOlderAnswerStale() {
        val jobs = ChordJobs()
        val first = jobs.start(ChordRequest.Follow(100, 4))
        val second = jobs.start(ChordRequest.Follow(90, 4))
        assertFalse(jobs.finish(first))
        assertTrue(jobs.finish(second))
        assertFalse(jobs.finish(second)) // answered once
        val third = jobs.start(ChordRequest.NewTake(90, 4))
        jobs.cancel()
        assertFalse(jobs.finish(third))
    }

    @Test
    fun theDetectorsOwnChartNeverReplacesAChartFixedByHandMeanwhile() {
        val fixed = chart(listOf(C, G), 100).setChord(1, F)
        assertNull(ChordFollowUp.outcome(ChordRequest.Follow(100, 4), chart(listOf(Am, Am), 100), fixed, 8))
    }

    // ---- C3: Repeat and Delete on the take's grid ----

    @Test
    fun repeatAndDeleteAreRefusedForAFixedChartOnAnotherGrid() {
        val fixed44 = chart(listOf(C, G, Am, F), 120).setChord(0, E)
        val meter = ChartArrangement.of(fixed44, 120, 3) as ChartArrangement.Refuse
        assertTrue(meter.message, meter.message.contains("4/4") && meter.message.contains("3/4") && !meter.message.contains("BPM"))
        val tempo = ChartArrangement.of(fixed44, 100, 4) as ChartArrangement.Refuse
        assertTrue(tempo.message, tempo.message.contains("120 BPM") && tempo.message.contains("100 BPM"))
        assertEquals(ChartArrangement.Edit, ChartArrangement.of(fixed44, 120, 4))
        assertEquals(ChartArrangement.Edit, ChartArrangement.of(null, 120, 3))
        // Before: at 3/4, deleting bar 1 took 3 beats of audio but 4 beats of chords.
        val audioBeats = 3
        val chartBeatsRemoved = fixed44.totalBeats - fixed44.deleteBars(1, 1).totalBeats
        assertEquals(4, chartBeatsRemoved)
        assertFalse(audioBeats == chartBeatsRemoved)
    }

    @Test
    fun theDetectorsChartOnAnotherGridIsHeardAgainInsteadOfEditedBarForBar() {
        val heard34 = chart(listOf(C, G, Am), 120, bpb = 3)
        assertEquals(ChartArrangement.Relisten, ChartArrangement.of(heard34, 120, 4))
        assertEquals(ChartArrangement.Relisten, ChartArrangement.of(chart(listOf(C), 100), 120, 4))
        // An older chart of the detector's (no tempo kept) in the song's meter followed every tempo change: edited as before.
        assertEquals(ChartArrangement.Edit, ChartArrangement.of(chart(listOf(C), 0), 120, 4))
    }

    // ---- C4: older charts and the wording ----

    @Test
    fun anOlderFixedChartIsRefusedForEveryBarEditAndSaysWhy() {
        val legacy = ChordChart.decode("riffley-chords 1\n4 0 Major 1 0\n0 4 0 0 -1\n4 4 7 0 -1\n")!!
        assertEquals(0, legacy.bpm)
        assertTrue(legacy.edited)
        val m = (ChartArrangement.of(legacy, 90, 4) as ChartArrangement.Refuse).message
        assertTrue(m, m.contains("earlier version"))
        assertNotNull(ChordContinuation.refusal(legacy, null, 90, 4, legacy.barCount))
        // Still read as it was: nothing about it is changed by being refused.
        assertEquals(legacy, ChordChart.decode(ChordChart.encode(legacy))!!.copy(bpm = 0))
    }

    @Test
    fun messagesUseListenAgainAndPromiseNoUndo() {
        val heard = chart(listOf(C, G, Am, F, C, G, Am, F), 120)
        val all = listOfNotNull(
            ChordContinuation.refusal(heard.setChord(0, E), heard, 120, 3, 8),
            ChordContinuation.refusal(heard.setChord(0, E), heard, 100, 4, 8),
            ChordContinuation.refusal(heard.setChord(0, E).copy(bpm = 0), heard, 120, 4, 8),
            ChordContinuation.refusal(heard.setChord(6, E), heard, 120, 4, 4),
            ChordContinuation.refusal(heard.setChord(0, E), null, 120, 4, 4),
            (ChartArrangement.of(heard.setChord(0, E), 120, 3) as ChartArrangement.Refuse).message,
        )
        assertEquals(6, all.size)
        for (m in all) {
            assertFalse(m, m.contains("Find chords"))
            assertFalse(m, m.contains("Undo brings"))
        }
        // Length conflicts and grid conflicts read differently.
        assertTrue(all[3].contains("after the cut") && !all[3].contains("BPM") && !all[3].contains("time signature"))
        assertTrue(all[0].contains("time signature") && all[1].contains("tempo"))
    }

    // ---- A: a retried save finds chords on the take's own grid ----

    @Test
    fun aRetriedSaveFindsChordsOnTheTakesGridThenFollowsTheSongsNewGrid() = runBlocking {
        // A new take at 120 BPM in 4/4 whose first save fails.
        val started = TakeStart(120, 4, 48_000, recordBars = 4, startFrame = 0, keepUntil = 0, keepBars = 0)
        val queue = SaveQueue(this, Dispatchers.IO)
        var failed = false
        queue.launch(stillOpen = { true }, work = { throw IOException("storage full") }, onError = { failed = true }).join()
        assertTrue(failed)
        // The grid lock is released once the failed save has answered (no take finishing, no take's chords running).
        assertFalse(GridLock.locked(transportBusy = false, guitarFinishing = false))
        // The player changes the song to 90 BPM in 3/4, then taps Save again: the retry follows up with the
        // recording's own settings (recordingStart.asNewTake()).
        val songBpm = 90
        val songBpb = 3
        val retry = started.asNewTake()
        var request: ChordRequest? = null
        var cut: Long? = -2
        TakeFinish.run(TakePlan.of(true, guitar = true, part = -1, continueFrom = 0), guitar = true, part = -1, hasHum = false, ops = object : TakeFinishOps {
            override suspend fun reloadTake() = Unit
            override fun showTakeAsBefore() = Unit
            override fun pushUndo() = Unit
            override fun autoTrim() { cut = retry.cutFor(FloatArray(0), 480, TakeGrid.barLine(4, retry.barFrames)) }
            override fun findChords() { request = ChordRequest.NewTake(retry.bpm, retry.beatsPerBar) }
            override fun analyseHum() = Unit
            override fun releaseHum() = Unit
            override fun applyMutes() = Unit
        })
        val r = request!!
        // The cut and the chords use the same grid: the one the take was played to.
        assertNull(cut) // four bars at 120 is exactly four bars: nothing to cut
        assertEquals(120, r.bpm)
        assertEquals(4, r.beatsPerBar)
        assertTrue(r.finishesTake)
        // The take's chart is the detector's: once found, it is heard again on the song's new grid, as after any tempo change.
        val found = chart(listOf(C, G, Am, F), 120)
        assertEquals(found, ChordFollowUp.outcome(r, found, null, 16)!!.chart)
        assertTrue(ChordFollowUp.relistenOnSongGrid(found, r, songBpm, songBpb))
        // A chart fixed by hand isn't: it keeps its own grid (and Continue, Repeat and Delete say so).
        assertFalse(ChordFollowUp.relistenOnSongGrid(found.setChord(0, F), r, songBpm, songBpb))
        assertFalse(ChordFollowUp.relistenOnSongGrid(found, r, 120, 4))
        // Before: the chords were found on the settings at the moment of the retry (90 BPM, 3/4) while the cut used 120 and 4/4.
        assertFalse(songBpm == r.bpm || songBpb == r.beatsPerBar)
    }

    @Test
    fun theGridStaysLockedUntilTheTakesOwnChordsAreFound() {
        val jobs = ChordJobs()
        jobs.start(ChordRequest.Continued(120, 4, null, 8))
        assertTrue(GridLock.locked(transportBusy = false, guitarFinishing = jobs.running?.finishesTake == true))
        jobs.cancel()
        jobs.start(ChordRequest.ListenAgain(120, 4))
        assertFalse(GridLock.locked(transportBusy = false, guitarFinishing = jobs.running?.finishesTake == true))
    }

    // ---- Round 3, C1: leaving the idea while a new take's chords are found ----

    @Test
    fun leavingTheIdeaWaitsForANewTakesChordsAndTheReopenedChartIsTheNewOne() {
        val dir = java.nio.file.Files.createTempDirectory("chart-switch").toFile()
        try {
            val store = ChordStore(dir)
            // Eight bars with a fixed chord, cut to four, four bars of new harmony added; the save has finished.
            val heard = chart(listOf(C, G, Am, F, C, G, Am, F), 120)
            val fixed = heard.setChord(1, E)
            val song = Song(fixed, heard)
            store.saveChart(fixed)
            song.applyTrim(4)
            val request = song.record(keepBars = 4)!!
            song.finish(request, fullBars = 8, cutBars = null)
            // The detector hasn't answered yet: leaving the idea is refused (canLeaveIdea: guitarFinishing).
            assertTrue(song.jobs.finishingTake)
            // Before: nothing refused it, switchTo set the detection aside, and the idea reopened with the chart of the
            // take before (bars 5-8 the old harmony over the new audio).
            val candidate = ChordJobs().apply { start(request) }
            candidate.cancel()
            assertFalse(candidate.finishingTake)
            assertEquals(listOf(C, E, Am, F, C, G, Am, F), store.loadChart()!!.chordPerBeat().chunked(4).map { it.first() })
            // The answer comes: the guard is released and the chart is saved (saveChords).
            assertTrue(song.answer(chart(listOf(C, G, Am, F, Dm, Dm, E, E), 120)))
            assertFalse(song.jobs.finishingTake)
            store.saveChart(song.chart)
            // Reopened: the new bars' chords, the fixed one kept.
            assertEquals(listOf(C, E, Am, F, Dm, Dm, E, E), store.loadChart()!!.chordPerBeat().chunked(4).map { it.first() })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aFailedOrSetAsideDetectionReleasesTheIdeaToo() {
        val heard = chart(listOf(C, G, Am, F), 120)
        val fixed = heard.setChord(0, E)
        // Failed (no chords found, or the detector threw: the app takes that as nothing found).
        val failed = Song(fixed, heard)
        failed.finish(failed.record(keepBars = 4)!!, fullBars = 8, cutBars = null)
        assertTrue(failed.jobs.finishingTake)
        failed.answer(null)
        assertFalse(failed.jobs.finishingTake)
        assertEquals(listOf(E, G, Am, F, null, null, null, null), failed.chart!!.chordPerBeat().chunked(4).map { it.first() })
        // Set aside by Undo of the take.
        val undone = Song(fixed, heard)
        undone.finish(undone.record(keepBars = 4)!!, fullBars = 8, cutBars = null)
        assertTrue(undone.jobs.onUndo(touchesChart = true) is ChordRequest.Continued)
        assertFalse(undone.jobs.finishingTake)
        // Other chord work never holds the idea: Listen again, or the follow-up on a moved grid.
        val jobs = ChordJobs()
        jobs.start(ChordRequest.ListenAgain(120, 4))
        assertFalse(jobs.finishingTake)
        jobs.start(ChordRequest.Follow(100, 4))
        assertFalse(jobs.finishingTake)
    }

    // ---- Round 3, C2: Listen again while the grid changes ----

    @Test
    fun aTempoChangeDuringListenAgainListensAgainOnTheNewTempo() {
        val fixed = chart(listOf(C, G), 100).setChord(0, F)
        val song = Song(fixed, null, bpm = 100)
        song.findChordsNow(ChordRequest.ListenAgain(100, 4))
        val old = song.ticket
        song.setGrid(120, 4)
        assertEquals(ChordRequest.ListenAgain(120, 4), song.jobs.running)
        // The answer heard at 100 bpm arrives late: dropped; the fixed chords stay, no Undo step.
        assertFalse(song.answer(chart(listOf(Am, Am), 100), forTicket = old))
        assertEquals(fixed, song.chart)
        assertEquals(0, song.undoSteps)
        // Before: the 100 bpm answer went in over the fixed chords with the song at 120.
        val candidate = ChordFollowUp.outcome(ChordRequest.ListenAgain(100, 4), chart(listOf(Am, Am), 100), fixed, 8)!!
        assertEquals(100, candidate.chart!!.bpm)
        // The new answer: in, at 120, with its Undo step bringing the fixed chords back.
        assertTrue(song.answer(chart(listOf(Am, Dm), 120)))
        assertEquals(120, song.chart!!.bpm)
        assertEquals(1, song.undoSteps)
        assertEquals(fixed, song.undoChart)
    }

    @Test
    fun aMeterChangeDuringListenAgainListensAgainInTheNewMeter() {
        val fixed = chart(listOf(C, G), 100).setChord(0, F)
        val song = Song(fixed, null, bpm = 100)
        song.findChordsNow(ChordRequest.ListenAgain(100, 4))
        val old = song.ticket
        song.setGrid(100, 3)
        assertEquals(ChordRequest.ListenAgain(100, 3), song.jobs.running)
        assertFalse(song.answer(chart(listOf(Am, Am), 100, 4), forTicket = old))
        assertEquals(fixed, song.chart)
        assertTrue(song.answer(chart(listOf(Am, Dm), 100, 3)))
        assertEquals(3, song.chart!!.beatsPerBar)
        assertEquals(fixed, song.undoChart)
    }

    @Test
    fun undoAfterTheRestartStopsItAndKeepsTheFixedChords() {
        val fixed = chart(listOf(C, G), 100).setChord(0, F)
        val song = Song(fixed, null, bpm = 100)
        song.findChordsNow(ChordRequest.ListenAgain(100, 4))
        val first = song.ticket
        song.setGrid(110, 4)
        val second = song.ticket
        assertTrue(song.jobs.onUndo(touchesChart = true) is ChordRequest.ListenAgain) // "Listen again stopped"
        assertFalse(song.jobs.finish(first))
        assertFalse(song.jobs.finish(second))
        assertEquals(fixed, song.chart)
        assertEquals(0, song.undoSteps)
        // A failed restarted detection uses no Undo step either.
        song.findChordsNow(ChordRequest.ListenAgain(110, 4))
        song.setGrid(90, 4)
        song.answer(null)
        assertEquals(fixed, song.chart)
        assertEquals(0, song.undoSteps)
    }

    @Test
    fun anAnswerOnAGridTheSongNoLongerHasIsNeverAppliedButATakesOwnChordsAre() {
        val fixed = chart(listOf(C, G), 100).setChord(0, F)
        val song = Song(fixed, null, bpm = 100)
        song.findChordsNow(ChordRequest.ListenAgain(100, 4))
        song.bpm = 120 // moved without the restart (it couldn't start): the old ticket is still current
        assertTrue(song.answer(chart(listOf(Am, Am), 100)))
        assertEquals(fixed, song.chart)
        assertEquals(0, song.undoSteps)
        assertFalse(ChordFollowUp.onSongGrid(ChordRequest.Follow(100, 4), 120, 4))
        assertTrue(ChordFollowUp.onSongGrid(ChordRequest.NewTake(100, 4), 120, 4))
        assertTrue(ChordFollowUp.onSongGrid(ChordRequest.Continued(100, 4, null, 8), 120, 4))
        // A change of tuning alone restarts it on the same grid; nothing else is restarted.
        assertEquals(ChordRequest.ListenAgain(100, 4), ChordFollowUp.restartListenAgain(ChordRequest.ListenAgain(100, 4), 100, 4))
        assertNull(ChordFollowUp.restartListenAgain(ChordRequest.Follow(100, 4), 120, 4))
        assertNull(ChordFollowUp.restartListenAgain(null, 120, 4))
    }

    // ---- Round 4, C1: tuning, detune and capo while a new take's chords are found ----

    @Test
    fun aTuningDetuneOrCapoChangeKeepsTheContinuedTakesOwnDetection() {
        for (change in listOf("tuning", "detune", "capo")) {
            // Continue a take whose chart the detector made.
            val heard = chart(listOf(C, G, Am, F), 120)
            val song = Song(heard, heard)
            val request = song.record(keepBars = 4)!!
            song.finish(request, fullBars = 8, cutBars = null)
            val first = song.ticket
            assertTrue(change, song.jobs.finishingTake)
            // Before (da5874c): the change started the background follow-up in its place, which releases the idea.
            val before = ChordJobs().apply { start(request) }
            val candidate = ChordFollowUp.restartListenAgain(before.running, 120, 4)
            assertNull(candidate)
            before.start(ChordRequest.Follow(120, 4))
            assertFalse(change, before.finishingTake)
            // Now: the same request is listened for again (with the new setting), still the take's own.
            song.settingsChanged()
            assertEquals(change, request, song.jobs.running)
            assertTrue(change, song.jobs.finishingTake)
            assertFalse(change, song.jobs.finish(first)) // the answer heard with the old setting is dropped
            assertTrue(change, song.jobs.finishingTake)
            // Its answer goes in as the take's own (the continued chart), and only then is the idea free.
            assertTrue(change, song.answer(chart(listOf(C, G, Am, F, Dm, Dm, E, E), 120)))
            assertFalse(change, song.jobs.finishingTake)
            assertEquals(change, listOf(C, G, Am, F, Dm, Dm, E, E), song.chart!!.chordPerBeat().chunked(4).map { it.first() })
        }
    }

    @Test
    fun aNewTakesDetectionStaysTheTakesOwnThroughSeveralChanges() {
        val jobs = ChordJobs()
        jobs.start(ChordRequest.NewTake(90, 3))
        repeat(3) {
            val again = ChordFollowUp.restartOnSettings(jobs.running, 90, 3)
            assertEquals(ChordRequest.NewTake(90, 3), again)
            jobs.start(again!!)
            assertTrue(jobs.finishingTake)
        }
        // A grid that moved anyway never re-grids the take's own request: it stays on the take's grid.
        assertEquals(ChordRequest.NewTake(90, 3), ChordFollowUp.restartOnSettings(jobs.running, 120, 4))
    }

    @Test
    fun afterARestartFailureAndCancellationStillReleaseTheIdea() {
        val heard = chart(listOf(C, G, Am, F), 120)
        val failed = Song(heard, heard)
        failed.finish(failed.record(keepBars = 4)!!, fullBars = 8, cutBars = null)
        failed.settingsChanged()
        failed.answer(null)
        assertFalse(failed.jobs.finishingTake)
        val undone = Song(heard, heard)
        undone.finish(undone.record(keepBars = 4)!!, fullBars = 8, cutBars = null)
        undone.settingsChanged()
        assertTrue(undone.jobs.onUndo(touchesChart = true) is ChordRequest.Continued)
        assertFalse(undone.jobs.finishingTake)
        // Listen again still restarts on the new grid, and background work still follows the setting.
        assertEquals(ChordRequest.ListenAgain(100, 3), ChordFollowUp.restartOnSettings(ChordRequest.ListenAgain(120, 4), 100, 3))
        assertNull(ChordFollowUp.restartOnSettings(ChordRequest.Follow(120, 4), 120, 4))
        assertNull(ChordFollowUp.restartOnSettings(null, 120, 4))
    }

    /** The merge as the candidate e265989 had it: every old beat kept, the detector only past the old chart's end. */
    private fun legacyMerge(old: ChordChart, found: ChordChart): ChordChart {
        val oldBeats = old.chordPerBeat()
        val foundBeats = found.chordPerBeat()
        val merged = List(maxOf(oldBeats.size, foundBeats.size)) { i -> if (i < oldBeats.size) oldBeats[i] else foundBeats[i] }
        return old.copy(spans = ChordChart.spansFrom(merged, found.beatsPerBar, old.spans.map { it.startBeat }.toSet()))
    }
}
