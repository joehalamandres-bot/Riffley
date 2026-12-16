package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the save queue promises when the app closes (the ViewModel is cleared)
 * while saves are still on their way, without threads or timing: every
 * coroutine runs on a dispatcher the test steps by hand, so each case happens
 * exactly the same way every time. (Lost take, lost cut, lost chords at close.)
 */
class SaveQueueLifecycleTest {
    /** Collects work; the test decides when, and in which order, it runs. */
    private class Manual : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { tasks.addLast(block) }
        fun runNext(newestFirst: Boolean): Boolean {
            val t = (if (newestFirst) tasks.removeLastOrNull() else tasks.removeFirstOrNull()) ?: return false
            t.run()
            return true
        }
    }

    private class Rig(val newestFirst: Boolean = false) {
        val main = Manual()
        val io = Manual()
        val scope = CoroutineScope(Job() + main)
        val queue = SaveQueue(scope, io)
        val events = ArrayList<String>()

        /** Runs everything that is ready, to the end. */
        fun drain() {
            var guard = 0
            while (true) {
                val ran = main.runNext(newestFirst) or io.runNext(newestFirst)
                if (!ran) return
                check(++guard < 10_000) { "queue never settled" }
            }
        }

        fun write(name: String) =
            queue.launch(stillOpen = { true }, work = { events += "$name written" }, after = { events += "$name follow-up" })
    }

    @Test
    fun aSaveAskedForRightBeforeTheAppClosesIsStillWritten() {
        val r = Rig()
        r.write("take")
        r.scope.cancel() // the ViewModel is cleared before the queue's coroutine ever got its turn
        r.drain()
        assertEquals(listOf("take written"), r.events) // written; the screen's follow-up is dropped
        assertFalse(r.queue.busy)
        assertFalse(r.queue.failed)
    }

    @Test
    fun writesKeepTheOrderAskedEvenWhenTheirCoroutinesStartBackwards() {
        val r = Rig(newestFirst = true)
        r.write("a"); r.write("b"); r.write("c")
        r.scope.cancel() // so only the writes themselves show
        r.drain()
        assertEquals(listOf("a written", "b written", "c written"), r.events)
    }

    @Test
    fun followUpsStillRunInOrderWhileTheAppStaysOpen() {
        val r = Rig(newestFirst = true)
        r.write("a"); r.write("b")
        r.drain()
        assertEquals(listOf("a written", "b written"), r.events.filter { it.endsWith("written") })
        assertEquals(setOf("a follow-up", "b follow-up"), r.events.filter { it.endsWith("follow-up") }.toSet())
        assertFalse(r.queue.busy)
    }

    @Test
    fun theEngineIsFreedOnlyAfterEveryRegisteredSaveHasFinished() {
        val r = Rig(newestFirst = true)
        r.write("take"); r.write("chart")
        r.scope.cancel()
        r.queue.whenIdle { r.events += "engine freed" }
        r.drain()
        assertEquals(listOf("take written", "chart written", "engine freed"), r.events)
    }

    @Test
    fun theEngineIsFreedAtOnceWhenNothingIsQueued() {
        val r = Rig()
        r.queue.whenIdle { r.events += "engine freed" }
        r.drain()
        assertEquals(listOf("engine freed"), r.events)
    }

    @Test
    fun theEngineIsNotFreedBeforeTheSaveItWaitsFor() {
        val r = Rig()
        r.write("take")
        r.queue.whenIdle { r.events += "engine freed" } // waits for the take only
        r.drain()
        assertEquals(listOf("take written", "engine freed"), r.events.filter { !it.endsWith("follow-up") })
    }

    @Test
    fun whatMustReachTheDiskRunsRightAfterTheWorkEvenAfterTheAppClosed() {
        val r = Rig()
        r.queue.launch(
            stillOpen = { true },
            work = { r.events += "audio edited"; 42 },
            persist = { n -> r.events += "cut and chords written for $n" },
            after = { r.events += "screen updated" },
        )
        r.scope.cancel()
        r.queue.whenIdle { r.events += "engine freed" }
        r.drain()
        assertEquals(listOf("audio edited", "cut and chords written for 42", "engine freed"), r.events)
    }

    @Test
    fun theScreenFollowUpStillRunsWhenTheAppStaysOpen() {
        val r = Rig()
        r.queue.launch(
            stillOpen = { true },
            work = { r.events += "work"; 1 },
            persist = { r.events += "persist" },
            after = { r.events += "screen" },
        )
        r.drain()
        assertEquals(listOf("work", "persist", "screen"), r.events)
    }

    @Test
    fun aFailedPersistIsReportedAndRememberedButTheDoneWorkStillShows() {
        val r = Rig()
        r.queue.launch(
            stillOpen = { true },
            work = { "edited" },
            onError = { r.events += "work failed" },
            persist = { throw IOException("storage full") },
            onPersistError = { r.events += "persist failed: ${it.message}" },
            after = { r.events += "screen $it" },
        )
        r.drain()
        assertEquals(listOf("persist failed: storage full", "screen edited"), r.events)
        assertTrue(r.queue.failed)
        assertFalse(r.queue.busy)
    }

    @Test
    fun nothingIsPersistedForWorkThatFailed() {
        val r = Rig()
        r.queue.launch(
            stillOpen = { true },
            work = { throw IOException("storage full") },
            onError = { r.events += "work failed" },
            persist = { _: Unit -> r.events += "persist" },
            after = { r.events += "screen" },
        )
        r.drain()
        assertEquals(listOf("work failed"), r.events)
        assertTrue(r.queue.failed)
    }

    @Test
    fun aFailedSaveNeverBlocksTheOnesBehindIt() {
        val r = Rig(newestFirst = true)
        r.queue.launch(stillOpen = { true }, work = { throw IOException("full") })
        r.write("next")
        r.scope.cancel()
        r.drain()
        assertEquals(listOf("next written"), r.events)
        assertFalse(r.queue.busy)
    }

    @Test
    fun persistOfAnIdeaThatIsNoLongerOpenStillWritesItsOwnFilesButShowsNothing() {
        var open = true
        val r = Rig()
        r.queue.launch(
            stillOpen = { open },
            work = { "idea A edited" },
            persist = { r.events += "A's cut written" },
            after = { r.events += "screen" },
        )
        open = false // another idea was opened meanwhile
        r.drain()
        assertEquals(listOf("A's cut written"), r.events)
    }

    @Test
    fun busyStaysUntilEveryRegisteredSaveIsDoneAndThenDrops() {
        val r = Rig()
        r.write("a"); r.write("b")
        assertTrue(r.queue.busy)
        r.main.runNext(false)
        assertTrue(r.queue.busy)
        r.drain()
        assertFalse(r.queue.busy)
        assertEquals(4, r.events.size)
    }

    // ---- Undo keeps its backups until everything it writes is saved; failed cut writes are never "saved" ----

    private fun backupDir(): File = Files.createTempDirectory("undo").toFile().also { File(it, "track.wav").writeText("take before") }

    @Test
    fun undoWritesTheCutAndChordsBeforeItDropsTheBackups() {
        val steps = ArrayList<String>()
        Restoration.finishUndo(
            saveCut = { steps += "cut"; true },
            writeChords = { steps += "chords" },
            dropBackups = { steps += "backups dropped" },
        )
        assertEquals(listOf("cut", "chords", "backups dropped"), steps)
    }

    @Test
    fun aCutThatCouldNotBeWrittenKeepsTheBackupsAndTheStepCanBeRetried() {
        val backups = backupDir()
        var cutWorks = false
        val chordsWritten = ArrayList<String>()
        fun undoOnce() = Restoration.finishUndo(
            saveCut = { cutWorks },
            writeChords = { chordsWritten += "chords" },
            dropBackups = { backups.deleteRecursively() },
        )
        val e = runCatching { undoOnce() }.exceptionOrNull()
        assertTrue(e is IOException)
        assertTrue(backups.exists() && File(backups, "track.wav").readText() == "take before")
        assertTrue(chordsWritten.isEmpty()) // nothing after the failed write ran
        cutWorks = true // storage has room again: the same Undo, tried again
        undoOnce()
        assertFalse(backups.exists())
        assertEquals(1, chordsWritten.size)
    }

    @Test
    fun chordFilesThatCouldNotBeWrittenKeepTheBackups() {
        val backups = backupDir()
        val e = runCatching {
            Restoration.finishUndo(
                saveCut = { true },
                writeChords = { throw IOException("storage full") },
                dropBackups = { backups.deleteRecursively() },
            )
        }.exceptionOrNull()
        assertEquals("storage full", e?.message)
        assertTrue(File(backups, "track.wav").exists())
    }

    @Test
    fun anUndoThatDoesNotTouchTheCutNeverWritesOne() {
        val steps = ArrayList<String>()
        Restoration.finishUndo(saveCut = null, writeChords = { steps += "chords" }, dropBackups = { steps += "dropped" })
        assertEquals(listOf("chords", "dropped"), steps)
    }

    @Test
    fun aWriteThatDidNotReachStorageIsNeverTakenForSaved() {
        Restoration.requireSaved(true, "the cut")
        val e = runCatching { Restoration.requireSaved(false, "the cut") }.exceptionOrNull()
        assertTrue(e is IOException)
        assertEquals("Couldn't save the cut", e?.message)
    }

    @Test
    fun aFailedUndoPersistOnTheQueueIsReportedKeepsTheBackupsAndTheNextTryDropsThem() {
        val r = Rig()
        val backups = backupDir()
        var storageFull = true
        fun undo() = r.queue.launch(
            stillOpen = { true },
            work = { r.events += "files restored"; 7L },
            persist = { cut ->
                Restoration.finishUndo(
                    saveCut = { !storageFull && cut == 7L },
                    writeChords = { r.events += "chords written" },
                    dropBackups = { backups.deleteRecursively() },
                )
            },
            onPersistError = { r.events += "retry offered: ${it.message}" },
            after = { r.events += "screen updated" },
        )
        undo()
        r.drain()
        assertEquals(listOf("files restored", "retry offered: Couldn't save the cut", "screen updated"), r.events)
        assertTrue(r.queue.failed) // Save must not say Saved
        assertTrue(File(backups, "track.wav").exists())
        r.events.clear()
        storageFull = false
        r.queue.clearFailure()
        undo()
        r.drain()
        assertEquals(listOf("files restored", "chords written", "screen updated"), r.events)
        assertFalse(r.queue.failed)
        assertFalse(backups.exists())
    }

    @Test
    fun anUndoWhoseAppClosesMidwayStillDropsItsBackupsOnlyAfterTheWrites() {
        val r = Rig()
        val backups = backupDir()
        r.queue.launch(
            stillOpen = { true },
            work = { 1L },
            persist = {
                Restoration.finishUndo({ true }, { r.events += "chords written" }, { backups.deleteRecursively(); r.events += "backups dropped" })
            },
        )
        r.scope.cancel()
        r.drain()
        assertEquals(listOf("chords written", "backups dropped"), r.events)
        assertFalse(backups.exists())
    }

    @Test
    fun aCutThatFailedOffTheQueueStopsSaveFromSayingSaved() {
        val r = Rig()
        assertFalse(r.queue.failed)
        r.queue.noteFailure() // a cut dragged on the screen could not be written
        assertTrue(r.queue.failed)
        r.queue.clearFailure()
        assertFalse(r.queue.failed)
    }
}
