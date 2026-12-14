package com.riffley.app.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ArrangeTest {
    @Test
    fun repeatingBarsCopiesNotesAndMovesLaterOnes() {
        val notes = listOf(HumNote(0.5, 1.0, 60f), HumNote(2.0, 2.5, 62f), HumNote(3.5, 4.5, 64f), HumNote(5.0, 6.0, 65f))
        // Repeat 2..4 s twice more (x3): 4 s of new material.
        val out = Arrange.repeatNotes(notes, 2.0, 4.0, 3)
        assertEquals(
            listOf(
                HumNote(0.5, 1.0, 60f), HumNote(2.0, 2.5, 62f), HumNote(3.5, 4.0, 64f),
                HumNote(4.0, 4.5, 62f), HumNote(5.5, 6.0, 64f), HumNote(6.0, 6.5, 62f), HumNote(7.5, 8.0, 64f),
                HumNote(9.0, 10.0, 65f),
            ),
            out,
        )
    }

    @Test
    fun repeatingFramesFollowsTheSameMap() {
        val v = floatArrayOf(0f, 1f, 2f, 3f)
        assertArrayEquals(floatArrayOf(0f, 1f, 2f, 1f, 2f, 3f), Arrange.repeatFrames(v, 1.0, 1.0, 3.0, 2), 0f)
    }

    @Test
    fun deletingBarsRemovesNotesAndMovesLaterOnesEarlier() {
        val notes = listOf(
            HumNote(0.0, 1.0, 60f),   // before: stays
            HumNote(2.5, 3.0, 62f),   // inside: goes
            HumNote(1.5, 2.5, 64f),   // crosses the start: keeps 1.5-2.0
            HumNote(3.5, 4.5, 65f),   // crosses the end: keeps 2.0-2.5
            HumNote(5.0, 6.0, 67f),   // after: moves 2 s earlier
        )
        val out = Arrange.deleteNotes(notes, 2.0, 4.0)
        assertEquals(listOf(60f, 64f, 65f, 67f), out.map { it.pitch })
        assertEquals(2.0, out[1].end, 1e-9)
        assertEquals(2.0, out[2].start, 1e-9)
        assertEquals(2.5, out[2].end, 1e-9)
        assertEquals(3.0, out[3].start, 1e-9)
    }

    @Test
    fun deletingFramesFollowsTheSameMap() {
        val v = floatArrayOf(0f, 1f, 2f, 3f, 4f)
        assertArrayEquals(floatArrayOf(0f, 3f, 4f), Arrange.deleteFrames(v, 1.0, 1.0, 3.0), 0f)
    }
}
