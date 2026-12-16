package com.riffley.app.data

/**
 * Whether a recording the app asked for is still on its way. The engine arms
 * the track as soon as Record is pressed (before the audio thread starts the
 * count-in) and disarms it when the run ends, however it ends: Stop, the end
 * of "record N bars", or the audio streams closing before the count-in began
 * (headphones in or out, the mic reopening, the app going to the background).
 */
object RecordingStart {
    /**
     * The recording on [recordingTrack] (-1 = none) is over, or never began:
     * the engine is idle and nothing is armed. Its take must then be committed
     * (which writes nothing if nothing was recorded), so no stale recording
     * state lingers: an instrument track kept silent for its hum is heard
     * again, and a later stop can't commit against a recording long gone.
     */
    fun isOver(recordingTrack: Int, engineIdle: Boolean, engineArmedTrack: Int): Boolean =
        recordingTrack >= 0 && engineIdle && engineArmedTrack < 0

    /** Reopening the audio streams (mic on or off) would drop a recording that is on its way: wait. */
    fun mayReopenStreams(recordingTrack: Int): Boolean = recordingTrack < 0

    /**
     * One recording attempt at a time: from the moment Record is accepted until the engine has
     * confirmed how it ended (the app then clears [recordingTrack] and saves on the save queue).
     * Until then Record and Play only stop it (Stop stays immediate), and nothing else may start
     * the transport, restore or edit tracks, reopen the streams or change the idea.
     */
    fun underWay(recordingTrack: Int): Boolean = recordingTrack >= 0

    /** What a press of Record (or Play) does now: stop the attempt under way, or start a new one. */
    fun pressStops(recordingTrack: Int, countingInOrRecording: Boolean): Boolean =
        underWay(recordingTrack) || countingInOrRecording

    /**
     * The attempt ended without the poll ever seeing it count in. The musician is told it didn't
     * start only if they didn't stop it themselves (a quick second press stops it before it begins).
     */
    fun sayDidNotStart(sawRun: Boolean, stopAsked: Boolean): Boolean = !sawRun && !stopAsked

    const val WAIT_MESSAGE = "One moment, the recording is starting."
}
