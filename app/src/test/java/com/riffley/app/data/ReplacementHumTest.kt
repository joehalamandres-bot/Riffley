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
 * RS04 correction 1: replacing a hum never leaves another hum's notes with it on disk, and the old
 * hum (hand-edited notes included) stays recoverable through the existing recovery hold, whenever
 * the app closes and whatever fails. Real files and a real [RecoveryHold]; the ops do what the
 * ViewModel's do (backUpHum, holdHum, clearOldNotes, restoreOldNotes, releaseHum). A process kill
 * is an [Error] thrown from a step: unlike an exception, nothing after it runs (no rollback).
 */
class ReplacementHumTest {
    private class AppKilled : Error()

    private class Track(root: File) {
        val part = 0
        val raw = File(root, "track3.wav").apply { writeText("humA") }
        val cleaned = File(root, "track2.wav").apply { writeText("cleanA") }
        val reference = File(root, "track3_ref.wav").apply { writeText("refA") }
        val analysis = File(root, "hum.txt").apply { writeText("analysisA") }
        val notes = File(root, "notes.txt").apply { writeText("editedA") } // hand-edited: must never be lost
        val recovery = RecoveryHold(root, File(root, "track0_previous.wav"), listOf(0, 1, 2, 3))
        val oldFiles = listOf(cleaned, reference, analysis, notes)
        val allFiles = listOf(cleaned, raw, reference, analysis, notes)

        var engineHum = "humB"
        var replaced = true
        var writeFails = false
        var referenceFails = false
        var killAt: String? = null
        var failDeleting: File? = null
        var restoreFails = false
        val calls = ArrayList<String>()

        private fun step(name: String) {
            calls += name
            if (killAt == name) throw AppKilled()
        }

        val ops = object : TakeSaveOps {
            override fun backUpTake() {}
            override fun backUpHum() {
                step("backUpHum")
                recovery.requireFree(part)
                SafeFiles.copyIntoDir(allFiles, recovery.backupDir(part))
            }
            override fun holdHum() {
                step("holdHum")
                recovery.begin(listOf(part))
            }
            override fun clearOldNotes() {
                step("clearOldNotes")
                for (f in oldFiles) {
                    if (f == failDeleting) throw IOException("can't delete ${f.name}")
                    Restoration.remove(f)
                }
            }
            override fun restoreOldNotes(): Boolean {
                step("restoreOldNotes")
                if (restoreFails) return false
                return runCatching { SafeFiles.restoreFromDir(oldFiles, recovery.backupDir(part)) }.isSuccess
            }
            override fun releaseHum() {
                step("releaseHum")
                recovery.release(listOf(part))
            }
            override fun commit(path: String): Boolean {
                step("commit")
                if (!replaced) return true // core/TakeCommit: Unchanged, nothing written
                if (writeFails) return false
                File(path).writeText(engineHum)
                return true
            }
            override fun splice(backupPath: String, from: Long, outPath: String) = false
            override fun length(): Long = engineHum.length.toLong()
            override fun saveReference(path: String): Boolean {
                step("saveReference")
                if (referenceFails) return false
                File(path).writeText("ref" + engineHum)
                return true
            }
            override fun showSaved(file: File) = false
        }

        fun save(replaced: Boolean = true, trouble: TakeSaveTrouble = TakeSaveTrouble()) = TakeSave.run(
            TakePlan.of(replaced.also { this.replaced = it }, guitar = false, part = part, continueFrom = 0L), raw, File(raw.path + ".bak"), reference, 0L, ops, trouble,
        )

        /** The new hum's analysis is saved (what runAnalysis's save does). */
        fun analysisSaved() {
            cleaned.writeText("cleanB")
            analysis.writeText("analysisB")
            notes.delete()
            recovery.release(listOf(part))
        }

        /** Undo's recovery on the next app run: the backup goes back whole. */
        fun recover() {
            SafeFiles.restoreFromDir(allFiles, recovery.backupDir(part))
            recovery.finishRecovery(listOf(part)) {}
        }

        fun held() = recovery.restorableKeys().contains(part)
        fun oldHumWhole() = raw.readText() == "humA" && cleaned.readText() == "cleanA" && reference.readText() == "refA" &&
            analysis.readText() == "analysisA" && notes.readText() == "editedA"
        /** No file of the old hum's analysis sits next to a new hum. */
        fun noOldNotesWithNewHum() = raw.readText() != "humB" || oldFiles.none { it.exists() && it.readText().endsWith("A") }
    }

    private fun track() = Track(Files.createTempDirectory("rephum").toFile())

    @Test
    fun oldNotesGoBeforeTheNewHumIsWrittenAndTheHoldLastsUntilItsAnalysis() {
        val t = track()
        t.save()
        assertEquals(listOf("backUpHum", "holdHum", "clearOldNotes", "commit", "saveReference"), t.calls)
        assertEquals("humB", t.raw.readText())
        assertEquals("refhumB", t.reference.readText())
        assertFalse(t.analysis.exists() || t.notes.exists() || t.cleaned.exists())
        assertTrue(t.held()) // until the new hum's analysis is saved
        t.analysisSaved()
        assertFalse(t.held())
        assertTrue(t.noOldNotesWithNewHum())
    }

    @Test
    fun killedAtAnyStepNeverPairsOldNotesWithTheNewHumAndTheOldHumComesBack() {
        for (killAt in listOf("clearOldNotes", "commit", "saveReference")) {
            val t = track()
            t.killAt = killAt
            try {
                t.save()
                fail()
            } catch (e: AppKilled) {
            }
            assertTrue(killAt, t.noOldNotesWithNewHum())
            assertTrue(killAt, t.held()) // the next run offers Undo, and blocks edits on the track meanwhile
            t.recover()
            assertTrue(killAt, t.oldHumWhole()) // hand-edited notes included
            assertFalse(killAt, t.held())
        }
    }

    @Test
    fun killedAfterTheNewHumIsSavedButBeforeItsAnalysisReopensWithoutNotes() {
        val t = track()
        t.save() // the analysis never finishes: the app closes
        assertEquals("humB", t.raw.readText())
        assertFalse(t.analysis.exists() || t.notes.exists() || t.cleaned.exists()) // no notes, not the old ones
        assertTrue(t.held())
        t.recover() // the interrupted new hum may be lost; the old work isn't
        assertTrue(t.oldHumWhole())
    }

    @Test
    fun aFailedWriteRollsBackAndReleases() {
        val t = track()
        t.writeFails = true
        try {
            t.save()
            fail()
        } catch (e: IOException) {
        }
        assertTrue(t.oldHumWhole())
        assertFalse(t.held())
        assertEquals("releaseHum", t.calls.last())
    }

    @Test
    fun aPartlyFailedCleanUpRollsBackBeforeAnythingNewIsWritten() {
        val t = track()
        t.failDeleting = t.analysis // the cleaned audio and reference are gone by then
        try {
            t.save()
            fail()
        } catch (e: IOException) {
        }
        assertFalse("commit" in t.calls)
        assertTrue(t.oldHumWhole())
        assertFalse(t.held())
    }

    @Test
    fun aRollbackThatFailsKeepsTheOldHumRecoverable() {
        val t = track()
        t.failDeleting = t.analysis
        t.restoreFails = true
        try {
            t.save()
            fail()
        } catch (e: IOException) {
        }
        assertEquals("humA", t.raw.readText()) // nothing new written
        assertTrue(t.held()) // stays on offer
        try {
            t.save() // a retry can't replace the only complete copy
            fail()
        } catch (e: IOException) {
        }
        t.restoreFails = false
        t.recover()
        assertTrue(t.oldHumWhole())
    }

    @Test
    fun aRetryAfterAFailedSaveWorksLikeTheFirstTry() {
        val t = track()
        t.writeFails = true
        runCatching { t.save() }
        assertTrue(t.oldHumWhole())
        t.writeFails = false
        t.calls.clear()
        t.save()
        assertEquals("humB", t.raw.readText())
        assertTrue(t.noOldNotesWithNewHum())
        assertTrue(t.held())
        t.analysisSaved()
        assertFalse(t.held())
    }

    @Test
    fun aHumWhoseReferenceFailedKeepsItsHoldForItsAnalysis() {
        val t = track()
        t.referenceFails = true
        val trouble = TakeSaveTrouble()
        try {
            t.save(trouble = trouble)
            fail()
        } catch (e: IOException) {
        }
        assertTrue(trouble.referenceNotSaved)
        assertEquals("humB", t.raw.readText())
        assertFalse(t.reference.exists()) // never the old hum's reference with the new hum
        assertFalse("restoreOldNotes" in t.calls)
        assertTrue(t.held())
        t.analysisSaved()
        assertFalse(t.held())
    }

    @Test
    fun aRecordingThatReplacedNothingTouchesNothing() {
        val t = track()
        t.save(replaced = false)
        assertEquals(listOf("commit"), t.calls)
        assertTrue(t.oldHumWhole())
        assertFalse(t.held())
    }

    @Test
    fun aHeldTrackFromBeforeIsNeverReplaced() {
        val t = track()
        t.recovery.begin(listOf(0)) // e.g. a delete that didn't finish
        t.recovery.backupDir(0).mkdirs()
        try {
            t.save()
            fail()
        } catch (e: IOException) {
        }
        assertEquals(listOf("backUpHum"), t.calls)
        assertTrue(t.oldHumWhole())
    }
}
