package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * R01-D, round 2: Undo of added bars puts the bass that followed the chords back as part of the same checked Undo,
 * through the real chord and note files. "Reopening" reads those files back the way the app does when an idea is
 * opened ([ChordStore.loadMeta], [HumTextFiles.loadNotes], then [BassLink.settle] and [BassLink.migrate] as in
 * loadChords) and asks [BassLink.follows], which is what the screen and every chord change go by.
 */
class BassUndoTest {
    private val dir: File = Files.createTempDirectory("bass-undo").toFile()
    private val chords = ChordStore(dir)
    private val hum = HumTextFiles(File(dir, "hum2.txt"), File(dir, "notes2.txt"))
    private val part = 2
    private val partId = 77L

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun note(start: Double, midi: Int) = PlayedNote(start, start + 0.5, midi)
    private val original = listOf(note(0.0, 36), note(0.5, 43), note(1.0, 36))
    private val extended = original + listOf(note(1.5, 38), note(2.0, 45))
    private fun meta(written: List<PlayedNote>) = ChordMeta(bassPart = part, detectedAt = 5L, written = written, bassPartId = partId)
    private val chart8 = ChordChart.fromDetected(DetectedChords(List(32) { Chord(0, ChordQuality.Major) }, 0, false), 4, 120)
    private val chart12 = ChordChart.fromDetected(DetectedChords(List(48) { Chord(0, ChordQuality.Major) }, 0, false), 4, 120)

    /** On disk after bars were added: the bass extended with them, and the chart's memory of it. */
    private fun afterContinuation() {
        chords.saveChart(chart12)
        chords.saveMeta(meta(extended))
        hum.saveNotes(extended)
    }

    /** The idea opened again from what is on disk: is the bass still linked to the chords? */
    private fun reopen(): Pair<List<PlayedNote>?, Boolean> {
        val notes = hum.loadNotes()
        val parts = listOf(PartIdentity(part, partId, notes ?: emptyList()))
        val m = BassLink.migrate(BassLink.settle(chords.loadMeta(), parts), parts)
        return notes to BassLink.follows(m, parts)
    }

    /** The Undo's persist step as the app runs it (RiffleyViewModel.undo, RestoreTake). */
    private fun persist(plan: BassUndo, failNotes: Boolean = false, failFinalMeta: Boolean = false) = BassContinuation.persist(
        plan, meta(original),
        writeChords = { m -> chords.saveChart(chart8); chords.saveMeta(m) },
        saveNotes = { p, n ->
            assertEquals(part, p)
            if (failNotes) throw IOException("storage full")
            hum.saveNotes(n)
        },
        saveMeta = { m -> if (failFinalMeta) throw IOException("storage full") else chords.saveMeta(m) },
    )

    private fun planNow(busy: Boolean = false, plays: List<PlayedNote> = extended, id: Long = partId) =
        BassContinuation.undoPlan(FollowingBass(partId, original), extended, listOf(PartIdentity(part, id, plays))) { busy }

    @Test
    fun successfulRestorationPutsTheBassBackAndKeepsItLinkedAfterReopening() {
        afterContinuation()
        val plan = planNow()
        assertEquals(BassUndo.Restore(part, original, extended), plan)
        persist(plan)
        val (notes, follows) = reopen()
        assertEquals(original, notes)
        assertTrue(follows)
        assertEquals(meta(original), chords.loadMeta()) // nothing pending left on disk
        assertEquals(chart8, chords.loadChart())
    }

    @Test
    fun aFailedNoteWriteLeavesTheSavedBassLinkedAndTheUndoCanBeTriedAgain() {
        afterContinuation()
        val plan = planNow()
        try {
            persist(plan, failNotes = true)
            fail("the Undo must not finish")
        } catch (e: IOException) {
            // The Undo reports failure (the app offers it again; the backups are kept).
        }
        // Reopened now: the notes are still the extended ones, and the memory accepts them, so the bass still follows.
        val (notes, follows) = reopen()
        assertEquals(extended, notes)
        assertTrue(follows)
        // Before: the memory went back without the notes, so the saved bass no longer matched what it remembered.
        val candidateMeta = meta(original)
        assertFalse(BassLink.follows(candidateMeta, listOf(PartIdentity(part, partId, extended))))
    }

    @Test
    fun retryAfterAFailureFinishesTheRestoration() {
        afterContinuation()
        val plan = planNow()
        runCatching { persist(plan, failNotes = true) }
        // Undo again: the plan is worked out the same way (the app's memory and the track are as before).
        val again = planNow()
        assertEquals(plan, again)
        persist(again)
        val (notes, follows) = reopen()
        assertEquals(original, notes)
        assertTrue(follows)
    }

    @Test
    fun stoppingAfterAnyStepLeavesTheBassLinked() {
        // Each prefix of the Undo's writes, as if the app closed (or a write failed) right after it.
        for (stopAfter in 0..3) {
            afterContinuation()
            val plan = planNow() as BassUndo.Restore
            val after = BassContinuation.metaAfterUndo(plan, meta(original))
            if (stopAfter >= 1) { chords.saveChart(chart8); chords.saveMeta(after.copy(pendingWritten = plan.replaced)) }
            if (stopAfter >= 2) hum.saveNotes(plan.notes)
            if (stopAfter >= 3) chords.saveMeta(after)
            val (notes, follows) = reopen()
            assertTrue("stopped after step $stopAfter", follows)
            assertEquals(if (stopAfter >= 2) original else extended, notes)
        }
        // A failure in the last step alone: the notes are back and still linked.
        afterContinuation()
        runCatching { persist(planNow(), failFinalMeta = true) }
        assertEquals(original to true, reopen())
    }

    @Test
    fun aBusyOrUnsavedBassMakesTheWholeUndoWait() {
        // Busy covers a new hum saving, being analysed, or held unsaved after a failed save (AnalysisHold.trackBusy).
        assertEquals(BassUndo.Wait, planNow(busy = true))
        assertTrue(AnalysisHold.trackBusy(part, emptyList(), PendingTakes(), UnsavedTakes().withFailed(Slots.raw(part))))
        assertTrue(AnalysisHold.trackBusy(part, listOf(part), PendingTakes(), UnsavedTakes()))
        // Waiting changes nothing on disk.
        afterContinuation()
        assertEquals(extended to true, reopen())
    }

    @Test
    fun anIndependentlyEditedOrReplacedBassIsLeftAlone() {
        val edited = extended.dropLast(1) + note(2.0, 47)
        assertEquals(BassUndo.Leave, planNow(plays = edited))
        assertEquals(BassUndo.Leave, planNow(id = 5L)) // another track in that slot
        assertEquals(BassUndo.Leave, BassContinuation.undoPlan(null, extended, listOf(PartIdentity(part, partId, extended))) { false })
        // The Undo then writes only the chart's memory; the player's notes stay as they are on disk.
        chords.saveMeta(meta(extended))
        hum.saveNotes(edited)
        persist(BassUndo.Leave)
        val (notes, follows) = reopen()
        assertEquals(edited, notes)
        assertFalse(follows) // the player's own bass: no longer the written one
    }

    @Test
    fun anUnchangedGeneratedBassKeepsItsLink() {
        afterContinuation()
        persist(planNow())
        val m = chords.loadMeta()
        val parts = listOf(PartIdentity(part, partId, hum.loadNotes()!!))
        assertTrue(BassLink.follows(m, parts))
        // And the next continuation remembers it again as the bass that follows.
        assertEquals(FollowingBass(partId, original), BassContinuation.before(m, parts))
    }

    @Test
    fun thePendingNotesAreSkippedByOlderVersionsAndNeverKeptInMemory() {
        val withPending = meta(original).copy(pendingWritten = extended)
        val text = ChordMeta.encode(withPending)
        assertEquals(withPending, ChordMeta.decode(text))
        // An older version's reader: only "start end midi" lines.
        val older = text.lines().drop(1).filter { it.split(" ").size == 3 }
        assertEquals(original.size, older.size)
        // A memory without pending notes is saved exactly as before.
        assertEquals("2 RootFifth 5 77\n0.0 0.5 36\n0.5 1.0 43\n1.0 1.5 36", ChordMeta.encode(meta(original)))
        // Settled on reading: whichever the track plays.
        val p = listOf(PartIdentity(part, partId, extended))
        assertEquals(meta(extended), BassLink.settle(withPending, p))
        assertEquals(meta(original), BassLink.settle(withPending, listOf(PartIdentity(part, partId, original))))
        assertNull(BassLink.settle(withPending, listOf(PartIdentity(part, partId, emptyList()))).pendingWritten.firstOrNull())
    }
}
