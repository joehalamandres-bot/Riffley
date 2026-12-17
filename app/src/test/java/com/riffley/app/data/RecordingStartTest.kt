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

    // ---- one recording attempt at a time (#60 review, finding 3) ----

    @Test
    fun aSecondRecordPressBeforeTheCountInStopsInsteadOfStartingAgain() {
        // Record accepted, the engine hasn't begun counting in: the poll still says Idle.
        assertTrue(RecordingStart.pressStops(recordingTrack = 0, countingInOrRecording = false))
        // Counting in or recording: Stop as before.
        assertTrue(RecordingStart.pressStops(recordingTrack = 0, countingInOrRecording = true))
        // Nothing under way: Record starts one.
        assertFalse(RecordingStart.pressStops(recordingTrack = -1, countingInOrRecording = false))
    }

    @Test
    fun everythingElseWaitsUntilTheEngineHasAnswered() {
        // From Record accepted until the app has taken the engine's answer (it then clears the track):
        // Play, Undo, Delete, bar edits, previews and idea changes wait; Stop doesn't.
        assertTrue(RecordingStart.underWay(recordingTrack = 0))
        assertTrue(RecordingStart.underWay(recordingTrack = 3)) // a hum
        assertFalse(RecordingStart.underWay(recordingTrack = -1))
    }

    @Test
    fun aStartTheMusicianStoppedIsNotReportedAsDropped() {
        // Record, then Record again before the count-in: the engine runs start then stop, so the poll
        // may never see the count-in. That is the musician's stop, not the audio dropping the start.
        val track = 0
        assertTrue(RecordingStart.pressStops(track, countingInOrRecording = false))
        assertTrue(RecordingStart.isOver(track, engineIdle = true, engineArmedTrack = -1))
        assertFalse(RecordingStart.sayDidNotStart(sawRun = false, stopAsked = true))
    }

    @Test
    fun aStartTheAudioDroppedIsReported() {
        assertTrue(RecordingStart.sayDidNotStart(sawRun = false, stopAsked = false))
        // It ran (count-in seen): an ordinary end, nothing to report.
        assertFalse(RecordingStart.sayDidNotStart(sawRun = true, stopAsked = false))
        assertFalse(RecordingStart.sayDidNotStart(sawRun = true, stopAsked = true))
    }
}
