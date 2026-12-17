package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A recovery marker that can't be read says nothing about which backups are unfinished, and every backup is
 * older than what was recorded since. So: every backup is kept, none is ever restored automatically, and the one
 * way on moves the old copies aside (never deletes them). Deterministic: real files in a temp folder.
 */
class UnverifiedRecoveryTest {
    private val parts = listOf(0, 1, 2, 3)
    private val everything = listOf(RecoveryHold.GUITAR, RecoveryHold.CHORDS) + parts

    private class Idea(val root: File) {
        /** What is on the phone now: newer than every backup. */
        val guitar = File(root, "track1.wav").apply { writeText("guitar, recorded after the backups") }
        val guitarBackup = File(root, "track1_previous.wav").apply { writeText("an older guitar take") }
        val chords = ChordStore(root).apply { saveMeta(ChordMeta()); saveChroma(listOf(floatArrayOf(1f, 0f))) }
        val hold = RecoveryHold(root, guitarBackup, listOf(0, 1, 2, 3))
        val marker = File(root, "recovery.incomplete")
        val garbage = "this is not a list of keys \u0000\u0001"
        init {
            for (p in 0..3) {
                hold.backupDir(p).also { it.mkdirs(); File(it, "track.wav").writeText("older part $p") }
                File(root, "part$p.wav").writeText("part $p, recorded after the backups")
            }
            SafeFiles.copyIntoDir(chords.files(), hold.chordsBackupDir())
            marker.writeText(garbage)
        }
        fun reopened() = RecoveryHold(root, guitarBackup, listOf(0, 1, 2, 3)) // a new app run
        fun currentFiles(): Map<String, String> =
            listOf(guitar) .plus((0..3).map { File(root, "part$it.wav") }).associate { it.name to it.readText() }
    }

    private fun idea() = Idea(Files.createTempDirectory("unverified").toFile())

    // ---- finding 1: an unreadable marker never restores anything ----

    @Test
    fun anUnreadableMarkerOffersNoAutomaticRestoreOfAnyBackup() {
        val i = idea()
        assertTrue(i.hold.unverified())
        assertTrue("nothing is known to need restoring", i.hold.restorableKeys().isEmpty())
        for (k in everything) assertTrue("but no backup is replaceable ($k)", i.hold.isHeld(k))
        assertEquals(everything, i.hold.heldKeys())
    }

    @Test
    fun newerRecordingsAreUntouchedBecauseNothingIsRestoredAutomatically() {
        val i = idea()
        val before = i.currentFiles()
        // What an Undo does with the information it has: it recovers only restorable keys.
        val recovers = i.hold.restorableKeys()
        assertTrue(recovers.isEmpty())
        assertEquals(before, i.currentFiles())
        assertEquals("an older guitar take", i.guitarBackup.readText())
    }

    @Test
    fun anUnreadableMarkerSurvivesARestartAsTheSameKeptButNeverRestoredState() {
        val i = idea()
        val again = i.reopened()
        assertTrue(again.unverified())
        assertTrue(again.restorableKeys().isEmpty())
        assertEquals(everything, again.heldKeys())
        assertEquals("the marker itself was never rewritten", i.garbage, i.marker.readText())
    }

    @Test
    fun noHoldCanBeBegunOrReleasedAndTheMarkerIsNeverRewrittenIntoAReadableOne() {
        val i = idea()
        assertTrue(runCatching { i.hold.begin(listOf(1)) }.exceptionOrNull() is IOException)
        assertEquals("nothing was released", listOf(RecoveryHold.GUITAR, 1), i.hold.release(listOf(RecoveryHold.GUITAR, 1)))
        var dropped = false
        assertTrue(runCatching { i.hold.finishRecovery(listOf(2)) { dropped = true } }.exceptionOrNull() is IOException)
        assertFalse("and nothing is dropped", dropped)
        // Looking at it any number of times changes nothing either.
        repeat(3) { i.hold.heldKeys(); i.hold.isHeld(0); i.hold.restorableKeys() }
        assertEquals(i.garbage, i.marker.readText())
        assertTrue(i.hold.restorableKeys().isEmpty())
    }

    @Test
    fun noBackupCanBeReplacedWhileTheMarkerCantBeRead() {
        val i = idea()
        for (k in everything) assertTrue(runCatching { i.hold.requireFree(k) }.exceptionOrNull() is IOException)
        assertEquals("an older guitar take", i.guitarBackup.readText())
    }

    @Test
    fun aMarkerThatIsAFolderIsUnreadableToo() {
        val i = idea()
        i.marker.delete(); i.marker.mkdirs(); File(i.marker, "x").writeText("x")
        assertTrue(i.hold.unverified())
        assertTrue(i.hold.restorableKeys().isEmpty())
    }

    @Test
    fun aMarkerWithNothingLeftToProtectIsJustClearedAway() {
        val i = idea()
        i.guitarBackup.delete(); i.hold.chordsBackupDir().deleteRecursively()
        for (p in parts) i.hold.backupDir(p).deleteRecursively()
        assertFalse(i.hold.unverified())
        assertFalse("the junk marker is gone", i.marker.exists())
        i.hold.begin(listOf(1)) // and ordinary work carries on
        assertTrue(i.marker.exists())
    }

    @Test
    fun aReadableMarkerStillRestoresOnlyWhatItListsNotAnUnrelatedNewerBackup() {
        val i = idea()
        i.marker.delete()
        i.hold.begin(listOf(1)) // only track 2's change was unfinished
        assertEquals(listOf(1), i.hold.restorableKeys())
        // track 4 has an ordinary backup (an earlier, finished edit) and a newer performance: not offered
        assertFalse(3 in i.hold.restorableKeys())
        assertEquals("part 3, recorded after the backups", File(i.root, "part3.wav").readText())
    }

    // ---- the way on: set the old copies aside, never delete them ----

    @Test
    fun settingTheCopiesAsideKeepsEveryOldCopyAndTouchesNoNewerRecording() {
        val i = idea()
        val before = i.currentFiles()
        val folder = i.hold.setAside()
        assertEquals(before, i.currentFiles())
        assertEquals("an older guitar take", File(folder, "track1_previous.wav").readText())
        for (p in parts) assertEquals("older part $p", File(File(folder, i.hold.backupDir(p).name), "track.wav").readText())
        assertTrue(File(folder, "chords_previous").list()!!.isNotEmpty())
        assertTrue("the unreadable marker is kept as evidence, not deleted", File(folder, "recovery.incomplete").exists())
        assertFalse(i.guitarBackup.exists())
        assertFalse(i.hold.unverified())
        assertTrue(i.hold.heldKeys().isEmpty())
        // everything works as before afterwards: a new backup and hold for track 2
        i.hold.backupDir(1).mkdirs(); File(i.hold.backupDir(1), "track.wav").writeText("newer backup")
        i.hold.begin(listOf(1))
        assertEquals(listOf(1), i.hold.restorableKeys())
    }

    @Test
    fun settingAsideSurvivesAFailureHalfWayARestartAndFinishesLater() {
        val i = idea()
        // the first attempts can only move some of the copies: track 3's copy can't be moved yet
        val stuck = i.hold.backupDir(2)
        val failing: (File, File) -> Boolean = { from, to -> from != stuck && from.renameTo(to) }
        assertTrue(runCatching { i.hold.setAside(failing) }.exceptionOrNull() is IOException)
        // what was moved stays moved; what wasn't is still kept, the marker is still unreadable, nothing restored
        assertTrue(i.reopened().unverified())
        assertTrue(i.reopened().restorableKeys().isEmpty())
        assertTrue(i.reopened().isHeld(2) && i.reopened().isHeld(3))
        assertFalse(i.guitarBackup.exists())
        assertEquals(i.garbage, i.marker.readText())
        // repeated failure: the same, and nothing is lost
        assertTrue(runCatching { i.reopened().setAside(failing) }.exceptionOrNull() is IOException)
        assertEquals("older part 2", File(stuck, "track.wav").readText())
        assertEquals("older part 3", File(i.hold.backupDir(3), "track.wav").readText())
        assertTrue(i.reopened().restorableKeys().isEmpty())
        // after a restart the obstacle is gone: the next try moves the rest
        i.reopened().setAside()
        assertFalse(i.reopened().unverified())
        for (p in parts) assertFalse(i.hold.backupDir(p).exists())
        assertEquals("guitar, recorded after the backups", i.guitar.readText())
        val everyOldCopy = File(i.root, RecoveryHold.SET_ASIDE_DIR).walkTopDown()
            .filter { it.isFile && it.name == "track.wav" }.map { it.readText() }.toList()
        assertEquals("every old copy is still on the phone, once", parts.map { "older part $it" }.sorted(), everyOldCopy.sorted())
    }

    @Test
    fun afterSettingAsideALaterFailedEditIsRecoveredNormally() {
        val i = idea()
        i.hold.setAside()
        i.guitarBackup.writeText("guitar before the new edit")
        i.hold.backupDir(1).mkdirs(); File(i.hold.backupDir(1), "track.wav").writeText("part 1 before the new edit")
        runCatching { i.hold.guarded(listOf(RecoveryHold.GUITAR, 1), rollBack = { false }) { throw IOException("x") } }
        assertEquals(listOf(RecoveryHold.GUITAR, 1), i.reopened().restorableKeys())
        i.hold.finishRecovery(listOf(RecoveryHold.GUITAR, 1)) { i.guitarBackup.delete(); i.hold.backupDir(1).deleteRecursively() }
        assertTrue(i.hold.restorableKeys().isEmpty())
        assertFalse(i.hold.unverified())
    }
}
