package com.riffley.app.data

import com.riffley.app.audio.parseHumAnalysis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RS04: while a new hum is saved and analysed, Record, Play, the click and drum
 * previews wait (the engine refuses them too); everything else carries on.
 */
class AnalysisHoldTest {
    private val hum1 = Slots.raw(1)

    @Test
    fun nothingHeldWhenNoHumIsOnItsWay() {
        assertFalse(AnalysisHold.blocksStart(emptyList(), PendingTakes()))
        // A guitar take being saved doesn't hold starts (its own save gate does what's needed).
        assertFalse(AnalysisHold.blocksStart(emptyList(), PendingTakes().accepted(GUITAR_TRACK_FOR_TEST)))
    }

    @Test
    fun aHumBeingSavedOrAnalysedHoldsStarts() {
        // From Record accepted, through its save...
        assertTrue(AnalysisHold.blocksStart(emptyList(), PendingTakes().accepted(hum1)))
        // ...and its analysis (or the wait for an idle transport before it).
        assertTrue(AnalysisHold.blocksStart(listOf(1), PendingTakes()))
        // Settled and analysed: free again.
        assertFalse(AnalysisHold.blocksStart(emptyList(), PendingTakes().accepted(hum1).settled(hum1)))
    }

    @Test
    fun onlyTheAffectedTrackIsBusy() {
        val none = PendingTakes()
        val clean = UnsavedTakes()
        assertTrue(AnalysisHold.trackBusy(1, listOf(1), none, clean))
        assertFalse(AnalysisHold.trackBusy(0, listOf(1), none, clean)) // other tracks stay editable
        assertFalse(AnalysisHold.trackBusy(-1, listOf(1), none, clean)) // no bass track
        assertTrue(AnalysisHold.trackBusy(1, emptyList(), none.accepted(hum1), clean)) // saving
        assertTrue(AnalysisHold.trackBusy(1, emptyList(), none, clean.withFailed(hum1))) // failed save, retry pending
        assertFalse(AnalysisHold.trackBusy(1, emptyList(), none, clean))
    }

    /** The guard is never stored: it follows the states, so every way out of them releases it. */
    @Test
    fun theGuardEndsWithEveryWayOutOfTheHumLifecycle() {
        fun busy(analysing: List<Int>, pending: PendingTakes, unsaved: UnsavedTakes) = AnalysisHold.trackBusy(1, analysing, pending, unsaved)
        val accepted = PendingTakes().accepted(hum1)
        assertTrue(busy(emptyList(), accepted, UnsavedTakes()))
        // Cancelled (replaced nothing): settled, no analysis.
        assertFalse(busy(emptyList(), accepted.settled(hum1), UnsavedTakes()))
        // Saved: analysing until the analysis ends (done, failed or no notes).
        assertTrue(busy(listOf(1), accepted.settled(hum1), UnsavedTakes()))
        assertFalse(busy(emptyList(), accepted.settled(hum1), UnsavedTakes()))
        // Save failed: held unsaved; a retry that works analyses, a confirmed Discard frees it.
        val failed = UnsavedTakes().withFailed(hum1)
        assertTrue(busy(emptyList(), accepted.settled(hum1), failed))
        assertTrue(busy(listOf(1), PendingTakes(), failed.without(hum1)))
        assertFalse(busy(emptyList(), PendingTakes(), failed.without(hum1)))
    }

    @Test
    fun onlyNoteChangingSettingsWait() {
        val s = HumSettings()
        for (next in listOf(
            s.copy(keyRoot = 2), s.copy(scale = Scale.entries.first { it != s.scale }), s.copy(octaveShift = 1),
            s.copy(quantizeBeats = 0.25), s.copy(chords = true), s.copy(removeEcho = false), s.copy(keyFromChords = false),
            s.copy(chordShape = ChordShape.entries.first { it != s.chordShape }),
        )) assertTrue(next.toString(), AnalysisHold.changesNotes(s, next))
        assertFalse(AnalysisHold.changesNotes(s, s.copy(sound = Sound.entries.first { it != s.sound })))
        assertFalse(AnalysisHold.changesNotes(s, s.copy(hearCleanHum = true)))
        assertFalse(AnalysisHold.changesNotes(s, s))
    }

    @Test
    fun aHumOnItsWayIsNotALeftoverRecovery() {
        assertEquals(setOf(1), AnalysisHold.inProgress(emptyList(), PendingTakes().accepted(hum1), UnsavedTakes()))
        assertEquals(setOf(2), AnalysisHold.inProgress(listOf(2), PendingTakes().accepted(0), UnsavedTakes()))
        assertTrue(AnalysisHold.inProgress(emptyList(), PendingTakes(), UnsavedTakes()).isEmpty())
    }

    @Test
    fun theMessageSaysWhatIsHappening() {
        assertTrue(AnalysisHold.MESSAGE.contains("notes"))
    }

    @Test
    fun nativeAnalysisResultsAreReadAsBefore() {
        assertNull(parseHumAnalysis(FloatArray(0)))
        val a = parseHumAnalysis(floatArrayOf(1f, 0.01f, 12f, 25f, 1f, 0.5f, 1.25f, 57f, 0f, 57f, 57f))!!
        assertEquals(1, a.notes.size)
        assertEquals(0.5, a.notes[0].start, 1e-6)
        assertEquals(1.25, a.notes[0].end, 1e-6)
        assertEquals(57f, a.notes[0].pitch)
        assertEquals(3, a.pitchTrack.size)
        assertTrue(a.echoCancelled)
        assertEquals(25f, a.delayMs)
    }

    private companion object {
        const val GUITAR_TRACK_FOR_TEST = 0
    }
}
