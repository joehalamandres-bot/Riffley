package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class NoteEditTest {
    private val note = PlayedNote(1.0, 1.5, 60)

    @Test
    fun moveKeepsLengthAndSnapsStart() {
        val out = NoteEdit.drag(note, NoteGrab.Move, 0.32, 2, 0.25)
        assertEquals(PlayedNote(1.25, 1.75, 62), out)
    }

    @Test
    fun moveNeverGoesBeforeTheStart() {
        val out = NoteEdit.drag(note, NoteGrab.Move, -5.0, 0, 0.0)
        assertEquals(0.0, out.start, 1e-9)
        assertEquals(0.5, out.end, 1e-9)
    }

    @Test
    fun endDragLengthensAndShortensButNotBelowOneStep() {
        assertEquals(2.0, NoteEdit.drag(note, NoteGrab.End, 0.45, 0, 0.25).end, 1e-9)
        assertEquals(1.25, NoteEdit.drag(note, NoteGrab.End, -2.0, 0, 0.25).end, 1e-9)
        // The pitch stays put when an end is dragged.
        assertEquals(60, NoteEdit.drag(note, NoteGrab.End, 0.45, 3, 0.25).midi)
    }

    @Test
    fun startDragKeepsTheEnd() {
        val out = NoteEdit.drag(note, NoteGrab.Start, -0.3, 0, 0.25)
        assertEquals(PlayedNote(0.75, 1.5, 60), out)
        assertEquals(1.45, NoteEdit.drag(note, NoteGrab.Start, 3.0, 0, 0.0).start, 1e-9)
    }

    @Test
    fun replaceKeepsTimeOrder() {
        val notes = listOf(PlayedNote(0.0, 0.5, 60), PlayedNote(1.0, 1.5, 62))
        val out = NoteEdit.replace(notes, 0, PlayedNote(2.0, 2.5, 64))
        assertEquals(listOf(62, 64), out.map { it.midi })
    }

    @Test
    fun quantizeSnapsEditedNotes() {
        // 120 BPM, 1/8 = 0.25 s.
        val out = NoteShaper.quantize(listOf(PlayedNote(0.3, 0.33, 60), PlayedNote(0.9, 1.6, 62)), 0.5, 120)
        assertEquals(PlayedNote(0.25, 0.5, 60), out[0])
        assertEquals(PlayedNote(1.0, 1.5, 62), out[1])
    }

    @Test
    fun keyChangeMovesEditedNotesIntoTheKey() {
        val out = NoteShaper.snapToKey(listOf(PlayedNote(0.0, 1.0, 61)), 0, Scale.Major)
        // C# is not in C major; C and D are equally near and the lower one wins.
        assertEquals(60, out[0].midi)
    }

    @Test
    fun repeatPlayedCopiesEditedNotes() {
        val out = Arrange.repeatPlayed(listOf(PlayedNote(0.0, 1.0, 60), PlayedNote(2.0, 3.0, 62)), 0.0, 2.0, 2)
        assertEquals(listOf(0.0, 2.0, 4.0), out.map { it.start })
        assertEquals(listOf(60, 60, 62), out.map { it.midi })
    }

    @Test
    fun velocityStartsTheSameForEveryNote() {
        val notes = NoteShaper.shape(listOf(HumNote(0.0, 0.5, 60f), HumNote(0.5, 1.0, 64f)), 0, Scale.Major, 0.0, 120, 0)
        assertEquals(listOf(PlayedNote.DEFAULT_VELOCITY, PlayedNote.DEFAULT_VELOCITY), notes.map { it.velocity })
    }

    @Test
    fun velocityIsKeptThroughEdits() {
        val soft = note.copy(velocity = 0.3f)
        assertEquals(0.3f, NoteEdit.drag(soft, NoteGrab.Move, 0.5, 1, 0.0).velocity)
        assertEquals(0.3f, NoteEdit.drag(soft, NoteGrab.End, 0.5, 0, 0.0).velocity)
        assertEquals(0.3f, NoteShaper.quantize(listOf(soft), 0.5, 120)[0].velocity)
        assertEquals(0.3f, NoteShaper.snapToKey(listOf(soft), 0, Scale.Major)[0].velocity)
        assertEquals(listOf(0.3f, 0.3f), Arrange.repeatPlayed(listOf(soft), 1.0, 2.0, 2).map { it.velocity })
        assertEquals(0.3f, Arrange.deletePlayed(listOf(soft), 0.0, 0.5)[0].velocity)
        assertEquals(listOf(0.3f, 0.3f, 0.3f), Chords.build(listOf(soft), 0, Scale.Major, ChordShape.entries[0]).map { it.velocity })
    }

    @Test
    fun velocityIsClampedAndCanBeEvenedOut() {
        assertEquals(PlayedNote.MIN_VELOCITY, NoteEdit.withVelocity(note, 0f).velocity)
        assertEquals(1f, NoteEdit.withVelocity(note, 3f).velocity)
        val mixed = listOf(note.copy(velocity = 0.2f), note.copy(start = 2.0, end = 2.5, velocity = 1f))
        assertEquals(listOf(PlayedNote.DEFAULT_VELOCITY, PlayedNote.DEFAULT_VELOCITY), NoteEdit.evenVelocities(mixed).map { it.velocity })
    }

    @Test
    fun engineGetsVelocity() {
        val out = NoteShaper.toEngine(listOf(note.copy(velocity = 0.5f)))
        assertEquals(NoteShaper.ENGINE_STRIDE, out.size)
        assertEquals(0.5f, out[3])
    }

    @Test
    fun rekeyGoesBackToTheHumsPitches() {
        // Hummed a little sharp of C#: in C major that snapped to D (or C); in A major it is C#.
        val hum = listOf(HumNote(0.0, 1.0, 61.3f), HumNote(1.0, 2.0, 64.0f))
        val inC = NoteShaper.shape(hum, 0, Scale.Major, 0.0, 120, 0)
        val handEdited = inC + PlayedNote(2.0, 3.0, 66) // a note added by hand (F#)
        val inA = NoteShaper.rekey(handEdited, hum, 0, 0, Scale.Major, 9, Scale.Major)
        assertEquals(listOf(61, 64, 66), inA.map { it.midi })
        val backInC = NoteShaper.rekey(inA, hum, 0, 9, Scale.Major, 0, Scale.Major)
        assertEquals(inC.map { it.midi } + 65, backInC.map { it.midi })
    }
}
