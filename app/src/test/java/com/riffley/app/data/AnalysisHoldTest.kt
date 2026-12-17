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
    fun onlyTheTrackBeingAnalysedHasItsNotesHeld() {
        assertFalse(AnalysisHold.mayEditNotes(1, listOf(1)))
        assertTrue(AnalysisHold.mayEditNotes(0, listOf(1)))
        assertTrue(AnalysisHold.mayEditNotes(1, emptyList()))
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
