package com.riffley.app.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What happens after a recording has been dealt with (#60 review, finding 1). A
 * recording that didn't replace the take (cancelled in the count-in, stopped before
 * any usable audio, or a start the audio dropped) only puts the screen back: no cut
 * is written or reset, the automatic cut isn't redone, chords aren't detected or
 * saved, the linked bass isn't rewritten, no Undo step is added and the idea's date
 * doesn't change. Each of those is a step below; a cancellation must run none of them.
 */
class TakeFinishTest {
    private class Ops : TakeFinishOps {
        val calls = ArrayList<String>()
        override suspend fun reloadTake() { calls += "reloadTake" }
        override fun showTakeAsBefore() { calls += "showTakeAsBefore" }
        override fun pushUndo() { calls += "pushUndo" }
        override fun autoTrim() { calls += "autoTrim" }
        override fun findChords() { calls += "findChords" }
        override fun analyseHum() { calls += "analyseHum" }
        override fun applyMutes() { calls += "applyMutes" }
        override fun releaseHum() { calls += "releaseHum" }
    }

    private fun finish(replaced: Boolean, guitar: Boolean, part: Int = -1, continueFrom: Long = 0, hasHum: Boolean = true): List<String> {
        val ops = Ops()
        val plan = TakePlan.of(replaced = replaced, guitar = guitar, part = part, continueFrom = continueFrom)
        runBlocking { TakeFinish.run(plan, guitar, part, hasHum, ops) }
        return ops.calls
    }

    /** Steps that change the saved idea or its history: none may follow a cancellation. */
    private val changes = setOf("reloadTake", "pushUndo", "autoTrim", "findChords", "analyseHum")

    @Test
    fun cancelledGuitarTakeOnlyPutsTheScreenBack() {
        // Covers a first-ever take (nothing on screen before) and a replacement (the old take on screen).
        assertEquals(listOf("showTakeAsBefore"), finish(replaced = false, guitar = true))
    }

    @Test
    fun cancelledContinuationOnlyPutsTheScreenBack() {
        assertEquals(listOf("showTakeAsBefore"), finish(replaced = false, guitar = true, continueFrom = 96_000))
    }

    @Test
    fun cancelledHumOnlyUnmutesItsTrack() {
        // The track kept silent while humming is heard again; the hum's notes and analysis stay.
        assertEquals(listOf("applyMutes"), finish(replaced = false, guitar = false, part = 0))
        assertEquals(listOf("applyMutes"), finish(replaced = false, guitar = false, part = 2, hasHum = true))
    }

    @Test
    fun cancellationChangesNothingSaved() {
        for (guitar in listOf(true, false)) {
            val calls = finish(replaced = false, guitar = guitar, part = if (guitar) -1 else 1)
            assertTrue(calls.none { it in changes })
        }
        val plan = TakePlan.of(replaced = false, guitar = true, part = -1, continueFrom = 0)
        assertFalse(plan.resetCut)
        assertFalse(plan.pushUndo)
        assertFalse(plan.touchIdea)
        assertFalse(plan.followUp)
    }

    @Test
    fun newGuitarTakeGetsItsUndoCutAndChords() {
        // First-ever take and replacement take: the same steps, in this order.
        assertEquals(listOf("pushUndo", "reloadTake", "autoTrim", "findChords"), finish(replaced = true, guitar = true))
        val plan = TakePlan.of(replaced = true, guitar = true, part = -1, continueFrom = 0)
        assertTrue(plan.resetCut)
        assertTrue(plan.touchIdea)
    }

    @Test
    fun addedBarsGetTheSameFollowUp() {
        assertEquals(
            listOf("pushUndo", "reloadTake", "autoTrim", "findChords"),
            finish(replaced = true, guitar = true, continueFrom = 96_000),
        )
    }

    @Test
    fun newHumIsAnalysedAfterItsUndoStep() {
        assertEquals(listOf("pushUndo", "analyseHum"), finish(replaced = true, guitar = false, part = 0))
        // A new hum the engine holds nothing of isn't analysed (can't happen: no audio = not replaced).
        // RS04: a new hum that won't be analysed releases its recovery hold at once (no leftover recovery).
        assertEquals(listOf("pushUndo", "applyMutes", "releaseHum"), finish(replaced = true, guitar = false, part = 0, hasHum = false))
    }
}
