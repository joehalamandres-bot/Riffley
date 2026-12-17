package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An instrument Delete that fails and can't fully put the track back: the backup is then the only
 * complete copy. It must survive whatever the player does next, until Undo has brought the track back,
 * and the screen must show only what really came back.
 */
class PartialRestoreSafetyTest {
    private fun tmp(): File = Files.createTempDirectory("partial").toFile()

    private class Engine {
        val slots = HashMap<Int, String>()
        var failLoadOf: String? = null
        val ops = TrackOps(
            load = { slot, path ->
                if (failLoadOf != null && path.endsWith(failLoadOf!!)) false else { slots[slot] = File(path).readText(); true }
            },
            loadReference = { _, _ -> true },
            clear = { slot -> slots.remove(slot) },
        )
    }

    private class Idea(val root: File) {
        val notes = File(root, "track3.wav").apply { writeText("notes now") }
        val raw = File(root, "track4.wav").apply { writeText("hum now") }
        val reference = File(root, "track4_playback.wav").apply { writeText("playback now") }
        val text = File(root, "hum.txt").apply { writeText("analysis now") }
        val backupDir = File(root, "hum_previous_p1").apply {
            mkdirs()
            for (f in listOf(notes, raw, reference, text)) File(this, f.name).writeText(f.readText())
        }
        val part = PartFiles(3, notes, 4, raw, reference, listOf(notes, raw, reference, text))
        val hold = RecoveryHold(root)
    }

    /** A delete that fails on the text files and whose restore fails on the raw hum: only partly back. */
    private fun failedDeleteThatCantBePutBack(idea: Idea, engine: Engine): PartDeleteFailed {
        engine.failLoadOf = "track4.wav"
        val e = runCatching {
            Restoration.deletePart(engine.ops, idea.part, idea.backupDir) { throw IOException("Couldn't remove hum.txt") }
        }.exceptionOrNull() as PartDeleteFailed
        if (!e.restored) idea.hold.hold(1)
        return e
    }

    @Test
    fun aTrackThatCameBackOnlyPartlyHoldsItsBackup() {
        val idea = Idea(tmp())
        val e = failedDeleteThatCantBePutBack(idea, Engine())
        assertFalse(e.restored)
        assertTrue(idea.hold.isHeld(1))
        assertEquals("hum now", File(idea.backupDir, "track4.wav").readText())
    }

    @Test
    fun aHeldBackupCantBeReplacedByAnotherDeleteRecordingOrEdit() {
        val idea = Idea(tmp())
        failedDeleteThatCantBePutBack(idea, Engine())
        // What every operation that would replace the backup does first, and then the copy it would make.
        idea.raw.writeText("a partly restored, different hum")
        val e = runCatching {
            idea.hold.requireFree(1)
            SafeFiles.copyIntoDir(idea.part.all, idea.backupDir)
        }.exceptionOrNull()
        assertTrue(e is IOException)
        assertEquals("the complete copy is untouched", "hum now", File(idea.backupDir, "track4.wav").readText())
        assertEquals("analysis now", File(idea.backupDir, "hum.txt").readText())
    }

    @Test
    fun theHoldSurvivesTheAppClosing() {
        val idea = Idea(tmp())
        failedDeleteThatCantBePutBack(idea, Engine())
        val afterRestart = RecoveryHold(idea.root)
        assertTrue(afterRestart.isHeld(1))
        assertEquals("the track is offered for recovery again", listOf(1), afterRestart.held(listOf(0, 1, 2)))
        assertFalse(afterRestart.isHeld(2))
    }

    @Test
    fun theHoldIsKeptEvenIfItsMarkerCouldNotBeWritten() {
        val hold = RecoveryHold(File(tmp(), "folder that is not there"))
        hold.hold(2)
        assertTrue(hold.isHeld(2))
        assertTrue(runCatching { hold.requireFree(2) }.isFailure)
    }

    @Test
    fun aSecondFailedRecoveryKeepsTheHoldAndTheBackupAndALaterOneReleasesThem() {
        val idea = Idea(tmp())
        val engine = Engine()
        failedDeleteThatCantBePutBack(idea, engine)
        // Undo tries again while the raw hum still can't be loaded: it fails, nothing is dropped.
        assertTrue(runCatching { Restoration.restorePart(engine.ops, idea.part, idea.backupDir) }.isFailure)
        assertTrue(idea.hold.isHeld(1))
        assertTrue(File(idea.backupDir, "track4.wav").exists())
        // Storage is fine again: Undo works, and only then are the backup and the hold given up.
        engine.failLoadOf = null
        Restoration.restorePart(engine.ops, idea.part, idea.backupDir)
        assertEquals("hum now", idea.raw.readText())
        assertEquals("hum now", engine.slots[4])
        idea.backupDir.deleteRecursively()
        idea.hold.release(1)
        assertFalse(idea.hold.isHeld(1))
        idea.hold.requireFree(1) // replacing the backup is allowed again
    }

    @Test
    fun aTrackThatWasNeverAtRiskIsNotHeld() {
        val idea = Idea(tmp())
        val engine = Engine()
        val e = runCatching {
            Restoration.deletePart(engine.ops, idea.part, idea.backupDir) { throw IOException("Couldn't remove hum.txt") }
        }.exceptionOrNull() as PartDeleteFailed
        assertTrue("fully put back", e.restored)
        assertFalse(idea.hold.isHeld(1))
    }

    @Test
    fun theTrackShownAfterAPartialRestoreIsWhatTheFilesHoldNotWhatWasThereBefore() {
        val dir = tmp()
        val analysis = File(dir, "hum.txt")
        val notes = File(dir, "hum.notes.txt")
        val text = HumTextFiles(analysis, notes)
        // The restore got neither text file back: nothing is shown for them.
        assertNull(text.loadAnalysis())
        assertNull(text.loadNotes())
        // The restore got the notes back but not the analysis: only the notes are shown.
        text.saveNotes(listOf(PlayedNote(0.0, 0.5, 60)))
        assertNull(text.loadAnalysis())
        assertEquals(1, text.loadNotes()?.size)
    }
}
