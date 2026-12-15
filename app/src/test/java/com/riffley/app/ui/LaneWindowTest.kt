package com.riffley.app.ui

import com.riffley.app.data.Timeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LaneWindowTest {
    private val bar = Timeline.barSeconds(100, 4)
    private val take = 8 * bar

    @Test fun spareBarIsScrollableWithoutChangingPixelsPerBeat() {
        val guitar = LaneWindow.forSong(take, 0.0, 0.0, bar)
        val notes = LaneWindow.forSong(take, take, 0.0, bar)
        assertEquals(take, guitar.extent, 1e-8)
        assertEquals(take, notes.span, 1e-8)
        assertEquals(9 * bar, notes.extent, 1e-8)
        for (i in 0..32) {
            val t = i * bar / 4
            assertEquals(guitar.x(t, 320f), notes.x(t, 320f), 0.001f)
        }
        val tail = notes.movedTo(100.0)
        assertEquals(bar, tail.start, 1e-8)
        assertEquals(280f, tail.x(take, 320f), 0.001f)
        assertNull(tail.audioTap(300f, 320f, take))
        assertEquals(0.0, tail.fitted().start, 0.0)
    }

    @Test fun partialTakeAndReversibleTrimKeepTheirRealPositions() {
        val seconds = 7.5 * bar
        val view = LaneWindow.forSong(seconds, 6 * bar, 0.0, bar)
        assertEquals(300f, view.x(seconds, 320f), 0.001f)
        assertEquals(240f, view.x(6 * bar, 320f), 0.001f)
        assertNull(view.audioTap(310f, 320f, seconds))
        val overrun = take + 0.001
        assertTrue(LaneWindow.forSong(overrun, 0.0, 0.0, bar).span >= overrun)
    }

    @Test fun notesBeyondTheGuitarAndPitchDataRemainReachable() {
        val view = LaneWindow.forSong(take, 9.2 * bar, 0.0, bar)
        assertEquals(10 * bar, view.fit, 1e-8)
        assertEquals(11 * bar, view.extent, 1e-8)
        assertEquals(256f, view.x(take, 320f), 0.001f)
        assertNull(view.audioTap(270f, 320f, take))
        assertTrue(view.rulerLabels(640, bar, 8, 48, 16).all { it.bar <= 8 })
        val pitch = LaneWindow.forSong(take, 0.0, 10.5 * bar, bar)
        assertEquals(take, pitch.fit, 1e-8)
        assertEquals(12 * bar, pitch.movedTo(100.0).end, 1e-8)
    }

    @Test fun sameHorizontalPointSeeksBarOneOnRulerAndBeatThreeOnAudio() {
        val view = LaneWindow.forSong(take, take, 0.0, bar)
        val labels = view.rulerLabels(320, bar, 8, 48, 16)
        assertEquals(listOf(1, 3, 5, 7), labels.map { it.bar })
        assertEquals(0, labels.first().x)
        assertEquals(0.0, view.rulerTap(20f, labels, 48, bar)!!, 0.0)
        val seconds = view.audioTap(20f, 320f, take)!!
        assertEquals(1.2, Timeline.snapToBeat(seconds, 100, take), 1e-8)
        assertNull(view.rulerTap(54f, labels, 48, bar))
    }

    @Test fun sparseNumbersStayOnTheirOwnBoundariesAcrossZoomAndPan() {
        for (beats in listOf(3, 4, 6, 7)) {
            val b = Timeline.barSeconds(107, beats)
            val view = LaneWindow.forSong(32 * b, 32 * b, 0.0, b)
            assertEquals(listOf(1, 9, 17, 25), view.rulerLabels(320, b, 32, 48, 16).map { it.bar })
            for (z in listOf(1f, 1.5f, 2f, 4f, 8f, 16f)) {
                val panned = view.transform(z).movedTo(5.25 * b)
                val labels = panned.rulerLabels(373, b, 32, 48, 20)
                assertTrue(labels.isNotEmpty())
                assertTrue(labels.zipWithNext().all { (a, c) -> a.left + 48 <= c.left })
                for (label in labels) {
                    assertTrue(label.left >= 0 && label.left + 48 <= 373)
                    assertTrue(label.x >= label.left && label.x + 20 <= label.left + 48)
                    val t = Timeline.barStart(label.bar, b)
                    assertEquals(t, panned.secondsAt(label.x.toFloat(), 373f), panned.span / 373)
                    val tapped = panned.rulerTap(label.x + 2f, labels, 48, b)!!
                    assertEquals(t, Timeline.snapToBeat(tapped, 107, 32 * b), 1e-8)
                }
            }
        }
    }

    @Test fun pinchKeepsTimeUnderMovingFingerAndClampsBothEdges() {
        val view = LaneWindow.forSong(take, take, 0.0, bar)
        val zoomed = view.transform(4f, anchor = 0.5f, pan = 0.125f)
        assertEquals(view.secondsAt(160f, 320f), zoomed.secondsAt(200f, 320f), 1e-8)
        assertEquals(0.0, zoomed.movedTo(-5.0).start, 0.0)
        assertEquals(view.extent, zoomed.movedTo(100.0).end, 1e-8)
        assertEquals(MAX_WAVE_ZOOM, zoomed.transform(50f).zoom, 0f)
        assertTrue(zoomed.rulerLabels(40, bar, 8, 48, 20).isEmpty())
    }
}
