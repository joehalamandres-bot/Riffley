package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChordChartTest {
    private val C = Chord(0, ChordQuality.Major)
    private val G = Chord(7, ChordQuality.Major)
    private val Am = Chord(9, ChordQuality.Minor)
    private val F = Chord(5, ChordQuality.Major)

    private fun chart(vararg beats: Chord?) = ChordChart.fromDetected(DetectedChords(beats.toList(), 0, false), 4)

    @Test
    fun spansBreakAtBarLinesAndChordChanges() {
        val c = chart(C, C, C, C, C, C, G, G, Am, Am, Am, Am)
        assertEquals(listOf(0 to 4, 4 to 2, 6 to 2, 8 to 4), c.spans.map { it.startBeat to it.beats })
        assertEquals(listOf(C, C, G, Am), c.spans.map { it.chord })
        assertEquals(3, c.barCount)
        assertEquals(listOf(listOf(0), listOf(1, 2), listOf(3)), c.bars())
    }

    @Test
    fun aLoneStrayBeatJoinsItsNeighbour() {
        val c = chart(C, G, C, C, F, F, F, F)
        assertEquals(listOf(C, F), c.spans.map { it.chord })
    }

    @Test
    fun nativeOutputParses() {
        val a = floatArrayOf(9f, 1f, 3f, 9f, 1f, -1f, 0.8f, 0f, 0f, 4f, 0.7f, -1f, 0f, -1f, 0f) +
            FloatArray(36) { it.toFloat() }
        val d = ChordChart.parseNative(a)!!
        assertEquals(3, d.chroma.size)
        assertEquals(12f, d.chroma[1][0])
        assertEquals(9, d.keyRoot)
        assertTrue(d.minorKey)
        assertEquals(listOf(Am, Chord(0, ChordQuality.Major, 4), null), d.beats)
        assertEquals("C/E", d.beats[1]!!.name)
    }

    @Test
    fun splitMergeAndSetChord() {
        var c = chart(C, C, C, C, G, G, G, G)
        c = c.split(0)
        assertEquals(listOf(0 to 2, 2 to 2, 4 to 4), c.spans.map { it.startBeat to it.beats })
        c = c.setChord(1, F)
        assertEquals(listOf(C, C, F, F, G, G, G, G), c.chordPerBeat())
        assertTrue(c.edited)
        c = c.mergeWithNext(0)
        assertEquals(listOf(C, C, C, C, G, G, G, G), c.chordPerBeat())
        // Never merges across a bar line.
        assertEquals(c, c.mergeWithNext(0))
    }

    @Test
    fun repeatAndDeleteBarsFollowTheTake() {
        val c = chart(C, C, C, C, G, G, Am, Am, F, F, F, F).let { it.split(0).setChord(1, F) }
        val r = c.repeatBars(2, 2, 3)
        assertEquals(20, r.totalBeats)
        assertEquals(listOf(C, C, F, F, G, G, Am, Am, G, G, Am, Am, G, G, Am, Am, F, F, F, F), r.chordPerBeat())
        // The player's split in bar 1 survives.
        assertEquals(2, r.bars()[0].size)
        val d = r.deleteBars(2, 3)
        assertEquals(listOf(C, C, F, F, G, G, Am, Am, F, F, F, F), d.chordPerBeat())
        assertEquals(d.spans.map { it.startBeat to it.beats }, d.spans.sortedBy { it.startBeat }.map { it.startBeat to it.beats })
    }

    @Test
    fun fitToGrowsWithRestsAndCuts() {
        val c = chart(C, C, C, C)
        val grown = c.fitTo(10)
        assertEquals(10, grown.totalBeats)
        assertNull(grown.chordPerBeat()[5])
        assertEquals(3, grown.barCount)
        assertEquals(listOf(C, C, C), c.fitTo(3).chordPerBeat())
    }

    @Test
    fun saveAndLoad() {
        val c = chart(C, C, Chord(7, ChordQuality.Major, 11), Chord(7, ChordQuality.Major, 11), null, null, null, null)
            .split(0).setChord(0, Chord(9, ChordQuality.Minor7))
        val back = ChordChart.decode(ChordChart.encode(c))
        assertEquals(c, back)
        assertNull(ChordChart.decode("nonsense"))
    }
}
