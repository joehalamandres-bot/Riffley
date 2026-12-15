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
}
