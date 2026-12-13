package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class BassWriterTest {
    private val C = Chord(0, ChordQuality.Major)
    private val G = Chord(7, ChordQuality.Major)
    private val Am = Chord(9, ChordQuality.Minor)
    private val F = Chord(5, ChordQuality.Major)

    private fun chart(vararg bars: Chord?) =
        ChordChart.fromDetected(DetectedChords(bars.flatMap { c -> List(4) { c } }, 0, false), 4)

    @Test
    fun everyStyleStaysInRegisterAndOnTheChord() {
        val c = chart(C, G, Am, F, C, G, F, C)
        for (style in BassStyle.entries) {
            val notes = BassWriter.write(c, 120, style)
            assertTrue(style.name, notes.isNotEmpty())
            for (n in notes) {
                assertTrue("$style ${n.midi}", n.midi in BassWriter.LOW..BassWriter.HIGH)
                assertTrue(n.end > n.start)
                val beat = (n.start / 0.5).toInt()
                val chord = c.chordPerBeat()[beat]!!
                // Every note is a chord tone, except walking's step into the next chord.
                if (style != BassStyle.Walking || beat % 4 != 3) {
                    assertTrue("$style ${n.midi} on ${chord.name}", Math.floorMod(n.midi, 12) in chord.pitchClasses)
                }
            }
            // No overlaps: one note at a time.
            notes.zipWithNext().forEach { (a, b) -> assertTrue(a.end <= b.start + 1e-9) }
        }
    }

    @Test
    fun rootFifthPlaysRootThenFifthEachBar() {
        val notes = BassWriter.write(chart(C, G), 60, BassStyle.RootFifth)
        assertEquals(listOf(0, 7, 7, 2), notes.map { Math.floorMod(it.midi, 12) })
        assertEquals(listOf(0.0, 2.0, 4.0, 6.0), notes.map { it.start })
    }

    @Test
    fun eighthsAndLongNotesCountRight() {
        assertEquals(16, BassWriter.write(chart(C, G), 100, BassStyle.Eighths).size)
        val long = BassWriter.write(chart(C, G), 60, BassStyle.Roots)
        assertEquals(2, long.size)
        assertTrue(long[0].end > 3.8)
    }

    @Test
    fun walkingStepsIntoTheNextChord() {
        val notes = BassWriter.write(chart(C, G, Am), 60, BassStyle.Walking)
        assertEquals(12, notes.size)
        // Beat 4 of each bar is a semitone from the next bar's first note.
        assertEquals(1, abs(notes[3].midi - notes[4].midi))
        assertEquals(1, abs(notes[7].midi - notes[8].midi))
    }

    @Test
    fun slashChordsPutTheirBassNoteFirstAndRestsStaySilent() {
        val c = chart(C, Chord(7, ChordQuality.Major, 11), null, Am)
        val notes = BassWriter.write(c, 60, BassStyle.Roots)
        assertEquals(listOf(0, 11, 9), notes.map { Math.floorMod(it.midi, 12) })
        assertTrue(notes.none { it.start >= 8.0 && it.start < 12.0 })
    }

    @Test
    fun theLineMovesByShortSteps() {
        val notes = BassWriter.write(chart(C, G, Am, F, C, G, F, C), 90, BassStyle.Roots)
        notes.zipWithNext().forEach { (a, b) -> assertTrue("${a.midi}->${b.midi}", abs(a.midi - b.midi) <= 7) }
    }
}
