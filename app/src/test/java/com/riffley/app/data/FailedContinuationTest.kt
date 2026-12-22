package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * W1 (decision D6): new bars that can't be joined to the saved take are kept, not dropped. Files stand in for WAVs
 * (the audio is text, a join is `take + "+" + bars`); the native join itself is tested in engine_tests.cpp
 * (testW1JoinFiles*). Isolated temporary directories and injected failures only.
 */
class FailedContinuationTest {
    /** The new bars (padded: a real WAV with audio is longer than its 44-byte header, and an empty one isn't kept). */
    private companion object {
        val NEW = "new" + ".".repeat(60)
    }

    private fun tmp(): File = Files.createTempDirectory("w1").toFile()

    /** One idea's guitar files, the engine's take and the failures to inject. */
    private class Idea(root: File = Files.createTempDirectory("w1").toFile()) {
        val file = File(root, "track1.wav").apply { writeText("ORIG") }
        val backup = File(root, "track1_previous.wav").apply { writeText("OLDER") }
        val reference = File(root, "track1_playback.wav")
        var engineTake = NEW // the new bars, as the engine holds them
        var commitFails = false
        var backupFails = false
        var spliceFails = false
        var stageFails = false
        var recordFails = false
        var loadJoinedOk = true
        var lastJoinResult: JoinResult? = null
        val joinedFrom = ArrayList<Long>()
        val calls = ArrayList<String>()

        val pending = PendingAddition(
            startFrame = 96_000, keepUntil = 95_000, keepBars = 2, bpm = 120, beatsPerBar = 4, sampleRate = 48_000,
            recordBars = 0, addedFrames = 192_000, original = null,
        )

        fun ops(fromDisk: Boolean = false) = object : TakeSaveOps {
            override fun backUpTake() {
                calls += "backUpTake"
                if (backupFails) throw IOException("full")
                file.copyTo(backup, overwrite = true)
            }
            override fun backUpHum() {}
            override fun commit(path: String): Boolean {
                calls += "commit"
                if (commitFails) return false
                File(path).writeText(engineTake)
                return true
            }
            override fun splice(backupPath: String, from: Long, keepUntil: Long, outPath: String): Boolean {
                calls += "splice"
                joinedFrom += from
                if (spliceFails) return false
                // From the take before and the bars as saved (from the file for a retry, the engine otherwise).
                val bars = if (fromDisk) Additions.audioFor(file).readText() else engineTake
                File(outPath).writeText(File(backupPath).readText() + "+" + bars)
                if (!fromDisk) engineTake = File(outPath).readText() // the engine's own join leaves it holding the result
                return true
            }
            override fun length() = engineTake.length.toLong()
            override fun saveReference(path: String) = true
            override fun holdHum() {}
            override fun clearOldNotes() {}
            override fun restoreOldNotes() = true
            override fun releaseHum() {}
            override fun showSaved(file: File): Boolean {
                calls += "showSaved"
                engineTake = file.readText()
                return true
            }
            override fun originalId() = OriginalId.of(file)
            override fun stageAddition(path: String): Boolean {
                calls += "stage"
                if (stageFails) return false
                File(path).writeText(engineTake)
                return true
            }
            override fun recordAddition(original: OriginalId?): Boolean {
                calls += "record"
                return !recordFails && Additions.keep(file, pending.copy(original = original))
            }
            override fun dropAddition() {
                calls += "drop"
                Additions.clear(file)
            }
            override fun loadJoined(file: File): Boolean {
                calls += "loadJoined"
                if (loadJoinedOk) engineTake = file.readText()
                return loadJoinedOk
            }
            override fun lastJoin() = lastJoinResult
        }

        val plan: TakePlan = TakePlan.of(true, guitar = true, part = -1, continueFrom = 96_000)

        /** The first save, as the recording's end runs it. */
        fun first(trouble: TakeSaveTrouble = TakeSaveTrouble()) =
            TakeSave.run(plan, file, backup, reference, 96_000, ops(), trouble, keepUntil = 95_000)

        /** Save again of the bars kept on disk. */
        fun retry(trouble: TakeSaveTrouble = TakeSaveTrouble(), p: PendingAddition = Additions.load(file)!!) =
            TakeSave.run(
                plan.copy(additionOnDisk = true), file, backup, reference, p.startFrame, ops(fromDisk = true), trouble,
                keepUntil = p.keepUntil, retryOf = p,
            )

        fun firstFails(trouble: TakeSaveTrouble = TakeSaveTrouble()) {
            try { first(trouble); fail("the save should have failed") } catch (e: IOException) { }
        }
        fun retryFails(trouble: TakeSaveTrouble = TakeSaveTrouble(), p: PendingAddition = Additions.load(file)!!) {
            try { retry(trouble, p); fail("the retry should have failed") } catch (e: IOException) { }
        }
    }

    // ---- ordinary continuation is unchanged ----

    @Test
    fun anOrdinaryContinuationJoinsAndLeavesNothingPending() {
        val idea = Idea()
        val trouble = TakeSaveTrouble()
        idea.first(trouble)
        assertEquals("ORIG+$NEW", idea.file.readText())
        assertEquals("ORIG", idea.backup.readText()) // Undo still has the take before
        assertEquals(listOf("backUpTake", "commit", "splice", "loadJoined", "drop"), idea.calls)
        assertFalse(trouble.continueFailed)
        assertNull(Additions.load(idea.file))
        assertFalse(Additions.audioFor(idea.file).exists() || Additions.recordFor(idea.file).exists())
    }

    // ---- a failed join keeps the bars and never the take ----

    @Test
    fun aFailedJoinKeepsTheOriginalAndTheNewBars() {
        val idea = Idea()
        idea.spliceFails = true
        val trouble = TakeSaveTrouble()
        idea.firstFails(trouble)
        assertEquals("ORIG", idea.file.readText()) // the saved take, byte for byte
        assertTrue(trouble.continueFailed && trouble.additionKept && trouble.engineKeptTake)
        assertEquals(NEW, Additions.audioFor(idea.file).readText())
        val kept = Additions.load(idea.file)!!
        assertEquals(96_000L, kept.startFrame) // where they were played
        assertEquals(95_000L, kept.keepUntil)
        assertEquals(2, kept.keepBars)
        assertEquals(120, kept.bpm)
        assertEquals(OriginalId.of(idea.file), kept.original) // whose take they belong to
        assertEquals("ORIG", idea.engineTake) // the saved take is shown again
    }

    @Test
    fun barsAreKeptEvenWhenTheBackupCouldntBeMade() {
        val idea = Idea()
        idea.backupFails = true
        val trouble = TakeSaveTrouble()
        idea.firstFails(trouble)
        assertEquals(listOf("backUpTake", "stage", "record", "showSaved"), idea.calls) // never committed: staged now
        assertEquals("ORIG", idea.file.readText())
        assertEquals("OLDER", idea.backup.readText()) // the earlier backup untouched
        assertTrue(trouble.additionKept)
        assertNotNull(Additions.load(idea.file))
    }

    @Test
    fun barsThatCouldntReachStorageStayInTheEngineAndSayso() {
        val idea = Idea()
        idea.commitFails = true
        idea.stageFails = true
        val trouble = TakeSaveTrouble()
        idea.firstFails(trouble)
        assertTrue(trouble.continueFailed)
        assertFalse(trouble.additionKept)
        assertFalse(trouble.engineKeptTake)
        assertEquals(NEW, idea.engineTake) // not replaced by the saved take: the engine holds the only copy
        assertEquals("ORIG", idea.file.readText())
        assertNull(Additions.load(idea.file))
        assertFalse(Additions.audioFor(idea.file).exists())
        // What the screen then holds: protected like any unsaved take, and honest about it.
        val u = UnsavedTakes().withAddition(idea.pending.copy(durable = false))
        assertTrue(u.guitar && !u.mayLeaveIdea() && !u.mayRecord())
        assertTrue(u.warning { "melody" }!!.contains("only exist until Riffley closes"))
    }

    @Test
    fun aRecordThatCouldntBeWrittenIsNotHalfKept() {
        val idea = Idea()
        idea.spliceFails = true
        idea.recordFails = true
        val trouble = TakeSaveTrouble()
        idea.firstFails(trouble)
        assertFalse(trouble.additionKept)
        assertFalse(Additions.audioFor(idea.file).exists()) // no bars without their record
        assertEquals(NEW, idea.engineTake)
    }

    // ---- retry ----

    @Test
    fun aRetryJoinsOnceWithoutDuplicatingBars() {
        val idea = Idea()
        idea.spliceFails = true
        idea.firstFails()
        idea.spliceFails = false
        idea.engineTake = "ORIG" // the engine shows the saved take, as after the failure
        val trouble = TakeSaveTrouble()
        idea.retry(trouble)
        assertEquals("ORIG+$NEW", idea.file.readText()) // once
        assertEquals(listOf(96_000L, 96_000L), idea.joinedFrom) // the position it was played at, both times
        assertNull(Additions.load(idea.file))
        assertFalse(Additions.audioFor(idea.file).exists())
        assertFalse(trouble.continueFailed)
    }

    @Test
    fun repeatedFailedRetriesChangeNothingAndALaterOneSucceeds() {
        val idea = Idea()
        idea.spliceFails = true
        idea.firstFails()
        val recordBefore = Additions.recordFor(idea.file).readText()
        repeat(3) {
            val t = TakeSaveTrouble()
            idea.retryFails(t)
            assertTrue(t.additionKept && !t.originalChanged)
            assertEquals("ORIG", idea.file.readText())
            assertEquals(NEW, Additions.audioFor(idea.file).readText())
            assertEquals(recordBefore, Additions.recordFor(idea.file).readText())
        }
        idea.spliceFails = false
        idea.retry()
        assertEquals("ORIG+$NEW", idea.file.readText())
    }

    @Test
    fun aRetryRightAfterAJoinThatWasWrittenButNotConfirmedStillAddsOnce() {
        // The join wrote the file, then reported failure (say the app was told the write didn't finish): the take is
        // now "ORIG+$NEW". A retry must refuse (the take is no longer the one the bars were recorded onto) rather than
        // join them a second time.
        val idea = Idea()
        idea.spliceFails = true
        idea.firstFails()
        idea.file.writeText("ORIG+$NEW")
        val t = TakeSaveTrouble()
        idea.retryFails(t)
        assertTrue(t.originalChanged)
        assertEquals("ORIG+$NEW", idea.file.readText())
    }

    // ---- never joined to another take ----

    @Test
    fun aChangedTakeIsNeverJoinedAndNothingIsWritten() {
        val idea = Idea()
        idea.spliceFails = true
        idea.firstFails()
        idea.file.writeText("SOMETHING ELSE") // another take, a cut bar edit, a restored take...
        idea.calls.clear()
        idea.spliceFails = false
        val t = TakeSaveTrouble()
        idea.retryFails(t)
        assertTrue(t.originalChanged)
        assertEquals(listOf<String>(), idea.calls) // not even a backup: nothing touched
        assertEquals("SOMETHING ELSE", idea.file.readText())
        assertEquals("ORIG", idea.backup.readText())
        assertEquals(NEW, Additions.audioFor(idea.file).readText()) // the bars are still kept
        assertNotNull(Additions.load(idea.file))
    }

    @Test
    fun barsRecordedOntoAnUnreadableTakeAreNeverJoinedLater() {
        val idea = Idea()
        idea.spliceFails = true
        // The take couldn't be read when they were recorded: nothing is known about whose they are.
        val noId = object : TakeSaveOps by idea.ops() {
            override fun originalId(): OriginalId? = null
        }
        try {
            TakeSave.run(idea.plan, idea.file, idea.backup, idea.reference, 96_000, noId, TakeSaveTrouble(), keepUntil = 95_000)
            fail()
        } catch (e: IOException) { }
        val kept = Additions.load(idea.file)!!
        assertNull(kept.original)
        assertEquals(OriginalCheck.Unknown, Additions.check(kept, idea.file))
        idea.spliceFails = false
        val t = TakeSaveTrouble()
        idea.retryFails(t, kept)
        assertTrue(t.originalChanged)
        assertEquals("ORIG", idea.file.readText())
    }

    @Test
    fun theKeptBarsReturnThePositionAndSettingsTheyWereRecordedWith() {
        val idea = Idea()
        idea.spliceFails = true
        idea.firstFails()
        // Whatever the song's settings are by then, the record decides (a retry joins at this position).
        val kept = Additions.load(idea.file)!!
        val start = kept.toTakeStart()
        assertEquals(96_000L, start.startFrame)
        assertEquals(95_000L, start.keepUntil)
        assertEquals(2, start.keepBars)
        assertEquals(120, start.bpm)
        assertEquals(4, start.beatsPerBar)
        assertEquals(0, start.recordBars)
        assertEquals(2, kept.bars) // 192,000 frames: two bars at 120 BPM in 4/4 at 48 kHz
    }

    // ---- saving them apart and discarding them ----

    @Test
    fun savedApartTheyGoOnTheTakeOnlyIfItIsStillTheSame() {
        val idea = Idea()
        idea.spliceFails = true
        idea.firstFails()
        val kept = Additions.load(idea.file)!!
        assertEquals(idea.file, Additions.joinSource(kept, idea.file))
        idea.file.writeText("CHANGED")
        assertNull(Additions.joinSource(kept, idea.file)) // the bars alone, where they were played
        idea.file.delete()
        assertNull(Additions.joinSource(kept, idea.file)) // a missing take is never "the same"
    }

    @Test
    fun discardForgetsTheRecordFirstAndNeverTouchesTheTake() {
        val idea = Idea()
        idea.spliceFails = true
        idea.firstFails()
        assertEquals(ClearResult.Cleared, Additions.clear(idea.file))
        assertNull(Additions.load(idea.file))
        assertEquals("ORIG", idea.file.readText())
        assertFalse(Additions.audioFor(idea.file).exists())
        assertEquals(ClearResult.Cleared, Additions.clear(idea.file)) // clearing nothing is fine
    }

    // ---- reopening ----

    @Test
    fun aKeptAdditionIsFoundAgainAfterReopeningAndOnlyIfWhole() {
        val idea = Idea()
        idea.spliceFails = true
        idea.firstFails()
        val kept = Additions.load(idea.file)!!
        val u = UnsavedTakes().withAddition(kept)
        assertTrue(u.any && u.canSaveAsNewIdea)
        assertFalse(u.guitar) // the saved take is what the engine holds: nothing unsaved in it
        assertTrue(u.mayLeaveIdea()) // safe on disk: the idea may be left and reopened
        assertFalse(u.mayRecord() || u.mayCut() || u.mayDeleteTake() || u.mayEditBars() || u.mayUndo(true, emptySet()))
        assertTrue(u.mayUndo(false, emptySet()))
        assertTrue(u.warning { "melody" }!!.contains("kept on the phone"))
        // A record without its bars, bars without a record, or a damaged record are not a pending addition.
        Additions.audioFor(idea.file).delete()
        assertNull(Additions.load(idea.file))
        Additions.audioFor(idea.file).writeText(NEW)
        val record = Additions.recordFor(idea.file)
        val text = record.readText()
        record.writeText(text.lines().filterNot { it.startsWith("startFrame") }.joinToString("\n"))
        assertNull(Additions.load(idea.file))
        record.writeText(text.replace("startFrame=96000", "startFrame=0"))
        assertNull(Additions.load(idea.file))
        record.writeText("")
        assertNull(Additions.load(idea.file))
        record.delete()
        assertNull(Additions.load(idea.file))
    }

    @Test
    fun aKeptAdditionSurvivesARetryThatCouldntFinish() {
        val idea = Idea()
        idea.spliceFails = true
        idea.firstFails()
        idea.retryFails()
        // "Reopened": nothing in memory, only the files.
        val again = Additions.load(idea.file)!!
        idea.spliceFails = false
        idea.retry(p = again)
        assertEquals("ORIG+$NEW", idea.file.readText())
    }

    @Test
    fun theRecordRoundTripsAndRefusesNonsense() {
        val p = PendingAddition(48_000, 40_000, 3, 100, 3, 48_000, 4, 9_999, OriginalId(12, "a".repeat(64)))
        assertEquals(p, PendingAddition.decode(p.encode()))
        assertEquals(p.copy(original = null), PendingAddition.decode(p.copy(original = null).encode()))
        assertNull(PendingAddition.decode("version=2\n"))
        assertNull(PendingAddition.decode(p.encode().replace("bpm=100", "bpm=0")))
        assertNull(PendingAddition.decode(p.encode().replace("addedFrames=9999", "addedFrames=0")))
    }

    @Test
    fun theTakesIdentityIsItsAudioNotItsName() {
        val dir = tmp()
        val a = File(dir, "a.wav").apply { writeText("same") }
        val b = File(dir, "b.wav").apply { writeText("same") }
        assertEquals(OriginalId.of(a), OriginalId.of(b))
        b.writeText("sama")
        assertTrue(OriginalId.of(a) != OriginalId.of(b))
        assertNull(OriginalId.of(File(dir, "missing.wav")))
    }

    @Test
    fun noWriteLeavesATempRecordThatCouldPassForOne() {
        val idea = Idea()
        idea.spliceFails = true
        idea.firstFails()
        // A record write that fails reports false, and what was there stays whole.
        val before = Additions.recordFor(idea.file).readText()
        val ok = Additions.keep(idea.file, idea.pending.copy(startFrame = 1), writeText = { _, _ -> throw IOException("full") })
        assertFalse(ok)
        assertEquals(before, Additions.recordFor(idea.file).readText())
    }

    // ---- W1-A: a join that is on disk, followed by an engine that can't take it ----

    @Test
    fun aJoinThatIsSavedStaysSavedWhateverTheEngineHolds() {
        for (engineHolds in listOf("", "ORIG")) { // nothing, or still the performance before
            val idea = Idea()
            idea.spliceFails = true
            idea.firstFails()
            idea.spliceFails = false
            idea.loadJoinedOk = false
            idea.engineTake = engineHolds
            val t = TakeSaveTrouble()
            idea.retry(t) // no exception: the take is saved
            assertEquals("ORIG+$NEW", idea.file.readText()) // never removed because the engine reports nothing
            assertTrue(t.joinedNotShown)
            assertFalse(t.continueFailed)
            assertNull(Additions.load(idea.file)) // the bars are in the take: nothing left to join again
            assertFalse(Additions.audioFor(idea.file).exists())
        }
    }

    @Test
    fun anAlreadyJoinedTakeIsNeverJoinedAgain() {
        val idea = Idea()
        idea.spliceFails = true
        idea.firstFails()
        val kept = Additions.load(idea.file)!!
        idea.spliceFails = false
        idea.loadJoinedOk = false
        idea.retry(TakeSaveTrouble(), kept)
        // A leftover record of the same bars (say its removal had failed): the take no longer matches it.
        Additions.audioFor(idea.file).writeText(NEW)
        assertTrue(Additions.keep(idea.file, kept))
        idea.calls.clear()
        val t = TakeSaveTrouble()
        idea.retryFails(t, Additions.load(idea.file)!!)
        assertTrue(t.originalChanged)
        assertEquals("ORIG+$NEW", idea.file.readText()) // still joined once
        assertEquals(listOf<String>(), idea.calls)
    }

    private class FinishOps : TakeFinishOps {
        val calls = ArrayList<String>()
        override suspend fun reloadTake() { calls += "reload" }
        override fun showTakeAsBefore() { calls += "before" }
        override fun pushUndo() { calls += "undo" }
        override fun autoTrim() { calls += "trim" }
        override fun findChords() { calls += "chords" }
        override fun analyseHum() { calls += "hum" }
        override fun releaseHum() { calls += "release" }
        override fun applyMutes() { calls += "mutes" }
    }

    @Test
    fun nothingIsFinishedFromAnEngineThatDoesntHoldTheJoinedTake() {
        val plan = TakePlan.of(true, guitar = true, part = -1, continueFrom = 96_000)
        val shown = FinishOps()
        kotlinx.coroutines.runBlocking { TakeFinish.run(plan, guitar = true, part = -1, hasHum = false, ops = shown) }
        assertEquals(listOf("undo", "reload", "trim", "chords"), shown.calls)
        val notShown = FinishOps()
        kotlinx.coroutines.runBlocking { TakeFinish.run(plan, guitar = true, part = -1, hasHum = false, ops = notShown, engineShowsTake = false) }
        assertEquals(listOf("reload"), notShown.calls) // what the engine holds is shown; no cut, chords or Undo from it
    }

    // ---- W1-B: only new bars in the engine ----

    @Test
    fun barsOnlyInMemoryStopChordsAndTuningUntilTheyAreResolved() {
        val memory = UnsavedTakes().withAddition(Idea().pending.copy(durable = false))
        assertTrue(memory.holdsAdditionOnly)
        assertFalse(memory.mayDetectChords()) // Listen again, a tuning-triggered listen, an answer arriving
        assertFalse(memory.mayChangeTuning())
        // Resolved (discarded, saved apart, joined): the saved take is what the engine holds again.
        assertTrue(memory.withoutAddition().mayDetectChords() && memory.withoutAddition().mayChangeTuning())
        // Bars kept on disk leave the engine holding the saved take: its chords may be worked out as always.
        val onDisk = UnsavedTakes().withAddition(Idea().pending)
        assertTrue(onDisk.mayDetectChords() && onDisk.mayChangeTuning())
        // Other unsaved recordings are as before.
        assertTrue(UnsavedTakes().withFailed(Slots.GUITAR).mayDetectChords())
        assertTrue(UnsavedTakes().withFailed(Slots.raw(0)).mayDetectChords())
    }

    // ---- W1-C: an unusable original must not stop the bars being saved ----

    @Test
    fun keptBarsAreSavedOnTheirOwnWhenTheTakeCantBeUsed() {
        val take = File(tmp(), "t.wav")
        val tried = ArrayList<String>()
        fun run(first: JoinResult, second: JoinResult = JoinResult.Ok) = AdditionApart.save(take) { old ->
            tried += old
            if (old.isNotEmpty()) first else second
        }
        assertEquals(AdditionApart.Outcome(true, JoinResult.Ok), run(JoinResult.Ok))
        assertEquals(listOf(take.absolutePath), tried)
        tried.clear()
        // Unchanged but incomplete: the identity matches, the native join refuses it.
        assertEquals(AdditionApart.Outcome(false, JoinResult.Ok), run(JoinResult.OldUnusable))
        assertEquals(listOf(take.absolutePath, ""), tried)
        tried.clear()
        assertEquals(AdditionApart.Outcome(false, JoinResult.Ok), run(JoinResult.Refused)) // a grid that no longer fits
        // An output that couldn't be written is not the take's fault: no second try without it.
        tried.clear()
        assertEquals(AdditionApart.Outcome(true, JoinResult.WriteFailed), run(JoinResult.WriteFailed))
        assertEquals(listOf(take.absolutePath), tried)
        // Bars that can't be read, or the second write failing too: reported, never claimed.
        assertEquals(AdditionApart.Outcome(true, JoinResult.AddedUnusable), run(JoinResult.AddedUnusable))
        assertEquals(AdditionApart.Outcome(false, JoinResult.WriteFailed), run(JoinResult.OldUnusable, JoinResult.WriteFailed))
        // No take to put them on (it changed): on their own straight away.
        tried.clear()
        assertEquals(AdditionApart.Outcome(false, JoinResult.Ok), AdditionApart.save(null) { old -> tried += old; JoinResult.Ok })
        assertEquals(listOf(""), tried)
    }

    @Test
    fun aRetryOntoAnUnusableTakeSaysSoInsteadOfAskingForSpace() {
        val idea = Idea()
        idea.spliceFails = true
        idea.firstFails()
        idea.lastJoinResult = JoinResult.OldUnusable
        val t = TakeSaveTrouble()
        idea.retryFails(t)
        assertEquals(JoinResult.OldUnusable, t.joinResult)
        assertEquals("ORIG", idea.file.readText())
        assertNotNull(Additions.load(idea.file)) // still kept, still saveable apart
        assertEquals(JoinResult.WriteFailed, JoinResult.fromNative(4))
        assertEquals(JoinResult.OldUnusable, JoinResult.fromNative(1))
        assertEquals(JoinResult.WriteFailed, JoinResult.fromNative(99))
    }

    // ---- W1-D: what is said, and what is still on offer ----

    @Test
    fun aCutThatCouldntBeSavedKeepsItsWarning() {
        assertEquals(UnsavedTakes.ADDITION_SAVED, UnsavedTakes.retrySucceededMessage(cutSaved = true, shown = true))
        assertNull(UnsavedTakes.retrySucceededMessage(cutSaved = false, shown = true)) // the warning stays
        // A result the engine couldn't show is always said, with the saved state it is in.
        assertEquals(UnsavedTakes.ADDITION_JOINED_NOT_SHOWN, UnsavedTakes.retrySucceededMessage(cutSaved = true, shown = false))
        // ... and, if the cut couldn't be saved either, that too (W1-D; JoinedFinishTest has every combination).
        assertEquals(UnsavedTakes.ADDITION_JOINED_NOT_SHOWN_NO_CUT, UnsavedTakes.retrySucceededMessage(cutSaved = false, shown = false))
    }

    @Test
    fun aDiscardIsOnlyRefusedWhileTheRecordIsStillThere() {
        val idea = Idea()
        idea.spliceFails = true
        idea.firstFails()
        // The bars file can't be removed (a directory stands in for a failed delete): the record is gone first, so the
        // bars are not findable or usable any more: the discard is done, the file only a leftover.
        val audio = Additions.audioFor(idea.file)
        audio.delete()
        audio.mkdir()
        File(audio, "x").writeText("x")
        val result = Additions.clear(idea.file)
        assertEquals(ClearResult.LeftoverAudio, result)
        assertTrue(result.forgotten)
        assertNull(Additions.load(idea.file))
        assertEquals("ORIG", idea.file.readText())

        // The record can't be removed: nothing was discarded, the bars are still kept and still offered.
        val other = Idea()
        other.spliceFails = true
        other.firstFails()
        val record = Additions.recordFor(other.file)
        val text = record.readText()
        record.delete()
        record.mkdir()
        File(record, "x").writeText("x")
        val stuck = Additions.clear(other.file)
        assertEquals(ClearResult.RecordKept, stuck)
        assertFalse(stuck.forgotten)
        assertEquals(NEW, Additions.audioFor(other.file).readText()) // the bars were not touched
        assertTrue(text.isNotEmpty())
    }

    @Test
    fun leftoverBarsWithoutARecordAreCleanedWhenTheIdeaIsOpened() {
        val idea = Idea()
        Additions.audioFor(idea.file).writeText(NEW)
        assertNull(Additions.load(idea.file))
        assertFalse(Additions.audioFor(idea.file).exists())
    }
}
