package com.riffley.app.ui

import com.riffley.app.data.HumSettings
import com.riffley.app.data.Lane

/**
 * Everything the screens can ask the app to do. RiffleyViewModel implements
 * it; screens only ever call these, never the audio engine. See UI_GUIDE.md.
 */
interface RecorderActions {
    // Transport
    /** Record the guitar take, or stop the recording or count-in in progress. */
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

    // Hum test
    /** Record a hum over the guitar, or stop it. */
    fun onHumRecordPressed()
    fun updateHum(change: (HumSettings) -> HumSettings)
    fun guessKey()
    fun deleteHum()

    /** The message in [RecorderUiState.message] has been shown. */
    fun dismissMessage()
}
