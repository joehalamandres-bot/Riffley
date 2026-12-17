package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The first-hum saving window (review of #65, correction 1): Cancel on an instrument track's card
 * (removeEmptyPart) between Record being accepted and its save answering.
 *
 * These test the extracted decision ([PendingTakes], [PartRemoval]) through [Track], a stand-in
 * that makes the same calls, in the same order, as RiffleyViewModel's beginRecording, commitTake
 * (onStatus sees the transport go idle), the save's onError / after with settleTake, retryUnsaved,
 * discardUnsaved and removeEmptyPart / dropPart / newPart. It is not the ViewModel itself.
 */
class FirstHumSavingTest {
    /** One idea's instrument tracks, as the ViewModel keeps them. */
    private class Track(val part: Int = 0) {
        val raw = Slots.raw(part)
        var parts = setOf(part) // track list: an empty track was just added
        var hasTake = false // a first hum: nothing shown yet
        var analysing = false
        var transportIdle = true
        var recordingTrack = -1
        var pending = PendingTakes()
        var unsaved = UnsavedTakes()
        var engineFrames = 0L // what the engine holds on the hum's raw track
        var messages = mutableListOf<String>()

        val hasContent get() = hasTake || analysing

        fun record() { recordingTrack = raw; pending = pending.accepted(raw) } // beginRecording
        fun countIn() { transportIdle = false }
        fun hum(frames: Long) { engineFrames = frames }
        /** The poll sees the transport idle again: commitTake. */
        fun stopped() { transportIdle = true; recordingTrack = -1 }
        /** The save answered: success (TakeFinish then settleTake). */
        fun saved(replaced: Boolean) {
            if (replaced) { unsaved = unsaved.without(raw); if (engineFrames > 0) analysing = true }
            settle()
        }
        /** The save failed (onError then settleTake). */
        fun saveFailed() {
            unsaved = unsaved.withFailed(raw)
            hasTake = engineFrames > 0
            settle()
        }
        private fun settle() {
            pending = pending.settled(raw)
            if (engineFrames > 0) hasTake = true
        }
        fun retry(ok: Boolean) { if (ok) { unsaved = unsaved.without(raw); analysing = true } }
        fun discard() { unsaved = unsaved.without(raw); engineFrames = 0; hasTake = false } // no saved hum: cleared

        fun cancel(): PartRemoval {
            if (part !in parts) return PartRemoval.Allowed
            val why = PartRemoval.check(
                part, hasContent, transportIdle, RecordingStart.underWay(recordingTrack), pending, unsaved,
            )
            if (why == PartRemoval.Allowed && PartRemoval.mayDrop(part, pending, unsaved)) parts = parts - part
            return why
        }
        fun newPartSlot(): Int = Parts.freeIndex(unsaved.slotsInUse(parts))
    }

    @Test
    fun firstHumThenStopKeepsItsTrackWhileSaving() {
        val t = Track()
        t.record(); t.countIn(); t.hum(48_000); t.stopped()
        // Transport idle, nothing shown yet, save not answered: the track isn't empty, just not shown.
        assertTrue(t.transportIdle)
        assertFalse(t.hasContent)
        assertEquals(PartRemoval.Saving, t.cancel())
        assertTrue(0 in t.parts)
    }

    @Test
    fun cancelBeforeTheCountInBeginsWaitsForTheRecording() {
        val t = Track()
        t.record() // accepted; the engine hasn't started counting in, the screen is still idle
        assertEquals(PartRemoval.RecordingUnderWay, t.cancel())
        assertTrue(0 in t.parts)
    }

    @Test
    fun rapidRepeatedCancelsDuringTheWindowNeverDropTheTrack() {
        val t = Track()
        t.record(); t.countIn(); t.hum(48_000)
        repeat(5) { assertEquals(PartRemoval.NotIdle, t.cancel()) }
        t.stopped()
        repeat(20) { assertEquals(PartRemoval.Saving, t.cancel()) }
        assertTrue(0 in t.parts)
    }

    @Test
    fun successfulSaveShowsTheHumAndKeepsTheTrack() {
        val t = Track()
        t.record(); t.countIn(); t.hum(48_000); t.stopped()
        t.saved(replaced = true)
        assertTrue(t.pending.tracks.isEmpty())
        assertTrue(t.hasTake)
        assertEquals(PartRemoval.HasContent, t.cancel())
        assertTrue(0 in t.parts)
    }

    @Test
    fun aSavedHumShowsEvenIfItsAnalysisDidNotStart() {
        // analyseHum returns early while that track's music is held by a recovery: the hum is on disk regardless.
        val t = Track()
        t.record(); t.countIn(); t.hum(48_000); t.stopped()
        t.pending = t.pending.settled(t.raw); t.hasTake = t.engineFrames > 0 // settleTake alone
        assertEquals(PartRemoval.HasContent, t.cancel())
    }

    @Test
    fun failedSaveKeepsTheTrackAndItsSlotUntilRetrySucceeds() {
        val t = Track()
        t.record(); t.countIn(); t.hum(48_000); t.stopped()
        assertEquals(PartRemoval.Saving, t.cancel())
        t.saveFailed()
        assertTrue(t.unsaved.reserves(0))
        assertEquals(PartRemoval.HasContent, t.cancel()) // it shows as a take now
        t.hasTake = false // even if the screen showed it empty, the unsaved reservation holds
        assertEquals(PartRemoval.Unsaved, t.cancel())
        assertTrue(0 in t.parts)
        // A new track can't take its slot.
        assertEquals(1, t.newPartSlot())
        t.parts = emptySet() // even if it were gone from the list
        assertEquals(1, t.newPartSlot())
        t.parts = setOf(0); t.hasTake = true
        t.retry(ok = false)
        assertEquals(PartRemoval.HasContent, t.cancel())
        assertTrue(t.unsaved.reserves(0))
        t.retry(ok = true)
        assertFalse(t.unsaved.reserves(0))
        assertEquals(PartRemoval.HasContent, t.cancel())
        assertTrue(0 in t.parts)
    }

    @Test
    fun confirmedDiscardOfAFirstHumLeavesAnEmptyTrackThatCancelRemoves() {
        val t = Track()
        t.record(); t.countIn(); t.hum(48_000); t.stopped()
        t.saveFailed()
        t.discard()
        assertEquals(PartRemoval.Allowed, t.cancel())
        assertFalse(0 in t.parts)
        assertEquals(0, t.newPartSlot()) // free again only now
    }

    @Test
    fun anEmptyRecordingIsStillCancelledAndTheTrackRemoved() {
        // Zero usable audio is a cancellation (16 Dec): nothing replaced, the track stays empty.
        val t = Track()
        t.record(); t.countIn(); t.stopped()
        assertEquals(PartRemoval.Saving, t.cancel()) // until the save answers
        t.saved(replaced = false)
        assertFalse(t.hasContent)
        assertEquals(PartRemoval.Allowed, t.cancel())
        assertFalse(0 in t.parts)
    }

    @Test
    fun anEmptyTrackNeverRecordedOnIsCancelledAsBefore() {
        val t = Track()
        assertEquals(PartRemoval.Allowed, t.cancel())
        assertFalse(0 in t.parts)
    }

    @Test
    fun noReservedSlotIsReusedWhileSaving() {
        val t = Track()
        t.record(); t.countIn(); t.hum(48_000); t.stopped()
        t.cancel()
        assertEquals(1, t.newPartSlot()) // the track stays in the list, so slot 0 is in use
    }

    @Test
    fun pendingIsPerTrack() {
        val p = PendingTakes().accepted(Slots.raw(1)).accepted(Slots.GUITAR)
        assertTrue(p.reserves(1))
        assertFalse(p.reserves(0))
        assertFalse(p.reserves(-1))
        assertFalse(p.settled(Slots.raw(1)).reserves(1))
        assertTrue(p.settled(Slots.GUITAR).reserves(1))
        assertEquals(p, p.accepted(-1))
    }

    @Test
    fun otherDropsWaitToo() {
        val pending = PendingTakes().accepted(Slots.raw(2))
        assertFalse(PartRemoval.mayDrop(2, pending, UnsavedTakes()))
        assertFalse(PartRemoval.mayDrop(2, PendingTakes(), UnsavedTakes(parts = setOf(2))))
        assertTrue(PartRemoval.mayDrop(2, PendingTakes(), UnsavedTakes()))
        assertTrue(PartRemoval.mayDrop(1, pending, UnsavedTakes()))
    }

    @Test
    fun contentAndTransportKeepTheirOldSilentRefusals() {
        val none = PendingTakes()
        assertEquals(PartRemoval.HasContent, PartRemoval.check(0, true, true, false, none, UnsavedTakes()))
        assertEquals(PartRemoval.NotIdle, PartRemoval.check(0, false, false, false, none, UnsavedTakes()))
        assertEquals(PartRemoval.Allowed, PartRemoval.check(0, false, true, false, none, UnsavedTakes()))
    }
}
