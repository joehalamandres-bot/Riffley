package com.riffley.app.ui

import androidx.compose.ui.geometry.Offset
import com.riffley.app.audio.HumAnalysis
import com.riffley.app.audio.Transport
import com.riffley.app.data.HumSettings
import com.riffley.app.data.NoteEdit
import com.riffley.app.data.NoteGrab
import com.riffley.app.data.PlayedNote
import com.riffley.app.data.Scale
import com.riffley.app.data.Sound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The enlarged note editor's decisions: what a touch means, which note stays picked, and when the editor is on. */
class NoteEditorTest {
    private val half = 14f
    private val edge = 14f
    private val minWidth = 48f

    private fun hit(boxes: List<NoteBox>, x: Float, y: Float, selected: Int) =
        hitNote(boxes, Offset(x, y), selected, half, edge, minWidth)

    private val wide = listOf(NoteBox(100f, 220f, 50f))

    // --- What a touch on a note does ---

    @Test fun aNoteThatIsNotPickedOnlyEverSelects() {
        // Body, both ends and just outside them: never Move, Start or End, so a drag from here can't edit it.
        for (x in listOf(101f, 160f, 219f)) assertEquals(0 to NoteTouch.Select, hit(wide, x, 50f, selected = -1))
        for (x in listOf(101f, 160f, 219f)) assertEquals(0 to NoteTouch.Select, hit(wide, x, 50f, selected = 3))
    }

    @Test fun aPickedNoteMovesFromItsBodyAndStretchesFromItsEnds() {
        assertEquals(0 to NoteTouch.Move, hit(wide, 160f, 50f, 0))
        assertEquals(0 to NoteTouch.End, hit(wide, 215f, 50f, 0))
        assertEquals(0 to NoteTouch.Start, hit(wide, 105f, 50f, 0))
        // The end zones reach past the note, so an end can be caught without landing exactly on it.
        assertEquals(0 to NoteTouch.End, hit(wide, 232f, 50f, 0))
        assertEquals(0 to NoteTouch.Start, hit(wide, 88f, 50f, 0))
        assertNull(hit(wide, 240f, 50f, 0))
        assertNull(hit(wide, 80f, 50f, 0))
    }

    @Test fun nothingIsHitOutsideTheNotesRow() {
        assertNull(hit(wide, 160f, 50f + half + 1f, 0))
        assertNull(hit(wide, 160f, 50f - half - 1f, -1))
        assertEquals(0 to NoteTouch.Select, hit(wide, 160f, 50f + half, -1))
    }

    @Test fun aVeryShortNoteIsTouchedAsIfItWereAtLeastTheMinimumWidth() {
        val short = listOf(NoteBox(100f, 106f, 50f)) // 6 px wide, centred on x = 103
        // Unpicked: anywhere in the 48 px around it picks it.
        assertEquals(0 to NoteTouch.Select, hit(short, 81f, 50f, -1))
        assertEquals(0 to NoteTouch.Select, hit(short, 125f, 50f, -1))
        assertNull(hit(short, 70f, 50f, -1))
        // Picked: a body to move it by, and an end each side to stretch it, none overlapping another.
        assertEquals(0 to NoteTouch.Move, hit(short, 103f, 50f, 0))
        assertEquals(0 to NoteTouch.Start, hit(short, 90f, 50f, 0))
        assertEquals(0 to NoteTouch.End, hit(short, 116f, 50f, 0))
        assertEquals(0 to NoteTouch.Start, hit(short, 70f, 50f, 0))
        assertEquals(0 to NoteTouch.End, hit(short, 135f, 50f, 0))
    }

    @Test fun aPickedNoteKeepsItsBodyEvenWhenNarrow() {
        // Width 30 grows to 48: a third of it is 16, capped at the edge size, so 20 px stay for moving.
        val narrow = listOf(NoteBox(100f, 130f, 50f))
        val grabs = (80..150 step 2).mapNotNull { hit(narrow, it.toFloat(), 50f, 0)?.second }.toSet()
        assertEquals(setOf(NoteTouch.Start, NoteTouch.Move, NoteTouch.End), grabs)
    }

    @Test fun thePickedNoteWinsWhereNotesOverlapAndOtherwiseTheNearestRow() {
        val stacked = listOf(NoteBox(100f, 220f, 50f), NoteBox(100f, 220f, 60f))
        assertEquals(0 to NoteTouch.Move, hit(stacked, 160f, 58f, selected = 0)) // nearer note 1, but 0 is picked
        assertEquals(1 to NoteTouch.Select, hit(stacked, 160f, 58f, selected = -1))
        assertEquals(0 to NoteTouch.Select, hit(stacked, 160f, 52f, selected = -1))
    }

    @Test fun anEndOfAPickedNoteBeatsTheNeighbourItTouches() {
        val pair = listOf(NoteBox(100f, 160f, 50f), NoteBox(160f, 220f, 50f))
        assertEquals(0 to NoteTouch.End, hit(pair, 165f, 50f, selected = 0))
        assertEquals(1 to NoteTouch.Select, hit(pair, 190f, 50f, selected = 0))
        assertEquals(1 to NoteTouch.Select, hit(pair, 165f, 50f, selected = -1)) // only the second is under the finger
    }

    @Test fun movingAndResizingStillUseTheExistingSnappingAndLimits() {
        val note = PlayedNote(1.0, 1.5, 60)
        val grid = 0.3125 // a 1/8 note at 96 BPM
        val moved = NoteEdit.drag(note, NoteGrab.Move, 0.4, 2, grid)
        assertEquals(62, moved.midi)
        assertEquals(0.5, moved.end - moved.start, 1e-9)
        assertEquals(0.0, (moved.start / grid) - Math.rint(moved.start / grid), 1e-9)
        // However far the end is dragged back, the note keeps at least one grid step.
        assertEquals(1.0 + grid, NoteEdit.drag(note, NoteGrab.End, -5.0, 0, grid).end, 1e-9)
        // Dragging an end changes only that end.
        assertEquals(note.start, NoteEdit.drag(note, NoteGrab.End, 0.4, 0, grid).start, 0.0)
        assertEquals(note.end, NoteEdit.drag(note, NoteGrab.Start, 0.2, 0, grid).end, 0.0)
    }

    @Test fun theHandlesAndTheTouchAreOnTheSameSpan() {
        // A wide note is touched by its own ends; a narrow one by a span the minimum wide, centred on it.
        assertEquals(100f to 220f, touchSpan(100f, 220f, 48f))
        assertEquals(79f to 127f, touchSpan(100f, 106f, 48f))
        assertEquals(100f to 148f, touchSpan(100f, 148f, 48f))
        // The picked note's end zone is anchored on the span's end, exactly where its handle is drawn.
        val (e0, e1) = touchSpan(100f, 106f, 48f)
        assertEquals(0 to NoteTouch.End, hit(listOf(NoteBox(100f, 106f, 50f)), e1, 50f, 0))
        assertEquals(0 to NoteTouch.Start, hit(listOf(NoteBox(100f, 106f, 50f)), e0, 50f, 0))
    }

    // --- Which note stays picked ---

    private val notes = listOf(
        PlayedNote(0.0, 0.5, 60), PlayedNote(1.0, 1.5, 62), PlayedNote(2.0, 2.5, 64), PlayedNote(3.0, 3.5, 65),
    )

    @Test fun theSelectionIsFoundAgainByItsNote() {
        val sel = NoteSelection(part = 1, index = 2, note = notes[2])
        assertEquals(2, resolveSelection(sel, 1, notes))
        // The list shifts (an earlier note was deleted): the same note, a place earlier.
        assertEquals(1, resolveSelection(sel, 1, notes.filterIndexed { i, _ -> i != 0 }))
        // The note is gone or was changed (Undo, quantize): nothing is picked.
        assertEquals(-1, resolveSelection(sel, 1, notes.filterIndexed { i, _ -> i != 2 }))
        assertEquals(-1, resolveSelection(sel, 1, notes.mapIndexed { i, n -> if (i == 2) n.copy(midi = 66) else n }))
    }

    @Test fun aSelectionBelongsToItsOwnTrackAndNeverCarriesOver() {
        val sel = NoteSelection(part = 1, index = 0, note = notes[0])
        assertEquals(-1, resolveSelection(sel, 0, notes))
        assertEquals(-1, resolveSelection(null, 1, notes))
    }

    @Test fun identicalNotesResolveToTheNearestOne() {
        val twin = PlayedNote(1.0, 1.5, 62)
        val list = listOf(twin, PlayedNote(0.5, 0.9, 50), twin.copy(), PlayedNote(4.0, 4.5, 70), twin.copy())
        assertEquals(2, resolveSelection(NoteSelection(0, 3, twin), 0, list))
        assertEquals(4, resolveSelection(NoteSelection(0, 9, twin), 0, list))
    }

    @Test fun anEditedNoteStaysPickedWhereverTheTimeOrderPutsIt() {
        // Dragging note 1 later than note 3 re-orders the list; the picked note follows it.
        val edited = notes[1].copy(start = 3.5, end = 4.0, midi = 70)
        val sel = selectionAfterEdit(0, notes, 1, edited)
        val after = NoteEdit.replace(notes, 1, edited)
        assertEquals(3, sel.index)
        assertEquals(sel.index, resolveSelection(sel, 0, after))
        // An edit that keeps the order keeps the place; changing velocity does too.
        assertEquals(2, selectionAfterEdit(0, notes, 2, NoteEdit.withVelocity(notes[2], 0.4f)).index)
        assertEquals(0.4f, selectionAfterEdit(0, notes, 2, NoteEdit.withVelocity(notes[2], 0.4f)).note.velocity, 0f)
    }

    // --- The grid, the button and when the editor is on ---

    @Test fun theGridIsAboutThreeHundredDpWhereThereIsRoomAndShrinksOnSmallScreens() {
        assertEquals(300f, noteGridHeight(600f, 1f), 0f)
        assertEquals(300f, noteGridHeight(456f, 1f), 0f)
        assertEquals(250f, noteGridHeight(406f, 1f), 0f)
        assertEquals(168f, noteGridHeight(300f, 1f), 0f)
        // Larger text leaves less for the grid: it keeps room for the larger controls under it.
        assertTrue(noteGridHeight(500f, 1.4f) < noteGridHeight(500f, 1f))
        assertEquals(168f, noteGridHeight(0f, 2f), 0f)
    }

    private val strings = HumUiState(index = 1, settings = HumSettings(sound = Sound.Strings), hasTake = true, notes = notes)
    // A track with a hum recorded but no notes yet found (or none found), and a track just added, still empty.
    private val none = HumUiState(index = 1, settings = HumSettings(sound = Sound.Strings), hasTake = true)
    private val fresh = HumUiState(index = 1, settings = HumSettings(sound = Sound.Strings))
    private fun analysis() = HumAnalysis(emptyList(), 0.01, FloatArray(100), 0f, 0f, false)
    private fun stateWith(vararg parts: HumUiState, transport: Transport = Transport.Idle, recording: Int = -1) =
        RecorderUiState(parts = parts.toList(), transport = transport, recordingTrack = recording)

    @Test fun editNotesIsOfferedWhereThereAreNotesOrAnAnalysedHum() {
        assertTrue(editNotesOffered(strings))
        assertTrue(editNotesOffered(none.copy(analysis = analysis()))) // "No notes found" can still be looked at
        assertFalse(editNotesOffered(none))
        assertFalse(editNotesOffered(none.copy(analysing = true)))
    }

    @Test fun editNotesIsGreyedOutWhileRecordingOrFindingNotes() {
        assertTrue(editNotesEnabled(stateWith(strings), strings))
        assertFalse(editNotesEnabled(stateWith(strings, transport = Transport.Recording), strings))
        assertFalse(editNotesEnabled(stateWith(strings, transport = Transport.CountIn), strings))
        assertFalse(editNotesEnabled(stateWith(strings, recording = 1), strings))
        assertFalse(editNotesEnabled(stateWith(strings), strings.copy(analysing = true)))
        // Playing does not stop editing: the notes can be changed while they play, as in the track card.
        assertTrue(editNotesEnabled(stateWith(strings, transport = Transport.Playing), strings))
    }

    @Test fun theEditorShowsOnlyWhileItsTrackExistsHasContentAndNothingIsRecording() {
        val state = stateWith(strings)
        assertEquals(strings, openEditor(state, 1))
        assertNull(openEditor(state, -1))
        assertNull(openEditor(state, 0)) // no such track
        assertNull(openEditor(stateWith(fresh), 1)) // a track just added has nothing to edit
        assertNull(openEditor(stateWith(strings, transport = Transport.Recording), 1))
        assertNull(openEditor(stateWith(strings, recording = 1), 1))
        // Opening or closing is a function of the state alone: the notes are the same object either way.
        assertTrue(openEditor(state, 1)!!.notes === strings.notes)
    }

    @Test fun theEditorSaysWhatIsHappeningInsteadOfShowingAnEmptyGrid() {
        assertNull(noteEditorEmptyState(strings))
        assertEquals("Finding the notes…", noteEditorEmptyState(none.copy(analysing = true)))
        assertEquals("No notes found", noteEditorEmptyState(none.copy(analysis = analysis())))
        assertEquals("No notes yet", noteEditorEmptyState(none))
        // Notes win over a stale analysis: nothing is claimed missing when there are notes.
        assertNull(noteEditorEmptyState(strings.copy(analysis = analysis())))
    }

    @Test fun quantizeNamesTheGridItWillUseAndTheGridStartsOnTheTracksOwn() {
        assertEquals("Quantize all notes to 1/8", quantizeActionLabel(0.5))
        assertEquals("Quantize all notes to 1/32", quantizeActionLabel(0.125))
        assertEquals("Quantize all notes to the grid", quantizeActionLabel(0.0))
        assertEquals(0.25, startingGrid(strings.copy(settings = strings.settings.copy(quantizeBeats = 0.25))), 0.0)
        assertEquals(0.5, startingGrid(strings.copy(settings = strings.settings.copy(quantizeBeats = 0.0))), 0.0)
        assertEquals(0.5, startingGrid(strings.copy(settings = strings.settings.copy(quantizeBeats = 0.3))), 0.0)
    }

    @Test fun theGridRowsFollowTheNotesAndOnlyUseTheHumWhenThereAreNone() {
        // Notes set the range (3 semitones of margin, at least 14 rows)...
        assertEquals(57f to 71f, pitchRange(listOf(60f, 68f), listOf(30f, 90f)))
        // ...so a stray hummed pitch far from them doesn't squash the melody.
        assertEquals(40f to 54f, pitchRange(emptyList(), listOf(43.2f, 45f)))
        assertEquals(57f to 75f, pitchRange(emptyList(), emptyList()))
        val wideNotes = pitchRange(listOf(40f, 80f), emptyList())
        assertEquals(37f to 83f, wideNotes)
    }

    @Test fun blackKeysAreOnlyTheFiveRaisedOnes() {
        assertEquals(listOf(1, 3, 6, 8, 10), (0..11).filter { isBlackKey(60 + it) }.map { it })
        assertTrue(isBlackKey(-2))
    }

    @Test fun theFoldedInstrumentSectionSummarisesVoiceKeyAndOctave() {
        assertEquals("Strings · G major", instrumentSummary(strings.copy(settings = HumSettings(sound = Sound.Strings, keyRoot = 7))))
        assertEquals("Soft bass · Eb minor · Octave -1", instrumentSummary(strings.copy(
            settings = HumSettings(sound = Sound.SoftBass, keyRoot = 3, scale = Scale.Minor, octaveShift = -1))))
        assertEquals("Piano · Any note · Octave +2", instrumentSummary(strings.copy(
            settings = HumSettings(sound = Sound.Piano, scale = Scale.Chromatic, octaveShift = 2))))
    }

    @Test fun theSelectionSavesAndRestoresAsItWas() {
        val sel = NoteSelection(1, 2, PlayedNote(2.0, 2.5, 64, 0.55f))
        val saved = with(NoteSelectionSaver) {
            val scope = androidx.compose.runtime.saveable.SaverScope { true }
            scope.save(sel)
        }
        assertNotNull(saved)
        assertEquals(sel, NoteSelectionSaver.restore(saved!!))
        assertNull(NoteSelectionSaver.restore(emptyList<Any>()))
    }
}
