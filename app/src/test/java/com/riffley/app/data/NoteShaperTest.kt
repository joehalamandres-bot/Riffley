package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class NoteShaperTest {
    @Test
    fun snapsToNearestNoteInKey() {
        assertEquals(60, NoteShaper.snap(60.4f, 0, Scale.Major))
        assertEquals(62, NoteShaper.snap(61.6f, 0, Scale.Major))
        // C# is not in C major: 61.2 goes to the nearer of C (1.2 away) and D (0.8 away).
        assertEquals(62, NoteShaper.snap(61.2f, 0, Scale.Major))
        // A minor (root 9): G is in it, G# is not.
        assertEquals(67, NoteShaper.snap(67.4f, 9, Scale.Minor))
        assertEquals(69, NoteShaper.snap(68.4f, 9, Scale.Minor))
        // Any note: plain rounding.
        assertEquals(61, NoteShaper.snap(61.2f, 0, Scale.Chromatic))
    }

    @Test
    fun quantizesToTheGridAndKeepsOneNoteAtATime() {
        // 120 BPM: an eighth note is 0.25 s.
        val hum = listOf(
            HumNote(0.03, 0.46, 60.1f),
            HumNote(0.52, 0.70, 61.8f),
            HumNote(0.55, 0.60, 64.0f), // lands on the same eighth: dropped
        )
        val out = NoteShaper.shape(hum, 0, Scale.Major, 0.5, 120, 0)
        assertEquals(2, out.size)
        assertEquals(PlayedNote(0.0, 0.5, 60), out[0])
        assertEquals(0.5, out[1].start, 1e-9)
        assertEquals(0.75, out[1].end, 1e-9)
        assertEquals(62, out[1].midi)
    }

    @Test
    fun octaveShiftMovesByTwelve() {
        val out = NoteShaper.shape(listOf(HumNote(0.0, 1.0, 57f)), 0, Scale.Chromatic, 0.0, 90, -1)
        assertEquals(45, out.single().midi)
    }

    @Test
    fun guessesKeyFromNotes() {
        // A natural minor line: A C D E G A
        val hum = listOf(57f, 60f, 62f, 64f, 67f, 69f, 57f).mapIndexed { i, p -> HumNote(i * 0.5, i * 0.5 + 0.4, p) }
        val (root, scale) = NoteShaper.guessKey(hum)
        assertEquals(9, root)
        assertEquals(Scale.Minor, scale)
    }

    @Test
    fun namesNotes() {
        assertEquals("C4", noteName(60))
        assertEquals("A3", noteName(57))
    }
}
