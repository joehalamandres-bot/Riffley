package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * R01-D, round 3: Undo of bars added to a take puts the guitar take, the chord files and the bass that followed the
 * chords back as ONE arrangement, through the production path the app runs ([ContinuationUndo.prepare], then
 * [Restoration.restoreGuitar], [Restoration.restorePart], [SafeFiles.restoreFromDir] for the chords, the cut, and
 * [RecoveryHold.finishRecovery]), on real files in a temporary idea folder.
 *
 * "The app closing" is a [Crash] at a named point: nothing after it runs. "Reopening" is a new [RecoveryHold] over the
 * same folder: if it lists unfinished keys, Undo offers "Undo failed edit" ([UndoStep.Recover] in the app), which runs
 * the same restore from the held backups, as the app does. The bass link is then read the way loadChords reads it
 * ([BassLink.migrate], then [BassLink.follows]).
 */
class BassUndoTest {
    private val dir: File = Files.createTempDirectory("bass-undo").toFile()
    private val part = 2
    private val partId = 77L

    // The idea's files, named as the app names them (only their roles matter here).
    private val guitar = File(dir, "track0.wav")
    private val guitarBackup = File(dir, "track0_previous.wav")
    private val cut = File(dir, "trim0.txt")
    private val backupCut = File(dir, "trim0_previous.txt")
    private val analysis = File(dir, "hum2.txt")
    private val notesFile = File(dir, "notes2.txt")
    private val bassFiles = listOf(File(dir, "track5.wav"), File(dir, "track6.wav"), File(dir, "track6_ref.wav"), analysis, notesFile)
    private val bassSpec = PartFiles(5, bassFiles[0], 6, bassFiles[1], bassFiles[2], bassFiles)
    private val chords = ChordStore(dir)
    private val hum = HumTextFiles(analysis, notesFile)
    private fun recovery() = RecoveryHold(dir, guitarBackup, Slots.parts.toList())

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private class Crash : RuntimeException("the app closed")

    private fun note(start: Double, midi: Int) = PlayedNote(start, start + 0.5, midi)
    private val original = listOf(note(0.0, 36), note(0.5, 43), note(1.0, 36))
    private val extended = original + listOf(note(1.5, 38), note(2.0, 45))
    private fun meta(written: List<PlayedNote>) = ChordMeta(bassPart = part, detectedAt = 5L, written = written, bassPartId = partId)
    private val chart8 = ChordChart.fromDetected(DetectedChords(List(32) { Chord(0, ChordQuality.Major) }, 0, false), 4, 120)
    private val chart12 = ChordChart.fromDetected(DetectedChords(List(48) { Chord(7, ChordQuality.Major) }, 0, false), 4, 120)

    /** On disk after four bars were added to eight: the take before them is in the backup, the bass was extended. */
    private fun afterContinuation(bassNotes: List<PlayedNote> = extended) {
        guitarBackup.writeText("take-8")
        backupCut.writeText("-1")
        guitar.writeText("take-12")
        cut.writeText("-1")
        chords.saveChart(chart12)
        chords.saveDetected(chart12)
        chords.saveMeta(meta(extended))
        analysis.writeText("analysis")
        bassSpec.notesAudio.writeText("bass-audio")
        hum.saveNotes(bassNotes)
    }

    /** What the Undo brings back, as the app's step remembers it (the chart's snapshot from before the bars). */
    private fun target(plan: BassUndo): (ChordStore) -> Unit = { cs ->
        cs.saveChart(chart8)
        cs.saveDetected(chart8)
        cs.saveChroma(emptyList())
        cs.saveMeta(ContinuationUndo.metaAfter(plan, meta(original)))
    }

    private val loaded = HashMap<Int, String?>()
    private var failLoad: (Int) -> Unit = {}
    private val ops = TrackOps(
        load = { slot, path -> failLoad(slot); loaded[slot] = File(path).readText(); true },
        loadReference = { _, _ -> true },
        clear = { slot -> loaded[slot] = null },
    )

    private fun planNow(busy: Boolean = false, plays: List<PlayedNote> = extended, id: Long = partId) =
        BassContinuation.undoPlan(FollowingBass(partId, original), extended, listOf(PartIdentity(part, id, plays))) { busy }

    /**
     * The restore and its save steps as RiffleyViewModel.restoreFromBackups runs them for [keys], stopping with a
     * [Crash] where [crashAt] names a point. [saveCut] stands for SongStore.saveTrimEnd.
     */
    private fun restore(r: RecoveryHold, keys: List<Int>, crashAt: String?, saveCut: (String) -> Boolean = { cut.writeText(it); true }) {
        fun point(name: String) { if (name == crashAt) throw Crash() }
        val parts = keys.filter { it >= 0 }
        // work
        var trim: String? = null
        if (RecoveryHold.GUITAR in keys) {
            Restoration.restoreGuitar(ops, 0, guitar, guitarBackup)
            trim = backupCut.readText()
            point("guitar")
        }
        for (p in parts) {
            assertEquals(part, p)
            Restoration.restorePart(ops, bassSpec, r.backupDir(p))
            point("bass")
        }
        if (RecoveryHold.CHORDS in keys) {
            SafeFiles.restoreFromDir(chords.files(), r.chordsBackupDir())
            point("chords")
        }
        // persist
        Restoration.finishUndo(
            saveCut = trim?.let { t -> { saveCut(t).also { point("cut") } } },
            writeChords = {},
            dropBackups = {
                r.finishRecovery(keys) {
                    point("released")
                    if (RecoveryHold.GUITAR in keys) { guitarBackup.delete(); backupCut.delete() }
                    if (RecoveryHold.CHORDS in keys) r.chordsBackupDir().deleteRecursively()
                    for (p in parts) r.backupDir(p).deleteRecursively()
                }
            },
        )
    }

    /** The Undo of the added bars (RiffleyViewModel.undoAddedBars): prepare, then the restore. */
    private fun undo(
        plan: BassUndo,
        crashAt: String? = null,
        writeNotes: ((File, List<PlayedNote>) -> Unit)? = null,
        saveCut: (String) -> Boolean = { cut.writeText(it); true },
        backupReplaced: () -> Unit = {},
    ) {
        val r = recovery()
        ContinuationUndo.prepare(
            r, guitarBackup, target(plan), plan,
            partFiles = { bassFiles }, notesFileName = { notesFile.name }, staging = File(dir, "undo_target.tmp"),
            writeNotes = writeNotes ?: { f, n -> HumTextFiles(File(f.parentFile, "analysis.tmp"), f).saveNotes(n) },
            bassBackupReplaced = backupReplaced,
        )
        if (crashAt == "prepared") throw Crash()
        restore(r, ContinuationUndo.keys(plan), crashAt, saveCut)
    }

    /** The idea opened again: a change left unfinished is recovered by Undo, from the held backups only. */
    private fun reopenAndRecover(crashAt: String? = null): List<Int> {
        val r = recovery()
        val keys = r.restorableKeys()
        if (keys.isNotEmpty()) restore(r, keys, crashAt)
        return keys
    }

    private enum class Arrangement { EIGHT_BARS, TWELVE_BARS, MIXED }

    /** What the idea's files hold, read the way the app reads them on opening. */
    private fun arrangement(): Arrangement {
        val notes = hum.loadNotes() ?: emptyList()
        val parts = listOf(PartIdentity(part, partId, notes))
        val m = BassLink.migrate(chords.loadMeta(), parts)
        val follows = BassLink.follows(m, parts)
        return when {
            guitar.readText() == "take-8" && chords.loadChart() == chart8 && notes == original && follows && cut.readText() == "-1" ->
                Arrangement.EIGHT_BARS
            guitar.readText() == "take-12" && chords.loadChart() == chart12 && notes == extended && follows -> Arrangement.TWELVE_BARS
            else -> Arrangement.MIXED
        }
    }

    private fun backupsGone() = !guitarBackup.exists() && !recovery().chordsBackupDir().exists() && !recovery().backupDir(part).exists()

    // ---- interruption at every stage ----

    @Test
    fun anUndoStoppedAtAnyStageEndsAsOneWholeArrangementAfterReopening() {
        val keys = listOf(RecoveryHold.GUITAR, RecoveryHold.CHORDS, part)
        for (stage in listOf("before", "inPrepare", "prepared", "guitar", "inBass", "bass", "chords", "cut", "released", "none")) {
            dir.listFiles()!!.forEach { it.deleteRecursively() }
            loaded.clear()
            afterContinuation()
            val plan = planNow()
            assertEquals(BassUndo.Restore(part, original, extended), plan)
            failLoad = { slot -> if (stage == "inBass" && slot == bassSpec.notesSlot) throw Crash() }
            try {
                when (stage) {
                    "before" -> throw Crash()
                    "inPrepare" -> undo(plan, writeNotes = { _, _ -> throw Crash() }) // the chords' target is written, the bass's isn't
                    "none" -> undo(plan)
                    else -> undo(plan, crashAt = stage)
                }
                assertEquals("finished", "none", stage)
            } catch (e: Crash) {
                // The app closed.
            }
            failLoad = {}
            // Reopened: what the files say is unfinished is exactly the Undo's arrangement, or nothing.
            val held = recovery().restorableKeys()
            val begun = stage !in listOf("before", "inPrepare")
            val unfinished = begun && stage !in listOf("released", "none")
            assertEquals(stage, if (unfinished) keys else emptyList<Int>(), held)
            val recovered = reopenAndRecover()
            assertEquals(stage, held, recovered)
            // Never an eight-bar guitar with the twelve-bar bass (or any other mix): the earlier arrangement whole,
            // or (stopped before the Undo had begun) the later one untouched.
            assertEquals(stage, if (begun) Arrangement.EIGHT_BARS else Arrangement.TWELVE_BARS, arrangement())
            if (begun && stage != "released") assertTrue(stage, backupsGone())
            if (!begun) {
                // Nothing held, nothing lost: the take before the bars is still in its backup.
                assertEquals("take-8", guitarBackup.readText())
                assertTrue(recovery().heldKeys().isEmpty())
            }
            assertTrue(recovery().restorableKeys().isEmpty())
        }
    }

    @Test
    fun theMismatchTheEarlierReadingAcceptedIsNeverTheResult() {
        // Stopped after the guitar came back and before the bass did.
        afterContinuation()
        try { undo(planNow(), crashAt = "guitar") } catch (e: Crash) { }
        assertEquals("take-8", guitar.readText())
        assertEquals(extended, hum.loadNotes())
        // Before (9ca40af): on reopening, BassLink.settle accepted whatever the track played as the written bass,
        // so an eight-bar take with the twelve-bar bass passed for a finished, linked arrangement.
        val parts = listOf(PartIdentity(part, partId, extended))
        val candidate = legacySettle(meta(original), pending = extended, parts)
        assertTrue(BassLink.follows(candidate, parts))
        // Now: the files say the Undo is unfinished, Undo offers to finish it, and it ends as the eight bars whole.
        assertEquals(listOf(RecoveryHold.GUITAR, RecoveryHold.CHORDS, part), recovery().restorableKeys())
        reopenAndRecover()
        assertEquals(Arrangement.EIGHT_BARS, arrangement())
    }

    @Test
    fun aRecoveryStoppedAgainIsFinishedOnTheNextReopening() {
        afterContinuation()
        try { undo(planNow(), crashAt = "guitar") } catch (e: Crash) { }
        for (stage in listOf("guitar", "bass", "chords", "cut")) {
            try { reopenAndRecover(crashAt = stage) } catch (e: Crash) { }
            assertEquals(stage, listOf(RecoveryHold.GUITAR, RecoveryHold.CHORDS, part), recovery().restorableKeys())
        }
        reopenAndRecover()
        assertEquals(Arrangement.EIGHT_BARS, arrangement())
        assertTrue(backupsGone())
    }

    // ---- repeated failures and retries ----

    @Test
    fun twoNoteWriteFailuresBeforeAnythingChangesLeaveTheTwelveBarsAndTheUndoWorksAfter() {
        afterContinuation()
        repeat(2) { attempt ->
            try {
                undo(planNow(), writeNotes = { _, _ -> throw IOException("storage full") })
                fail("the Undo must not finish")
            } catch (e: IOException) {
                // Reported; the app puts the step back on the Undo list.
            }
            assertEquals("attempt $attempt", Arrangement.TWELVE_BARS, arrangement())
            assertTrue(recovery().heldKeys().isEmpty())
            assertFalse(File(dir, "undo_target.tmp").exists())
            assertEquals("take-8", guitarBackup.readText())
        }
        // The plan is worked out again from what the files hold, unchanged.
        undo(planNow())
        assertEquals(Arrangement.EIGHT_BARS, arrangement())
        assertTrue(backupsGone())
    }

    @Test
    fun twoNoteWriteFailuresWhileTheBassGoesBackAreRetriedFromTheHeldBackups() {
        afterContinuation()
        // The notes file can't be replaced (a directory squats on its temporary name).
        val block = File(dir, notesFile.name + ".tmp")
        File(block, "x").mkdirs()
        try {
            undo(planNow())
            fail("the Undo must not finish")
        } catch (e: IOException) { }
        // Half done, and the files say so: the guitar is back, the bass and the chart aren't yet.
        assertEquals("take-8", guitar.readText())
        assertEquals(Arrangement.MIXED, arrangement())
        assertEquals(listOf(RecoveryHold.GUITAR, RecoveryHold.CHORDS, part), recovery().restorableKeys())
        // Second failure: the recovery (after reopening) fails the same way and holds everything again.
        try {
            reopenAndRecover()
            fail("the recovery must not finish")
        } catch (e: IOException) { }
        assertEquals(listOf(RecoveryHold.GUITAR, RecoveryHold.CHORDS, part), recovery().restorableKeys())
        // The target is still in the backups, whatever the screen was shown meanwhile.
        assertEquals(original, HumTextFiles(File(dir, "none"), File(recovery().backupDir(part), notesFile.name)).loadNotes())
        assertEquals(meta(original), ChordStore(recovery().chordsBackupDir()).loadMeta())
        block.deleteRecursively()
        reopenAndRecover()
        assertEquals(Arrangement.EIGHT_BARS, arrangement())
        assertTrue(backupsGone())
    }

    @Test
    fun failedSaveStepsLeaveTheRetryReadingTheBackupsNotTheScreen() {
        afterContinuation()
        val plan = planNow() as BassUndo.Restore
        // The cut can't be saved, twice: the files are back, the backups and their holds stay.
        try {
            undo(plan, saveCut = { false })
            fail("the Undo must not finish")
        } catch (e: IOException) { }
        // The app's completion callback runs anyway (SaveQueue does after a failed save step). It now reads the
        // chart, the bass memory and the notes back from the files, so the screen is what the disk holds.
        val screenNotes = hum.loadNotes()
        val screenMeta = chords.loadMeta()
        assertEquals(original, screenNotes)
        assertEquals(meta(original), screenMeta)
        // Before (9ca40af): the callback set the bass on screen from the plan, without the disk (toDisk = false); a
        // failed note write left the disk on the extended bass while the screen and the next Undo's plan used the
        // original one.
        val candidateScreen = plan.notes
        val candidateDisk = plan.replaced
        assertNotEquals(candidateScreen, candidateDisk)
        // The next Undo is the recovery (the keys are held), which reads only the backups.
        assertEquals(listOf(RecoveryHold.GUITAR, RecoveryHold.CHORDS, part), recovery().restorableKeys())
        try {
            restore(recovery(), recovery().restorableKeys(), null, saveCut = { false })
            fail("the recovery must not finish")
        } catch (e: IOException) { }
        assertEquals(listOf(RecoveryHold.GUITAR, RecoveryHold.CHORDS, part), recovery().restorableKeys())
        reopenAndRecover()
        assertEquals(Arrangement.EIGHT_BARS, arrangement())
        assertTrue(backupsGone())
    }

    // ---- what is not the continuation's bass ----

    @Test
    fun aBusyOrUnsavedBassMakesTheWholeUndoWaitWithNothingChanged() {
        // Busy covers a new hum saving, being analysed, or held unsaved after a failed save (AnalysisHold.trackBusy).
        assertEquals(BassUndo.Wait, planNow(busy = true))
        assertTrue(AnalysisHold.trackBusy(part, emptyList(), PendingTakes(), UnsavedTakes().withFailed(Slots.raw(part))))
        assertTrue(AnalysisHold.trackBusy(part, listOf(part), PendingTakes(), UnsavedTakes()))
        // The app returns before preparing anything: the files are as they were.
        afterContinuation()
        assertEquals(Arrangement.TWELVE_BARS, arrangement())
        assertTrue(recovery().heldKeys().isEmpty())
    }

    @Test
    fun anIndependentlyEditedBassIsNeverTouchedEvenWhenTheUndoIsInterrupted() {
        val edited = extended.dropLast(1) + note(2.0, 47)
        assertEquals(BassUndo.Leave, planNow(plays = edited))
        assertEquals(BassUndo.Leave, planNow(id = 5L)) // another track in that slot
        assertEquals(BassUndo.Leave, BassContinuation.undoPlan(null, extended, listOf(PartIdentity(part, partId, extended))) { false })
        assertEquals(listOf(RecoveryHold.GUITAR, RecoveryHold.CHORDS), ContinuationUndo.keys(BassUndo.Leave))
        // The bass track's own older backup (from an earlier recording) must survive too.
        val older = recovery().backupDir(part).apply { mkdirs() }
        File(older, notesFile.name).writeText("older")
        for (crash in listOf("guitar", "chords", null)) {
            afterContinuation(bassNotes = edited)
            try { undo(BassUndo.Leave, crashAt = crash) } catch (e: Crash) { }
            reopenAndRecover()
            assertEquals("take-8", guitar.readText())
            assertEquals(chart8, chords.loadChart())
            assertEquals(edited, hum.loadNotes()) // the player's notes, as they were
            assertEquals("older", File(older, notesFile.name).readText())
            val parts = listOf(PartIdentity(part, partId, edited))
            assertFalse(BassLink.follows(BassLink.migrate(chords.loadMeta(), parts), parts)) // theirs, not the written one
            assertTrue(recovery().restorableKeys().isEmpty())
        }
    }

    @Test
    fun aBassBackupHeldByAnotherUnfinishedChangeIsNeverReplaced() {
        afterContinuation()
        val r = recovery()
        File(r.backupDir(part), notesFile.name).apply { parentFile.mkdirs() }.writeText("held")
        r.begin(listOf(part))
        try {
            undo(planNow())
            fail("the Undo must not start")
        } catch (e: IOException) { }
        assertEquals("held", File(r.backupDir(part), notesFile.name).readText())
        assertEquals(listOf(part), recovery().restorableKeys())
        // Nothing of the arrangement was touched, and the Undo's own target was never held.
        assertEquals("take-12", guitar.readText())
        assertEquals(chart12, chords.loadChart())
        assertEquals(extended, hum.loadNotes())
    }

    @Test
    fun aMissingTakeBackupRefusesTheUndoAndNeverDeletesTheTake() {
        afterContinuation()
        guitarBackup.delete()
        try {
            undo(planNow())
            fail("the Undo must not start")
        } catch (e: IOException) { }
        assertEquals(Arrangement.TWELVE_BARS, arrangement())
        assertTrue(guitar.exists())
        assertTrue(recovery().heldKeys().isEmpty())
    }

    @Test
    fun anUnchangedGeneratedBassKeepsItsLink() {
        afterContinuation()
        undo(planNow())
        val m = chords.loadMeta()
        val parts = listOf(PartIdentity(part, partId, hum.loadNotes()!!))
        assertTrue(BassLink.follows(m, parts))
        // And the next continuation remembers it again as the bass that follows.
        assertEquals(FollowingBass(partId, original), BassContinuation.before(m, parts))
        // The chord memory is saved in the format every version reads.
        assertEquals("2 RootFifth 5 77\n0.0 0.5 36\n0.5 1.0 43\n1.0 1.5 36", ChordMeta.encode(m))
    }

    // ---- Round 4: the bass track's earlier note steps survive an Undo of added bars ----

    /** The Undo list's steps, as RiffleyViewModel.UndoStep reports them to [UndoHistory]. */
    private sealed class Step(override val parts: Set<Int>) : UndoRef {
        override val usesTakeBackup: Boolean get() = this is AddedBars
        override val ignoresPartBackups: Boolean get() = this is AddedBars
        override val ownNotes: Boolean get() = this is Notes
        /** UndoStep.Notes: puts [notes] back on track [part] (a hand edit, a bass rewrite). */
        class Notes(val part: Int, val notes: List<PlayedNote>, val label: String) : Step(setOf(part))
        /** UndoStep.RestoreHum: reads track [part]'s backup folder. */
        class Hum(part: Int) : Step(setOf(part))
        /** UndoStep.RestoreTake with continuation. */
        object AddedBars : Step(emptySet())
    }

    private val corrected = listOf(note(0.0, 36), note(0.5, 41), note(1.0, 36)) // the player's fix in bar 1

    /**
     * Joey's sequence: a generated bass is written, corrected by hand, rewritten (the dialog promises Undo brings the
     * corrections back), then bars are added. Returns the Undo list at that point, oldest first.
     */
    private fun historyBeforeTheUndo(): ArrayDeque<Step> {
        afterContinuation()
        return ArrayDeque(
            listOf(
                Step.Hum(1), // another track's recording: never affected
                Step.Hum(part), // the bass track's earlier backup (relies on its folder)
                Step.Notes(part, original, "Undo note change"), // the hand correction
                Step.Notes(part, corrected, "Undo bass"), // the rewrite: Undo brings the correction back
                Step.AddedBars,
            ),
        )
    }

    /** Undo of a note step as the app does it (setEditedNotes, saved). */
    private fun undoNotes(steps: ArrayDeque<Step>): Step.Notes {
        val step = steps.removeLast() as Step.Notes
        hum.saveNotes(step.notes)
        return step
    }

    @Test
    fun theHandCorrectedBassIsStillOneUndoAwayAfterUndoingAddedBars() {
        val steps = historyBeforeTheUndo()
        // Before (da5874c): the bass track's backup was "forgotten" before preparing, and with it every step of that
        // track, its self-contained note steps too.
        val candidate = UndoHistory.withoutBackedUpBy(steps.toList().dropLast(1), take = false, parts = setOf(part))
        assertTrue(candidate.none { it is Step.Notes })
        // Now: the Undo of the added bars, through the production path, then only what read the old backup folder goes.
        assertEquals(Step.AddedBars, steps.removeLast())
        var replaced = false
        val plan = planNow()
        undo(plan, backupReplaced = { replaced = true })
        assertTrue(replaced)
        val left = ArrayDeque(ContinuationUndo.stepsAfter(steps, plan, replaced))
        assertEquals(Arrangement.EIGHT_BARS, arrangement())
        assertEquals(listOf("Undo note change", "Undo bass"), left.filterIsInstance<Step.Notes>().map { it.label })
        assertFalse(left.any { it is Step.Hum && part in it.parts }) // its backup folder now holds something else
        assertTrue(left.any { it is Step.Hum && 1 in it.parts })
        // Undo again: the rewrite is undone, and the hand correction is back on disk.
        assertEquals("Undo bass", undoNotes(left).label)
        assertEquals(corrected, hum.loadNotes())
        // And once more: the bass as written before the correction.
        undoNotes(left)
        assertEquals(original, hum.loadNotes())
    }

    @Test
    fun aFailedPreparationKeepsEveryStepAndTheRetryKeepsTheNoteSteps() {
        val steps = historyBeforeTheUndo()
        val step = steps.removeLast()
        val plan = planNow()
        var replaced = false
        // The bass target can't be written: nothing of the arrangement or of its backups changed.
        try {
            undo(plan, writeNotes = { _, _ -> throw IOException("storage full") }, backupReplaced = { replaced = true })
            fail("the Undo must not finish")
        } catch (e: IOException) { }
        assertFalse(replaced)
        val afterFailure = ContinuationUndo.stepsAfter(steps, plan, replaced)
        assertEquals(steps.toList(), afterFailure) // every step stays, the bass track's backup step too
        assertEquals(Arrangement.TWELVE_BARS, arrangement())
        // The Undo is offered again and works; the note steps are still there.
        val retry = ArrayDeque(afterFailure + step)
        retry.removeLast()
        replaced = false
        undo(planNow(), backupReplaced = { replaced = true })
        val left = ArrayDeque(ContinuationUndo.stepsAfter(retry, plan, replaced))
        assertEquals(Arrangement.EIGHT_BARS, arrangement())
        assertEquals("Undo bass", undoNotes(left).label)
        assertEquals(corrected, hum.loadNotes())
    }

    @Test
    fun aHeldRecoveryFinishedInTheSameSessionKeepsTheNoteSteps() {
        val steps = historyBeforeTheUndo()
        steps.removeLast()
        val plan = planNow()
        var replaced = false
        try { undo(plan, crashAt = "guitar", backupReplaced = { replaced = true }) } catch (e: Crash) { }
        // The app's step is offered again (requeued) and the holds stand; the bass track's note steps are kept.
        val requeued = ArrayDeque(ContinuationUndo.stepsAfter(steps, plan, replaced) + Step.AddedBars)
        val heldParts = recovery().restorable(listOf(part)).toSet() // RiffleyViewModel.continuationHolds
        assertEquals(setOf(part), heldParts)
        // Undo now is the recovery; when it is done, the steps relying on the consumed backups go, the note steps stay.
        val keys = reopenAndRecover()
        val partList = keys.filter { it >= 0 }.toSet()
        val left = ArrayDeque(
            UndoHistory.withoutBackedUpBy(requeued, take = RecoveryHold.GUITAR in keys, parts = partList, notesStay = partList intersect heldParts),
        )
        assertEquals(Arrangement.EIGHT_BARS, arrangement())
        assertFalse(left.contains(Step.AddedBars)) // its take backup is consumed
        assertEquals("Undo bass", undoNotes(left).label)
        assertEquals(corrected, hum.loadNotes())
    }

    @Test
    fun noteStepsStillGoWhenTheTracksPerformanceIsReplaced() {
        val steps = historyBeforeTheUndo().toList().dropLast(1)
        // A new recording on the bass track (or anything else that replaces what it plays) keeps the old rule.
        assertTrue(UndoHistory.withoutBackedUpBy(steps, take = false, parts = setOf(part)).none { it is Step.Notes })
        // Notes stay only for the tracks named, never for others.
        val other = UndoHistory.withoutBackedUpBy(steps + Step.Notes(1, original, "track 2"), take = false, parts = setOf(1, part), notesStay = setOf(part))
        assertEquals(listOf("Undo note change", "Undo bass"), other.filterIsInstance<Step.Notes>().map { it.label })
        // An Undo that leaves the bass alone (edited, replaced, none) changes nothing in the list.
        assertEquals(steps, ContinuationUndo.stepsAfter(steps, BassUndo.Leave, bassBackupReplaced = false))
    }

    /** BassLink.settle as 9ca40af had it: a pending memory took whichever notes the track played. */
    private fun legacySettle(meta: ChordMeta, pending: List<PlayedNote>, parts: List<PartIdentity>): ChordMeta {
        val plays = parts.firstOrNull { it.index == meta.bassPart }?.notes
        return if (plays == pending) meta.copy(written = pending) else meta
    }
}
