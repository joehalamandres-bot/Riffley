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
}
