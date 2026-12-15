package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TimelineTest {
    private val bar = Timeline.barSeconds(120, 4) // 2 s

    @Test fun barStartsAreWholeBars() {
        assertEquals(0.0, Timeline.barStart(1, bar), 0.0)
        assertEquals(2.0, Timeline.barStart(2, bar), 1e-12)
        assertEquals(14.0, Timeline.barStart(8, bar), 1e-12)
    }

    @Test fun barCountRoundsUpWithSlack() {
        assertEquals(8, Timeline.barsFor(16.0, bar))
        assertEquals(8, Timeline.barsFor(16.005, bar)) // a hair over: no extra bar
        assertEquals(9, Timeline.barsFor(16.5, bar))
        assertEquals(1, Timeline.barsFor(0.0, bar))
    }

    @Test fun songSecondsIsWholeBars() {
        assertEquals(16.0, Timeline.songSeconds(15.3, bar), 1e-12)
    }

    @Test fun editableKeepsOneSpareBarAndFollowsStretchedNotes() {
        // 8-bar take: 8 bars + 1 spare, same as the note graph's old rule for notes inside the take.
        assertEquals(18.0, Timeline.editableSeconds(16.0, 10.0, bar), 1e-12)
        // A note stretched into bar 10 keeps a spare bar after it.
        assertEquals(22.0, Timeline.editableSeconds(16.0, 19.0, bar), 1e-12)
        // No notes yet.
        assertEquals(18.0, Timeline.editableSeconds(16.0, 0.0, bar), 1e-12)
    }

    @Test fun tapSnapsToNearestBeat() {
        assertEquals(1.0, Timeline.snapToBeat(0.8, 120, 16.0), 1e-12) // beats are 0.5 s
        assertEquals(0.5, Timeline.snapToBeat(0.6, 120, 16.0), 1e-12)
        assertEquals(0.0, Timeline.snapToBeat(-3.0, 120, 16.0), 0.0)
    }

    @Test fun pastTheEndWrapsToStart() {
        assertEquals(0.0, Timeline.snapToBeat(16.2, 120, 16.0), 0.0)
        assertEquals(5.0, Timeline.snapToBeat(5.0, 120, 0.0), 1e-12) // no take: no wrap
    }

    @Test fun barStartSeekIsExactAtAwkwardTempos() {
        for (bpm in intArrayOf(73, 90, 97, 111, 133, 168)) for (beats in intArrayOf(3, 4, 6, 7)) {
            val b = Timeline.barSeconds(bpm, beats)
            for (n in 1..16) {
                val want = Timeline.barStart(n, b)
                assertEquals("bpm $bpm, $beats/4, bar $n", want, Timeline.snapToBeat(want, bpm, 1e9), 1e-9)
            }
        }
    }
}
