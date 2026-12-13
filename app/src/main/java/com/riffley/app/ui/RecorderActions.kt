package com.riffley.app.ui

import com.riffley.app.data.DrumPad
import com.riffley.app.data.HumSettings
import com.riffley.app.data.Lane

/**
 * Everything the screens can ask the app to do. RiffleyViewModel implements
 * it; screens only ever call these, never the audio engine. See UI_GUIDE.md.
 */
interface RecorderActions {
    // Transport
    /**
     * Record onto the armed track (a guitar take, or a hum that becomes the
     * melody's notes), or stop the recording or count-in in progress.
     * Recording over a part replaces it; Undo brings the old one back.
     */
    fun onRecordPressed()
    /** Play the song from the top (every lane, through the mix), or stop. */
    fun onPlayPressed()
    /** Start or stop the click on its own (when nothing else is running). */
    fun onMetronomePressed()

    // Tempo and metre (ignored while recording or playing)
    fun setBpm(bpm: Int)
    fun nudgeBpm(delta: Int)
    /** Call on each tap; the tempo follows the taps. */
    fun tapTempo(nowMillis: Long)
    fun setBeatsPerBar(beats: Int)
    fun setCountInBars(bars: Int)
    /** Stop recording by itself after this many bars; 0 = until Stop. */
    fun setRecordBars(bars: Int)

    // Click and input
    fun setClickVolume(v: Float)
    fun setClickWhileRecording(on: Boolean)
    fun setClickWhilePlaying(on: Boolean)
    fun setLatencyOffset(ms: Int)
    fun setMicGain(db: Int)

    // Guitar take
    fun deleteTake()
    /** Take bars [fromBar]..[toBar] (1-based, inclusive) out; every track follows, later bars move up. Undo puts them back. */
    fun deleteBars(fromBar: Int, toBar: Int)
    /** Move the end of the take to the bar line nearest [seconds]. */
    fun trimAt(seconds: Double)
    /** Take the cut off, so the whole take plays (can itself be undone). */
    fun undoTrim()
    /** Undo the last change to the guitar take: a cut, a delete or a new take. */
    fun undo()

    // Mix: DAW-style M and S buttons and volume, live while playing
    fun toggleMute(lane: Lane)
    fun toggleSolo(lane: Lane)
    /** Track volume, 0..MAX_VOLUME (1 = as recorded). */
    fun setVolume(lane: Lane, volume: Float)

    // Tuner (listens to the mic; only while nothing is playing)
    fun openTuner()
    fun closeTuner()

    // Drums
    /** Open the drum finder and start the song so you can tap along. */
    fun openDrumFinder()
    /** Start (or stop) the song for tapping; taps so far are kept until cleared. */
    fun onDrumTapPlayPressed()
    /** A pad was pressed. Call on touch-down, not release, so the timing is right. */
    fun tapDrum(pad: DrumPad)
    fun clearDrumTaps()
    /**
     * Preview: play the song with this groove on the drum track (or the
     * groove alone before there is a take), to try it before adding it.
     * Pressing it again while it plays stops it. Nothing changes until [useGroove].
     */
    fun auditionGroove(id: Int)
    /** Show grooves of this style (a label from [DrumUiState.styles]) to preview, no tapping needed. */
    fun browseDrumStyle(style: String)
    /** Add this groove to the drum track (it loops to fill the song). */
    fun useGroove(id: Int)
    fun closeDrumFinder()
    fun removeDrums()

    // Hum test
    fun updateHum(change: (HumSettings) -> HumSettings)
    fun guessKey()
    fun deleteHum()
    /** Replace note [index] of the melody after a drag in the graph. */
    fun editNote(index: Int, note: com.riffley.app.data.PlayedNote)
    fun deleteNote(index: Int)
    /** Line the melody's notes up to a grid of [beats] (0 = back to the hummed timing, unedited notes only). */
    fun quantizeNotes(beats: Double)

    /** Guitar: Record adds bars at the end of the take (on) or records a new take (off). */
    fun setContinueTake(on: Boolean)
    /**
     * Plays bars [fromBar]..[toBar] (from 1, inclusive) [times] times in a
     * row, on every track; later bars move on. Undo puts it back. When stopped.
     */
    fun repeatBars(fromBar: Int, toBar: Int, times: Int)

    /** Record-arm a track (Guitar or Melody; one at a time). Only when stopped. */
    fun arm(lane: Lane)

    // Ideas (songs). All only when stopped (transport Idle).
    /** Everything already saves as it goes; this names the idea (if [name] is given) and confirms. */
    fun saveIdea(name: String? = null)
    /** Starts a blank idea and opens it. The current one stays saved. */
    fun newIdea()
    fun openIdeas()
    fun closeIdeas()
    fun openIdea(id: String)
    fun renameIdea(id: String, name: String)
    /** Deletes for good: confirm first. Deleting the open idea opens the next one. */
    fun deleteIdea(id: String)

    /**
     * Mix the open idea down to an audio file (as Play sounds, without the
     * click) and hand it to the share sheet via [RecorderUiState.share].
     * Only when stopped.
     */
    fun shareIdea()
    /** The share sheet for [RecorderUiState.share] has been opened. */
    fun shareOpened()

    /** The message in [RecorderUiState.message] has been shown. */
    fun dismissMessage()
}
