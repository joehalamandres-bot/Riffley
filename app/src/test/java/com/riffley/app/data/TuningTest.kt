package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TuningTest {
    @Test
    fun readsNotesAndCents() {
        val a = Tuning.reading(440f)!!
        assertEquals("A", a.name); assertEquals(4, a.octave); assertEquals(0, a.cents); assertTrue(a.inTune)
        val lowE = Tuning.reading(82.41f)!!
        assertEquals("E", lowE.name); assertEquals(2, lowE.octave); assertEquals(40, lowE.midi)
        val sharp = Tuning.reading(440f * 1.0116f)!! // about 20 cents sharp
        assertEquals(20, sharp.cents); assertFalse(sharp.inTune)
        val flat = Tuning.reading(110f / 1.0058f)!! // about 10 cents flat of A2
        assertEquals("A", flat.name); assertEquals(-10, flat.cents)
        assertNull(Tuning.reading(0f))
    }

    @Test
    fun findsTheNearestString() {
        assertEquals(0, Tuning.nearestString(40))
        assertEquals(4, Tuning.nearestString(59))
        assertEquals(5, Tuning.nearestString(66))
    }

    @Test
    fun smoothingIgnoresOneBadReading() {
        assertEquals(110f, Tuning.smooth(listOf(110f, 220f, 110.5f, 109.8f, 110f)), 0.6f)
        assertEquals(0f, Tuning.smooth(listOf(0f, 0f, 110f)), 0f)
    }
}
