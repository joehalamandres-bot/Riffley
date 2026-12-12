package com.riffley.app.ui

import com.riffley.app.audio.HumAnalysis
import com.riffley.app.audio.Transport
import com.riffley.app.data.HumSettings
import com.riffley.app.data.Mix
import com.riffley.app.data.PlayedNote
import com.riffley.app.data.SongSettings

// The contract between the screens and the rest of the app: everything a
// screen can show (this file) and everything it can ask for (RecorderActions).
// Screens get these two things and nothing else. See UI_GUIDE.md.

/** Everything the recorder screen shows. */
data class RecorderUiState(
    val settings: SongSettings = SongSettings(),
    val engineReady: Boolean = false,
    val micReady: Boolean = false,
    val transport: Transport = Transport.Idle,
    /** Beat in the bar being heard now, 0-based; -1 when none. */
    val beatInBar: Int = -1,
    /** Increases on every beat, so the UI can flash. */
    val beatCounter: Long = -1,
    /** Count-in beats still to come (4, 3, 2, 1); 0 outside the count-in. */
    val countInLeft: Int = 0,
    /** Bar number in the song, from 1; 0 when stopped or counting in. */
    val bar: Int = 0,
    val positionSeconds: Double = 0.0,
    val take: TakeUi = TakeUi(),
    val inputLevel: Float = 0f,
    val message: String? = null,
    val hum: HumUiState = HumUiState(),
    /** Which track the recording in progress goes to, -1 if none. */
    val recordingTrack: Int = -1,
    /** What Undo would undo ("Undo cut", "Undo delete", "Undo new take"); null when there is nothing. */
    val undoLabel: String? = null,
    /** Mute and solo of each lane. Play always plays the whole song through this. */
    val mix: Mix = Mix(),
) {
    private val takingTake: Boolean get() = transport == Transport.Recording || transport == Transport.CountIn
    /** Counting in for, or recording, the guitar. */
    val recordingGuitar: Boolean get() = takingTake && recordingTrack == GUITAR_TRACK
    /** Counting in for, or recording, a hum. */
    val recordingHum: Boolean get() = takingTake && recordingTrack == HUM_RAW_TRACK
}

/** The headphone-free hum test. */
data class HumUiState(
    val settings: HumSettings = HumSettings(),
    val hasTake: Boolean = false,
    val analysing: Boolean = false,
    val analysis: HumAnalysis? = null,
    val notes: List<PlayedNote> = emptyList(),
)

/** Track 1's take as drawn in its lane. */
data class TakeUi(
    /** Length of the whole recording, including any part trimmed off. */
    val seconds: Double = 0.0,
    /** Where the take is cut, in seconds; null when it plays in full. */
    val trimSeconds: Double? = null,
    /** The cut was made automatically after recording: offer Undo. */
    val autoTrimmed: Boolean = false,
    /** Loudness of the take, one value (0..1) per 10 ms. */
    val peaks: FloatArray = FloatArray(0),
    val live: Boolean = false,
) {
    val hasAudio: Boolean get() = seconds > 0.0
}
