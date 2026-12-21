package com.riffley.app.ui

import com.riffley.app.audio.HumAnalysis
import com.riffley.app.audio.Transport
import com.riffley.app.data.HumSettings
import com.riffley.app.data.Lane
import com.riffley.app.data.LiveNote
import com.riffley.app.data.LivePitch
import com.riffley.app.data.MAX_PARTS
import com.riffley.app.data.Effects
import com.riffley.app.data.Mix
import com.riffley.app.data.Parts
import com.riffley.app.data.Slots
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
    /** Where Play starts in the song (tap the guitar waveform to move it; on a beat). 0 = the top. */
    val playFromSeconds: Double = 0.0,
    val take: TakeUi = TakeUi(),
    val inputLevel: Float = 0f,
    val message: String? = null,
    /**
     * The instrument tracks (hummed or generated notes), in track order, up to
     * MAX_PARTS. Includes a track just added that has nothing in it yet.
     */
    val parts: List<HumUiState> = emptyList(),
    /** Which track the recording in progress goes to, -1 if none. */
    val recordingTrack: Int = -1,
    /** What Undo would undo ("Undo cut", "Undo delete", "Undo new take"); null when there is nothing. */
    val undoLabel: String? = null,
    /** Mute and solo of each lane. Play always plays the whole song through this. */
    val mix: Mix = Mix(),
    /** Each lane's sound (EQ, even out, pan, room, echo), behind the track's Sound row. */
    val fx: Effects = Effects(),
    val drums: DrumUiState = DrumUiState(),
    val tuner: TunerUiState = TunerUiState(),
    val ideas: IdeasUiState = IdeasUiState(),
    /**
     * The track Record records onto (DAW-style record arm): Guitar or an instrument
     * track ([Lane.Part]). Null = nothing armed: the mic is closed and Record is greyed out.
     */
    val armed: Lane? = Lane.Guitar,
    /** Record guitar adds bars after the take (from [continueFromBar]) instead of replacing it. */
    val continueTake: Boolean = false,
    /** The bar (from 1) a continued take starts at: the first bar after the take. */
    val continueFromBar: Int = 1,
    /** Whole bars in the idea (the guitar take, rounded up); 0 before there is one. */
    val songBars: Int = 0,
    /** The guitar take's chord chart and the bass written from it. */
    val chords: ChordsUiState = ChordsUiState(),
    /** Share is mixing the idea down to a file (a second or two). */
    val exporting: Boolean = false,
    /** A file ready to share: the screen opens the phone's share sheet, then calls shareOpened(). */
    val share: ShareRequest? = null,
    /**
     * A new recording couldn't be saved and exists only until Riffley closes. Shown for as long
     * as it lasts, with Save (tries again) and Discard (confirm first: goes back to the saved version).
     */
    val unsaved: UnsavedUi? = null,
) {
    private val takingTake: Boolean get() = transport == Transport.Recording || transport == Transport.CountIn
    /** Counting in for, or recording, the guitar. */
    val recordingGuitar: Boolean get() = takingTake && recordingTrack == GUITAR_TRACK
    /** The instrument track a hum is being counted in for or recorded onto, -1 if none. */
    val recordingPart: Int get() = if (takingTake) Slots.partOfRaw(recordingTrack) else -1
    /** Counting in for, or recording, a hum. */
    val recordingHum: Boolean get() = recordingPart >= 0

    /** Instrument track [index], or null if there is none. */
    fun part(index: Int): HumUiState? = parts.firstOrNull { it.index == index }
    /** Another instrument track can be added (fewer than MAX_PARTS). */
    val canAddPart: Boolean get() = parts.size < MAX_PARTS
    /** The written bass track is still as written, so chord changes rewrite it by themselves. */
    val bassFollowsChords: Boolean get() = com.riffley.app.data.BassLink.follows(chords.meta, partIdentities)
    /** The instrument track holding the written bass, or -1 (gone, or its slot now holds another track). */
    val bassTrack: Int get() = com.riffley.app.data.BassLink.bassTrack(chords.meta, partIdentities)
    val partIdentities: List<com.riffley.app.data.PartIdentity>
        get() = parts.map { com.riffley.app.data.PartIdentity(it.index, it.settings.partId, it.notes) }
    /** Track names: the sound, numbered when two tracks share it ("Piano 2"). */
    val partNames: Map<Int, String> get() = Parts.names(parts.map { it.index to it.settings.sound })
}

/** The warning for a recording that isn't saved; [text] says what is at risk and what to do. */
data class UnsavedUi(
    val text: String,
    /** New bars that couldn't be added to the take are kept: they can be saved as an idea of their own. */
    val canSaveAsNewIdea: Boolean = false,
    /** The button that tries to save again. */
    val saveLabel: String = "Save",
)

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

/** One instrument track: hummed over the guitar (headphone-free), or notes written for it. */
data class HumUiState(
    /** Which instrument track (0 until MAX_PARTS); its mix lane is Lane.Part(index). */
    val index: Int = 0,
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
) {
    val lane: Lane get() = Lane.Part(index)
    /** Has a hum or notes (an empty track was just added and waits for a hum). */
    val hasContent: Boolean get() = hasTake || analysing || analysis != null || notes.isNotEmpty()
}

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

/** The chord chart found in the guitar take, and the bass line written from it. */
data class ChordsUiState(
    /** Null before there is a take (or while the first look is running). */
    val chart: com.riffley.app.data.ChordChart? = null,
    /** Listening to the take for chords (a second or two). */
    val detecting: Boolean = false,
    /** The instrument track holding the written bass, -1 if none. Check [RecorderUiState.bassTrack], not this. */
    val bassPart: Int = -1,
    /** That track's [com.riffley.app.data.HumSettings.partId]. */
    val bassPartId: Long = 0L,
    val bassStyle: com.riffley.app.data.BassStyle = com.riffley.app.data.BassStyle.RootFifth,
    /** The bass notes last written; while the bass track still plays exactly these, it follows chord changes. */
    val written: List<PlayedNote> = emptyList(),
    /** Beats of corrected chords Riffley has learned from on this phone (all ideas). */
    val learnedBeats: Int = 0,
    /** Test copies of corrected takes are being kept (off by default). */
    val collectTestTakes: Boolean = false,
    /** How many test copies are kept on the phone. */
    val testTakes: Int = 0,
) {
    val meta: com.riffley.app.data.ChordMeta
        get() = com.riffley.app.data.ChordMeta(bassPart = bassPart, style = bassStyle, written = written, bassPartId = bassPartId)
}
