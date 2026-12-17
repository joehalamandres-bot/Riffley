package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The save queue keeps each idea's writes in order, tied to that idea, and
 * tells the app while anything is still being written (audit findings C1, C3,
 * M1, M3: saves racing an idea switch, an Undo or each other).
 */
class SaveQueueTest {
    private fun tmp(): File = Files.createTempDirectory("saves").toFile()

    @Test
    fun writesRunOneAtATimeInTheOrderAsked() = runBlocking {
        val q = SaveQueue(this, Dispatchers.IO)
        val running = AtomicInteger(0)
        var overlapped = false
        val order = Collections.synchronizedList(ArrayList<Int>())
        val jobs = (0 until 20).map { i ->
            q.launch(stillOpen = { true }, work = {
                if (running.incrementAndGet() > 1) overlapped = true
                Thread.sleep(if (i % 3 == 0) 5L else 1L) // slow and fast writes mixed
                order += i
                running.decrementAndGet()
            })
        }
        jobs.forEach { it.join() }
        assertFalse("two writes ran at the same time", overlapped)
        assertEquals((0 until 20).toList(), order.toList())
    }

    @Test
    fun busyFromTheMomentAskedUntilTheFollowUpHasRun() = runBlocking {
        val q = SaveQueue(this, Dispatchers.IO)
        val release = CountDownLatch(1)
        var busyInFollowUp = false
        assertFalse(q.busy)
        val job = q.launch(stillOpen = { true }, work = { release.await(5, TimeUnit.SECONDS) }) {
            busyInFollowUp = q.busy
        }
        // Not started yet, then blocked: an idea switch, Undo or Record must wait.
        assertTrue(q.busy)
        yield()
        assertTrue(q.busy)
        release.countDown()
        job.join()
        assertTrue("still busy while the follow-up (Undo step, UI) runs", busyInFollowUp)
        assertFalse(q.busy)
    }

    /**
     * C1: work asked for in idea A writes to A's files even if B is opened
     * before it runs, and its follow-up (an Undo step, a cut, a chord chart)
     * never reaches B.
     */
    @Test
    fun workForOneIdeaNeverLandsInAnother() = runBlocking {
        val root = tmp()
        val ideaA = File(root, "songs/A").apply { mkdirs() }
        val ideaB = File(root, "songs/B").apply { mkdirs() }
        File(ideaB, "chords.txt").writeText("B's chart")
        var open = ideaA
        val q = SaveQueue(this, Dispatchers.IO)
        val release = CountDownLatch(1)
        var followUpRanIn: File? = null

        val forA = open // captured when the user acted, as RiffleyViewModel.save does
        val job = q.launch(
            stillOpen = { open === forA },
            work = {
                release.await(5, TimeUnit.SECONDS)
                File(forA, "chords.txt").writeText("A's chart")
            },
        ) { followUpRanIn = open }
        open = ideaB // another idea is opened while the write waits
        release.countDown()
        job.join()

        assertEquals("A's chart", File(ideaA, "chords.txt").readText())
        assertEquals("B's chart", File(ideaB, "chords.txt").readText())
        assertEquals("no follow-up in the other idea", null, followUpRanIn)
    }

    /** C3: a restore asked for after a take's save always runs after it, never alongside. */
    @Test
    fun aRestoreAskedForDuringASaveWaitsForIt() = runBlocking {
        val dir = tmp()
        val take = File(dir, "track1.wav").apply { writeText("old take") }
        val backup = File(dir, "track1_previous.wav")
        val q = SaveQueue(this, Dispatchers.IO)
        val release = CountDownLatch(1)
        val commit = q.launch(stillOpen = { true }, work = {
            SafeFiles.copyReplacing(take, backup)
            release.await(5, TimeUnit.SECONDS) // the new take is still being written
            take.writeText("new take")
        })
        val restore = q.launch(stillOpen = { true }, work = {
            SafeFiles.copyReplacing(backup, take)
            backup.delete()
        })
        release.countDown()
        commit.join()
        restore.join()
        assertEquals("old take", take.readText())
        assertFalse(backup.exists())
    }

    @Test
    fun aFailedWriteIsReportedNotThrownAndRemembered() = runBlocking {
        val q = SaveQueue(this, Dispatchers.IO)
        var error: Exception? = null
        var followedUp = false
        q.launch(stillOpen = { true }, work = { throw IOException("No space left on device") }, onError = { error = it }) {
            followedUp = true
        }.join()
        assertTrue(error is IOException)
        assertFalse("a failed save must not carry on as if it worked", followedUp)
        assertTrue(q.failed)
        assertFalse(q.busy)
        // The queue still works afterwards.
        var ran = false
        q.launch(stillOpen = { true }, work = { ran = true }).join()
        assertTrue(ran)
        assertTrue("one failure is enough for Save not to say Saved", q.failed)
        q.clearFailure()
        assertFalse(q.failed)
    }

    /**
     * The app closing right after a take: the write still asked for runs to
     * the end, only its follow-up is dropped, and the engine is freed after it.
     */
    @Test
    fun askedForWritesFinishEvenWhenTheAppCloses() = runBlocking {
        val dir = tmp()
        val scope = CoroutineScope(Job() + Dispatchers.Default)
        val q = SaveQueue(scope, Dispatchers.IO)
        val release = CountDownLatch(1)
        val events = Collections.synchronizedList(ArrayList<String>())
        q.launch(stillOpen = { true }, work = {
            release.await(5, TimeUnit.SECONDS)
            File(dir, "track1.wav").writeText("new take")
            events += "take written"
        }) { events += "follow-up" }
        q.launch(stillOpen = { true }, work = {
            File(dir, "chords.txt").writeText("chart")
            events += "chart written"
        })
        scope.cancel() // the ViewModel is cleared
        val freed = CountDownLatch(1)
        q.whenIdle { events += "engine freed"; freed.countDown() }
        release.countDown()
        assertTrue(freed.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("take written", "chart written", "engine freed"), events.toList())
        assertEquals("new take", File(dir, "track1.wav").readText())
    }

    @Test
    fun copyReplacingReplacesTheFile() {
        val dir = tmp()
        val src = File(dir, "a.wav").apply { writeText("new") }
        val dst = File(dir, "b.wav").apply { writeText("old") }
        SafeFiles.copyReplacing(src, dst)
        assertEquals("new", dst.readText())
        assertFalse(File(dir, "b.wav.tmp").exists())
    }

    @Test
    fun aFailedCopyLeavesTheOldFileWhole() {
        val dir = tmp()
        val dst = File(dir, "track1.wav").apply { writeText("the take") }
        val failed = runCatching { SafeFiles.copyReplacing(File(dir, "missing.wav"), dst) }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals("the take", dst.readText())
        assertFalse(File(dir, "track1.wav.tmp").exists())
    }

    @Test
    fun copyIntoDirKeepsTheOldBackupUntilTheNewOneIsComplete() {
        val dir = tmp()
        val backup = File(dir, "hum_previous").apply { mkdirs() }
        File(backup, "track3.wav").writeText("old hum")
        val a = File(dir, "track3.wav").apply { writeText("new hum") }
        val notes = File(dir, "notes.txt") // absent: left out of the backup
        SafeFiles.copyIntoDir(listOf(a, notes), backup)
        assertEquals("new hum", File(backup, "track3.wav").readText())
        assertEquals(1, backup.list()!!.size)

        // Two files with one name: the second copy fails part-way.
        val other = File(dir, "x").apply { mkdirs() }
        val clash = File(other, "track3.wav").apply { writeText("clash") }
        val failed = runCatching { SafeFiles.copyIntoDir(listOf(a, clash), backup) }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals("new hum", File(backup, "track3.wav").readText())
        assertFalse(File(dir, "hum_previous.tmp").exists())
    }

    // ---- backup replacement (review item 3) ----

    private fun backupWith(root: File, text: String): File =
        File(root, "hum_previous").apply { mkdirs() }.also { File(it, "track3.wav").writeText(text) }

    @Test
    fun aFailedSwapOfTheBackupFolderKeepsTheLastGoodBackup() {
        val root = tmp()
        val backup = backupWith(root, "last good hum")
        val live = File(root, "track3.wav").apply { writeText("current hum") }
        // The complete new copy is made, then putting it in place fails.
        var renames = 0
        val failed = runCatching {
            SafeFiles.copyIntoDir(listOf(live), backup) { a, b -> if (++renames == 2) false else a.renameTo(b) }
        }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals("last good hum", File(backup, "track3.wav").readText())
        assertFalse(File(root, "hum_previous.old").exists())
        assertFalse(File(root, "hum_previous.tmp").exists())
        // And nothing is stuck: the next try works.
        SafeFiles.copyIntoDir(listOf(live), backup)
        assertEquals("current hum", File(backup, "track3.wav").readText())
    }

    @Test
    fun aSwapCutShortByTheAppDyingStillHasTheLastGoodBackup() {
        val root = tmp()
        val backup = backupWith(root, "last good hum")
        val live = File(root, "track3.wav").apply { writeText("current hum") }
        // The app dies right after the old folder was moved aside.
        assertTrue(backup.renameTo(File(root, "hum_previous.old")))
        assertFalse(backup.exists())
        File(root, "hum_previous.tmp").apply { mkdirs() }.also { File(it, "track3.wav").writeText("half") }
        // The next backup recovers it first, and only then replaces it.
        var recoveredBeforeSwap = false
        SafeFiles.copyIntoDir(listOf(live), backup) { a, b ->
            if (a.name == "hum_previous.old") recoveredBeforeSwap = File(a, "track3.wav").readText() == "last good hum"
            a.renameTo(b)
        }
        assertTrue(recoveredBeforeSwap)
        assertEquals("current hum", File(backup, "track3.wav").readText())
        assertFalse(File(root, "hum_previous.old").exists())
    }

    // ---- restoring (review items 1 and 3: failed restoration, retry, reopening) ----

    @Test
    fun aFailedRestoreKeepsTheBackupSoItCanBeTriedAgain() {
        val root = tmp()
        val backup = backupWith(root, "hum before the edit")
        File(backup, "notes.txt").writeText("notes before the edit")
        val hum = File(root, "track3.wav").apply { writeText("edited hum") }
        // The notes file can't be put back (something is in its way).
        val notes = File(root, "notes.txt").apply { mkdirs() }.also { File(it, "in-the-way").writeText("x") }
        val failed = runCatching { SafeFiles.restoreFromDir(listOf(hum, notes), backup) }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals("hum before the edit", hum.readText()) // what could be put back was
        assertEquals("hum before the edit", File(backup, "track3.wav").readText())
        assertEquals("notes before the edit", File(backup, "notes.txt").readText())
        // Once the problem is gone, the same backup restores everything.
        notes.deleteRecursively()
        SafeFiles.restoreFromDir(listOf(hum, notes), backup)
        assertEquals("notes before the edit", notes.readText())
        assertTrue(File(backup, "track3.wav").exists())
    }

    @Test
    fun aMissingBackupFolderNeverDeletesTheTrack() {
        val root = tmp()
        val hum = File(root, "track3.wav").apply { writeText("the hum") }
        val notes = File(root, "notes.txt").apply { writeText("the notes") }
        val failed = runCatching { SafeFiles.restoreFromDir(listOf(hum, notes), File(root, "hum_previous")) }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals("the hum", hum.readText())
        assertEquals("the notes", notes.readText())
    }

    @Test
    fun anEmptyBackupFolderMeansTheTrackWasEmpty() {
        val root = tmp()
        val empty = File(root, "hum_previous").apply { mkdirs() }
        val hum = File(root, "track3.wav").apply { writeText("a hum recorded since") }
        SafeFiles.restoreFromDir(listOf(hum), empty)
        assertFalse(hum.exists())
    }

    @Test
    fun theMessageNeverSaysLeftAsItWasUnlessEverythingWasPutBack() {
        assertTrue(EditRecovery.message(emptyList()).contains("left as it was"))
        val partial = EditRecovery.message(listOf("the guitar", "track 2"))
        assertFalse(partial.contains("left as it was"))
        assertTrue(partial.contains("the guitar, track 2"))
        assertTrue(partial.contains("Undo"))
    }

    // ---- restoration (review round 2): every step checked, backups kept, retry works ----

    /** An engine stand-in: remembers what each slot holds, and can be made to fail. */
    private class FakeEngine {
        val slots = HashMap<Int, String>()
        val references = HashMap<Int, String>()
        var failLoadOf: String? = null
        /** A file that is cut short: it loads as far as it goes, but isn't all there. */
        var partialLoadOf: String? = null
        var failReferenceLoad = false
        val ops = TrackOps(
            load = { slot, path ->
                if (failLoadOf != null && path.endsWith(failLoadOf!!)) false
                else if (partialLoadOf != null && path.endsWith(partialLoadOf!!)) { slots[slot] = "partial audio"; false }
                else { slots[slot] = File(path).readText(); true }
            },
            loadReference = { slot, path ->
                if (failReferenceLoad) false else { references[slot] = File(path).readText(); true }
            },
            clear = { slot -> slots.remove(slot); references.remove(slot) },
        )
    }

    private class Idea(root: File) {
        val notes = File(root, "track3.wav")
        val raw = File(root, "track4.wav")
        val reference = File(root, "track4_playback.wav")
        val text = File(root, "hum.txt")
        val backup = File(root, "hum_previous")
        val part = PartFiles(3, notes, 4, raw, reference, listOf(notes, raw, reference, text))
    }

    private fun ideaWithBackup(): Idea {
        val idea = Idea(tmp())
        idea.backup.mkdirs()
        File(idea.backup, "track3.wav").writeText("notes before")
        File(idea.backup, "track4.wav").writeText("hum before")
        File(idea.backup, "track4_playback.wav").writeText("playback before")
        File(idea.backup, "hum.txt").writeText("analysis before")
        idea.notes.writeText("notes after the edit")
        idea.raw.writeText("hum after the edit")
        idea.reference.writeText("playback after the edit")
        idea.text.writeText("analysis after the edit")
        return idea
    }

    @Test
    fun aSuccessfulRestorePutsBackFilesAndEngineAndKeepsTheBackup() {
        val idea = ideaWithBackup()
        val engine = FakeEngine()
        Restoration.restorePart(engine.ops, idea.part, idea.backup)
        assertEquals("notes before", idea.notes.readText())
        assertEquals("analysis before", idea.text.readText())
        assertEquals("notes before", engine.slots[3])
        assertEquals("hum before", engine.slots[4])
        assertEquals("playback before", engine.references[4])
        assertTrue("the caller deletes the backup only after everything worked", File(idea.backup, "track3.wav").exists())
    }

    @Test
    fun aFailedTrackLoadIsAFailedRestoreThatCanBeRetried() {
        val idea = ideaWithBackup()
        val engine = FakeEngine().apply { failLoadOf = "track4.wav" }
        val failed = runCatching { Restoration.restorePart(engine.ops, idea.part, idea.backup) }
        assertTrue(failed.exceptionOrNull() is IOException)
        // All of the backup is still there, so nothing is lost.
        assertEquals(4, idea.backup.list()!!.size)
        // The engine does not pretend to hold the old audio of the track that didn't load.
        assertEquals(null, engine.slots[4])
        // The problem goes away: the same backup restores everything.
        engine.failLoadOf = null
        Restoration.restorePart(engine.ops, idea.part, idea.backup)
        assertEquals("hum before", engine.slots[4])
    }

    @Test
    fun aFailedReferenceLoadIsAFailedRestore() {
        val idea = ideaWithBackup()
        val engine = FakeEngine().apply { failReferenceLoad = true }
        val failed = runCatching { Restoration.restorePart(engine.ops, idea.part, idea.backup) }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals(4, idea.backup.list()!!.size)
        engine.failReferenceLoad = false
        Restoration.restorePart(engine.ops, idea.part, idea.backup)
        assertEquals("playback before", engine.references[4])
    }

    @Test
    fun aStaleReferenceNeverLingersInTheEngine() {
        // The backup has no reference (an idea from before they were kept); the engine still holds a newer one.
        val idea = ideaWithBackup()
        File(idea.backup, "track4_playback.wav").delete()
        val engine = FakeEngine().apply { references[4] = "newer playback" }
        Restoration.restorePart(engine.ops, idea.part, idea.backup)
        assertFalse(idea.reference.exists())
        assertEquals(null, engine.references[4])
    }

    @Test
    fun aFileThatMustBeAbsentButCantBeDeletedIsAFailedRestore() {
        val idea = ideaWithBackup()
        File(idea.backup, "hum.txt").delete() // no analysis at that time
        // Something is in the way of deleting it (here: a non-empty folder where the file was).
        idea.text.delete()
        idea.text.mkdirs()
        File(idea.text, "x").writeText("x")
        val engine = FakeEngine()
        val failed = runCatching { Restoration.restorePart(engine.ops, idea.part, idea.backup) }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals(3, idea.backup.list()!!.size)
        // Cleared: the retry succeeds and the file is absent.
        idea.text.deleteRecursively()
        Restoration.restorePart(engine.ops, idea.part, idea.backup)
        assertFalse(idea.text.exists())
    }

    @Test
    fun restoringTheGuitarChecksTheLoadAndKeepsItsBackup() {
        val root = tmp()
        val file = File(root, "track1.wav").apply { writeText("edited take") }
        val backup = File(root, "track1_previous.wav").apply { writeText("take before") }
        val engine = FakeEngine().apply { failLoadOf = "track1.wav" }
        val failed = runCatching { Restoration.restoreGuitar(engine.ops, 0, file, backup) }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals("take before", file.readText()) // the file is back; the engine isn't, and says so
        assertEquals(null, engine.slots[0])
        assertTrue(backup.exists())
        engine.failLoadOf = null
        Restoration.restoreGuitar(engine.ops, 0, file, backup)
        assertEquals("take before", engine.slots[0])
    }

    @Test
    fun undoingTheFirstTakeLeavesNoneAndFailsIfTheFileCantBeRemoved() {
        val root = tmp()
        val engine = FakeEngine().apply { slots[0] = "the only take" }
        val file = File(root, "track1.wav").apply { writeText("the only take") }
        Restoration.restoreGuitar(engine.ops, 0, file, File(root, "track1_previous.wav"))
        assertFalse(file.exists())
        assertEquals(null, engine.slots[0])
        // A take that can't be removed is not reported as undone.
        val stuck = File(root, "track1.wav").apply { mkdirs() }.also { File(it, "x").writeText("x") }
        val failed = runCatching { Restoration.restoreGuitar(engine.ops, 0, stuck, File(root, "track1_previous.wav")) }
        assertTrue(failed.exceptionOrNull() is IOException)
    }

    // ---- review round 3: partial reads, and a failed backup before a continuation ----

    @Test
    fun aPartialReadIsNotACompleteRestoreButShowsWhatIsThere() {
        val idea = ideaWithBackup()
        val engine = FakeEngine().apply { partialLoadOf = "track4.wav" }
        val failed = runCatching { Restoration.restorePart(engine.ops, idea.part, idea.backup) }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals("partial audio", engine.slots[4]) // the engine shows what the file holds, as on reopening
        assertEquals(4, idea.backup.list()!!.size)    // and the backup is kept for another try
        engine.partialLoadOf = null
        Restoration.restorePart(engine.ops, idea.part, idea.backup)
        assertEquals("hum before", engine.slots[4])
    }

    @Test
    fun aPartialGuitarRestoreIsReportedAndKeepsItsBackup() {
        val root = tmp()
        val file = File(root, "track1.wav").apply { writeText("edited take") }
        val backup = File(root, "track1_previous.wav").apply { writeText("take before") }
        val engine = FakeEngine().apply { partialLoadOf = "track1.wav" }
        val failed = runCatching { Restoration.restoreGuitar(engine.ops, 0, file, backup) }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertTrue(backup.exists())
        assertEquals("partial audio", engine.slots[0])
    }

    @Test
    fun showSavedSaysWhetherTheWholeSavedTakeIsThere() {
        val root = tmp()
        val file = File(root, "track1.wav").apply { writeText("saved take") }
        val engine = FakeEngine().apply { slots[0] = "new bars only" }
        assertTrue(Restoration.showSaved(engine.ops, 0, file))
        assertEquals("saved take", engine.slots[0])
        // Cut short: shown as far as it goes, reported as not whole.
        engine.partialLoadOf = "track1.wav"
        assertFalse(Restoration.showSaved(engine.ops, 0, file))
        assertEquals("partial audio", engine.slots[0])
        // Unreadable: nothing is shown, and the new bars are gone from the engine too.
        engine.partialLoadOf = null
        engine.failLoadOf = "track1.wav"
        engine.slots[0] = "new bars only"
        assertFalse(Restoration.showSaved(engine.ops, 0, file))
        assertEquals(null, engine.slots[0])
        // Missing: same.
        file.delete()
        engine.failLoadOf = null
        engine.slots[0] = "new bars only"
        assertFalse(Restoration.showSaved(engine.ops, 0, file))
        assertEquals(null, engine.slots[0])
    }

    @Test
    fun aBackupThatFailsBeforeAContinuationLeavesTheSavedTakeAndTheEngineShowsIt() {
        val root = tmp()
        val file = File(root, "track1.wav").apply { writeText("the saved take") }
        // The backup can't be made (here: a non-empty folder is in its place).
        val backup = File(root, "track1_previous.wav").apply { mkdirs() }.also { File(it, "x").writeText("x") }
        val engine = FakeEngine().apply { slots[0] = "new bars only" } // what a finished recording leaves
        val failed = runCatching { SafeFiles.copyReplacing(file, backup) }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals("the saved take", file.readText())
        // The recovery the commit runs next: the engine shows the saved take, whole.
        assertTrue(Restoration.showSaved(engine.ops, 0, file))
        assertEquals("the saved take", engine.slots[0])
    }
}
