package com.riffley.app.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An instrument-only Undo or recovery that fails (review of #65, correction 2) must not reload the
 * guitar: RiffleyViewModel's refreshTake puts the saved cut back (applyTrim) and, when the chart is
 * shorter than the take, re-detects chords, over whatever the guitar holds, which may be a newer take
 * whose save failed (held in memory only).
 *
 * These test the extracted [Restoration.afterFailedRestore], which the ViewModel's restoreFromBackups
 * calls on both of its failure paths (the restore threw, or its cut / chord files couldn't be saved),
 * with a stand-in for the ViewModel's screen and guitar. Not the ViewModel itself.
 */
class RecoveryRefreshTest {
    /** The guitar as it is in memory, and what reloading it from the saved state would do. */
    private class Screen(
        val savedCut: Long, // the cut stored for the saved take on disk
        var cut: Long, // the cut the guitar plays with now
        var chordRuns: Int = 0,
        var takeSeconds: Double,
        val engineSeconds: Double,
        val engineParts: Map<Int, Boolean>,
    ) : FailedRestoreOps {
        val requeued = mutableListOf<String>()
        var labelRefreshes = 0
        var reloads = 0
        val partsShown = mutableMapOf<Int, Boolean>()
        override fun requeue() { requeued += "step" }
        override fun refreshUndoLabel() { labelRefreshes++ }
        override suspend fun reloadTake() {
            reloads++
            takeSeconds = engineSeconds
            cut = savedCut // applyTrim(store.trimEnd(GUITAR))
            chordRuns++ // the chart is shorter than the take: chords found again
        }
        override fun showPart(part: Int) { partsShown[part] = engineParts.getValue(part) }
    }

    /** A new guitar take whose save failed: uncut, 12 s long; the saved take on disk was cut at 4 s. */
    private fun unsavedGuitar() = Screen(
        savedCut = 192_000, cut = -1, takeSeconds = 12.0, engineSeconds = 12.0,
        engineParts = mapOf(1 to true, 2 to false),
    )

    @Test
    fun failedInstrumentRecoveryLeavesTheUnsavedGuitarAlone() = runBlocking {
        val s = unsavedGuitar()
        Restoration.afterFailedRestore(guitar = false, parts = listOf(1), ops = s)
        assertEquals(0, s.reloads)
        assertEquals(-1L, s.cut) // still uncut: the older saved cut wasn't put back
        assertEquals(0, s.chordRuns) // no chord processing
        assertEquals(12.0, s.takeSeconds, 0.0)
        // The instrument track shows what the engine holds; the step is offered again.
        assertEquals(mapOf(1 to true), s.partsShown)
        assertEquals(1, s.requeued.size)
        assertEquals(1, s.labelRefreshes)
    }

    @Test
    fun failedUndoOfSeveralInstrumentTracksShowsEachAndNotTheGuitar() = runBlocking {
        val s = unsavedGuitar()
        Restoration.afterFailedRestore(guitar = false, parts = listOf(1, 2), ops = s)
        assertEquals(0, s.reloads)
        assertEquals(mapOf(1 to true, 2 to false), s.partsShown)
    }

    @Test
    fun failedGuitarRestoreStillShowsTheGuitarAsTheEngineHoldsIt() = runBlocking {
        // A guitar restore may have changed the engine's take before it failed: it is shown again.
        val s = Screen(savedCut = 192_000, cut = 96_000, takeSeconds = 8.0, engineSeconds = 10.0, engineParts = mapOf(1 to true))
        Restoration.afterFailedRestore(guitar = true, parts = listOf(1), ops = s)
        assertEquals(1, s.reloads)
        assertEquals(10.0, s.takeSeconds, 0.0)
        assertEquals(192_000L, s.cut)
        assertEquals(mapOf(1 to true), s.partsShown)
    }

    @Test
    fun theGuitarIsReloadedBeforeTheTracksAndAfterTheStepIsOfferedAgain() = runBlocking {
        val order = mutableListOf<String>()
        val ops = object : FailedRestoreOps {
            override fun requeue() { order += "requeue" }
            override fun refreshUndoLabel() { order += "label" }
            override suspend fun reloadTake() { order += "guitar" }
            override fun showPart(part: Int) { order += "part$part" }
        }
        Restoration.afterFailedRestore(guitar = true, parts = listOf(0, 3), ops = ops)
        assertEquals(listOf("requeue", "label", "guitar", "part0", "part3"), order)
        order.clear()
        Restoration.afterFailedRestore(guitar = false, parts = listOf(3), ops = ops)
        assertEquals(listOf("requeue", "label", "part3"), order)
        assertFalse("guitar" in order)
        assertTrue(order.isNotEmpty())
    }
}
