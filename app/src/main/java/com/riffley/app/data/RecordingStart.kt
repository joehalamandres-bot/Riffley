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
}
