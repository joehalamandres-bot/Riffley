package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * W1 objective 2: bars, drums and the Continue point follow the cut of the recording the engine holds. A saved cut
 * belongs to the take on disk: while an unsaved recording plays instead, it plays uncut, and drum hits made for the
 * saved four bars would end before it.
 */
class EffectiveCutTest {
    private val rate = 48_000
    private val bar120 = TakeGrid.barFrames(4, 120, rate) // 96,000 frames
    private fun bars(n: Int) = Math.round(n * bar120)

    @Test
    fun anUnsavedEightBarTakeOverASavedFourBarCutCoversEightBars() {
        val savedCut = bars(4) // the saved take is cut at four bars
        val unsaved = UnsavedTakes().withFailed(Slots.GUITAR)
        val full = bars(8) // the engine holds the unsaved eight-bar performance
        // What the old default used: the saved cut of the other take.
        assertEquals(4, TakeGrid.barsFor(full, savedCut, bar120))
        // What the engine plays: all eight bars, so drums and bar counts cover them.
        assertEquals(8, TakeGrid.barsFor(full, unsaved.effectiveCut(savedCut), bar120))
    }

    @Test
    fun aTempoChangeWhileUnsavedStillUsesTheCurrentPerformance() {
        val unsaved = UnsavedTakes().withFailed(Slots.GUITAR)
        val full = bars(8) // 8 bars at 120 BPM = 16 s
        val bar90 = TakeGrid.barFrames(4, 90, rate)
        // The same frames at 90 BPM: bars are longer, so fewer of them; never the saved cut's count.
        assertEquals(6, TakeGrid.barsFor(full, unsaved.effectiveCut(bars(4)), bar90))
        assertEquals(TakeGrid.barsCovering(full, bar90), TakeGrid.barsFor(full, unsaved.effectiveCut(bars(4)), bar90))
    }

    @Test
    fun theSavedCutIsKeptWhenTheSavedTakeIsWhatTheEngineHolds() {
        val savedCut = bars(4)
        val full = bars(8)
        // Nothing unsaved (a deliberate manual trim stays), or only a hum, or kept bars (the engine shows the saved take).
        for (u in listOf(
            UnsavedTakes(),
            UnsavedTakes().withFailed(Slots.raw(1)),
            UnsavedTakes().withAddition(addition(durable = true)),
        )) {
            assertEquals(savedCut, u.effectiveCut(savedCut))
            assertEquals(4, TakeGrid.barsFor(full, u.effectiveCut(savedCut), bar120))
        }
    }

    @Test
    fun discardingTheUnsavedTakeRestoresTheSavedCutAndItsBars() {
        val savedCut = bars(4)
        val full = bars(8)
        var u = UnsavedTakes().withFailed(Slots.GUITAR)
        assertEquals(8, TakeGrid.barsFor(full, u.effectiveCut(savedCut), bar120))
        u = u.without(Slots.GUITAR)
        // The saved take is back in the engine (four bars on disk, cut at four, never rewritten).
        assertEquals(4, TakeGrid.barsFor(bars(4), u.effectiveCut(savedCut), bar120))
        assertEquals(savedCut, u.effectiveCut(savedCut))
    }

    @Test
    fun barsInMemoryOnlyPlayUncutToo() {
        val u = UnsavedTakes().withAddition(addition(durable = false))
        assertEquals(-1L, u.effectiveCut(bars(4)))
        assertEquals(2, TakeGrid.barsFor(bars(2), u.effectiveCut(bars(4)), bar120))
    }

    @Test
    fun noTakeAtAllIsEightBars() {
        assertEquals(8, TakeGrid.barsFor(0L, -1L, bar120))
    }

    private fun addition(durable: Boolean) =
        PendingAddition(bars(4), bars(4), 4, 120, 4, rate, 0, bars(2), OriginalId(1, "0".repeat(64)), durable)
}
