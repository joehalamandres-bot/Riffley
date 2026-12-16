package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deleting a take or an instrument track while an earlier Undo step still
 * relies on the backup: a delete that fails must neither displace that backup
 * nor leave disk, engine and Undo disagreeing, and must say what really happened.
 */
class DeleteSafetyTest {
    private fun tmp(): File = Files.createTempDirectory("delete").toFile()

    /** The guitar take, the backup an earlier Undo step relies on, and the cut kept with it. */
    private class Take(root: File) {
        val file = File(root, "track1.wav").apply { writeText("current take") }
        val backup = File(root, "track1_previous.wav").apply { writeText("take before") }
        /** The backup's cut as the disk holds it, with a switch for a full disk. */
        var cutOnDisk = 111L
        var writesFail = false
        val cutWrites = ArrayList<Long>()
        val saveBackupCut: (Long) -> Boolean = { frames ->
            cutWrites += frames
            if (writesFail) false else { cutOnDisk = frames; true }
        }
    }

    // ---- deleting the guitar take ----

    @Test
    fun aDeletedTakeIsGoneAndHeldByTheBackupWithItsCut() {
        val t = Take(tmp())
        Restoration.moveIntoBackup(t.file, t.backup, cutNow = 222, backupCutBefore = 111, saveBackupCut = t.saveBackupCut)
        assertFalse(t.file.exists())
        assertEquals("current take", t.backup.readText()) // replaces the older backup in one step
        assertEquals(222L, t.cutOnDisk)
    }

    @Test
    fun aCutThatCantBeSavedLeavesTheTakeAndTheEarlierBackupExactlyAsTheyWere() {
        val t = Take(tmp())
        var calls = 0
        // The cut write fails, the reinstatement of the earlier cut works.
        val saveCut: (Long) -> Boolean = { frames -> t.cutWrites += frames; if (++calls == 1) false else { t.cutOnDisk = frames; true } }
        val e = runCatching {
            Restoration.moveIntoBackup(t.file, t.backup, cutNow = 222, backupCutBefore = 111, saveBackupCut = saveCut)
        }.exceptionOrNull()
        assertTrue(e is IOException && e !is BackupDisplaced)
        assertEquals("current take", t.file.readText())
        assertEquals("take before", t.backup.readText())
        assertEquals(111L, t.cutOnDisk)
        assertEquals("the value held in memory is put right too", 111L, t.cutWrites.last())
    }

    @Test
    fun aTakeThatCantBeMovedKeepsBothFilesAndPutsTheEarlierCutBack() {
        val t = Take(tmp())
        val e = runCatching {
            Restoration.moveIntoBackup(t.file, t.backup, 222, 111, t.saveBackupCut, rename = { _, _ -> false })
        }.exceptionOrNull()
        assertTrue(e is IOException && e !is BackupDisplaced)
        assertEquals("current take", t.file.readText())
        assertEquals("take before", t.backup.readText())
        assertEquals("the earlier step still restores the earlier cut", 111L, t.cutOnDisk)
    }

    @Test
    fun aFailedCutWriteIsFollowedByACheckedReinstatementOfTheEarlierCut() {
        val t = Take(tmp()).also { it.writesFail = true }
        runCatching { Restoration.moveIntoBackup(t.file, t.backup, 222, 111, t.saveBackupCut) }
        assertEquals("the first write and then the reinstatement of the earlier cut", listOf(222L, 111L), t.cutWrites)
    }

    @Test
    fun ifTheEarlierCutCantBeConfirmedEitherTheStepsRelyingOnTheBackupAreDropped() {
        val t = Take(tmp()).also { it.writesFail = true } // every write fails, the reinstatement too
        val e = runCatching { Restoration.moveIntoBackup(t.file, t.backup, 222, 111, t.saveBackupCut) }.exceptionOrNull()
        assertTrue("a second failure is explicit, never taken for 'nothing changed'", e is BackupDisplaced)
        assertEquals("current take", t.file.readText())
        assertEquals("take before", t.backup.readText())
    }

    @Test
    fun consecutiveFailuresThenARetryOnceStorageHasRoom() {
        val t = Take(tmp())
        // 1) the cut write fails and so does its reinstatement
        t.writesFail = true
        assertTrue(runCatching { Restoration.moveIntoBackup(t.file, t.backup, 222, 111, t.saveBackupCut) }.exceptionOrNull() is BackupDisplaced)
        // 2) the cut write works but the move fails, and the reinstatement fails too
        var writes = 0
        t.writesFail = false
        val e = runCatching {
            Restoration.moveIntoBackup(t.file, t.backup, 222, 111, { f -> t.cutWrites += f; ++writes == 1 }, rename = { _, _ -> false })
        }.exceptionOrNull()
        assertTrue(e is BackupDisplaced)
        // 3) a retry with everything working is a clean delete
        Restoration.moveIntoBackup(t.file, t.backup, 222, 111, t.saveBackupCut)
        assertFalse(t.file.exists())
        assertEquals("current take", t.backup.readText())
        assertEquals(222L, t.cutOnDisk)
    }

    @Test
    fun aMoveThatReallyFailsOnTheDiskKeepsBothFiles() {
        val t = Take(tmp())
        // A folder in the way: a file can't be renamed over it.
        t.backup.delete()
        t.backup.mkdirs()
        File(t.backup, "inside").writeText("x")
        val e = runCatching {
            Restoration.moveIntoBackup(t.file, t.backup, 222, 111, t.saveBackupCut)
        }.exceptionOrNull()
        assertTrue(e is IOException)
        assertEquals("current take", t.file.readText())
        assertEquals(111L, t.cutOnDisk)
    }

    @Test
    fun anEarlierCutThatCantBePutBackIsReportedSoStepsRelyingOnTheBackupAreDropped() {
        val t = Take(tmp())
        var writes = 0
        val e = runCatching {
            Restoration.moveIntoBackup(
                t.file, t.backup, 222, 111,
                saveBackupCut = { frames -> t.cutWrites += frames; ++writes == 1 }, // the first write works, the put-back doesn't
                rename = { _, _ -> false },
            )
        }.exceptionOrNull()
        assertTrue("the backup's cut is now wrong: say so, don't pretend nothing changed", e is BackupDisplaced)
        assertEquals("current take", t.file.readText()) // the take itself is never lost
    }

    @Test
    fun aFailedDeleteCanBeRetriedOnceStorageHasRoom() {
        val t = Take(tmp()).also { it.writesFail = true }
        runCatching { Restoration.moveIntoBackup(t.file, t.backup, 222, 111, t.saveBackupCut) }
        assertTrue(t.file.exists())
        t.writesFail = false
        Restoration.moveIntoBackup(t.file, t.backup, 222, 111, t.saveBackupCut)
        assertFalse(t.file.exists())
        assertEquals("current take", t.backup.readText())
        assertEquals(222L, t.cutOnDisk)
    }

    // ---- deleting an instrument track ----

    private class FakeEngine {
        val slots = HashMap<Int, String>()
        val ops = TrackOps(
            load = { slot, path -> slots[slot] = File(path).readText(); true },
            loadReference = { _, _ -> true },
            clear = { slot -> slots.remove(slot) },
        )
    }

    private class Idea(root: File) {
        val notes = File(root, "track3.wav").apply { writeText("notes now") }
        val raw = File(root, "track4.wav").apply { writeText("hum now") }
        val reference = File(root, "track4_playback.wav").apply { writeText("playback now") }
        val text = File(root, "hum.txt").apply { writeText("analysis now") }
        val backup = File(root, "hum_previous").apply {
            mkdirs()
            File(this, "track3.wav").writeText("notes now") // the backup of this very attempt: the track as it is
            File(this, "track4.wav").writeText("hum now")
            File(this, "track4_playback.wav").writeText("playback now")
            File(this, "hum.txt").writeText("analysis now")
        }
        val part = PartFiles(3, notes, 4, raw, reference, listOf(notes, raw, reference, text))
    }

    @Test
    fun aDeletedTrackIsGoneFromDiskAndEngine() {
        val idea = Idea(tmp())
        val engine = FakeEngine().apply { slots[3] = "notes now"; slots[4] = "hum now" }
        Restoration.deletePart(engine.ops, idea.part, idea.backup) { idea.text.delete() }
        assertFalse(idea.notes.exists() || idea.raw.exists() || idea.reference.exists() || idea.text.exists())
        assertTrue(engine.slots.isEmpty())
        assertTrue("the backup is what Undo brings it back from", File(idea.backup, "track4.wav").exists())
    }

    @Test
    fun aFileThatCantBeRemovedPutsTheTrackBackAndSaysSo() {
        val idea = Idea(tmp())
        val engine = FakeEngine().apply { slots[3] = "notes now"; slots[4] = "hum now" }
        val e = runCatching {
            Restoration.deletePart(engine.ops, idea.part, idea.backup) { throw IOException("Couldn't remove hum.txt") }
        }.exceptionOrNull()
        assertTrue(e is PartDeleteFailed)
        assertTrue("disk and engine hold the track again", (e as PartDeleteFailed).restored)
        assertEquals("notes now", idea.notes.readText())
        assertEquals("hum now", idea.raw.readText())
        assertEquals("notes now", engine.slots[3])
        assertEquals("hum now", engine.slots[4])
        assertTrue(File(idea.backup, "track3.wav").exists())
    }

    @Test
    fun aTrackThatCantBePutBackIsReportedNotHidden() {
        val idea = Idea(tmp())
        idea.backup.deleteRecursively() // no backup folder: nothing can be put back from it
        val e = runCatching {
            Restoration.deletePart(FakeEngine().ops, idea.part, idea.backup) { throw IOException("Couldn't remove hum.txt") }
        }.exceptionOrNull()
        assertTrue(e is PartDeleteFailed)
        assertFalse((e as PartDeleteFailed).restored)
        assertFalse("the backup was not touched or recreated", idea.backup.exists())
    }

    @Test
    fun aDeleteThatFailedOnceWorksOnTheNextTry() {
        val idea = Idea(tmp())
        val engine = FakeEngine()
        var attempt = 0
        val clear = { if (++attempt == 1) throw IOException("Couldn't remove hum.txt") else { idea.text.delete(); Unit } }
        runCatching { Restoration.deletePart(engine.ops, idea.part, idea.backup, clear) }
        assertTrue(idea.notes.exists() && idea.raw.exists()) // back after the first failure
        Restoration.deletePart(engine.ops, idea.part, idea.backup, clear)
        assertFalse(idea.notes.exists() || idea.raw.exists() || idea.text.exists())
    }

    // ---- the track's text files ----

    @Test
    fun clearingATracksTextFilesRemovesBothAndSaysWhenOneStays() {
        val dir = tmp()
        val analysis = File(dir, "hum.txt").apply { writeText("a") }
        val notes = File(dir, "hum.notes.txt").apply { writeText("n") }
        HumTextFiles(analysis, notes).clear()
        assertFalse(analysis.exists() || notes.exists())

        // A file that can't be removed (a folder with something in it stands in for a locked file).
        val stuck = File(dir, "hum2.txt").apply { mkdirs() }.also { File(it, "inside").writeText("x") }
        val other = File(dir, "hum2.notes.txt").apply { writeText("n") }
        val e = runCatching { HumTextFiles(stuck, other).clear() }.exceptionOrNull()
        assertTrue(e is IOException)
        assertFalse("the other file is still removed", other.exists())
    }
}
