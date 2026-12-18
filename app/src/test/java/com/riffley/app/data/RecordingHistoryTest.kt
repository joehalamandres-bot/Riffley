package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Five-generation, session-only recording history (G1): real temporary files, injected failures, and "process
 * death" simulated by an [Error] that skips every clean-up and a fresh [OpenSessions] for the next process.
 */
class RecordingHistoryTest {
    /** The app stopping mid-step: not an Exception, so no catch block runs. */
    private class Killed : Error("killed")

    /** File operations that can be made to fail; every failure is armed for one call by default. */
    private class FlakyIo : HistoryIo() {
        var failCopyNamed: String? = null
        var truncateCopy = false
        var failRenameTo: ((File) -> Boolean)? = null
        var killOnRenameTo: ((File) -> Boolean)? = null
        var failWriteNamed: String? = null
        var space = Long.MAX_VALUE
        /** Copies to a matching file arrive with one byte changed (a bad write the copy itself didn't report). */
        var corruptCopyTo: ((File) -> Boolean)? = null

        override fun copyFile(src: File, dst: File) {
            if (failCopyNamed != null && src.name == failCopyNamed) {
                dst.writeBytes(src.readBytes().copyOf(src.length().toInt() / 2)) // half written, then the phone is full
                throw IOException("No space left on device")
            }
            if (truncateCopy) {
                dst.writeBytes(src.readBytes().copyOf((src.length() - 1).coerceAtLeast(0).toInt()))
                return
            }
            super.copyFile(src, dst)
            if (corruptCopyTo?.invoke(dst) == true && dst.length() > 0) {
                dst.writeBytes(dst.readBytes().also { it[0] = (it[0] + 1).toByte() })
            }
        }

        override fun rename(from: File, to: File): Boolean {
            if (killOnRenameTo?.invoke(to) == true) throw Killed()
            if (failRenameTo?.invoke(to) == true) return false
            return super.rename(from, to)
        }

        override fun writeText(file: File, text: String) {
            if (file.name == failWriteNamed) throw IOException("No space left on device")
            super.writeText(file, text)
        }

        override fun usableSpace(dir: File): Long = space

        /** Folders whose contents can't be read (an I/O error while listing). */
        var unreadableDirs: ((File) -> Boolean)? = null
        override fun list(dir: File): Array<File>? = if (unreadableDirs?.invoke(dir) == true) null else super.list(dir)
    }

    private class Idea(val dir: File) {
        val take = File(dir, "track1.wav")
        val chart = File(dir, "chords.txt")
        val detected = File(dir, "chords_detected.txt")
        val chroma = File(dir, "chords_chroma.txt")
        val meta = File(dir, "chords_meta.txt")
        var cut = -1L
        val files get() = RecordingFiles(take, listOf(chart, detected, chroma, meta), cut)

        /** A take and chords that say which performance [n] they are. */
        fun perform(n: Int, cutFrames: Long = n * 1000L) {
            take.writeBytes(ByteArray(4000 + n) { (it * 31 + n).toByte() })
            chart.writeText("chart $n")
            detected.writeText("detected $n")
            chroma.writeText("chroma $n")
            meta.writeText("meta $n")
            cut = cutFrames
        }

        fun assertIsPerformance(n: Int) {
            assertArrayEquals("take $n", ByteArray(4000 + n) { (it * 31 + n).toByte() }, take.readBytes())
            assertEquals("chart $n", chart.readText())
            assertEquals("detected $n", detected.readText())
            assertEquals("chroma $n", chroma.readText())
            assertEquals("meta $n", meta.readText())
        }

        fun snapshot(): Map<String, ByteArray> =
            dir.walkTopDown().filter { it.isFile && !it.path.contains("/${RecordingHistory.DIR}/") }
                .associate { it.relativeTo(dir).path to it.readBytes() }
    }

    private fun idea(name: String = "current"): Idea =
        Idea(File(Files.createTempDirectory("rechistory").toFile(), "songs/$name").apply { mkdirs() }.canonicalFile)

    private fun history(idea: Idea, io: HistoryIo = HistoryIo.Real, process: OpenSessions = OpenSessions(), sid: String? = null) =
        if (sid == null) RecordingHistory(idea.dir, io, sessions = process)
        else RecordingHistory(idea.dir, io, sessionId = sid, sessions = process)

    /** A successful recording: history first, then the new take, cut and chords, then commit. */
    private fun record(h: RecordingHistory, idea: Idea, n: Int): RecordingGeneration {
        val tx = h.begin(idea.files, newTakeBytes = 5000)
        idea.perform(n)
        return tx.commit(idea.take)
    }

    private fun undo(h: RecordingHistory, idea: Idea) {
        val g = h.latest()!!
        assertTrue(h.followsFrom(g, idea.take))
        idea.cut = h.restore(g, idea.files)
        h.finishRestore(g, idea.files)
    }

    private fun rootOf(idea: Idea) = File(idea.dir, RecordingHistory.DIR)
    /** The marker of [sid]'s session (each session keeps its own, in its own folder). */
    private fun markerOf(idea: Idea, sid: String) = File(rootOf(idea), "session-$sid/pending")
    /** Whichever session's marker exists (tests leave at most one), or a file that doesn't exist. */
    private fun pendingOf(idea: Idea): File =
        rootOf(idea).listFiles()?.map { File(it, "pending") }?.firstOrNull { it.exists() } ?: File(rootOf(idea), "no-marker")

    // ---------------------------------------------------------------- generations and capacity

    @Test
    fun eachSuccessfulReplacementKeepsItsPredecessorInOrder() {
        val idea = idea().apply { perform(1) }
        val h = history(idea)
        record(h, idea, 2)
        record(h, idea, 3)
        record(h, idea, 4)
        val gens = h.generations()
        assertEquals(listOf(1, 2, 3), gens.map { it.seq })
        assertEquals(listOf(1000L, 2000L, 3000L), gens.map { it.cutFrames })
        assertTrue(gens.all { it.hadTake && it.looksIntact })
        assertFalse(pendingOf(idea).exists())
        idea.assertIsPerformance(4)
    }

    @Test
    fun fiveUndosBringBackEveryPredecessorWithItsCutAndChords() {
        val idea = idea() // no take yet, no chords: the first recording replaces nothing
        val h = history(idea)
        for (n in 1..5) record(h, idea, n)
        assertEquals(5, h.generations().size)
        for (n in 4 downTo 1) {
            undo(h, idea)
            idea.assertIsPerformance(n)
            assertEquals(n * 1000L, idea.cut)
        }
        val first = h.latest()!!
        assertFalse(first.hadTake)
        idea.cut = h.restore(first, idea.files)
        h.finishRestore(first, idea.files)
        assertFalse(idea.take.exists())
        assertFalse(idea.chart.exists())
        assertFalse(idea.meta.exists())
        assertEquals(-1L, idea.cut)
        assertTrue(h.generations().isEmpty())
    }

    @Test
    fun theSixthReplacementDisplacesOnlyTheOldest() {
        val idea = idea().apply { perform(0) }
        val h = history(idea)
        for (n in 1..5) record(h, idea, n)
        assertEquals(listOf(1, 2, 3, 4, 5), h.generations().map { it.seq })
        record(h, idea, 6)
        assertEquals(listOf(2, 3, 4, 5, 6), h.generations().map { it.seq })
        for (n in 5 downTo 1) {
            undo(h, idea)
            idea.assertIsPerformance(n)
        }
        assertTrue(h.generations().isEmpty())
        // Nothing half-deleted is left behind.
        assertTrue(File(rootOf(idea), "session-${h.sessionId}").listFiles()!!.isEmpty())
    }

    @Test
    fun manyReplacementsNeverKeepMoreThanFive() {
        val idea = idea().apply { perform(0) }
        val h = history(idea)
        for (n in 1..12) record(h, idea, n)
        assertEquals(listOf(8, 9, 10, 11, 12), h.generations().map { it.seq })
    }

    @Test
    fun undoThenAnotherRecordingKeepsTheEarlierGenerations() {
        val idea = idea().apply { perform(0) }
        val h = history(idea)
        for (n in 1..3) record(h, idea, n)
        undo(h, idea) // back to 2
        idea.assertIsPerformance(2)
        record(h, idea, 7) // replaces 2
        assertEquals(listOf(1, 2, 4), h.generations().map { it.seq }) // numbers never go back
        undo(h, idea); idea.assertIsPerformance(2)
        undo(h, idea); idea.assertIsPerformance(1)
        undo(h, idea); idea.assertIsPerformance(0)
    }

    // ---------------------------------------------------------------- failed and cancelled replacements

    @Test
    fun aCancelledOrFailedReplacementUsesNoGeneration() {
        val idea = idea().apply { perform(0) }
        val h = history(idea)
        for (n in 1..5) record(h, idea, n)
        val before = idea.snapshot()
        repeat(3) { h.begin(idea.files, 5000).abandon() } // cancelled in the count-in, no usable audio, take write failed
        assertEquals(listOf(1, 2, 3, 4, 5), h.generations().map { it.seq })
        assertEquals(before.keys, idea.snapshot().keys)
        assertFalse(pendingOf(idea).exists())
        record(h, idea, 6)
        assertEquals(listOf(2, 3, 4, 5, 6), h.generations().map { it.seq })
    }

    @Test
    fun anUncommittedReplacementNeverDisplacesHistoryAndIsntOfferedForUndo() {
        val idea = idea().apply { perform(0) }
        val h = history(idea)
        for (n in 1..5) record(h, idea, n)
        val tx = h.begin(idea.files, 5000)
        assertEquals(listOf(1, 2, 3, 4, 5), h.generations().map { it.seq })
        assertEquals(5, h.latest()!!.seq)
        tx.abandon()
        assertEquals(listOf(1, 2, 3, 4, 5), h.generations().map { it.seq })
        try {
            tx.commit(idea.take)
            fail("A finished replacement can't be committed")
        } catch (e: IllegalStateException) {
        }
    }

    @Test
    fun aReplacementThatChangedFilesAndFailedIsRolledBack() {
        val idea = idea().apply { perform(1) }
        val h = history(idea)
        val tx = h.begin(idea.files, 5000)
        idea.take.writeBytes(ByteArray(10)) // the new take went in, then the cut couldn't be saved
        idea.chart.writeText("half")
        idea.cut = tx.rollBack(idea.files)
        assertEquals(1000L, idea.cut)
        tx.finishRollBack(idea.files)
        idea.assertIsPerformance(1)
        assertTrue(h.generations().isEmpty())
        assertFalse(pendingOf(idea).exists())
    }

    @Test
    fun aRollBackThatFailsKeepsTheCopyAndCanBeRetried() {
        val idea = idea().apply { perform(1) }
        val io = FlakyIo()
        val h = history(idea, io)
        val tx = h.begin(idea.files, 5000)
        idea.perform(2)
        io.failRenameTo = { it == idea.take }
        assertTrue(runCatching { tx.rollBack(idea.files) }.exceptionOrNull() is IOException)
        assertTrue(pendingOf(idea).exists())
        io.failRenameTo = null
        idea.cut = tx.rollBack(idea.files)
        tx.finishRollBack(idea.files)
        idea.assertIsPerformance(1)
        assertFalse(pendingOf(idea).exists())
    }

    // ---------------------------------------------------------------- storage and write failures

    @Test
    fun notEnoughStorageRefusesBeforeTouchingAnything() {
        val idea = idea().apply { perform(1) }
        val io = FlakyIo()
        val h = history(idea, io)
        record(h, idea, 2)
        val before = idea.snapshot()
        io.space = 4000L + RecordingHistory.STORAGE_MARGIN // room for the copy, not for the new take as well
        val e = runCatching { h.begin(idea.files, newTakeBytes = 5000) }.exceptionOrNull()
        assertTrue(e is NotEnoughStorage)
        assertEquals(before.keys, idea.snapshot().keys)
        idea.assertIsPerformance(2)
        assertEquals(listOf(1), h.generations().map { it.seq })
        assertFalse(pendingOf(idea).exists())
    }

    @Test
    fun aCopyThatRunsOutOfSpaceLeavesTheOriginalAndNoGeneration() {
        val idea = idea().apply { perform(1) }
        val io = FlakyIo().apply { failCopyNamed = "track1.wav" }
        val h = history(idea, io)
        assertTrue(runCatching { h.begin(idea.files, 5000) }.exceptionOrNull() is HistoryUnavailable)
        idea.assertIsPerformance(1)
        assertTrue(h.generations().isEmpty())
        assertFalse(pendingOf(idea).exists())
        assertTrue(File(rootOf(idea), "session-${h.sessionId}").listFiles()!!.isEmpty()) // no staging left
        io.failCopyNamed = null
        record(h, idea, 2) // and the next one works, as generation 1
        assertEquals(listOf(1), h.generations().map { it.seq })
    }

    @Test
    fun aCopyThatDoesntMatchIsRefused() {
        val idea = idea().apply { perform(1) }
        val h = history(idea, FlakyIo().apply { truncateCopy = true })
        assertTrue(runCatching { h.begin(idea.files, 5000) }.exceptionOrNull() is HistoryUnavailable)
        idea.assertIsPerformance(1)
        assertTrue(h.generations().isEmpty())
    }

    @Test
    fun theMarkerOrTheFinalRenameFailingLeavesNothing() {
        val idea = idea().apply { perform(1) }
        val io = FlakyIo().apply { failWriteNamed = "pending" }
        val h = history(idea, io)
        assertTrue(runCatching { h.begin(idea.files, 5000) }.exceptionOrNull() is HistoryUnavailable)
        io.failWriteNamed = null
        io.failRenameTo = { it.name.startsWith("g0") }
        assertTrue(runCatching { h.begin(idea.files, 5000) }.exceptionOrNull() is HistoryUnavailable)
        idea.assertIsPerformance(1)
        assertTrue(h.generations().isEmpty())
        assertFalse(pendingOf(idea).exists())
    }

    @Test
    fun aFailedEvictionKeepsHistoryAndTriesAgainLater() {
        val idea = idea().apply { perform(0) }
        val io = FlakyIo()
        val h = history(idea, io)
        for (n in 1..5) record(h, idea, n)
        io.failRenameTo = { it.name.endsWith(".del") }
        record(h, idea, 6)
        assertEquals(listOf(2, 3, 4, 5, 6), h.generations().map { it.seq }) // the oldest is given up even if its folder stays
        io.failRenameTo = null
        record(h, idea, 7)
        assertEquals(listOf(3, 4, 5, 6, 7), h.generations().map { it.seq })
    }

    // ---------------------------------------------------------------- damaged generations

    @Test
    fun aMissingOrDamagedGenerationIsRefusedWithoutChangingAnything() {
        val idea = idea().apply { perform(1) }
        val h = history(idea)
        record(h, idea, 2)
        record(h, idea, 3)
        val newest = h.latest()!!
        File(newest.dir, "take.wav").delete()
        assertFalse(newest.looksIntact)
        assertTrue(runCatching { h.restore(newest, idea.files) }.exceptionOrNull() is DamagedGeneration)
        idea.assertIsPerformance(3)
        assertFalse(pendingOf(idea).exists())

        val older = h.generations().first()
        File(older.dir, "take.wav").let { f -> f.writeBytes(f.readBytes().also { it[100] = (it[100] + 1).toByte() }) }
        assertTrue(older.looksIntact) // same size: only the full check finds it
        assertTrue(runCatching { h.restore(older, idea.files) }.exceptionOrNull() is DamagedGeneration)
        idea.assertIsPerformance(3)

        h.discard(newest)
        assertEquals(listOf(1), h.generations().map { it.seq })
    }

    @Test
    fun aCommitWhoseMetaCantBeUpdatedKeepsItsUndo() {
        val idea = idea().apply { perform(1) }
        val io = FlakyIo()
        val h = history(idea, io)
        val tx = h.begin(idea.files, 5000)
        idea.perform(2)
        io.failWriteNamed = "meta.txt"
        tx.commit(idea.take)
        io.failWriteNamed = null
        undo(h, idea)
        idea.assertIsPerformance(1)
    }

    @Test
    fun aGenerationWithUnreadableMetaIsRefused() {
        val idea = idea().apply { perform(1) }
        val h = history(idea)
        record(h, idea, 2)
        File(h.latest()!!.dir, "meta.txt").writeText("garbage")
        val g = h.latest()!!
        assertFalse(g.looksIntact)
        assertTrue(runCatching { h.restore(g, idea.files) }.exceptionOrNull() is DamagedGeneration)
        idea.assertIsPerformance(2)
    }

    @Test
    fun undoIsOnlyOfferedOverTheTakeThatRecordingMade() {
        val idea = idea().apply { perform(1) }
        val h = history(idea)
        val g = record(h, idea, 2)
        assertTrue(h.followsFrom(g, idea.take))
        idea.take.writeBytes(ByteArray(99)) // a bar edit that wasn't undone
        assertFalse(h.followsFrom(h.latest()!!, idea.take))
    }

    // ---------------------------------------------------------------- the app stopping mid-change

    @Test
    fun interruptedStagingIsClearedByTheNextSession() {
        val idea = idea().apply { perform(1) }
        val io = FlakyIo().apply { killOnRenameTo = { it.name.startsWith("g0") } }
        val first = history(idea, io)
        runCatching { first.begin(idea.files, 5000) }.exceptionOrNull().let { assertTrue(it is Killed) }
        assertTrue(pendingOf(idea).exists())

        val next = history(idea) // a new process
        assertTrue(next.reconcile(idea.files).isEmpty())
        assertFalse(pendingOf(idea).exists())
        assertEquals(1, next.clearExpired(arrangementSettled = true))
        assertEquals(listOf<String>(), rootOf(idea).list()!!.toList())
        idea.assertIsPerformance(1)
    }

    @Test
    fun aReplacementThatNeverReachedTheTakeLeavesNothingToRecover() {
        val idea = idea().apply { perform(1) }
        history(idea).begin(idea.files, 5000) // then the app is killed before the new take is written
        val next = history(idea)
        assertTrue(next.reconcile(idea.files).isEmpty())
        assertEquals(1, next.clearExpired(true))
        idea.assertIsPerformance(1)
    }

    @Test
    fun aReplacementCutShortIsKeptAsAnInterruptedChangeUntilResolved() {
        val idea = idea().apply { perform(1) }
        history(idea).begin(idea.files, 5000)
        idea.take.writeBytes(ByteArray(50)) // the new take was written; the app died before the cut and chords
        val next = history(idea)
        val found = next.reconcile(idea.files)
        assertEquals(1, found.size)
        assertEquals(InterruptedChange.Kind.REPLACE, found[0].kind)
        assertEquals(1000L, found[0].cutFrames)
        assertFalse(pendingOf(idea).exists())

        // Clearing expired history never removes it, however often it runs.
        next.clearExpired(true)
        next.clearExpired(true)
        assertEquals(1, next.interrupted().size)

        idea.cut = next.restoreInterrupted(found[0], idea.files)
        idea.assertIsPerformance(1)
        assertEquals(1, next.interrupted().size) // kept until the caller says it is resolved
        next.finishInterrupted(found[0], idea.files)
        assertTrue(next.interrupted().isEmpty())
    }

    @Test
    fun aCommitWhoseMarkerWasLeftIsRecognisedAsFinished() {
        val idea = idea().apply { perform(1) }
        val first = history(idea)
        record(first, idea, 2)
        markerOf(idea, first.sessionId).writeText("replace ${first.sessionId} 1\n") // as if removing it was the step that didn't happen
        val next = history(idea)
        assertTrue(next.reconcile(idea.files).isEmpty())
        assertEquals(1, next.clearExpired(true))
        idea.assertIsPerformance(2)
    }

    @Test
    fun anUndoCutShortIsKeptSoItCanBeFinished() {
        val idea = idea().apply { perform(1) }
        val io = FlakyIo()
        val first = history(idea, io)
        record(first, idea, 2)
        io.killOnRenameTo = { it == idea.take } // the chords are back, the take isn't
        runCatching { first.restore(first.latest()!!, idea.files) }.exceptionOrNull().let { assertTrue(it is Killed) }
        assertEquals("chart 1", idea.chart.readText())

        val next = history(idea)
        val found = next.reconcile(idea.files)
        assertEquals(listOf(InterruptedChange.Kind.RESTORE), found.map { it.kind })
        idea.cut = next.restoreInterrupted(found[0], idea.files)
        idea.assertIsPerformance(1)
        next.finishInterrupted(found[0], idea.files)
    }

    @Test
    fun anUndoThatFinishedButLeftItsMarkerIsFinished() {
        val idea = idea().apply { perform(1) }
        val first = history(idea)
        record(first, idea, 2)
        val g = first.latest()!!
        idea.cut = first.restore(g, idea.files) // the app dies before finishRestore
        val next = history(idea)
        assertTrue(next.reconcile(idea.files).isEmpty())
        idea.assertIsPerformance(1)
    }

    @Test
    fun aSessionOpenInThisProcessIsNeverSettledOrCleared() {
        val idea = idea().apply { perform(1) }
        val process = OpenSessions()
        val a = history(idea, process = process)
        record(a, idea, 2)
        a.begin(idea.files, 5000) // under way
        val b = history(idea, process = process)
        assertTrue(b.reconcile(idea.files).isEmpty())
        assertTrue(pendingOf(idea).exists())
        assertEquals(0, b.clearExpired(true))
        assertEquals(listOf(1), a.generations().map { it.seq })
    }

    // ---------------------------------------------------------------- clearing expired sessions

    @Test
    fun expiredHistoryIsClearedOnlyOnceTheArrangementIsSettled() {
        val idea = idea().apply { perform(1) }
        val old = history(idea)
        record(old, idea, 2)
        record(old, idea, 3) // the process dies: no endSession
        val next = history(idea)
        next.reconcile(idea.files)
        assertEquals(0, next.clearExpired(arrangementSettled = false))
        assertTrue(File(rootOf(idea), "session-${old.sessionId}").exists())
        assertEquals(1, next.clearExpired(arrangementSettled = true))
        assertFalse(File(rootOf(idea), "session-${old.sessionId}").exists())
        idea.assertIsPerformance(3)
        assertTrue(next.generations().isEmpty()) // session-only: the earlier session's Undo is gone
    }

    @Test
    fun clearingNeverTouchesTheCurrentSessionUnsettledChangesOrUnrelatedFiles() {
        val idea = idea().apply { perform(1) }
        File(idea.dir, "track1_previous.wav").writeBytes(ByteArray(77) { 7 })
        File(idea.dir, "recovery.incomplete").writeText("-1")
        File(idea.dir, "hum_previous").mkdirs(); File(idea.dir, "hum_previous/hum.wav").writeText("hum")
        File(idea.dir, "recovery_set_aside/set_aside_1").mkdirs()
        val root = rootOf(idea).apply { mkdirs() }
        File(root, "notes.txt").writeText("not ours")
        File(root, "session-file").writeText("a file, not a session")
        File(root, "session-bad.name").mkdirs()
        File(root, "other").mkdirs()

        val dead = history(idea)
        record(dead, idea, 2)
        val unsettled = history(idea)
        record(unsettled, idea, 3)
        unsettled.begin(idea.files, 5000) // dies mid-change; its marker names its session
        // Make the marker unreadable: nothing may be judged.
        val markerText = pendingOf(idea).readText()
        pendingOf(idea).writeText("??")
        val now = history(idea)
        assertEquals(1, now.clearExpired(true)) // only `dead`: a folder holding a marker is never cleared, whatever it says
        assertFalse(File(root, "session-${dead.sessionId}").exists())
        assertTrue(File(root, "session-${unsettled.sessionId}").exists())
        pendingOf(idea).writeText(markerText)

        val legacy = idea.snapshot()
        val mine = history(idea)
        // Recording waits until the unsettled change is settled.
        assertTrue(runCatching { mine.begin(idea.files, 5000) }.exceptionOrNull() is HistoryUnavailable)
        assertEquals(0, mine.clearExpired(true)) // the unsettled session stays until it is settled
        assertTrue(File(root, "session-${unsettled.sessionId}").exists())
        // Settled: nothing had changed, so its copy goes, and its folder becomes ordinary expired history.
        assertTrue(mine.reconcile(idea.files).isEmpty())
        record(mine, idea, 4)
        assertEquals(1, mine.clearExpired(true))
        assertFalse(File(root, "session-${unsettled.sessionId}").exists())
        assertTrue(File(root, "session-${mine.sessionId}").exists())
        for (keep in listOf("notes.txt", "session-file", "session-bad.name", "other")) assertTrue(keep, File(root, keep).exists())
        val after = idea.snapshot()
        for (name in listOf("track1_previous.wav", "recovery.incomplete", "hum_previous/hum.wav")) {
            assertArrayEquals(name, legacy[name], after[name])
        }
        assertTrue(File(idea.dir, "recovery_set_aside/set_aside_1").isDirectory)
    }

    @Test
    fun endingASessionDeletesItsHistoryUnlessAChangeIsUnderWay() {
        val idea = idea().apply { perform(1) }
        val process = OpenSessions()
        val a = history(idea, process = process)
        record(a, idea, 2)
        a.endSession()
        assertFalse(File(rootOf(idea), "session-${a.sessionId}").exists())

        val b = history(idea, process = process)
        record(b, idea, 3)
        b.begin(idea.files, 5000)
        idea.take.writeBytes(ByteArray(3)) // part-way through
        b.endSession()
        assertTrue(File(rootOf(idea), "session-${b.sessionId}").exists())
        val c = history(idea, process = process)
        assertEquals(listOf(InterruptedChange.Kind.REPLACE), c.reconcile(idea.files).map { it.kind })
    }

    @Test
    fun aSessionIdCanOnlyBeOpenOnce() {
        val idea = idea()
        val process = OpenSessions()
        history(idea, process = process, sid = "abc")
        assertTrue(runCatching { history(idea, process = process, sid = "abc") }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { history(idea, process = process, sid = "../x") }.exceptionOrNull() is IllegalArgumentException)
    }

    // ---------------------------------------------------------------- isolation and compatibility

    @Test
    fun ideasNeverShareOrClearEachOthersHistory() {
        val a = idea("a").apply { perform(1) }
        val b = Idea(File(a.dir.parentFile, "b").apply { mkdirs() }).apply { perform(10) }
        val process = OpenSessions()
        val ha = history(a, process = process)
        val hb = history(b, process = process)
        record(ha, a, 2)
        record(hb, b, 11)
        assertTrue(runCatching { ha.begin(b.files, 5000) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { ha.restore(hb.latest()!!, a.files) }.exceptionOrNull() is IllegalArgumentException)

        val deadB = history(b)
        record(deadB, b, 12)
        val a2 = history(a, process = process)
        assertEquals(0, a2.clearExpired(true)) // a has none expired, and b's are never looked at
        assertTrue(File(rootOf(b), "session-${deadB.sessionId}").exists())
        undo(ha, a); a.assertIsPerformance(1)
        assertFalse(hb.followsFrom(hb.latest()!!, b.take)) // b's take changed in another session since
        undo(deadB, b); b.assertIsPerformance(11)
        undo(hb, b); b.assertIsPerformance(10)
    }

    @Test
    fun anExistingIdeaIsLeftExactlyAsItWas() {
        val idea = idea().apply { perform(1) }
        File(idea.dir, "track1_previous.wav").writeBytes(ByteArray(64) { 3 })
        File(idea.dir, "chords_previous").mkdirs(); File(idea.dir, "chords_previous/chords.txt").writeText("old chart")
        File(idea.dir, "hum.txt").writeText("hum analysis")
        val before = idea.snapshot()
        val h = history(idea)
        assertTrue(h.reconcile(idea.files).isEmpty())
        assertEquals(0, h.clearExpired(true))
        assertFalse(rootOf(idea).exists()) // opening creates nothing
        assertNull(h.latest())

        record(h, idea, 2)
        undo(h, idea)
        val after = idea.snapshot()
        assertEquals(before.keys, after.keys)
        for ((k, v) in before) assertArrayEquals(k, v, after[k])
    }

    // ---------------------------------------------------------------- review corrections (Chat 04, 18 Dec)

    /** Finding 1: a rollback keeps its copy until the earlier cut is saved and confirmed, and can be repeated. */
    @Test
    fun aRollBackKeepsItsCopyUntilTheCutIsSaved() {
        val idea = idea().apply { perform(1) }
        val h = history(idea)
        val tx = h.begin(idea.files, 5000)
        idea.perform(2)
        repeat(3) {
            assertEquals(1000L, tx.rollBack(idea.files)) // files back; the caller's cut save then fails
            assertTrue(runCatching { tx.finishRollBack(idea.files) }.exceptionOrNull() is IOException) // cut still 2000
            assertTrue(pendingOf(idea).exists())
            assertEquals(1, File(rootOf(idea), "session-${h.sessionId}").listFiles()!!.count { it.name.startsWith("g") })
        }
        assertTrue(runCatching { h.begin(idea.files, 5000) }.isFailure) // still under way
        idea.cut = 1000L // saved now
        tx.finishRollBack(idea.files)
        idea.assertIsPerformance(1)
        assertFalse(pendingOf(idea).exists())
        assertTrue(h.generations().isEmpty())
        assertTrue(runCatching { tx.finishRollBack(idea.files) }.exceptionOrNull() is IllegalStateException)
    }

    /** Finding 1 across a restart: the cut wasn't saved when the app died, so the copy is kept as interrupted. */
    @Test
    fun aRollBackCutShortBeforeTheCutIsSavedIsKept() {
        val idea = idea().apply { perform(1) }
        val h = history(idea)
        val tx = h.begin(idea.files, 5000)
        idea.perform(2)
        tx.rollBack(idea.files) // the app dies before the cut is saved
        idea.assertIsPerformance(1)
        val next = history(idea)
        val found = next.reconcile(idea.files) // cut is still 2000
        assertEquals(1, found.size)
        assertEquals(1000L, found[0].cutFrames)
        idea.cut = next.restoreInterrupted(found[0], idea.files)
        next.finishInterrupted(found[0], idea.files)
        idea.assertIsPerformance(1)
    }

    /** Finding 2: a description with a line missing never means "there was no take"; nothing is changed. */
    @Test
    fun anIncompleteDescriptionCantRemoveTheTake() {
        for (lost in listOf("take", "end", "absent", "file")) {
            val idea = idea().apply { perform(1) }
            idea.meta.delete() // so the generation lists one chord file as absent
            val h = history(idea)
            record(h, idea, 2)
            val metaFile = File(h.latest()!!.dir, "meta.txt")
            metaFile.writeText(metaFile.readLines().filterNot { it.startsWith(lost) }.joinToString("\n"))
            val g = h.latest()!!
            val before = idea.snapshot()
            val e = runCatching { h.restore(g, idea.files) }.exceptionOrNull()
            assertTrue("$lost: ${e}", e is DamagedGeneration)
            assertTrue(lost, idea.take.exists())
            idea.assertIsPerformance(2)
            assertEquals(lost, before.keys, idea.snapshot().keys)
            if (lost == "take" || lost == "end") assertTrue(lost, g.damaged)
            assertFalse(lost, g.hadTake && g.damaged)
            h.discard(g) // refused before anything changed: Undo may go on
            assertNull(h.latest())
        }
    }

    /** Finding 2 for interrupted copies: an incomplete one can't be restored, and the take stays. */
    @Test
    fun anIncompleteInterruptedCopyCantBeRestored() {
        val idea = idea().apply { perform(1) }
        history(idea).begin(idea.files, 5000)
        idea.perform(2)
        val next = history(idea)
        val change = next.reconcile(idea.files).single()
        val metaFile = File(change.dir, "meta.txt")
        metaFile.writeText(metaFile.readLines().filterNot { it.startsWith("take") }.joinToString("\n"))
        val listed = next.interrupted().single()
        assertTrue(listed.damaged)
        assertFalse(listed.hadTake)
        assertTrue(runCatching { next.restoreInterrupted(listed, idea.files) }.exceptionOrNull() is DamagedGeneration)
        idea.assertIsPerformance(2)
        assertEquals(1, next.interrupted().size) // still kept
    }

    /** Finding 3: an Undo that stopped partway keeps its generation and blocks recording until it is finished. */
    @Test
    fun aPartlyDoneUndoBlocksEverythingElseUntilFinished() {
        val idea = idea().apply { perform(1) }
        val io = FlakyIo()
        val h = history(idea, io)
        record(h, idea, 2)
        record(h, idea, 3)
        val g = h.latest()!!
        io.failRenameTo = { it == idea.take }
        repeat(2) { assertTrue(runCatching { h.restore(g, idea.files) }.exceptionOrNull() is IOException) }
        assertEquals("chart 2", idea.chart.readText()) // chords back, take not
        assertEquals(g.seq, h.unfinishedRestore()!!.seq)

        assertTrue(runCatching { h.begin(idea.files, 5000) }.exceptionOrNull() is HistoryUnavailable)
        assertTrue(runCatching { h.discard(g) }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { h.restore(h.generations().first(), idea.files) }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { h.finishRestore(g, idea.files) }.isFailure) // not complete: can't be declared done
        h.endSession() // the session ends: the history stays for the next session's reconcile
        assertTrue(File(rootOf(idea), "session-${h.sessionId}/g%06d".format(g.seq)).exists())
    }

    @Test
    fun aPartlyDoneUndoCanBeRetriedAndFinished() {
        val idea = idea().apply { perform(1) }
        val io = FlakyIo()
        val h = history(idea, io)
        record(h, idea, 2)
        val g = h.latest()!!
        io.failRenameTo = { it == idea.take }
        assertTrue(runCatching { h.restore(g, idea.files) }.isFailure)
        io.failRenameTo = null
        idea.cut = h.restore(g, idea.files)
        assertTrue(runCatching { h.finishRestore(g, idea.files.withCut(2000)) }.isFailure) // cut not saved yet
        h.finishRestore(g, idea.files)
        idea.assertIsPerformance(1)
        assertNull(h.unfinishedRestore())
        record(h, idea, 3) // recording possible again
    }

    /** Finding 4: a generation whose folder can't be removed is neither offered nor counted. */
    @Test
    fun aGenerationThatCantBeRemovedIsNotCounted() {
        val idea = idea().apply { perform(0) }
        val io = FlakyIo()
        val h = history(idea, io)
        io.failRenameTo = { it.name.endsWith(".del") }
        repeat(3) { h.begin(idea.files, 5000).abandon() } // cancelled while removal keeps failing
        assertTrue(h.generations().isEmpty())
        for (n in 1..5) record(h, idea, n)
        assertEquals(5, h.generations().size)
        record(h, idea, 6) // the oldest can't be removed either
        assertEquals(5, h.generations().size)
        undo(h, idea) // its folder can't be removed: still not offered again
        idea.assertIsPerformance(5)
        assertEquals(4, h.generations().size)
        assertTrue(h.followsFrom(h.latest()!!, idea.take))
        io.failRenameTo = null
        record(h, idea, 7) // removal retried
        val left = File(rootOf(idea), "session-${h.sessionId}").listFiles()!!.filter { it.name.startsWith("g") }
        assertEquals(h.generations().size, left.size)
        for (n in listOf(5, 4, 3, 2, 1)) { undo(h, idea); idea.assertIsPerformance(n) }
    }

    /** Finding 5: an interrupted copy is only used by the idea it belongs to, as it was listed. */
    @Test
    fun anInterruptedCopyIsOnlyUsedByItsOwnIdea() {
        val a = idea("a").apply { perform(1) }
        val b = Idea(File(a.dir.parentFile, "b").apply { mkdirs() }).apply { perform(7) }
        history(b).begin(b.files, 5000)
        b.perform(8)
        val hb = history(b)
        val change = hb.reconcile(b.files).single()
        val ha = history(a)
        assertTrue(runCatching { ha.restoreInterrupted(change, a.files) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { ha.finishInterrupted(change, a.files) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { ha.release(change) }.exceptionOrNull() is IllegalArgumentException)
        a.assertIsPerformance(1)
        assertEquals(1, hb.interrupted().size)

        // Swapped for something else since it was listed: refused too.
        File(change.dir, "meta.txt").writeText(File(change.dir, "meta.txt").readText().replace("cut 7000", "cut 1"))
        assertTrue(runCatching { hb.restoreInterrupted(change, b.files) }.exceptionOrNull() is IllegalArgumentException)
        b.assertIsPerformance(8)
    }

    /** Finding 6: a copy put back wrong never counts as restored, and the generation stays. */
    @Test
    fun aRestoredCopyIsCheckedBeforeItCounts() {
        val idea = idea().apply { perform(1) }
        val io = FlakyIo()
        val h = history(idea, io)
        record(h, idea, 2)
        val g = h.latest()!!
        io.corruptCopyTo = { it.name == "track1.wav.tmp" }
        repeat(2) { assertTrue(runCatching { h.restore(g, idea.files) }.isFailure) }
        idea.take.readBytes().let { assertEquals(4002, it.size) } // the take wasn't replaced by the bad copy
        assertTrue(runCatching { h.finishRestore(g, idea.files.withCut(1000)) }.isFailure)
        assertTrue(g.dir.exists())
        io.corruptCopyTo = null
        idea.cut = h.restore(g, idea.files)
        h.finishRestore(g, idea.files)
        idea.assertIsPerformance(1)
    }

    @Test
    fun aRolledBackOrInterruptedCopyIsCheckedBeforeItIsReleased() {
        val idea = idea().apply { perform(1) }
        val io = FlakyIo()
        val h = history(idea, io)
        val tx = h.begin(idea.files, 5000)
        idea.perform(2)
        io.corruptCopyTo = { it.name == "chords.txt.tmp" }
        assertTrue(runCatching { tx.rollBack(idea.files) }.isFailure)
        assertTrue(runCatching { tx.finishRollBack(idea.files.withCut(1000)) }.isFailure)
        assertTrue(pendingOf(idea).exists())
        io.corruptCopyTo = null
        idea.cut = tx.rollBack(idea.files)
        tx.finishRollBack(idea.files)
        idea.assertIsPerformance(1)

        history(idea).begin(idea.files, 5000)
        idea.perform(3)
        val next = history(idea, io)
        val change = next.reconcile(idea.files).single()
        io.corruptCopyTo = { it.name == "track1.wav.tmp" }
        assertTrue(runCatching { next.restoreInterrupted(change, idea.files) }.isFailure)
        assertTrue(runCatching { next.finishInterrupted(change, idea.files.withCut(1000)) }.isFailure)
        assertEquals(1, next.interrupted().size)
        io.corruptCopyTo = null
        idea.cut = next.restoreInterrupted(change, idea.files)
        next.finishInterrupted(change, idea.files)
        idea.assertIsPerformance(1)
        assertTrue(next.interrupted().isEmpty())
    }

    /** Finding 2 (markers): a marker naming nothing that exists never lets the unresolved session expire unprotected. */
    @Test
    fun aMarkerNamingNothingPreservesWhatItMightBeAbout() {
        val idea = idea().apply { perform(1) }
        val dead = history(idea)
        dead.begin(dead.let { idea.files }, 5000)
        idea.perform(2) // replaced, then the app died
        pendingOf(idea).writeText("replace ${dead.sessionId} 42\n") // damaged but parseable
        val next = history(idea)
        val found = next.reconcile(idea.files)
        assertEquals(listOf(InterruptedChange.Kind.UNKNOWN), found.map { it.kind })
        assertEquals(1000L, found[0].cutFrames)
        next.clearExpired(true)
        assertEquals(1, next.interrupted().size) // survives expiry
        idea.cut = next.restoreInterrupted(found[0], idea.files)
        next.finishInterrupted(found[0], idea.files)
        idea.assertIsPerformance(1)
    }

    @Test
    fun anUnreadableMarkerPreservesEveryExpiredGeneration() {
        val idea = idea().apply { perform(1) }
        val dead = history(idea)
        record(dead, idea, 2)
        dead.begin(idea.files, 5000)
        idea.perform(3)
        pendingOf(idea).writeText("??")
        val next = history(idea)
        assertEquals(2, next.reconcile(idea.files).count { it.kind == InterruptedChange.Kind.UNKNOWN })
        assertFalse(pendingOf(idea).exists())
        next.clearExpired(true)
        assertEquals(2, next.interrupted().size)
        record(next, idea, 4) // recording can go on
    }

    @Test
    fun aMarkerForAnotherSessionsGenerationIsNotTrustedBlindly() {
        val idea = idea().apply { perform(1) }
        val dead = history(idea)
        record(dead, idea, 2)
        File(dead.latest()!!.dir, "meta.txt").let { it.writeText(it.readText().replace("seq 1", "seq 9")) } // identity wrong
        markerOf(idea, dead.sessionId).writeText("restore ${dead.sessionId} 1\n")
        val next = history(idea)
        val found = next.reconcile(idea.files).single()
        assertTrue(found.damaged)
        assertTrue(runCatching { next.restoreInterrupted(found, idea.files) }.exceptionOrNull() is DamagedGeneration)
        idea.assertIsPerformance(2)
    }

    /** Finding 3: finishing must name the Undo that is under way. */
    @Test
    fun finishRestoreOnlyFinishesTheUndoUnderWay() {
        val idea = idea().apply { perform(1) }
        val h = history(idea)
        record(h, idea, 2)
        record(h, idea, 3)
        val older = h.generations().first()
        assertTrue(runCatching { h.finishRestore(older, idea.files) }.exceptionOrNull() is IllegalStateException)
        val g = h.latest()!!
        idea.cut = h.restore(g, idea.files)
        assertTrue(runCatching { h.finishRestore(older, idea.files) }.exceptionOrNull() is IllegalStateException)
        h.finishRestore(g, idea.files)
        idea.assertIsPerformance(2)
    }

    /** Finding 5: a handle that was used, removed or changed is refused. */
    @Test
    fun staleOrConsumedGenerationHandlesAreRefused() {
        val idea = idea().apply { perform(1) }
        val h = history(idea)
        record(h, idea, 2)
        record(h, idea, 3)
        val g = h.latest()!!
        idea.cut = h.restore(g, idea.files)
        h.finishRestore(g, idea.files)
        assertTrue(runCatching { h.restore(g, idea.files) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { h.discard(g) }.exceptionOrNull() is IllegalArgumentException)
        idea.assertIsPerformance(2)
        val older = h.latest()!!
        File(older.dir, "meta.txt").let { it.writeText(it.readText().replace("cut 1000", "cut 5")) }
        assertTrue(runCatching { h.restore(older, idea.files) }.exceptionOrNull() is IllegalArgumentException)
        idea.assertIsPerformance(2)
    }

    // ---------------------------------------------------------------- final recheck corrections (18 Dec)

    private fun replacedThenKilled(idea: Idea): RecordingHistory {
        val dead = history(idea)
        dead.begin(idea.files, 5000)
        idea.perform(2) // the new take is in; the app dies before commit
        return dead
    }

    private fun copiesOf(idea: Idea) = rootOf(idea).walk().count { it.name == "meta.txt" }

    /** G1-R1: a marker naming a session that isn't there can't let the real unresolved copy expire. */
    @Test
    fun aMarkerWithTheWrongSessionKeepsTheRealCopy() {
        val idea = idea().apply { perform(1) }
        replacedThenKilled(idea)
        pendingOf(idea).writeText("replace zzzzzz 1\n")
        val next = history(idea)
        assertEquals(listOf(InterruptedChange.Kind.UNKNOWN), next.reconcile(idea.files).map { it.kind })
        next.clearExpired(true)
        val change = next.interrupted().single()
        idea.cut = next.restoreInterrupted(change, idea.files)
        next.finishInterrupted(change, idea.files)
        idea.assertIsPerformance(1)
    }

    @Test
    fun aMarkerWithAnImpossibleSessionIdIsUnreadable() {
        for (bad in listOf("replace ../../x 1", "replace a/b 1", "replace abc 0", "restore abc -3", "replace  1")) {
            val idea = idea().apply { perform(1) }
            replacedThenKilled(idea)
            pendingOf(idea).writeText("$bad\n")
            val next = history(idea)
            assertEquals(bad, 1, next.reconcile(idea.files).size)
            next.clearExpired(true)
            assertEquals(bad, 1, copiesOf(idea))
            assertFalse(bad, File(idea.dir.parentFile, "x").exists())
        }
    }

    /** G1-R1: without any marker (lost or never written), an uncommitted copy is never cleared as expired history. */
    @Test
    fun anUncommittedCopyIsKeptWhenItsSessionExpires() {
        val idea = idea().apply { perform(1) }
        val dead = history(idea)
        record(dead, idea, 2) // committed history
        dead.begin(idea.files, 5000)
        idea.perform(3) // replaced, then the app dies
        pendingOf(idea).delete() // and the marker is lost
        val next = history(idea)
        assertTrue(next.reconcile(idea.files).isEmpty()) // nothing pending
        assertEquals(1, next.clearExpired(true))
        val kept = next.interrupted().single() // the uncommitted copy; committed history cleared
        assertEquals(InterruptedChange.Kind.UNKNOWN, kept.kind)
        idea.cut = next.restoreInterrupted(kept, idea.files)
        next.finishInterrupted(kept, idea.files)
        idea.assertIsPerformance(2)
    }

    /** G1-R1: a folder whose contents can't be read is never treated as empty. */
    @Test
    fun anUnreadableFolderIsNeverTakenToBeEmpty() {
        val idea = idea().apply { perform(1) }
        val dead = replacedThenKilled(idea)
        pendingOf(idea).writeText("??")
        val io = FlakyIo()
        val next = history(idea, io)
        val deadDir = File(rootOf(idea), "session-${dead.sessionId}")
        io.unreadableDirs = { it == deadDir }
        repeat(2) { assertTrue(runCatching { next.reconcile(idea.files) }.exceptionOrNull() is IOException) }
        assertTrue(pendingOf(idea).exists()) // the marker stays until it can be settled
        assertEquals(0, next.clearExpired(true))
        io.unreadableDirs = { it == rootOf(idea) }
        assertTrue(runCatching { next.reconcile(idea.files) }.exceptionOrNull() is IOException)
        assertEquals(0, next.clearExpired(true))
        assertTrue(deadDir.exists())
        io.unreadableDirs = null
        assertEquals(1, next.reconcile(idea.files).size) // retry succeeds: preserved, then the marker goes
        assertFalse(pendingOf(idea).exists())
        next.clearExpired(true) // and expiry afterwards can't reach it
        assertEquals(1, copiesOf(idea))
        val change = next.interrupted().single()
        idea.cut = next.restoreInterrupted(change, idea.files)
        next.finishInterrupted(change, idea.files)
        idea.assertIsPerformance(1)
    }

    @Test
    fun clearingSkipsASessionWhoseContentsCantBeRead() {
        val idea = idea().apply { perform(1) }
        val dead = replacedThenKilled(idea)
        pendingOf(idea).delete() // the marker is gone: only the folder itself can protect the copy
        val io = FlakyIo()
        val next = history(idea, io)
        val deadDir = File(rootOf(idea), "session-${dead.sessionId}")
        io.unreadableDirs = { it == deadDir }
        assertEquals(0, next.clearExpired(true))
        assertTrue(deadDir.exists())
        io.unreadableDirs = null
        assertEquals(1, next.clearExpired(true))
        assertEquals(1, next.interrupted().size)
        io.unreadableDirs = { it == File(rootOf(idea), "interrupted") }
        assertTrue(runCatching { next.interrupted() }.exceptionOrNull() is IOException) // never "none"
    }

    /** G1-R2: "take none" with a take in the copy is a contradiction: refused, nothing deleted. */
    @Test
    fun aContradictedNoTakeDescriptionCantDeleteTheTake() {
        val idea = idea().apply { perform(1) }
        val h = history(idea)
        record(h, idea, 2)
        val meta = File(h.latest()!!.dir, "meta.txt")
        meta.writeText(meta.readLines().map { if (it.startsWith("take ")) "take none" else it }.joinToString("\n"))
        val g = h.latest()!!
        assertTrue(g.damaged)
        assertFalse(g.hadTake)
        assertTrue(runCatching { h.restore(g, idea.files) }.exceptionOrNull() is DamagedGeneration)
        idea.assertIsPerformance(2)
    }

    @Test
    fun aContradictedAbsentDescriptionCantDeleteTheChords() {
        for (line in listOf("absent chords.txt", "absent chords_meta.txt")) {
            val idea = idea().apply { perform(1) }
            val h = history(idea)
            record(h, idea, 2)
            val meta = File(h.latest()!!.dir, "meta.txt")
            val name = line.removePrefix("absent ")
            meta.writeText(meta.readLines().map { if (it.startsWith("file ") && it.endsWith(" $name")) line else it }.joinToString("\n"))
            assertTrue(line, h.latest()!!.damaged)
            assertTrue(line, runCatching { h.restore(h.latest()!!, idea.files) }.exceptionOrNull() is DamagedGeneration)
            idea.assertIsPerformance(2)
        }
    }

    @Test
    fun contradictoryOrMalformedDescriptionsAreDamaged() {
        val idea = idea().apply { perform(1) }
        val h = history(idea)
        record(h, idea, 2)
        val meta = File(h.latest()!!.dir, "meta.txt")
        val good = meta.readText()
        val fileLine = good.lines().first { it.startsWith("file ") && it.endsWith(" chords.txt") }
        val variants = listOf(
            good.replace("end\n", "$fileLine\nend\n"),                       // the same file twice
            good.replace("end\n", "absent chords.txt\nend\n"),               // copied and absent
            good.replace("end\n", "absent ../track1.wav\nend\n"),            // not a file of the copy
            good.replace("end\n", "absent take.wav\nend\n"),                 // the take named as a chord file
            good.replace(fileLine, fileLine.replace(" chords.txt", " a/chords.txt")),
            good.lines().joinToString("\n") { if (it.startsWith("take ")) "take none extra" else it },
        )
        for (v in variants) {
            meta.writeText(v)
            val g = h.latest()!!
            assertTrue(v, g.damaged)
            assertTrue(v, runCatching { h.restore(g, idea.files) }.exceptionOrNull() is DamagedGeneration)
            idea.assertIsPerformance(2)
        }
        meta.writeText(good)
        undo(h, idea)
        idea.assertIsPerformance(1)
    }

    /** G1-R2 at reconcile: a contradicted copy is never judged identical and deleted. */
    @Test
    fun aContradictedCopyIsNotDeletedAsIdentical() {
        val idea = idea().apply { perform(1) }
        val dead = history(idea)
        dead.begin(idea.files, 5000)
        idea.take.delete() // now: no take
        val meta = File(File(rootOf(idea), "session-${dead.sessionId}/g000001"), "meta.txt")
        meta.writeText(meta.readLines().map { if (it.startsWith("take ")) "take none" else it }.joinToString("\n"))
        val next = history(idea)
        val kept = next.reconcile(idea.files).single()
        assertTrue(kept.damaged)
        next.clearExpired(true)
        assertEquals(1, copiesOf(idea))
        assertTrue(File(kept.dir, "take.wav").exists())
        // Freshly listed and restored: refused before anything changes.
        idea.perform(5)
        val listed = next.interrupted().single()
        assertTrue(runCatching { next.restoreInterrupted(listed, idea.files) }.exceptionOrNull() is DamagedGeneration)
        assertTrue(runCatching { next.finishInterrupted(listed, idea.files.withCut(1000)) }.isFailure)
        idea.assertIsPerformance(5)
        assertTrue(File(listed.dir, "take.wav").exists())
    }

    @Test
    fun aContradictedInterruptedCopyCantDeleteTheChords() {
        val idea = idea().apply { perform(1) }
        replacedThenKilled(idea)
        val next = history(idea)
        val change = next.reconcile(idea.files).single()
        val meta = File(change.dir, "meta.txt")
        meta.writeText(meta.readLines().map { if (it.startsWith("file ") && it.endsWith(" chords.txt")) "absent chords.txt" else it }.joinToString("\n"))
        val listed = next.interrupted().single()
        assertTrue(listed.damaged)
        assertTrue(runCatching { next.restoreInterrupted(listed, idea.files) }.exceptionOrNull() is DamagedGeneration)
        idea.assertIsPerformance(2)
        assertTrue(File(listed.dir, "chords.txt").exists())
    }

    // ---------------------------------------------------------------- identity and commit bookkeeping (18 Dec)

    /** A dead session B with ordinary history, and a dead session A whose Undo of a committed generation stopped halfway. */
    private fun twoSessionsWithInterruptedUndo(idea: Idea): Pair<RecordingHistory, RecordingHistory> {
        val b = history(idea)
        record(b, idea, 2) // B: generation 1 = performance 1; B dies
        val io = FlakyIo()
        val a = history(idea, io)
        record(a, idea, 3) // A: generation 1 = performance 2 (committed)
        io.killOnRenameTo = { it == idea.take }
        assertTrue(runCatching { a.restore(a.latest()!!, idea.files) }.exceptionOrNull() is Killed)
        assertEquals("chart 2", idea.chart.readText()) // chords back to 2, take still 3: A dies
        return a to b
    }

    private fun holdsPerformance(dir: File, n: Int) =
        File(dir, "take.wav").let { it.isFile && it.readBytes().contentEquals(ByteArray(4000 + n) { i -> (i * 31 + n).toByte() }) }

    private fun copiesOfPerformance(idea: Idea, n: Int) =
        rootOf(idea).walk().filter { it.isDirectory && it.name.matches(Regex(".*g\\d{6}")) }.count { holdsPerformance(it, n) }

    /** Correction 1: the marker's text names another existing session; the Undo's copy is kept through expiry. */
    @Test
    fun anInterruptedUndoWhoseMarkerNamesAnotherExistingSessionIsKept() {
        val idea = idea().apply { perform(1) }
        val (a, b) = twoSessionsWithInterruptedUndo(idea)
        val marker = markerOf(idea, a.sessionId)
        assertEquals("restore ${a.sessionId} 1", marker.readText().trim())
        marker.writeText("restore ${b.sessionId} 1\n") // corrupted into B's valid id, B's generation 1 exists

        val io = FlakyIo()
        val next = history(idea, io)
        val aDir = File(rootOf(idea), "session-${a.sessionId}")
        io.unreadableDirs = { it == aDir }
        repeat(2) {
            assertTrue(runCatching { next.reconcile(idea.files) }.exceptionOrNull() is IOException) // retried, never cleared
            next.clearExpired(true)
            assertTrue(marker.exists())
            assertEquals(1, copiesOfPerformance(idea, 2))
        }
        io.unreadableDirs = null
        val found = next.reconcile(idea.files)
        assertFalse(marker.exists())
        assertEquals(1, next.clearExpired(true)) // B's ordinary history expires; A's copies were moved aside first
        assertFalse(File(rootOf(idea), "session-${b.sessionId}").exists())
        assertEquals(1, copiesOfPerformance(idea, 2))
        assertEquals(0, copiesOfPerformance(idea, 1)) // B's ordinary copy was disposable history
        val undo = next.interrupted().single { holdsPerformance(it.dir, 2) }
        assertTrue(found.any { it.dir == undo.dir })
        idea.cut = next.restoreInterrupted(undo, idea.files) // finish the Undo
        next.finishInterrupted(undo, idea.files)
        idea.assertIsPerformance(2)
    }

    /** Correction 1: a marker that names the right session but the wrong generation of an unfinished Undo. */
    @Test
    fun anInterruptedUndoWhoseMarkerNamesTheWrongGenerationKeepsTheSession() {
        for (wrongSeq in listOf(1, 7)) {
            val idea = idea().apply { perform(1) }
            val io = FlakyIo()
            val a = history(idea, io)
            record(a, idea, 2) // generation 1 = performance 1
            record(a, idea, 3) // generation 2 = performance 2
            io.killOnRenameTo = { it == idea.take }
            runCatching { a.restore(a.latest()!!, idea.files) } // Undo of generation 2 stops halfway
            markerOf(idea, a.sessionId).writeText("restore ${a.sessionId} $wrongSeq\n")
            val next = history(idea)
            next.reconcile(idea.files)
            next.clearExpired(true)
            assertEquals("seq $wrongSeq", 1, copiesOfPerformance(idea, 2))
            assertEquals("seq $wrongSeq", 1, copiesOfPerformance(idea, 1))
            val undo = next.interrupted().single { holdsPerformance(it.dir, 2) }
            idea.cut = next.restoreInterrupted(undo, idea.files)
            next.finishInterrupted(undo, idea.files)
            idea.assertIsPerformance(2)
        }
    }

    /** Correction 2: the sixth commit succeeds even if housekeeping can't read the folder. */
    @Test
    fun aSixthCommitWhoseHousekeepingFailsIsStillCommittedAndHistoryStaysFive() {
        val idea = idea().apply { perform(0) }
        val io = FlakyIo()
        val h = history(idea, io)
        for (n in 1..5) record(h, idea, n)
        val sessionDir = File(rootOf(idea), "session-${h.sessionId}")
        val tx = h.begin(idea.files, 5000)
        idea.perform(6)
        io.unreadableDirs = { it == sessionDir }
        io.failRenameTo = { it.name.endsWith(".del") } // and its folder can't be removed either
        val committed = tx.commit(idea.take) // must not throw: the replacement is in
        assertEquals(6, committed.seq)
        assertTrue(h.housekeepingPending())
        assertFalse(pendingOf(idea).exists())
        // History needs no listing: five, the oldest displaced at the commit, even while the folder can't be read.
        assertEquals(listOf(2, 3, 4, 5, 6), h.generations().map { it.seq })
        assertTrue(File(sessionDir, "g000001").isDirectory) // kept on disk for now
        assertTrue(runCatching { tx.abandon() }.exceptionOrNull() is IllegalStateException) // it's committed
        io.unreadableDirs = null
        io.failRenameTo = null

        assertEquals(listOf(2, 3, 4, 5, 6), h.generations().map { it.seq })
        assertTrue(h.followsFrom(h.latest()!!, idea.take))
        for (n in 5 downTo 1) {
            undo(h, idea)
            idea.assertIsPerformance(n)
        }
        assertTrue(h.generations().isEmpty())
        assertFalse(File(sessionDir, "g000001").exists()) // deferred clean-up done
        assertFalse(h.housekeepingPending())
    }

    @Test
    fun deferredHousekeepingIsRetriedAndNeverCostsGenuineHistory() {
        val idea = idea().apply { perform(0) }
        val io = FlakyIo()
        val h = history(idea, io)
        for (n in 1..5) record(h, idea, n)
        val sessionDir = File(rootOf(idea), "session-${h.sessionId}")
        repeat(2) { i ->
            val tx = h.begin(idea.files, 5000)
            idea.perform(6 + i)
            io.unreadableDirs = { it == sessionDir }
            tx.commit(idea.take)
            io.unreadableDirs = null
        }
        assertEquals(listOf(3, 4, 5, 6, 7), h.generations().map { it.seq })
        record(h, idea, 8) // a commit with working housekeeping removes the deferred folders
        assertEquals(listOf(4, 5, 6, 7, 8), h.generations().map { it.seq })
        assertEquals(5, sessionDir.listFiles()!!.count { it.name.matches(Regex("g\\d{6}")) })
        assertFalse(h.housekeepingPending())

        // A later session: the extra folder of a session that died before its clean-up is ordinary expired history.
        val dead = history(idea, io)
        for (n in 9..14) record(dead, idea, n)
        val deadDir = File(rootOf(idea), "session-${dead.sessionId}")
        val tx = dead.begin(idea.files, 5000)
        idea.perform(15)
        io.unreadableDirs = { it == deadDir }
        tx.commit(idea.take)
        io.unreadableDirs = null
        val next = history(idea)
        assertTrue(next.reconcile(idea.files).isEmpty())
        next.clearExpired(true)
        assertTrue(next.interrupted().isEmpty())
        idea.assertIsPerformance(15)
    }

    // ---------------------------------------------------------------- storage-contract corrections (18 Dec, b730fa2 recheck)

    /** B: Undo straight from commit()'s handle, with no listing in between, never brings back the displaced generation. */
    @Test
    fun aDisplacedGenerationNeverComesBackWhateverTheOrderOfCalls() {
        val idea = idea().apply { perform(0) }
        val io = FlakyIo()
        val h = history(idea, io)
        val first = record(h, idea, 1) // generation 1 = performance 0
        for (n in 2..5) record(h, idea, n)
        val sessionDir = File(rootOf(idea), "session-${h.sessionId}")
        val tx = h.begin(idea.files, 5000)
        idea.perform(6)
        io.unreadableDirs = { it == sessionDir }
        io.failRenameTo = { it.name.endsWith(".del") } // eviction can't remove generation 1's folder
        val g6 = tx.commit(idea.take)
        idea.cut = h.restore(g6, idea.files) // Undo at once with the returned handle
        h.finishRestore(g6, idea.files)
        idea.assertIsPerformance(5)
        io.unreadableDirs = null
        assertEquals(listOf(2, 3, 4, 5), h.generations().map { it.seq })
        assertTrue(File(sessionDir, "g000001").isDirectory) // physically retained, logically gone
        assertFalse(h.followsFrom(first, idea.take))
        assertTrue(runCatching { h.restore(first, idea.files) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { h.discard(first) }.exceptionOrNull() is IllegalArgumentException)
        for (n in 4 downTo 1) { undo(h, idea); idea.assertIsPerformance(n) }
        assertNull(h.latest()) // four Undos after the sixth's: five in all, never six
        idea.assertIsPerformance(1)
        io.failRenameTo = null
        record(h, idea, 9) // deferred clean-up done on the next commit
        assertFalse(File(sessionDir, "g000001").exists())
        assertEquals(listOf(7), h.generations().map { it.seq })
        assertFalse(h.housekeepingPending())
    }

    @Test
    fun theHistoryIsTheSameHoweverOftenItIsAskedFor() {
        val idea = idea().apply { perform(0) }
        val io = FlakyIo().apply { failRenameTo = { it.name.endsWith(".del") } }
        val h = history(idea, io)
        for (n in 1..8) record(h, idea, n)
        repeat(3) { assertEquals(listOf(4, 5, 6, 7, 8), h.generations().map { it.seq }) }
        undo(h, idea)
        repeat(3) { assertEquals(listOf(4, 5, 6, 7), h.generations().map { it.seq }) }
        // A new session (the app restarted) never inherits these folders as history.
        val next = history(idea)
        assertTrue(next.generations().isEmpty())
    }

    /** A: a preservation that moved generation 1 and then stopped is carried on, never taken as finished. */
    @Test
    fun aPreservationCutShortIsCarriedOnUntilEveryGenerationIsKept() {
        for (stop in listOf("fail", "kill")) {
            val idea = idea().apply { perform(1) }
            val io = FlakyIo()
            val a = history(idea, io)
            record(a, idea, 2) // generation 1 = performance 1
            record(a, idea, 3) // generation 2 = performance 2
            io.killOnRenameTo = { it == idea.take }
            runCatching { a.restore(a.latest()!!, idea.files) } // the Undo of generation 2 stops halfway
            val marker = markerOf(idea, a.sessionId)
            marker.writeText("restore ${a.sessionId} 1\n") // names generation 1

            val io2 = FlakyIo()
            if (stop == "fail") io2.failRenameTo = { it.name.endsWith("-g000002") } else io2.killOnRenameTo = { it.name.endsWith("-g000002") }
            val first = history(idea, io2)
            repeat(2) {
                val e = runCatching { first.reconcile(idea.files) }.exceptionOrNull()
                assertTrue("$stop: $e", e is IOException || e is Killed)
                assertTrue(stop, marker.exists())
                assertEquals(stop, 1, copiesOfPerformance(idea, 2))
                if (stop == "fail") first.clearExpired(true) // expiry in between: the marked folder stays
            }
            assertTrue(stop, File(rootOf(idea), "session-${a.sessionId}/g000002").isDirectory)

            val next = history(idea) // reopened
            next.reconcile(idea.files)
            assertFalse(stop, marker.exists())
            next.clearExpired(true)
            assertEquals(stop, 1, copiesOfPerformance(idea, 2))
            assertEquals(stop, 1, copiesOfPerformance(idea, 1))
            val undo = next.interrupted().single { holdsPerformance(it.dir, 2) }
            idea.cut = next.restoreInterrupted(undo, idea.files)
            next.finishInterrupted(undo, idea.files)
            idea.assertIsPerformance(2)
        }
    }

    @Test
    fun aPreservationWhoseMarkerCantBeRewrittenChangesNothing() {
        val idea = idea().apply { perform(1) }
        val io = FlakyIo()
        val a = history(idea, io)
        record(a, idea, 2)
        record(a, idea, 3)
        io.killOnRenameTo = { it == idea.take }
        runCatching { a.restore(a.latest()!!, idea.files) }
        markerOf(idea, a.sessionId).writeText("restore zzz 2\n") // wrong session: preserve all
        val io2 = FlakyIo().apply { failWriteNamed = "pending" }
        val first = history(idea, io2)
        assertTrue(runCatching { first.reconcile(idea.files) }.exceptionOrNull() is IOException)
        assertEquals("restore zzz 2", markerOf(idea, a.sessionId).readText().trim()) // untouched
        assertEquals(2, File(rootOf(idea), "session-${a.sessionId}").listFiles()!!.count { it.name.startsWith("g") })
        val next = history(idea)
        assertEquals(2, next.reconcile(idea.files).size)
        next.clearExpired(true)
        assertEquals(1, copiesOfPerformance(idea, 2))
    }
}
