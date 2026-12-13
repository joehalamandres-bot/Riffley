package com.riffley.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LeakTest {
    private fun held(n: Int) = List(n) { HumNote(it * 1.0, it * 1.0 + 0.8, 60f) }
    private fun blips(n: Int) = List(n) { HumNote(100.0 + it, 100.0 + it + 0.05, 52f) }

    @Test fun cleanHumIsFine() = assertFalse(Leak.guitarCreptIn(held(8), true, 15f))
    @Test fun weakRemovalIsALeak() = assertTrue(Leak.guitarCreptIn(held(8), true, 3f))
    @Test fun weakRemovalCountsOnlyWhenRemovalRan() = assertFalse(Leak.guitarCreptIn(held(8), false, 0f))
    @Test fun manyBlipsAreALeak() = assertTrue(Leak.guitarCreptIn(held(6) + blips(4), true, 15f))
    @Test fun aFewBlipsAreNormal() = assertFalse(Leak.guitarCreptIn(held(12) + blips(3), true, 15f))
    @Test fun noNotesNoTip() = assertFalse(Leak.guitarCreptIn(emptyList(), true, 0f))
}
