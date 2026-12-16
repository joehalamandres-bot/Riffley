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
                file.copyTo(backup, overwrite = true)
            }
            override fun backUpHum() { calls += "backUpHum" }
            override fun commit(path: String): Boolean {
                calls += "commit"
                if (!replaced) return true // core/TakeCommit: Unchanged, nothing written
                if (writeFails) return false
                File(path).writeText(engineTake)
                return true
            }
            override fun splice(backupPath: String, from: Long, outPath: String): Boolean {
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

    @Test
    fun barsCantBeAddedToATakeOnlyTheEngineHolds() {
        assertFalse(TakePlan.canContinue(takeOnlyInEngine = true))
        assertTrue(TakePlan.canContinue(takeOnlyInEngine = false))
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
    fun aFailedContinuationKeepsTheTakeAndShowsIt() {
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
        assertTrue(trouble.engineKeptTake)
        assertEquals("A", idea.file.readText())
        assertEquals("A", idea.engineTake) // the engine shows the saved take again
        assertFalse(File(idea.file.path + ".new").exists())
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
        assertEquals(listOf("backUpHum", "commit", "saveReference"), idea.calls)
        assertEquals("humB", idea.file.readText())
    }
}
