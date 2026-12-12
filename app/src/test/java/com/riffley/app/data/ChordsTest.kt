package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChordsTest {
    private fun chords(midis: List<Int>, key: Int, scale: Scale, shape: ChordShape): List<List<Int>> {
        val notes = midis.mapIndexed { i, m -> PlayedNote(i.toDouble(), i + 1.0, m) }
        return Chords.build(notes, key, scale, shape).groupBy { it.start }.values.map { c -> c.map { it.midi }.sorted() }
    }

    @Test
    fun everyChordIsADiatonicTriadWithTheTuneOnTop() {
        val major = setOf(0, 2, 4, 5, 7, 9, 11)
        val tune = listOf(64, 62, 60, 62, 64, 64, 64, 67, 65, 69, 71, 72)
        val out = chords(tune, 0, Scale.Major, ChordShape.OnTop)
        assertEquals(tune.size, out.size)
        out.forEachIndexed { i, c ->
            assertEquals(3, c.size)
            assertEquals(tune[i], c.last())                    // tune on top
            assertTrue(c.all { ((it % 12) + 12) % 12 in major })  // all in C major
            assertTrue(c.last() - c.first() < 12)              // close position
            // A triad: some note is a root with a third (3 or 4) and fifth (6..8) above, mod 12.
            val pcs = c.map { it % 12 }.toSet()
            assertTrue(pcs.any { r -> ((r + 3) % 12 in pcs || (r + 4) % 12 in pcs) && ((r + 7) % 12 in pcs || (r + 6) % 12 in pcs) })
        }
    }

    @Test
    fun tonicNoteGetsTheTonicChord() {
        // C on top in C major: C major chord (E G C).
        assertEquals(listOf(52, 55, 60), chords(listOf(60), 0, Scale.Major, ChordShape.OnTop)[0])
        // A as root in A minor: A C E.
        assertEquals(listOf(57, 60, 64), chords(listOf(57), 9, Scale.Minor, ChordShape.Root)[0])
        // B as root in C major: diminished B D F.
        assertEquals(listOf(59, 62, 65), chords(listOf(59), 0, Scale.Major, ChordShape.Root)[0])
    }

    @Test
    fun notesOutsideTheKeyGetAMajorTriad() {
        assertEquals(listOf(61, 65, 68), chords(listOf(61), 0, Scale.Major, ChordShape.Root)[0])
    }
}
