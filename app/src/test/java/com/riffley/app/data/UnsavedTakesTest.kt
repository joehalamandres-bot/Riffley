package com.riffley.app.data

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A new recording whose save failed exists only in the engine (#60 review,
 * finding 2). It is protected until saved or discarded: nothing may replace,
 * cut, edit or restore over it, or leave the idea. The warning says so and never
 * promises that Undo brings it back. The same holds for a first-ever take
 * (nothing saved before it) and a replacement (the old take still on disk).
 */
class UnsavedTakesTest {
    private val guitar = Slots.GUITAR
    private val hum0 = Slots.raw(0)
    private val hum2 = Slots.raw(2)

    @Test
    fun nothingUnsavedBlocksNothing() {
        val u = UnsavedTakes()
        assertFalse(u.any)
        assertTrue(u.mayRecord() && u.mayDeleteTake() && u.mayDeletePart(0) && u.mayEditBars())
        assertTrue(u.mayCut() && u.mayLeaveIdea() && u.mayUndo(guitarAudio = true, parts = Slots.parts.toSet()))
        assertNull(u.warning { "melody" })
        assertTrue(u.tracks.isEmpty())
    }

    @Test
    fun aFailedGuitarSaveIsProtected() {
        val u = UnsavedTakes().withFailed(guitar)
        assertTrue(u.guitar && u.holds(guitar) && !u.holds(hum0))
        assertFalse(u.mayRecord()) // a new take would replace it; bars would join the older saved take
        assertFalse(u.mayDeleteTake())
        assertFalse(u.mayEditBars())
        assertFalse(u.mayCut())
        assertFalse(u.mayLeaveIdea())
        assertFalse(u.mayUndo(guitarAudio = true, parts = emptySet())) // Undo new take, cut, bar edit
        assertFalse(u.mayUndo(guitarAudio = true, parts = Slots.parts.toSet()))
        // Hums and note or chord edits don't touch it.
        assertTrue(u.mayDeletePart(0))
        assertTrue(u.mayUndo(guitarAudio = false, parts = setOf(0)))
        assertTrue(u.mayUndo(guitarAudio = false, parts = emptySet()))
        assertEquals(listOf(guitar), u.tracks)
    }

    @Test
    fun aFailedHumSaveIsProtected() {
        val u = UnsavedTakes().withFailed(hum2)
        assertTrue(u.holds(hum2) && !u.holds(hum0) && !u.guitar)
        assertFalse(u.mayRecord())
        assertFalse(u.mayDeletePart(2))
        assertTrue(u.mayDeletePart(0))
        assertTrue(u.mayDeleteTake())
        assertFalse(u.mayEditBars())
        assertFalse(u.mayLeaveIdea())
        assertFalse(u.mayUndo(guitarAudio = false, parts = setOf(2))) // Undo new hum on that track
        assertFalse(u.mayUndo(guitarAudio = true, parts = Slots.parts.toSet())) // bar edit undo: every track
        assertTrue(u.mayUndo(guitarAudio = true, parts = emptySet()))
        assertTrue(u.mayCut())
        assertEquals(listOf(hum2), u.tracks)
    }

    @Test
    fun savedOrDiscardedLetsGo() {
        val u = UnsavedTakes().withFailed(guitar).withFailed(hum0)
        assertEquals(listOf(guitar, hum0), u.tracks)
        assertFalse(u.without(guitar).guitar)
        assertTrue(u.without(guitar).any)
        assertFalse(u.without(guitar).without(hum0).any)
        // A slot that is neither the guitar nor a hum changes nothing.
        assertEquals(UnsavedTakes(), UnsavedTakes().withFailed(Slots.DRUMS))
    }

    @Test
    fun theWarningSaysWhatToDoAndNeverPromisesUndo() {
        val names = mapOf(0 to "melody", 2 to "piano")
        val texts = listOf(
            UnsavedTakes(guitar = true),
            UnsavedTakes(parts = setOf(2)),
            UnsavedTakes(guitar = true, parts = setOf(0)),
        ).map { it.warning { p -> names.getValue(p) }!! }
        assertTrue(texts[0].startsWith("Your new guitar take isn't saved"))
        assertTrue(texts[1].startsWith("Your new piano hum isn't saved"))
        assertTrue(texts[2].startsWith("Your new recordings aren't saved"))
        for (t in texts + UnsavedTakes.BLOCKED) {
            assertFalse(t, t.contains("Undo"))
            assertTrue(t, t.contains("Save"))
        }
        for (t in texts) assertTrue(t.contains("until Riffley closes"))
    }

    // ---- Discard ----

    private class Engine {
        val takes = HashMap<Int, String>()
        val refs = HashMap<Int, String>()
        val ops = DiscardOps(
            loadWhole = { t, path -> read(path)?.let { takes[t] = it; true } ?: false },
            loadReferenceWhole = { t, path -> read(path)?.let { refs[t] = it; true } ?: false },
            clearReference = { t -> refs.remove(t) },
            clear = { t -> takes.remove(t); refs.remove(t) },
        )
        /** A file counts as readable whole unless it says "damaged". */
        private fun read(path: String): String? = File(path).readText().takeIf { it != "damaged" }
    }

    private fun tmp(): File = Files.createTempDirectory("unsaved").toFile()

    @Test
    fun discardingAReplacementBringsBackTheSavedTake() {
        val dir = tmp()
        val file = File(dir, "track0.wav").apply { writeText("A") }
        val e = Engine().apply { takes[guitar] = "B" }
        assertEquals(DiscardResult.Discarded, UnsavedDiscard.run(guitar, file, null, e.ops))
        assertEquals("A", e.takes[guitar])
        assertEquals("A", file.readText()) // no file is touched
    }

    @Test
    fun discardingAFirstEverTakeLeavesNone() {
        val dir = tmp()
        val e = Engine().apply { takes[guitar] = "B" }
        assertEquals(DiscardResult.Discarded, UnsavedDiscard.run(guitar, File(dir, "track0.wav"), null, e.ops))
        assertNull(e.takes[guitar])
        assertFalse(File(dir, "track0.wav").exists())
    }

    @Test
    fun aDamagedSavedTakeDiscardsNothing() {
        val dir = tmp()
        val file = File(dir, "track0.wav").apply { writeText("damaged") }
        val e = Engine().apply { takes[guitar] = "B" }
        assertEquals(DiscardResult.NotDiscarded, UnsavedDiscard.run(guitar, file, null, e.ops))
        assertEquals("B", e.takes[guitar]) // still there, still protected
    }

    @Test
    fun discardingAHumBringsBackWhatPlayedUnderIt() {
        val dir = tmp()
        val file = File(dir, "track3.wav").apply { writeText("humA") }
        val ref = File(dir, "track3_ref.wav").apply { writeText("refA") }
        val e = Engine().apply { takes[hum0] = "humB"; refs[hum0] = "refB" }
        assertEquals(DiscardResult.Discarded, UnsavedDiscard.run(hum0, file, ref, e.ops))
        assertEquals("humA", e.takes[hum0])
        assertEquals("refA", e.refs[hum0])
    }

    @Test
    fun discardingAFirstEverHumClearsItsTrack() {
        val dir = tmp()
        val e = Engine().apply { takes[hum0] = "humB"; refs[hum0] = "refB" }
        val result = UnsavedDiscard.run(hum0, File(dir, "track3.wav"), File(dir, "track3_ref.wav"), e.ops)
        assertEquals(DiscardResult.Discarded, result)
        assertNull(e.takes[hum0])
        assertNull(e.refs[hum0])
    }

    @Test
    fun anUnreadableSavedBackingIsNeverReplacedByTheDiscardedOne() {
        val dir = tmp()
        val file = File(dir, "track3.wav").apply { writeText("humA") }
        val ref = File(dir, "track3_ref.wav").apply { writeText("damaged") }
        val e = Engine().apply { takes[hum0] = "humB"; refs[hum0] = "refB" }
        assertEquals(DiscardResult.DiscardedWithoutReference, UnsavedDiscard.run(hum0, file, ref, e.ops))
        assertEquals("humA", e.takes[hum0])
        assertNull(e.refs[hum0]) // the discarded hum's backing is gone, not left with hum A
        assertEquals("damaged", ref.readText()) // no file touched
    }

    @Test
    fun aMissingSavedBackingLeavesNone() {
        // A replacement hum whose saved hum has no backing file (an older idea, or one lost).
        val dir = tmp()
        val file = File(dir, "track3.wav").apply { writeText("humA") }
        val e = Engine().apply { takes[hum0] = "humB"; refs[hum0] = "refB" }
        assertEquals(DiscardResult.DiscardedWithoutReference, UnsavedDiscard.run(hum0, file, File(dir, "track3_ref.wav"), e.ops))
        assertEquals("humA", e.takes[hum0])
        assertNull(e.refs[hum0])
    }

    @Test
    fun aDamagedSavedHumKeepsTheUnsavedHumAndItsBacking() {
        val dir = tmp()
        val file = File(dir, "track3.wav").apply { writeText("damaged") }
        val ref = File(dir, "track3_ref.wav").apply { writeText("refA") }
        val e = Engine().apply { takes[hum0] = "humB"; refs[hum0] = "refB" }
        assertEquals(DiscardResult.NotDiscarded, UnsavedDiscard.run(hum0, file, ref, e.ops))
        assertEquals("humB", e.takes[hum0])
        assertEquals("refB", e.refs[hum0])
    }

    // ---- an unsaved hum keeps its track (#63 review, correction 1) ----

    @Test
    fun anUnsavedFirstHumKeepsItsTrackAndSlot() {
        // Track 2 was added for this hum: nothing of it was ever saved (no notes, no analysis).
        val u = UnsavedTakes().withFailed(hum2)
        assertTrue(u.reserves(2))
        assertFalse(u.mayRemovePart(2)) // not removable as an empty track, nor dropped by an Undo
        assertTrue(u.mayRemovePart(0))
        // A new track never gets slot 2, even if the track list lost it.
        assertEquals(setOf(0, 1, 2), u.slotsInUse(listOf(0, 1)))
        assertEquals(3, Parts.freeIndex(u.slotsInUse(listOf(0, 1))))
        assertEquals(2, Parts.freeIndex(UnsavedTakes().slotsInUse(listOf(0, 1))))
    }

    @Test
    fun saveOrDiscardReleasesTheTrack() {
        val u = UnsavedTakes().withFailed(hum2)
        val released = u.without(hum2)
        assertTrue(released.mayRemovePart(2))
        assertTrue(released.mayDeletePart(2))
        assertTrue(released.mayRecord())
        assertEquals(2, Parts.freeIndex(released.slotsInUse(listOf(0, 1))))
    }

    // ---- a hum's whole life after a failed save ----

    /** One instrument track's files and what the engine holds for it. */
    private inner class HumTrack(dir: File, savedHum: String?, savedRef: String?) {
        val file = File(dir, "track3.wav").apply { if (savedHum != null) writeText(savedHum) }
        val ref = File(dir, "track3_ref.wav").apply { if (savedRef != null) writeText(savedRef) }
        val backup = File(dir, "track0_previous.wav")
        val engine = Engine().apply {
            if (savedHum != null) takes[hum0] = savedHum
            if (savedRef != null) refs[hum0] = savedRef
        }
        var full = false
        var oldNotesCleared = 0
        var unsaved = UnsavedTakes()

        private fun ops(alwaysWrite: Boolean, replaced: Boolean) = object : TakeSaveOps {
            override fun backUpTake() {}
            override fun backUpHum() { if (full) throw java.io.IOException("full") }
            override fun commit(path: String): Boolean {
                if (!replaced && !alwaysWrite) return true
                if (full) return false
                File(path).writeText(engine.takes.getValue(hum0))
                return true
            }
            override fun splice(backupPath: String, from: Long, keepUntil: Long, outPath: String) = false
            override fun length(): Long = (engine.takes[hum0] ?: "").length.toLong()
            override fun saveReference(path: String): Boolean {
                if (full) return false
                File(path).writeText(engine.refs.getValue(hum0))
                return true
            }
            override fun holdHum() {}
            override fun clearOldNotes() { oldNotesCleared++ }
            override fun restoreOldNotes() = true
            override fun releaseHum() {}
            override fun showSaved(file: File) = false
        }

        /** A new hum is recorded and its save is attempted. */
        fun record(hum: String, backing: String) {
            engine.takes[hum0] = hum
            engine.refs[hum0] = backing
            try {
                TakeSave.run(TakePlan.of(true, guitar = false, part = 0, continueFrom = 0), file, backup, ref, 0, ops(false, true), TakeSaveTrouble())
            } catch (e: java.io.IOException) {
                unsaved = unsaved.withFailed(hum0)
            }
        }

        /** Save, while it is unsaved. */
        fun retry(): Boolean = try {
            TakeSave.run(TakePlan.of(true, guitar = false, part = 0, continueFrom = 0), file, backup, ref, 0, ops(true, true), TakeSaveTrouble())
            unsaved = unsaved.without(hum0)
            true
        } catch (e: java.io.IOException) {
            false
        }

        fun discard(): DiscardResult = UnsavedDiscard.run(hum0, file, ref, engine.ops).also {
            if (it != DiscardResult.NotDiscarded) unsaved = unsaved.without(hum0)
        }
    }

    @Test
    fun firstHumFailedSaveRetriedThenSaved() {
        val t = HumTrack(tmp(), savedHum = null, savedRef = null)
        t.full = true
        t.record("humB", "refB")
        assertTrue(t.unsaved.reserves(0))
        assertFalse(t.file.exists())
        // Save while still full: nothing changes, the hum stays reserved and in the engine.
        assertFalse(t.retry())
        assertTrue(t.unsaved.reserves(0))
        assertEquals("humB", t.engine.takes[hum0])
        // Space freed: Save writes the hum and its backing, and lets the track go.
        t.full = false
        assertTrue(t.retry())
        assertFalse(t.unsaved.any)
        assertEquals("humB", t.file.readText())
        assertEquals("refB", t.ref.readText())
        // Recording carries on as normal.
        t.record("humC", "refC")
        assertFalse(t.unsaved.any)
        assertEquals("humC", t.file.readText())
        assertEquals("refC", t.ref.readText())
    }

    @Test
    fun firstHumDiscardedLeavesAnEmptyTrackThatCanGo() {
        val t = HumTrack(tmp(), savedHum = null, savedRef = null)
        t.full = true
        t.record("humB", "refB")
        assertEquals(DiscardResult.Discarded, t.discard())
        assertNull(t.engine.takes[hum0])
        assertNull(t.engine.refs[hum0])
        assertTrue(t.unsaved.mayRemovePart(0))
        // A new hum afterwards saves as usual once there is space.
        t.full = false
        t.record("humC", "refC")
        assertEquals("humC", t.file.readText())
        assertEquals("refC", t.ref.readText())
    }

    @Test
    fun replacementHumDiscardedBringsBackItsOwnBacking() {
        val t = HumTrack(tmp(), savedHum = "humA", savedRef = "refA")
        t.full = true
        t.record("humB", "refB")
        assertEquals("humA", t.file.readText())
        assertEquals("refA", t.ref.readText()) // the failed save never reached the backing
        assertFalse(t.retry())
        assertEquals(DiscardResult.Discarded, t.discard())
        assertEquals("humA", t.engine.takes[hum0])
        assertEquals("refA", t.engine.refs[hum0])
        assertFalse(t.unsaved.any)
        t.full = false
        t.record("humC", "refC")
        assertEquals("humC", t.file.readText())
        assertEquals("refC", t.ref.readText())
    }

    @Test
    fun replacementHumWithUnreadableBackingDiscardsWithoutIt() {
        val t = HumTrack(tmp(), savedHum = "humA", savedRef = "damaged")
        t.full = true
        t.record("humB", "refB")
        assertEquals(DiscardResult.DiscardedWithoutReference, t.discard())
        assertEquals("humA", t.engine.takes[hum0])
        assertNull(t.engine.refs[hum0])
    }
}
