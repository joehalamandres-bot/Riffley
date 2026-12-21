package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Saving a finished recording (RS01/RS02): a recording that didn't replace the
 * take (cancelled, stopped before any usable audio, or never started) writes,
 * backs up and deletes nothing, even when the engine holds a take that only it
 * has (its save failed). Files stand in for WAVs; the fake engine writes only a
 * replaced take, as core/TakeCommit does (tested natively).
 */
class TakeSaveTest {
    private fun tmp(): File = Files.createTempDirectory("takesave").toFile()

    /** One idea's guitar (or hum) files and an engine holding [engineTake]. */
    private class Idea(root: File) {
        val file = File(root, "track0.wav").apply { writeText("A") }
        val backup = File(root, "track0_previous.wav").apply { writeText("A0") }
        val reference = File(root, "track0_ref.wav").apply { writeText("refA") }
        var engineTake = "A"
        var replaced = false
        var writeFails = false
        var backupFails = false
        var referenceFails = false
        var spliceFails = false
        val calls = ArrayList<String>()

        val ops = object : TakeSaveOps {
            override fun backUpTake() {
                calls += "backUpTake"
                if (backupFails) throw IOException("full")
                // As backUpGuitarTake: no take before = no backup.
                if (file.exists()) file.copyTo(backup, overwrite = true) else backup.delete()
            }
            override fun backUpHum() { calls += "backUpHum" }
            override fun commit(path: String): Boolean {
                calls += "commit"
                if (!replaced) return true // core/TakeCommit: Unchanged, nothing written
                if (writeFails) return false
                File(path).writeText(engineTake)
                return true
            }
            override fun splice(backupPath: String, from: Long, keepUntil: Long, outPath: String): Boolean {
                calls += "splice"
                if (spliceFails) return false
                val joined = File(backupPath).readText() + "+" + engineTake
                File(outPath).writeText(joined)
                engineTake = joined
                return true
            }
            override fun length(): Long = engineTake.length.toLong()
            override fun saveReference(path: String): Boolean {
                calls += "saveReference"
                if (referenceFails) return false
                File(path).writeText("ref" + engineTake)
                return true
            }
            override fun holdHum() { calls += "holdHum" }
            override fun clearOldNotes() { calls += "clearOldNotes" }
            override fun restoreOldNotes(): Boolean { calls += "restoreOldNotes"; return true }
            override fun releaseHum() { calls += "releaseHum" }
            override fun showSaved(file: File): Boolean {
                calls += "showSaved"
                engineTake = file.readText()
                return true
            }
        }

        fun save(plan: TakePlan, from: Long = 0L, trouble: TakeSaveTrouble = TakeSaveTrouble()) =
            TakeSave.run(plan, file, backup, reference, from, ops, trouble)
    }

    private fun guitar(replaced: Boolean, from: Long = 0L) = TakePlan.of(replaced, guitar = true, part = -1, continueFrom = from)
    private fun hum(replaced: Boolean) = TakePlan.of(replaced, guitar = false, part = 0, continueFrom = 0L)

    @Test
    fun aRecordingThatReplacedNothingPlansNothing() {
        for (plan in listOf(guitar(false), guitar(false, from = 96000), hum(false))) {
            assertEquals(TakePlan(false, false, false, false, false, false, false, false), plan)
        }
    }

    @Test
    fun aNewTakeOrHumPlansItsBackupUndoAndFollowUp() {
        assertEquals(TakePlan(true, true, false, false, false, true, true, true), guitar(true))
        assertEquals(TakePlan(true, true, false, true, false, true, true, true), guitar(true, from = 96000))
        assertEquals(TakePlan(true, false, true, false, true, false, true, true), hum(true))
    }

    @Test
    fun aCancelledRecordingTouchesNoFile() {
        val idea = Idea(tmp())
        idea.engineTake = "B" // whatever the engine holds
        idea.save(guitar(false))
        assertEquals(listOf("commit"), idea.calls) // only stops the run and frees its memory
        assertEquals("A", idea.file.readText())
        assertEquals("A0", idea.backup.readText())
        assertEquals("refA", idea.reference.readText())
    }

    @Test
    fun aCancelledHumKeepsItsReferenceAndBackup() {
        val idea = Idea(tmp())
        idea.engineTake = "humB"
        idea.save(hum(false))
        assertEquals(listOf("commit"), idea.calls)
        assertEquals("refA", idea.reference.readText())
    }

    @Test
    fun anEmptiedSlotNeverDeletesTheSavedTake() {
        val idea = Idea(tmp())
        idea.engineTake = "" // the slot was cleared (its file couldn't be read back)
        idea.save(guitar(false))
        assertTrue(idea.file.exists())
        assertEquals("A", idea.file.readText())
    }

    /** RS02 end to end: B's save fails, then a cancelled count-in, then a real take. */
    @Test
    fun anEngineOnlyTakeNeverReachesTheDiskThroughACancel() {
        val idea = Idea(tmp())
        // 1. New take B: backed up first, then its write fails (storage full).
        idea.engineTake = "B"
        idea.replaced = true
        idea.writeFails = true
        try {
            idea.save(guitar(true))
            fail("a failed write must be reported")
        } catch (e: IOException) {
        }
        assertEquals("A", idea.file.readText()) // A is still the saved take
        assertEquals("A", idea.backup.readText())
        // 2. Space is freed, Record, cancelled in the count-in: the engine still holds B.
        idea.writeFails = false
        idea.replaced = false
        idea.calls.clear()
        idea.save(guitar(false))
        assertEquals(listOf("commit"), idea.calls)
        assertEquals("A", idea.file.readText()) // B was not written over A
        assertEquals("A", idea.backup.readText())
        // 3. A real take C afterwards is backed up and saved as usual.
        idea.engineTake = "C"
        idea.replaced = true
        idea.save(guitar(true))
        assertEquals("C", idea.file.readText())
        assertEquals("A", idea.backup.readText())
    }

    /** Save, after a failed save: the retry writes what the engine holds, as the first save would have. */
    private fun Idea.retry() {
        calls.clear()
        val retryOps = object : TakeSaveOps by ops {
            override fun commit(path: String): Boolean {
                calls += "saveTake"
                if (writeFails) return false
                File(path).writeText(engineTake) // engine.saveTake: replaced just now or not
                return true
            }
        }
        TakeSave.run(guitar(true), file, backup, reference, 0L, retryOps, TakeSaveTrouble())
    }

    @Test
    fun saveAgainKeepsAReplacementTakeWithItsUndo() {
        val idea = Idea(tmp())
        idea.engineTake = "B"
        idea.replaced = true
        idea.writeFails = true
        try { idea.save(guitar(true)); fail() } catch (e: IOException) {}
        assertEquals("A", idea.file.readText())
        // Still full: the retry fails too, nothing changes, B stays in the engine.
        try { idea.retry(); fail() } catch (e: IOException) {}
        assertEquals("A", idea.file.readText())
        assertEquals("B", idea.engineTake)
        // Space freed: Save writes B, with A in the backup for "Undo new take".
        idea.writeFails = false
        idea.retry()
        assertEquals(listOf("backUpTake", "saveTake"), idea.calls)
        assertEquals("B", idea.file.readText())
        assertEquals("A", idea.backup.readText())
    }

    @Test
    fun saveAgainKeepsAFirstEverTake() {
        val idea = Idea(tmp())
        idea.file.delete()
        idea.backup.delete()
        idea.engineTake = "B"
        idea.replaced = true
        idea.writeFails = true
        try { idea.save(guitar(true)); fail() } catch (e: IOException) {}
        assertFalse(idea.file.exists())
        idea.writeFails = false
        idea.retry()
        assertEquals("B", idea.file.readText())
    }

    @Test
    fun barsCantBeAddedToATakeOnlyTheEngineHolds() {
        // Recording (a new take or bars added) waits while a take exists only in the engine.
        assertFalse(UnsavedTakes(guitar = true).mayRecord())
        assertTrue(UnsavedTakes().mayRecord())
    }

    @Test
    fun aFailedBackupWritesNothing() {
        val idea = Idea(tmp())
        idea.engineTake = "B"
        idea.replaced = true
        idea.backupFails = true
        try {
            idea.save(guitar(true))
            fail()
        } catch (e: IOException) {
        }
        assertEquals(listOf("backUpTake"), idea.calls)
        assertEquals("A", idea.file.readText())
        assertEquals("A0", idea.backup.readText())
    }

    @Test
    fun aNewTakeIsBackedUpThenSaved() {
        val idea = Idea(tmp())
        idea.engineTake = "B"
        idea.replaced = true
        idea.save(guitar(true))
        assertEquals(listOf("backUpTake", "commit"), idea.calls)
        assertEquals("B", idea.file.readText())
        assertEquals("A", idea.backup.readText())
    }

    @Test
    fun continuedBarsJoinTheSavedTake() {
        val idea = Idea(tmp())
        idea.engineTake = "new"
        idea.replaced = true
        idea.save(guitar(true, from = 96000), from = 96000)
        assertEquals(listOf("backUpTake", "commit", "splice"), idea.calls)
        assertEquals("A+new", idea.file.readText())
        assertFalse(File(idea.file.path + ".new").exists())
    }

    @Test
    fun aFailedContinuationNoLongerDropsTheNewBars() {
        // W1 (D6) reversed the 15 Dec rule: the saved take is untouched and the new bars are not thrown away. This fake
        // keeps nothing on disk (the default ops), so the engine keeps them; FailedContinuationTest covers keeping
        // them on disk, retrying, saving them apart and discarding.
        val idea = Idea(tmp())
        idea.engineTake = "new"
        idea.replaced = true
        idea.spliceFails = true
        val trouble = TakeSaveTrouble()
        try {
            idea.save(guitar(true, from = 96000), from = 96000, trouble = trouble)
            fail()
        } catch (e: IOException) {
        }
        assertTrue(trouble.continueFailed)
        assertFalse(trouble.engineKeptTake) // the saved take is not put over the new bars
        assertFalse(trouble.additionKept)
        assertEquals("A", idea.file.readText())
        assertEquals("new", idea.engineTake)
        assertFalse(idea.calls.contains("showSaved"))
    }

    @Test
    fun aHumWhoseReferenceCantBeSavedIsReported() {
        val idea = Idea(tmp())
        idea.engineTake = "humB"
        idea.replaced = true
        idea.referenceFails = true
        val trouble = TakeSaveTrouble()
        try {
            idea.save(hum(true), trouble = trouble)
            fail()
        } catch (e: IOException) {
        }
        assertTrue(trouble.referenceNotSaved)
        assertEquals(listOf("backUpHum", "holdHum", "clearOldNotes", "commit", "saveReference"), idea.calls)
        assertEquals("humB", idea.file.readText())
    }

    // RS04: a new hum takes the old hum's notes, analysis, cleaned audio and reference off disk (held
    // in its backup) before it is written itself, so an idea closed at any point never shows the old
    // hum's notes on the new hum (see ReplacementHumTest for interruptions with real files).

    @Test
    fun aSavedNewHumClearsTheOldNotesBeforeItIsWritten() {
        val idea = Idea(tmp())
        idea.engineTake = "humB"
        idea.replaced = true
        idea.save(hum(true))
        assertEquals(listOf("backUpHum", "holdHum", "clearOldNotes", "commit", "saveReference"), idea.calls)
        assertTrue(hum(true).clearOldNotes)
    }

    @Test
    fun aHumThatCouldntBeSavedPutsTheOldNotesBack() {
        val idea = Idea(tmp())
        idea.engineTake = "humB"
        idea.replaced = true
        idea.writeFails = true
        try {
            idea.save(hum(true))
            fail()
        } catch (e: IOException) {
        }
        // RS04 correction: the old notes went first (held), and are put back before the hold is released.
        assertEquals(listOf("backUpHum", "holdHum", "clearOldNotes", "commit", "restoreOldNotes", "releaseHum"), idea.calls)
        assertEquals("A", idea.file.readText())
    }

    @Test
    fun onlyANewHumClearsNotes() {
        assertFalse(hum(false).clearOldNotes) // cancelled, no usable audio, never started
        assertFalse(guitar(true).clearOldNotes)
        assertFalse(guitar(true, from = 96000).clearOldNotes)
        val idea = Idea(tmp())
        idea.save(hum(false))
        assertFalse("clearOldNotes" in idea.calls)
        val guitarIdea = Idea(tmp())
        guitarIdea.engineTake = "B"
        guitarIdea.replaced = true
        guitarIdea.save(guitar(true))
        assertFalse("clearOldNotes" in guitarIdea.calls)
    }

    @Test
    fun aHumWhoseBackupFailsLeavesTheOldNotes() {
        val idea = Idea(tmp())
        idea.engineTake = "humB"
        idea.replaced = true
        val failing = object : TakeSaveOps by idea.ops {
            override fun backUpHum() = throw IOException("full")
        }
        try {
            TakeSave.run(hum(true), idea.file, idea.backup, idea.reference, 0L, failing, TakeSaveTrouble())
            fail()
        } catch (e: IOException) {
        }
        assertFalse("clearOldNotes" in idea.calls)
    }
}
