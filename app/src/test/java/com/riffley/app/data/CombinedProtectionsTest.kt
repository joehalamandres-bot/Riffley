package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The recovery protections (RecoveryHold) and the recording-safety protections (UnsavedTakes, TakeSave, discard)
 * together, on real files with the same ordering the app uses: a save backs up through requireFree, a recovery
 * asks CombinedGuards first. Deterministic, no threads.
 */
class CombinedProtectionsTest {
    private val parts = Slots.parts.toList()

    private class Idea(val root: File) {
        val guitar = File(root, "track0.wav").apply { writeText("saved take") }
        val guitarBackup = File(root, "track0_previous.wav").apply { writeText("older take") }
        val reference = File(root, "track0_ref.wav")
        val hold = RecoveryHold(root, guitarBackup, Slots.parts.toList())
        var engineTake = "the new take, only in the engine"
        val calls = ArrayList<String>()
        var commitOk = true

        /** The app's TakeSaveOps for the guitar: the backup goes through requireFree, as backUpGuitarTake does. */
        val ops = object : TakeSaveOps {
            override fun backUpTake() {
                calls += "backUpTake"
                hold.requireFree(RecoveryHold.GUITAR)
                if (guitar.exists()) guitar.copyTo(guitarBackup, overwrite = true)
            }
            override fun backUpHum() { calls += "backUpHum" }
            override fun commit(path: String): Boolean { calls += "commit"; if (commitOk) File(path).writeText(engineTake); return commitOk }
            override fun splice(backupPath: String, from: Long, keepUntil: Long, outPath: String) = false
            override fun length(): Long = engineTake.length.toLong()
            override fun saveReference(path: String) = true
            override fun holdHum() { calls += "holdHum" }
            override fun clearOldNotes() { calls += "clearOldNotes" }
            override fun restoreOldNotes() = true
            override fun releaseHum() { calls += "releaseHum" }
            override fun showSaved(file: File) = true
        }
        fun save(): Result<Unit> = runCatching {
            TakeSave.run(TakePlan.of(replaced = true, guitar = true, part = -1, continueFrom = 0L), guitar, guitarBackup, reference, 0L, ops, TakeSaveTrouble())
        }
    }

    private fun idea() = Idea(Files.createTempDirectory("combined").toFile())

    // ---- recovery cannot overwrite an unsaved performance ----

    @Test
    fun aRecoveryNeverPutsASavedCopyOverARecordingOnlyTheEngineHolds() {
        val all = listOf(RecoveryHold.GUITAR, RecoveryHold.CHORDS) + parts
        assertFalse("guitar", CombinedGuards.mayRecover(UnsavedTakes(guitar = true), all))
        assertFalse("an arrangement recovery touches every track", CombinedGuards.mayRecover(UnsavedTakes(parts = setOf(3)), all))
        assertFalse("that track's own recovery", CombinedGuards.mayRecover(UnsavedTakes(parts = setOf(1)), listOf(1)))
        assertTrue("another track's recovery", CombinedGuards.mayRecover(UnsavedTakes(parts = setOf(1)), listOf(0, 2)))
        assertTrue("a track recovery doesn't reach the guitar", CombinedGuards.mayRecover(UnsavedTakes(guitar = true), listOf(2)))
        assertTrue("nothing unsaved", CombinedGuards.mayRecover(UnsavedTakes(), all))
        assertTrue("chords alone", CombinedGuards.mayRecover(UnsavedTakes(guitar = true), listOf(RecoveryHold.CHORDS)))
    }

    @Test
    fun anUnsavedRecordingStaysAfterTheRecoveryWasRefusedAndTheRecoveryStaysOnOffer() {
        val i = idea()
        runCatching { i.hold.guarded(listOf(RecoveryHold.GUITAR, 0), rollBack = { false }) { throw IOException("x") } }
        val unsaved = UnsavedTakes(guitar = true)
        val keys = i.hold.restorableKeys()
        assertFalse(CombinedGuards.mayRecover(unsaved, keys))
        assertEquals("still on offer, after a restart too", keys, RecoveryHold(i.root, i.guitarBackup, parts).restorableKeys())
        // Once the performance is saved or discarded, the recovery may run.
        assertTrue(CombinedGuards.mayRecover(unsaved.without(Slots.GUITAR), keys))
    }

    // ---- unsaved recordings cannot displace held backups ----

    @Test
    fun savingAnUnsavedTakeNeverReplacesAHeldBackupAndTheTakeStaysUnsaved() {
        val i = idea()
        i.hold.begin(listOf(RecoveryHold.GUITAR)) // a recovery is pending for the guitar
        val r = i.save()
        assertTrue(r.exceptionOrNull() is IOException)
        assertEquals("the held backup is as it was", "older take", i.guitarBackup.readText())
        assertEquals("the saved take is as it was", "saved take", i.guitar.readText())
        assertFalse("nothing was written", "commit" in i.calls)
        // the app's reaction: the recording stays unsaved, kept and protected
        val unsaved = UnsavedTakes().withFailed(Slots.GUITAR)
        assertTrue(unsaved.guitar)
        assertFalse(unsaved.mayRecord())
    }

    @Test
    fun onceTheRecoveryIsDoneTheSaveRetryWorksAndReplacesTheBackupNormally() {
        val i = idea()
        i.hold.begin(listOf(RecoveryHold.GUITAR))
        assertTrue(i.save().isFailure)
        i.hold.finishRecovery(listOf(RecoveryHold.GUITAR)) { }
        assertTrue(i.save().isSuccess)
        assertEquals("the retry's backup is the take that was saved", "saved take", i.guitarBackup.readText())
        assertEquals("the new take is saved", "the new take, only in the engine", i.guitar.readText())
    }

    @Test
    fun anUnreadableMarkerNeverRestoresAndKeepsTheSaveFromReplacingAnyBackupUntilTheCopiesAreSetAside() {
        val i = idea()
        File(i.root, "recovery.incomplete").writeText("not keys")
        assertTrue(i.hold.restorableKeys().isEmpty()) // nothing is ever restored, with an unsaved recording or not
        assertTrue(i.save().isFailure)
        assertEquals("older take", i.guitarBackup.readText())
        assertEquals("saved take", i.guitar.readText())
        // the one way on: set the old copies aside (this touches no recording), then Save works
        i.hold.setAside()
        assertEquals("the old copy was moved, not deleted", "older take",
            File(File(File(i.root, RecoveryHold.SET_ASIDE_DIR), "set_aside_1"), "track0_previous.wav").readText())
        assertTrue(i.save().isSuccess)
        assertEquals("the new take is saved", "the new take, only in the engine", i.guitar.readText())
        assertEquals("saved take", i.guitarBackup.readText())
    }

    // ---- Discard and the saved version ----

    @Test
    fun aConfirmedDiscardTouchesNoFileSoAHeldBackupIsUntouched() {
        val i = idea()
        i.hold.begin(listOf(RecoveryHold.GUITAR))
        val loaded = ArrayList<String>()
        val ops = DiscardOps(
            loadWhole = { _, path -> loaded += path; true }, loadReferenceWhole = { _, _ -> true },
            clearReference = {}, clear = {},
        )
        val result = UnsavedDiscard.run(Slots.GUITAR, i.guitar, null, ops)
        assertEquals(DiscardResult.Discarded, result)
        assertEquals(listOf(i.guitar.absolutePath), loaded)
        assertEquals("older take", i.guitarBackup.readText())
        assertEquals("saved take", i.guitar.readText())
        assertEquals(listOf(RecoveryHold.GUITAR), i.hold.restorableKeys())
        // and now the saved version is what the engine holds, so the recovery may run
        assertTrue(CombinedGuards.mayRecover(UnsavedTakes(guitar = true).without(Slots.GUITAR), i.hold.restorableKeys()))
    }

    // ---- track allocation respects both ----

    @Test
    fun aNewTrackNeverTakesASlotThatHoldsAnUnsavedHumOrAKeptBackupOrATrack() {
        val i = idea()
        i.hold.backupDir(0).mkdirs(); File(i.hold.backupDir(0), "t").writeText("t")
        i.hold.begin(listOf(0)) // slot 1: a failed Delete's backup is kept (its track is gone from the list)
        val unsaved = UnsavedTakes(parts = setOf(1)) // slot 2: a first hum that exists only in the engine
        val tracks = listOf(2) // slot 3 has a track
        val inUse = CombinedGuards.slotsInUse(unsaved, tracks, i.hold)
        assertEquals(setOf(0, 1, 2), inUse)
        assertEquals("the one free slot", 3, Parts.freeIndex(inUse))
        // with that one taken as well there is no room, rather than a slot that would displace something
        assertEquals(-1, Parts.freeIndex(inUse + 3))
    }

    @Test
    fun aKeptBackupKeepsItsSlotEvenWhenTheMarkerIsUnreadable() {
        val i = idea()
        for (p in parts) i.hold.backupDir(p).also { it.mkdirs(); File(it, "t").writeText("t") }
        File(i.root, "recovery.incomplete").writeText("garbage")
        assertEquals(-1, Parts.freeIndex(CombinedGuards.slotsInUse(UnsavedTakes(), emptyList(), i.hold)))
    }
}
