package com.riffley.app.ui

import com.riffley.app.audio.HumAnalysis
import com.riffley.app.audio.Transport
import com.riffley.app.data.HumSettings
import com.riffley.app.data.Lane
import com.riffley.app.data.LiveNote
import com.riffley.app.data.LivePitch
import com.riffley.app.data.Mix
import com.riffley.app.data.PlayedNote
import com.riffley.app.data.SongSettings
import com.riffley.app.data.TunerReading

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
    val drums: DrumUiState = DrumUiState(),
    val tuner: TunerUiState = TunerUiState(),
    val ideas: IdeasUiState = IdeasUiState(),
    /** The track Record records onto (DAW-style record arm): Guitar or Melody. */
    val armed: Lane = Lane.Guitar,
    /** Record guitar adds bars after the take (from [continueFromBar]) instead of replacing it. */
    val continueTake: Boolean = false,
    /** The bar (from 1) a continued take starts at: the first bar after the take. */
    val continueFromBar: Int = 1,
    /** Whole bars in the idea (the guitar take, rounded up); 0 before there is one. */
    val songBars: Int = 0,
    /** Share is mixing the idea down to a file (a second or two). */
    val exporting: Boolean = false,
    /** A file ready to share: the screen opens the phone's share sheet, then calls shareOpened(). */
    val share: ShareRequest? = null,
) {
    private val takingTake: Boolean get() = transport == Transport.Recording || transport == Transport.CountIn
    /** Counting in for, or recording, the guitar. */
    val recordingGuitar: Boolean get() = takingTake && recordingTrack == GUITAR_TRACK
    /** Counting in for, or recording, a hum. */
    val recordingHum: Boolean get() = takingTake && recordingTrack == HUM_RAW_TRACK
}

/** The mixed-down idea as an audio file, to hand to the phone's share sheet. */
data class ShareRequest(val path: String, val mimeType: String, val title: String)

/** The open idea and the list of saved ideas. Everything saves as it happens. */
data class IdeasUiState(
    val currentId: String = "",
    /** The open idea's name, shown as the song title (tap to rename). */
    val currentName: String = "",
    /** The Ideas list is showing. */
    val listOpen: Boolean = false,
    /** Most recently changed first. */
    val list: List<IdeaUi> = emptyList(),
)

data class IdeaUi(val id: String, val name: String, val updatedMillis: Long)

/** The chromatic tuner. */
data class TunerUiState(
    val open: Boolean = false,
    /** What the mic hears now; null when there is no clear note. */
    val reading: TunerReading? = null,
    /** The guitar string (0 = low E .. 5 = high E) the note is nearest to; -1 with no reading. */
    val nearestString: Int = -1,
)

/** The drum track and the drum finder (tap pads and matching grooves). */
data class DrumUiState(
    /** The groove library and drum sounds are loaded. */
    val ready: Boolean = false,
    /** The finder (pads and matches) is showing. */
    val finderOpen: Boolean = false,
    /** Taps are being taken: the song is playing for you to tap along. */
    val tapping: Boolean = false,
    val kickTaps: Int = 0,
    val snareTaps: Int = 0,
    /** Best matches first. Empty until something has been tapped. */
    val matches: List<GrooveUi> = emptyList(),
    /** The groove playing as a preview, if any. */
    val auditioningId: Int? = null,
    /** The groove on the drum track, if any. */
    val chosen: GrooveUi? = null,
    /** The song isn't in 4/4: the library only has 4/4 grooves. */
    val needsFourFour: Boolean = false,
    /** Styles to browse without tapping ("Rock", "Funk", ...), most grooves first. */
    val styles: List<String> = emptyList(),
    /** The style being browsed (one of [styles]), or null before one is picked. */
    val browseStyle: String? = null,
    /** Grooves of [browseStyle] to preview, nearest the song's tempo first. */
    val browse: List<GrooveUi> = emptyList(),
)

/** A groove in the list. */
data class GrooveUi(
    val id: Int,
    /** How well it matches the taps, 0..100; null for the chosen groove shown on its own. */
    val percent: Int?,
    /** "Rock", "Funk", "Hip-hop", ... */
    val style: String,
    /** The tempo the drummer played it at (it plays at the song's tempo). */
    val originalBpm: Int,
    val drummer: Int,
)

/** The headphone-free hum test. */
data class HumUiState(
    val settings: HumSettings = HumSettings(),
    val hasTake: Boolean = false,
    val analysing: Boolean = false,
    val analysis: HumAnalysis? = null,
    val notes: List<PlayedNote> = emptyList(),
    /** The notes were changed by hand (dragged, resized, deleted): they no longer follow the hum. */
    val edited: Boolean = false,
    /** While a hum is recorded: the pitch heard so far (song time), for the live piano roll. */
    val livePitch: List<LivePitch> = emptyList(),
    /** While a hum is recorded: rough notes made from [livePitch]. A preview; the real notes come after Stop. */
    val liveNotes: List<LiveNote> = emptyList(),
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
