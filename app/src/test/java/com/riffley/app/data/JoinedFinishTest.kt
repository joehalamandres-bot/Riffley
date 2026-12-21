package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * W1 correction round 2.
 *
 * W1-A: bars were joined to the take and saved, but the engine couldn't be given the result. What is left (the cut, the
 * chords of the new bars, the bass that follows them) is finished when the idea is reopened, without joining again and
 * without touching the saved audio. W1-B: while only the engine holds new bars, nothing may write the bass again from
 * their length. W1-D: both consequences of a failed reload and a failed cut are said.
 *
 * The ViewModel can't run here (it needs Android): [Phone] plays the files and the engine, [Song] the chart and bass the
 * way the ViewModel keeps them, each calling the same production decisions ([TakeSave], [Additions], [JoinedFinishRule],
 * [TakeFinish], [ChordFollowUp], [BassWriter]) in the same order. The wiring itself is checked by CI's compile and review.
 */
class JoinedFinishTest {
    private val C = Chord(0, ChordQuality.Major)
    private val G = Chord(7, ChordQuality.Major)
    private val Am = Chord(9, ChordQuality.Minor)
    private val F = Chord(5, ChordQuality.Major)
    private val Dm = Chord(2, ChordQuality.Minor)
    private val E = Chord(4, ChordQuality.Major)

    private fun chart(perBar: List<Chord?>, bpm: Int = 120, bpb: Int = 4): ChordChart =
        ChordChart.fromDetected(DetectedChords(perBar.flatMap { c -> List(bpb) { c } }, 0, false), bpb, bpm)

    private fun perBar(c: ChordChart): List<Chord?> = c.chordPerBeat().chunked(4).map { it.first() }

    private val bar = 96_000L // 120 bpm, 4/4, 48 kHz

    /** The idea's guitar files and what the engine can load of them. */
    private class Phone {
        val dir: File = Files.createTempDirectory("w1b").toFile()
        val take = File(dir, "track1.wav").apply { writeText("ORIG") }
        val backup = File(dir, "track1_previous.wav")
        val reference = File(dir, "track1_playback.wav")
        var savedCut: Long = 4 * 96_000L // an earlier, shorter cut
        var cutSaveFails = false
        var engineLoadFails = false
        var engineTake = ""
        var joins = 0
        var markerFails = false
        var dropFails = false

        val bars = "new" + ".".repeat(60)

        /** The state a failed first join left: the bars and their record beside the take, which is untouched. */
        fun keptBars(): PendingAddition {
            Additions.audioFor(take).writeText(bars)
            val pending = PendingAddition(
                startFrame = 8 * 96_000L, keepUntil = 8 * 96_000L, keepBars = 8, bpm = 120, beatsPerBar = 4, sampleRate = 48_000,
                recordBars = 4, addedFrames = 4 * 96_000L, original = OriginalId.of(take),
            )
            assertTrue(Additions.keep(take, pending))
            return pending
        }

        fun ops(pending: PendingAddition) = object : TakeSaveOps {
            override fun backUpTake() { take.copyTo(backup, overwrite = true) }
            override fun backUpHum() {}
            override fun commit(path: String) = true
            override fun splice(backupPath: String, from: Long, keepUntil: Long, outPath: String): Boolean {
                joins++
                File(outPath).writeText(File(backupPath).readText() + "+" + Additions.audioFor(take).readText())
                return true
            }
            override fun length() = engineTake.length.toLong()
            override fun saveReference(path: String) = true
            override fun holdHum() {}
            override fun clearOldNotes() {}
            override fun restoreOldNotes() = true
            override fun releaseHum() {}
            override fun showSaved(file: File) = true
            override fun originalId() = OriginalId.of(take)
            override fun dropAddition() {
                if (!dropFails) Additions.clear(take)
            }
            override fun loadJoined(file: File): Boolean {
                if (engineLoadFails) { engineTake = ""; return false }
                engineTake = file.readText()
                return true
            }
            override fun keepFinish(): Boolean {
                if (markerFails) return false
                val now = OriginalId.of(take) ?: return false
                return Additions.keepFinish(take, JoinedFinish(pending.copy(durable = true), now))
            }
        }

        /** The save again of the kept bars, as the app runs it. */
        fun retry(pending: PendingAddition, trouble: TakeSaveTrouble = TakeSaveTrouble()): TakeSaveTrouble {
            val plan = TakePlan.of(true, guitar = true, part = -1, continueFrom = pending.startFrame).copy(additionOnDisk = true)
            TakeSave.run(plan, take, backup, reference, pending.startFrame, ops(pending), trouble, pending.keepUntil, retryOf = pending)
            // What persist does after the work: the cut is reset.
            if (!cutSaveFails) savedCut = -1L
            return trouble
        }

        /** Opening the idea: the engine loads the take, then the marker is weighed (as `loadSong` does). */
        fun reopen(): JoinedFinishAction? {
            engineTake = if (engineLoadFails) "" else take.readText()
            val finish = Additions.loadFinish(take) ?: return null
            // The engine's length of the joined take: the take before, then the new bars (frames, not text).
            val frames = if (engineLoadFails) 0L else finish.pending.startFrame + finish.pending.addedFrames
            return JoinedFinishRule.onReopen(finish, OriginalId.of(take), frames, OriginalId.of(backup))
        }
    }

    /** The chart and linked bass as the ViewModel keeps them. */
    private inner class Song(var chart: ChordChart?, var detected: ChordChart?, val phone: Phone? = null) {
        var songBars = chart!!.barCount
        val jobs = ChordJobs()
        var takeFinishing = false
        var ticket = 0L
        var undoSteps = 0
        var style = BassStyle.RootFifth
        var bass: List<PlayedNote> = emptyList()
        val calls = ArrayList<String>()
        var continueBefore: ChordChart? = null

        init { bass = bassFor(chart!!) }

        fun bassFor(c: ChordChart): List<PlayedNote> = BassWriter.write(c.fitTo(songBars * 4), 120, style)

        fun setChart(c: ChordChart?, followBass: Boolean) {
            chart = c
            if (followBass && c != null) bass = bassFor(c)
        }

        fun applyTrim(bars: Int) {
            songBars = bars
            when (val next = ChordFollowUp.afterLength(chart, songBars, 4, jobs.busy || takeFinishing)) {
                ChordFollowUp.Length.Keep -> Unit
                is ChordFollowUp.Length.Fit -> setChart(next.chart, followBass = false)
                ChordFollowUp.Length.Listen -> ticket = jobs.start(ChordRequest.Follow(120, 4))
            }
        }

        fun answer(found: ChordChart?) {
            val request = jobs.running ?: return
            if (!jobs.finish(ticket)) return
            val out = ChordFollowUp.outcome(request, found, chart, songBars * 4) ?: return
            if (found != null) detected = found
            out.undoChart?.let { undoSteps++ }
            setChart(out.chart, followBass = true)
            if (request is ChordRequest.Continued) phone?.let { Additions.clearFinish(it.take) } // finishDone
        }

        /** `loadSong`'s `after` for a take to finish, then `finishJoinedTake`: the cut is reset first, then TakeFinish. */
        fun finishJoined(m: JoinedFinish, pushUndo: Boolean, fullBars: Int): Boolean {
            val p = phone!!
            // The loaded take is the joined one: nothing pads or listens under the chart meanwhile.
            takeFinishing = true
            continueBefore = chart
            if (p.cutSaveFails) { takeFinishing = false; return false } // the marker stays
            p.savedCut = -1L
            val started = m.pending.toTakeStart()
            runBlocking {
                TakeFinish.run(
                    TakePlan.of(true, guitar = true, part = -1, continueFrom = m.pending.startFrame).copy(pushUndo = pushUndo),
                    guitar = true, part = -1, hasHum = false,
                    ops = object : TakeFinishOps {
                        override suspend fun reloadTake() { calls += "reload"; applyTrim(fullBars) }
                        override fun showTakeAsBefore() = Unit
                        override fun pushUndo() { calls += "undo"; undoSteps++ }
                        override fun autoTrim() { calls += "trim" }
                        override fun findChords() {
                            calls += "chords"
                            ticket = jobs.start(ChordRequest.Continued(started.bpm, started.beatsPerBar, continueBefore, started.keepBars))
                        }
                        override fun analyseHum() = Unit
                        override fun releaseHum() = Unit
                        override fun applyMutes() = Unit
                    },
                )
            }
            takeFinishing = false
            return true
        }
    }

    // ---- W1-A: marker and reopen decision ----

    @Test
    fun theMarkerSurvivesEncodingAndAHalfWrittenOneIsNotUsed() {
        val phone = Phone()
        val pending = phone.keptBars()
        val joined = OriginalId(123, "a".repeat(64))
        val marker = JoinedFinish(pending, joined)
        assertEquals(marker, JoinedFinish.decode(marker.encode()))
        assertNull(JoinedFinish.decode(pending.encode())) // the bars' own record is not a marker
        assertNull(JoinedFinish.decode(marker.encode().lines().dropLast(2).joinToString("\n"))) // cut short
        assertNull(JoinedFinish.decode(marker.encode().replace("a".repeat(64), "short")))
        assertTrue(Additions.keepFinish(phone.take, marker))
        assertEquals(marker, Additions.loadFinish(phone.take))
        assertTrue(Additions.clearFinish(phone.take))
        assertNull(Additions.loadFinish(phone.take))
        assertTrue(Additions.clearFinish(phone.take)) // nothing there: fine
    }

    @Test
    fun theDecisionFinishesOnlyTheTakeTheJoinMade() {
        val phone = Phone()
        val pending = phone.keptBars()
        val joined = OriginalId(500, "b".repeat(64))
        val marker = JoinedFinish(pending, joined)
        val before = pending.original
        val frames = pending.startFrame + pending.addedFrames
        assertEquals(JoinedFinishAction.Finish(pushUndo = true), JoinedFinishRule.onReopen(marker, joined, frames, before))
        // The backup is no longer the take before (another recording backed up over it): no Undo step for it.
        assertEquals(JoinedFinishAction.Finish(pushUndo = false), JoinedFinishRule.onReopen(marker, joined, frames, OriginalId(1, "c".repeat(64))))
        assertEquals(JoinedFinishAction.Finish(pushUndo = false), JoinedFinishRule.onReopen(marker, joined, frames, null))
        // A take that isn't the joined one (replaced, edited, restored since) is never finished: the marker goes.
        assertEquals(JoinedFinishAction.Drop, JoinedFinishRule.onReopen(marker, OriginalId(501, "b".repeat(64)), frames, before))
        // The joined take can't be read or loaded now: nothing is done, the marker stays.
        assertEquals(JoinedFinishAction.Wait, JoinedFinishRule.onReopen(marker, null, frames, before))
        assertEquals(JoinedFinishAction.Wait, JoinedFinishRule.onReopen(marker, joined, 0L, before))
        assertEquals(JoinedFinishAction.Wait, JoinedFinishRule.onReopen(marker, joined, pending.startFrame, before))
    }

    @Test
    fun aJoinWhoseReloadFailsKeepsTheJoinedTakeAndNotesWhatIsLeft() {
        val phone = Phone()
        val pending = phone.keptBars()
        phone.engineLoadFails = true
        val trouble = phone.retry(pending)
        assertTrue(trouble.joinedNotShown)
        assertTrue(trouble.finishKept)
        assertEquals(1, phone.joins)
        assertEquals("ORIG+${phone.bars}", phone.take.readText())
        // The bars' own record and file are gone (the take has them); only the marker is left, for the joined take.
        assertNull(Additions.load(phone.take))
        assertFalse(Additions.audioFor(phone.take).exists())
        val marker = Additions.loadFinish(phone.take)!!
        assertEquals(OriginalId.of(phone.take), marker.joined)
        assertEquals(pending.copy(durable = true), marker.pending)
    }

    @Test
    fun aMarkerThatCouldntBeWrittenStillLeavesTheJoinAndDropsTheBars() {
        val phone = Phone()
        val pending = phone.keptBars()
        phone.engineLoadFails = true
        phone.markerFails = true
        val trouble = phone.retry(pending)
        assertTrue(trouble.joinedNotShown)
        assertFalse(trouble.finishKept)
        assertEquals("ORIG+${phone.bars}", phone.take.readText())
        assertNull(Additions.loadFinish(phone.take))
        assertNull(Additions.load(phone.take)) // joined: not offered again to a take that has them
        assertEquals(1, phone.joins)
    }

    // ---- W1-A: the regression ----

    @Test
    fun anEditedEightBarChartAndFourAddedBarsAreFinishedAfterAFailedReloadAndAReopen() {
        val heard = chart(listOf(C, G, Am, F, C, G, Am, F))
        val fixed = heard.setChord(1, E).setChord(6, Dm) // hand changes in bars 2 and 7
        val phone = Phone()
        val song = Song(fixed, heard, phone)
        val bassBefore = song.bass
        assertEquals(8, bassBefore.maxOf { it.end }.let { kotlin.math.ceil(it / 2.0).toInt() })

        // Four bars are added; the file join works, the engine can't load the result.
        val pending = phone.keptBars()
        phone.engineLoadFails = true
        val trouble = phone.retry(pending)
        assertTrue(trouble.joinedNotShown)
        val joinedAudio = phone.take.readText()
        assertEquals(1, phone.joins)
        // Nothing changed meanwhile: the chart and bass are those of the eight-bar take, as on disk.
        assertEquals(fixed, song.chart)
        assertEquals(bassBefore, song.bass)

        // Riffley is closed and reopened; the engine loads the joined take this time.
        phone.engineLoadFails = false
        val action = phone.reopen()
        assertEquals(JoinedFinishAction.Finish(pushUndo = true), action)
        val finished = song.finishJoined(Additions.loadFinish(phone.take)!!, (action as JoinedFinishAction.Finish).pushUndo, fullBars = 12)
        assertTrue(finished)
        // The order a finished take goes through, with the cut reset first.
        assertEquals(listOf("undo", "reload", "trim", "chords"), song.calls)
        assertEquals(-1L, phone.savedCut)
        // The reload did not pad the chart: the chord work decides the new bars.
        assertEquals(fixed, song.chart)
        song.answer(chart(listOf(C, G, Am, F, C, G, Am, F, Dm, Dm, E, E)))
        // Bars 1-8 keep the hand changes; bars 9-12 are what was heard in the new bars.
        assertEquals(listOf(C, E, Am, F, C, G, Dm, F, Dm, Dm, E, E), perBar(song.chart!!))
        assertTrue(song.chart!!.edited)
        // The linked bass follows the chart: twelve bars, the first eight exactly as they were.
        assertEquals(bassBefore, song.bass.filter { it.start < 16.0 })
        assertTrue(song.bass.any { it.start >= 16.0 })
        assertEquals(12, song.bass.maxOf { it.end }.let { kotlin.math.ceil(it / 2.0).toInt() })
        // The saved audio was never touched again, nothing was joined twice and nothing is left to finish.
        assertEquals(joinedAudio, phone.take.readText())
        assertEquals(1, phone.joins)
        assertNull(Additions.loadFinish(phone.take))
        assertNull(phone.reopen())
    }

    @Test
    fun aReopenThatCantLoadTheTakeChangesNothingAndTriesAgainNextTime() {
        val heard = chart(listOf(C, G, Am, F, C, G, Am, F))
        val fixed = heard.setChord(1, E)
        val phone = Phone()
        val song = Song(fixed, heard, phone)
        val pending = phone.keptBars()
        phone.engineLoadFails = true
        phone.retry(pending)
        // Reopened, and the engine still can't load it.
        assertEquals(JoinedFinishAction.Wait, phone.reopen())
        assertEquals(fixed, song.chart)
        assertNotNull(Additions.loadFinish(phone.take))
        assertEquals(1, phone.joins)
        // The next opening can: the same marker finishes it.
        phone.engineLoadFails = false
        assertEquals(JoinedFinishAction.Finish(pushUndo = true), phone.reopen())
    }

    @Test
    fun aTakeChangedAfterTheJoinIsNeverFinished() {
        val phone = Phone()
        val pending = phone.keptBars()
        phone.engineLoadFails = true
        phone.retry(pending)
        phone.engineLoadFails = false
        // Another take replaced it before the idea was reopened.
        phone.take.writeText("SOMETHING ELSE")
        assertEquals(JoinedFinishAction.Drop, phone.reopen())
    }

    @Test
    fun aCutThatCantBeResetLeavesTheMarkerAndTheChartAlone() {
        val heard = chart(listOf(C, G, Am, F, C, G, Am, F))
        val fixed = heard.setChord(1, E)
        val phone = Phone()
        val song = Song(fixed, heard, phone)
        val pending = phone.keptBars()
        phone.engineLoadFails = true
        phone.retry(pending)
        phone.engineLoadFails = false
        phone.cutSaveFails = true
        val action = phone.reopen() as JoinedFinishAction.Finish
        assertFalse(song.finishJoined(Additions.loadFinish(phone.take)!!, action.pushUndo, 12))
        assertEquals(fixed, song.chart)
        assertTrue(song.calls.isEmpty())
        assertNotNull(Additions.loadFinish(phone.take)) // the next opening tries again
    }

    // ---- W1-D: both consequences ----

    @Test
    fun aFailedReloadAndAFailedCutAreBothSaid() {
        val both = UnsavedTakes.retrySucceededMessage(cutSaved = false, shown = false, finishKept = true)!!
        assertTrue(both.contains("couldn't load"))
        assertTrue(both.contains("cut"))
        assertEquals(UnsavedTakes.ADDITION_JOINED_NOT_SHOWN_NO_CUT, both)
        // Nothing could be noted either: it says what to do by hand.
        val nothing = UnsavedTakes.retrySucceededMessage(cutSaved = false, shown = false, finishKept = false)!!
        assertEquals(UnsavedTakes.ADDITION_JOINED_NOT_SHOWN_NOTHING_KEPT, nothing)
        assertTrue(nothing.contains("Listen again"))
        // Only the reload failed: reopening finishes it, or by hand if that wasn't noted.
        assertEquals(UnsavedTakes.ADDITION_JOINED_NOT_SHOWN, UnsavedTakes.retrySucceededMessage(cutSaved = true, shown = false, finishKept = true))
        assertEquals(UnsavedTakes.ADDITION_JOINED_NOT_SHOWN_NOT_NOTED, UnsavedTakes.retrySucceededMessage(cutSaved = true, shown = false, finishKept = false))
        // Nothing failed with the engine: as before.
        assertEquals(UnsavedTakes.ADDITION_SAVED, UnsavedTakes.retrySucceededMessage(cutSaved = true, shown = true))
        assertNull(UnsavedTakes.retrySucceededMessage(cutSaved = false, shown = true))
        // All of them are different, so none hides another.
        val all = listOf(
            UnsavedTakes.ADDITION_JOINED_NOT_SHOWN, UnsavedTakes.ADDITION_JOINED_NOT_SHOWN_NO_CUT,
            UnsavedTakes.ADDITION_JOINED_NOT_SHOWN_NOT_NOTED, UnsavedTakes.ADDITION_JOINED_NOT_SHOWN_NOTHING_KEPT,
        )
        assertEquals(4, all.toSet().size)
    }

    // ---- W1-B: nothing writes the bass from memory-only bars ----

    /** What the ViewModel does with the chart and bass for each action, with and without the guard. */
    private inner class Arrangement(val guarded: Boolean, var unsaved: UnsavedTakes) {
        val heard = chart(listOf(C, G, Am, F, C, G, Am, F))
        val fixed = heard.setChord(1, E)
        var chart: ChordChart = fixed
        var songBars = 8
        var style = BassStyle.RootFifth
        var bass: List<PlayedNote> = BassWriter.write(fixed, 120, style)
        var written = bass // the chart file's memory of the bass
        val undo = ArrayList<ChordChart>()
        val messages = ArrayList<String>()

        private fun bassFor(c: ChordChart) = BassWriter.write(c.fitTo(songBars * 4), 120, style)
        private fun blocked(): Boolean {
            if (!guarded || unsaved.mayChangeMusic()) return false
            messages += UnsavedTakes.ADDITION_ONLY_BLOCKS_MUSIC
            return true
        }
        fun setChord(span: Int, chord: Chord?) {
            val next = chart.setChord(span, chord)
            if (next == chart || blocked()) return
            undo += chart
            chart = next
            bass = bassFor(next); written = bass
        }
        fun setBassStyle(next: BassStyle) {
            if (next == style || blocked()) return
            style = next
            bass = bassFor(chart); written = bass
        }
        fun writeBass() {
            if (blocked()) return
            bass = bassFor(chart); written = bass
        }
        fun undoChart() {
            if (undo.isEmpty() || blocked()) return // before the step is taken off the list
            val step = undo.removeAt(undo.size - 1)
            chart = step
            bass = bassFor(step); written = bass
        }
    }

    private fun memoryOnly(): UnsavedTakes =
        UnsavedTakes().withAddition(
            PendingAddition(8 * 96_000L, 8 * 96_000L, 8, 120, 4, 48_000, 0, 2 * 96_000L, null, durable = false),
        )

    private fun attemptEverything(a: Arrangement) {
        a.songBars = 2 // all the engine holds: the two new bars
        a.setChord(2, Dm)
        a.setBassStyle(BassStyle.Eighths)
        a.writeBass()
        a.undoChart()
    }

    @Test
    fun withoutTheGuardTwoMemoryOnlyBarsWouldShortenAnEightBarArrangement() {
        val a = Arrangement(guarded = false, unsaved = memoryOnly())
        val chartBefore = a.chart
        attemptEverything(a)
        assertTrue(a.bass.maxOf { it.end } < 5.0) // two bars of bass instead of eight: the defect
        assertTrue(a.written != BassWriter.write(chartBefore, 120, BassStyle.RootFifth))
    }

    @Test
    fun whileOnlyTheEngineHoldsTheNewBarsNothingRegeneratesTheArrangementAndDiscardLeavesItWhole() {
        val a = Arrangement(guarded = true, unsaved = UnsavedTakes())
        val chartBefore = a.chart
        val bassBefore = a.bass
        // An Undo step from before the bars (an earlier chord change) is on the list: it is not used up either.
        a.setChord(5, Dm)
        assertEquals(1, a.undo.size)
        val chartWithStep = a.chart
        val bassWithStep = a.bass
        // Then four bars were recorded and only the engine holds them.
        a.unsaved = memoryOnly()
        attemptEverything(a)
        assertEquals(chartWithStep, a.chart)
        assertEquals(bassWithStep, a.bass)
        assertEquals(bassWithStep, a.written)
        assertEquals(BassStyle.RootFifth, a.style)
        assertEquals(1, a.undo.size) // the step wasn't consumed
        assertEquals(4, a.messages.size)
        assertTrue(a.messages.all { it == UnsavedTakes.ADDITION_ONLY_BLOCKS_MUSIC })
        assertTrue(chartBefore != chartWithStep && bassBefore != bassWithStep)
        // Discard: the engine holds the eight-bar take again and the same actions work on the whole arrangement.
        val discarded = Arrangement(guarded = true, unsaved = UnsavedTakes())
        discarded.setChord(5, Dm)
        assertEquals(chartWithStep, discarded.chart)
        assertEquals(bassWithStep, discarded.bass)
        discarded.setBassStyle(BassStyle.Eighths)
        assertEquals(8, discarded.bass.maxOf { it.end }.let { kotlin.math.ceil(it / 2.0).toInt() })
        discarded.undoChart()
        assertEquals(chartBefore, discarded.chart)
    }

    @Test
    fun onlyBarsHeldOnlyInTheEngineHoldMusicBack() {
        assertFalse(memoryOnly().mayChangeMusic())
        assertTrue(UnsavedTakes().mayChangeMusic())
        // Bars kept on the phone beside the take: the engine shows the saved take, whose length the bass follows.
        val kept = UnsavedTakes().withAddition(PendingAddition(8 * 96_000L, 8 * 96_000L, 8, 120, 4, 48_000, 0, 96_000L, null, durable = true))
        assertTrue(kept.mayChangeMusic())
        assertTrue(UnsavedTakes().withFailed(1).mayChangeMusic())
        // Discarded or joined: music is free again.
        assertTrue(memoryOnly().withoutAddition().mayChangeMusic())
    }
}
