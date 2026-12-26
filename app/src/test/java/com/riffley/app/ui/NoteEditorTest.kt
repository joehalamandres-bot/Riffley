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
import com.riffley.app.data.noteName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The enlarged note editor's decisions: what a touch means, which note stays picked, and when the editor is on. */
class NoteEditorTest {
    private val rowHalf = 8f // half the drawn height of a note
    private val half = 14f // half the touch height of a row
    private val edge = 14f
    private val handleR = 10f
    private val minWidth = 48f

    private fun hit(boxes: List<NoteBox>, x: Float, y: Float, selected: Int) =
        hitNote(boxes, Offset(x, y), selected, rowHalf, half, edge, handleR, minWidth)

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

    // --- Notes side by side: the picked note's reach never takes a visible neighbour ---

    /** Three short notes 8 px apart, so each one's 48 px touch span overlaps both neighbours. */
    private val dense = listOf(NoteBox(100f, 104f, 50f), NoteBox(112f, 116f, 50f), NoteBox(124f, 128f, 50f))

    @Test fun aVisibleNeighbourCanBeSelectedWhateverReachThePickedNoteHas() {
        // Note 1 is picked; its span (90 to 138) covers both neighbours' drawn boxes.
        assertEquals(0 to NoteTouch.Select, hit(dense, 102f, 50f, selected = 1))
        assertEquals(2 to NoteTouch.Select, hit(dense, 126f, 50f, selected = 1))
        // Its own body still moves it, and beyond the neighbours the reach still catches its ends.
        assertEquals(1 to NoteTouch.Move, hit(dense, 114f, 50f, selected = 1))
        assertEquals(1 to NoteTouch.Start, hit(dense, 90f, 50f, selected = 1))
        assertEquals(1 to NoteTouch.End, hit(dense, 138f, 50f, selected = 1))
        // The same touches with nothing picked select the same notes.
        assertEquals(0 to NoteTouch.Select, hit(dense, 102f, 50f, selected = -1))
        assertEquals(2 to NoteTouch.Select, hit(dense, 126f, 50f, selected = -1))
    }

    @Test fun aTouchThatBeginsOnAnAdjacentNoteNeverEditsAnything() {
        // Whatever note is picked, a touch on a different visible note is only ever a selection, so a drag that
        // begins there navigates and can't turn into a move or a resize.
        for (picked in dense.indices) for (note in dense.indices) {
            if (note == picked) continue
            val x = (dense[note].x0 + dense[note].x1) / 2
            val h = hit(dense, x, 50f, picked)
            if (h == note to NoteTouch.Select) continue
            // The one other outcome: the picked note's own handle is drawn over this note. A drag from there
            // resizes the picked note, but a tap that doesn't move still picks this note (noteBehindHandle).
            assertTrue("picked $picked, touching $note: $h", h != null && h.first == picked && h.second != NoteTouch.Move)
            assertEquals(note, noteBehindHandle(dense, Offset(x, 50f), picked, rowHalf))
        }
    }

    @Test fun aTapOnAHandleCoveringAShortNeighbourPicksTheNeighbour() {
        // Note 0 is picked and its far handle (at 126) is drawn right over note 2's body.
        assertEquals(0 to NoteTouch.End, hit(dense, 126f, 50f, selected = 0))
        assertEquals(2, noteBehindHandle(dense, Offset(126f, 50f), 0, rowHalf))
        // Where no other note is drawn, a handle has nothing behind it.
        assertNull(noteBehindHandle(dense, Offset(90f, 50f), 1, rowHalf))
        assertNull(noteBehindHandle(dense, Offset(114f, 50f), 1, rowHalf)) // the picked note itself doesn't count
        assertNull(noteBehindHandle(dense, Offset(126f, 80f), 0, rowHalf)) // another row
    }

    @Test fun theSpaceBetweenShortNotesGoesToTheNearestNote() {
        // Neither drawn box is under the finger; the touch spans overlap and the nearer centre takes it.
        assertEquals(0 to NoteTouch.Select, hit(dense, 107f, 50f, selected = -1))
        assertEquals(1 to NoteTouch.Select, hit(dense, 110f, 50f, selected = -1))
        // With note 1 picked, space beside it is its own to stretch or move by.
        assertEquals(1 to NoteTouch.Move, hit(dense, 108f, 50f, selected = 1))
    }

    @Test fun theHandleIsOnTopWhereItCoversANeighbour() {
        // The picked note's drawn handle sits at 138 and the neighbour's box ends at 128: only the handle itself
        // (within its radius) is the picked note's, the neighbour's box is not.
        assertEquals(1 to NoteTouch.End, hit(dense, 134f, 50f, selected = 1))
        assertEquals(2 to NoteTouch.Select, hit(dense, 127f, 50f, selected = 1))
    }

    @Test fun anEditCanStillBeStartedOnAPickedShortNoteWithNeighboursClose() {
        // Move from the body, resize from the handles: the picked note keeps every grab, only not at neighbours.
        val grabs = (80..150).mapNotNull { hit(dense, it.toFloat(), 50f, 1)?.takeIf { h -> h.first == 1 }?.second }.toSet()
        assertEquals(setOf(NoteTouch.Start, NoteTouch.Move, NoteTouch.End), grabs)
    }

    // --- Which note stays picked ---

    private val notes = listOf(
        PlayedNote(0.0, 0.5, 60), PlayedNote(1.0, 1.5, 62), PlayedNote(2.0, 2.5, 64), PlayedNote(3.0, 3.5, 65),
    )

    private fun track(list: List<PlayedNote>, index: Int = 1, partId: Long = 7L) =
        HumUiState(index = index, settings = HumSettings(sound = Sound.Strings, partId = partId), hasTake = true, notes = list)

    @Test fun theSelectionIsFoundAgainByItsNote() {
        val sel = selectionOf(track(notes), 2)!!
        assertEquals(2, resolveSelection(sel, track(notes)))
        // The list shifts (an earlier note was deleted): the same note, a place earlier.
        assertEquals(1, resolveSelection(sel, track(notes.filterIndexed { i, _ -> i != 0 })))
        // The note is gone or was changed (Undo, quantize): nothing is picked.
        assertEquals(-1, resolveSelection(sel, track(notes.filterIndexed { i, _ -> i != 2 })))
        assertEquals(-1, resolveSelection(sel, track(notes.mapIndexed { i, n -> if (i == 2) n.copy(midi = 66) else n })))
        assertEquals(-1, resolveSelection(null, track(notes)))
        assertNull(selectionOf(track(notes), 9))
    }

    @Test fun aSelectionBelongsToItsOwnTrackAndNeverCarriesOver() {
        val sel = selectionOf(track(notes), 0)!!
        assertEquals(-1, resolveSelection(sel, track(notes, index = 0))) // another slot
        assertEquals(-1, resolveSelection(sel, track(notes, partId = 8L))) // the same slot, replaced by another track
        assertEquals(0, resolveSelection(sel, track(notes)))
    }

    @Test fun identicalNotesAreNeverMistakenForEachOther() {
        val twin = PlayedNote(1.0, 1.5, 62)
        val list = listOf(twin, PlayedNote(0.5, 0.9, 50), twin.copy(), PlayedNote(4.0, 4.5, 70))
        // Still at its own place: that one.
        assertEquals(2, resolveSelection(NoteSelection(1, 7L, 2, twin), track(list)))
        assertEquals(0, resolveSelection(NoteSelection(1, 7L, 0, twin), track(list)))
        // Its place no longer holds it and two notes look the same: which was picked can't be told, so none.
        assertEquals(-1, resolveSelection(NoteSelection(1, 7L, 3, twin), track(list)))
        assertEquals(-1, resolveSelection(NoteSelection(1, 7L, 9, twin), track(list)))
        // A single match elsewhere is unambiguous.
        assertEquals(3, resolveSelection(NoteSelection(1, 7L, 0, PlayedNote(4.0, 4.5, 70)), track(list)))
    }

    @Test fun anEditedNoteStaysPickedWhereverTheTimeOrderPutsIt() {
        // Dragging note 1 later than note 3 re-orders the list; the picked note follows it.
        val edited = notes[1].copy(start = 3.5, end = 4.0, midi = 70)
        val sel = selectionAfterEdit(track(notes), 1, edited)
        val after = track(NoteEdit.replace(notes, 1, edited))
        assertEquals(3, sel.index)
        assertEquals(sel.index, resolveSelection(sel, after))
        assertEquals(7L, sel.partId)
        // An edit that keeps the order keeps the place; changing velocity does too.
        assertEquals(2, selectionAfterEdit(track(notes), 2, NoteEdit.withVelocity(notes[2], 0.4f)).index)
        assertEquals(0.4f, selectionAfterEdit(track(notes), 2, NoteEdit.withVelocity(notes[2], 0.4f)).note.velocity, 0f)
    }

    @Test fun undoNeverMovesThePickToAnotherNote() {
        // D (index 3) is picked, then dragged to a new pitch: the pick follows the edited D.
        val sel0 = selectionOf(track(notes), 3)!!
        val edited = notes[3].copy(midi = 70)
        val afterEdit = track(NoteEdit.replace(notes, 3, edited))
        val sel1 = selectionAfterEdit(track(notes), 3, edited)
        assertEquals(3, resolveSelection(sel1, afterEdit))
        assertEquals(sel0.note, notes[3])
        // Undo brings the old D back. The edited note is gone: nothing is picked (index 3 is now the old D, which a
        // position-only pick would have silently kept), and the stale pick is dropped for good.
        assertEquals(-1, resolveSelection(sel1, track(notes)))
        assertNull(reconcileSelection(sel1, track(notes)))
        // ...even if a note like it comes back later.
        assertNull(reconcileSelection(reconcileSelection(sel1, track(notes)), afterEdit))
    }

    @Test fun anUndoThatShiftsTheListKeepsThePickOnTheSameNoteOrDropsIt() {
        val sel = selectionOf(track(notes), 2)!!
        // A note was inserted before it (Undo of a delete): same note, one place later; the pick is refreshed.
        val inserted = listOf(PlayedNote(0.2, 0.4, 55)) + notes
        assertEquals(3, resolveSelection(sel, track(inserted)))
        assertEquals(3, reconcileSelection(sel, track(inserted))!!.index)
        // Quantize changed every note: nothing is picked.
        val quantized = notes.map { it.copy(start = it.start + 0.01) }
        assertNull(reconcileSelection(sel, track(quantized)))
    }

    @Test fun theSelectionDoesNotSurviveAReplacedOrRemovedTrack() {
        val sel = selectionOf(track(notes), 1)!!
        assertNull(reconcileSelection(sel, track(notes, partId = 99L)))
        assertNull(reconcileSelection(sel, track(notes, index = 2)))
        assertNull(reconcileSelection(sel, track(emptyList())))
        assertEquals(sel, reconcileSelection(sel, track(notes)))
        assertNull(reconcileSelection(null, track(notes)))
    }

    @Test fun whatTheScreenReaderSaysFollowsTheNotesAsTheyAre() {
        val first = noteGridDescription(notes, 1)
        assertTrue(first, first.contains("4 notes") && first.contains(noteName(62)))
        // The picked note's pitch is edited: the description changes with it, though the count and the pick don't.
        val edited = notes.mapIndexed { i, n -> if (i == 1) n.copy(midi = 70) else n }
        val second = noteGridDescription(edited, 1)
        assertTrue(second, second.contains(noteName(70)) && !second.contains(noteName(62)))
        assertEquals("Selected note ${noteName(70)}", selectedNoteDescription(edited[1]))
        assertEquals("Note grid, 4 notes", noteGridDescription(notes, -1))
    }

    // --- The grid, the button and when the editor is on ---

    @Test fun theGridIsAboutThreeHundredDpWhereThereIsRoomAndShrinksOnSmallScreens() {
        assertEquals(300f, noteGridHeight(700f, 1f), 0f)
        assertEquals(300f, noteGridHeight(562f, 1f), 0f)
        assertEquals(250f, noteGridHeight(512f, 1f), 0f)
        assertEquals(168f, noteGridHeight(300f, 1f), 0f)
        // Larger text leaves less for the grid: it keeps room for the larger controls under it.
        assertTrue(noteGridHeight(500f, 1.4f) < noteGridHeight(500f, 1f))
        assertEquals(168f, noteGridHeight(0f, 2f), 0f)
        // Open choices take room from the grid instead of pushing it away, but never below its least.
        assertTrue(noteGridHeight(640f, 1f, quantizeOpen = true) < noteGridHeight(640f, 1f))
        assertTrue(noteGridHeight(700f, 1f, settingsOpen = true) < noteGridHeight(700f, 1f))
        assertEquals(168f, noteGridHeight(500f, 1f, quantizeOpen = true, settingsOpen = true), 0f)
        assertEquals(300f, noteGridHeight(900f, 1f, quantizeOpen = true), 0f)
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

    @Test fun theEditorIsNotOpenedOverTheTunerOrTheIdeasList() {
        // Those cards open in the arrangement, which the editor covers: not offered, and an open editor closes.
        val tuner = stateWith(strings).copy(tuner = TunerUiState(open = true))
        val ideas = stateWith(strings).copy(ideas = IdeasUiState(listOpen = true))
        assertFalse(editNotesEnabled(tuner, strings))
        assertFalse(editNotesEnabled(ideas, strings))
        assertNull(openEditor(tuner, 1))
        assertNull(openEditor(ideas, 1))
        assertNotNull(openEditor(stateWith(strings), 1))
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
        val sel = NoteSelection(1, 123456789012L, 2, PlayedNote(2.0, 2.5, 64, 0.55f))
        val saved = with(NoteSelectionSaver) {
            val scope = androidx.compose.runtime.saveable.SaverScope { true }
            scope.save(sel)
        }
        assertNotNull(saved)
        assertEquals(sel, NoteSelectionSaver.restore(saved!!))
        assertNull(NoteSelectionSaver.restore(emptyList<Any>()))
    }
}
