package com.riffley.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stale recording state after Record (RS01/RS02 package, with #57's dropped starts). */
class RecordingStartTest {
    @Test
    fun aRecordStillOnItsWayIsNotOver() {
        // Record pressed: the engine has armed the track, the count-in hasn't begun yet.
        assertFalse(RecordingStart.isOver(recordingTrack = 0, engineIdle = true, engineArmedTrack = 0))
        // Counting in or recording.
        assertFalse(RecordingStart.isOver(recordingTrack = 0, engineIdle = false, engineArmedTrack = 0))
    }

    @Test
    fun aDroppedStartIsOver() {
        // The streams closed before the count-in: the engine dropped it, idle and nothing armed.
        assertTrue(RecordingStart.isOver(recordingTrack = 0, engineIdle = true, engineArmedTrack = -1))
        assertTrue(RecordingStart.isOver(recordingTrack = 3, engineIdle = true, engineArmedTrack = -1)) // a hum
    }

    @Test
    fun aRunThatEndedBetweenPollsIsOver() {
        assertTrue(RecordingStart.isOver(recordingTrack = 0, engineIdle = true, engineArmedTrack = -1))
    }

    @Test
    fun withoutARecordingNothingIsOver() {
        assertFalse(RecordingStart.isOver(recordingTrack = -1, engineIdle = true, engineArmedTrack = -1))
        assertFalse(RecordingStart.isOver(recordingTrack = -1, engineIdle = false, engineArmedTrack = 0))
    }

    @Test
    fun streamsWaitForARecordingOnItsWay() {
        assertFalse(RecordingStart.mayReopenStreams(recordingTrack = 0))
        assertTrue(RecordingStart.mayReopenStreams(recordingTrack = -1))
    }
}
