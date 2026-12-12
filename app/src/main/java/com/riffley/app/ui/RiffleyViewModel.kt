package com.riffley.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.riffley.app.audio.EngineStatus
import com.riffley.app.audio.NativeEngine
import com.riffley.app.audio.Transport
import com.riffley.app.data.SongSettings
import com.riffley.app.data.SongStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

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
)

/** Track 1's take as drawn in its lane. */
data class TakeUi(
    val seconds: Double = 0.0,
    /** One peak per [PEAK_FRAMES] frames. */
    val peaks: FloatArray = FloatArray(0),
    val live: Boolean = false,
) {
    val hasAudio: Boolean get() = seconds > 0.0
}

const val GUITAR_TRACK = 0
private const val PEAK_FRAMES = 480L // 10 ms at 48 kHz
private const val MAX_RECORD_SECONDS = 600

class RiffleyViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SongStore(app)
    private val engine = NativeEngine()
    private val _state = MutableStateFlow(RecorderUiState(settings = store.load()))
    val state: StateFlow<RecorderUiState> = _state.asStateFlow()

    private var pollJob: Job? = null
    private var lastTransport = Transport.Idle
    private var recordingTrack = -1
    private var sampleRate = 48_000
    private var level = 0f
    private val tapTimes = ArrayDeque<Long>()

    init {
        applySettingsToEngine(_state.value.settings)
        viewModelScope.launch {
            val file = store.trackFile(GUITAR_TRACK)
            if (file.exists()) {
                withContext(Dispatchers.IO) { engine.loadTrack(GUITAR_TRACK, file.absolutePath) }
                refreshTake()
            }
        }
    }

    // ---- lifecycle, called by the activity ----

    fun startEngine(micPermission: Boolean) {
        val ok = engine.start(withInput = micPermission)
        val mic = ok && engine.hasInput
        _state.update {
            it.copy(
                engineReady = ok,
                micReady = mic,
                message = when {
                    !ok -> "Couldn't start audio. Close other music apps and try again."
                    micPermission && !mic -> "Couldn't open the microphone."
                    else -> null
                },
            )
        }
        startPolling()
    }

    fun stopEngine() {
        pollJob?.cancel()
        engine.stop()
        // Stopping the streams ends a recording; keep what was captured.
        if (recordingTrack >= 0) commitTake()
        lastTransport = Transport.Idle
        _state.update { it.copy(transport = Transport.Idle, engineReady = false, beatInBar = -1) }
    }

    override fun onCleared() {
        pollJob?.cancel()
        engine.stop()
        engine.release()
    }

    // ---- transport ----

    fun onRecordPressed() {
        val s = _state.value
        when (s.transport) {
            Transport.CountIn, Transport.Recording -> engine.stopTransport()
            else -> {
                if (!s.micReady) {
                    _state.update { it.copy(message = "Riffley needs the microphone to record.") }
                    return
                }
                val ok = engine.startRecording(GUITAR_TRACK, s.settings.latencyOffsetMs, MAX_RECORD_SECONDS)
                if (ok) recordingTrack = GUITAR_TRACK
            }
        }
    }

    fun onPlayPressed() {
        when (_state.value.transport) {
            Transport.Playing -> engine.stopTransport()
            Transport.Idle, Transport.ClickOnly -> {
                if (!engine.startPlayback()) {
                    _state.update { it.copy(message = "Record something first.") }
                }
            }
            else -> engine.stopTransport()
        }
    }

    /** Tapping the metronome starts or stops the click on its own. */
    fun onMetronomePressed() {
        when (_state.value.transport) {
            Transport.Idle -> engine.startClickOnly()
            Transport.ClickOnly -> engine.stopTransport()
            else -> Unit
        }
    }

    fun deleteTake() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                engine.clearTrack(GUITAR_TRACK)
                store.trackFile(GUITAR_TRACK).delete()
            }
            refreshTake()
        }
    }

    fun dismissMessage() = _state.update { it.copy(message = null) }

    // ---- settings ----

    val tempoLocked: Boolean
        get() = _state.value.transport.let { it != Transport.Idle && it != Transport.ClickOnly }

    fun setBpm(bpm: Int) = updateSettings { it.copy(bpm = bpm.coerceIn(40, 240)) }
    fun nudgeBpm(delta: Int) = setBpm(_state.value.settings.bpm + delta)
    fun setBeatsPerBar(beats: Int) = updateSettings { it.copy(beatsPerBar = beats) }
    fun setCountInBars(bars: Int) = updateSettings { it.copy(countInBars = bars) }
    fun setClickVolume(v: Float) = updateSettings { it.copy(clickVolume = v) }
    fun setClickWhileRecording(on: Boolean) = updateSettings { it.copy(clickWhileRecording = on) }
    fun setClickWhilePlaying(on: Boolean) = updateSettings { it.copy(clickWhilePlaying = on) }
    fun setLatencyOffset(ms: Int) = updateSettings { it.copy(latencyOffsetMs = ms) }
    fun setMicGain(db: Int) = updateSettings { it.copy(micGainDb = db.coerceIn(0, 30)) }

    /** Tap tempo: averages the gaps between the last few taps. */
    fun tapTempo(nowMillis: Long) {
        if (tapTimes.isNotEmpty() && nowMillis - tapTimes.last() > 2000) tapTimes.clear()
        tapTimes.addLast(nowMillis)
        while (tapTimes.size > 6) tapTimes.removeFirst()
        if (tapTimes.size >= 2) {
            val avgGap = (tapTimes.last() - tapTimes.first()).toDouble() / (tapTimes.size - 1)
            setBpm((60_000.0 / avgGap).roundToInt())
        }
    }

    private fun updateSettings(change: (SongSettings) -> SongSettings) {
        val tempoBefore = _state.value.settings
        val next = change(tempoBefore)
        val tempoChanged = next.bpm != tempoBefore.bpm || next.beatsPerBar != tempoBefore.beatsPerBar ||
            next.countInBars != tempoBefore.countInBars
        if (tempoChanged && tempoLocked) return // can't change the grid mid-take
        _state.update { it.copy(settings = next) }
        applySettingsToEngine(next)
        store.save(next)
    }

    private fun applySettingsToEngine(s: SongSettings) {
        engine.setTempo(s.bpm.toDouble())
        engine.setBeatsPerBar(s.beatsPerBar)
        engine.setCountInBars(s.countInBars)
        engine.setClickVolume(s.clickVolume)
        engine.setClickWhileRecording(s.clickWhileRecording)
        engine.setClickWhilePlaying(s.clickWhilePlaying)
        engine.setInputGainDb(s.micGainDb.toFloat())
    }

    // ---- polling the engine ----

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            var frame = 0
            while (isActive) {
                onStatus(engine.status(), refreshLive = frame % 6 == 0)
                frame++
                delay(16)
            }
        }
    }

    private fun onStatus(st: EngineStatus, refreshLive: Boolean) {
        sampleRate = st.sampleRate
        val bpb = max(1, st.beatsPerBar)
        val beatInBar = if (st.beat >= 0) (st.beat % bpb).toInt() else -1
        val countInLeft =
            if (st.transport == Transport.CountIn && st.beat >= 0) max(0, st.countInBeats - st.beat.toInt()) else 0
        val songSeconds = max(0L, st.songFrame).toDouble() / sampleRate
        val songBeat = st.beat - st.countInBeats
        val bar = if ((st.transport == Transport.Recording || st.transport == Transport.Playing) && songBeat >= 0) {
            (songBeat / bpb).toInt() + 1
        } else 0

        // Meter falls back slowly so short peaks stay visible.
        level = max(st.inputPeak, level * 0.85f)

        if (lastTransport == Transport.Recording || lastTransport == Transport.CountIn) {
            if (st.transport != Transport.Recording && st.transport != Transport.CountIn) {
                commitTake()
            }
        }
        lastTransport = st.transport

        _state.update {
            it.copy(
                transport = st.transport,
                beatInBar = beatInBar,
                beatCounter = st.beat,
                countInLeft = countInLeft,
                bar = bar,
                positionSeconds = songSeconds,
                inputLevel = level,
            )
        }
        if (st.transport == Transport.Recording && refreshLive) refreshLiveTake(st.recordedFrames)
    }

    private fun refreshLiveTake(recordedFrames: Long) {
        val buckets = (recordedFrames / PEAK_FRAMES).toInt() + 1
        val peaks = FloatArray(buckets)
        val n = engine.peaks(GUITAR_TRACK, PEAK_FRAMES, live = true, out = peaks)
        _state.update {
            it.copy(take = TakeUi(recordedFrames.toDouble() / sampleRate, peaks.copyOf(n), live = true))
        }
    }

    private fun commitTake() {
        val track = recordingTrack
        recordingTrack = -1
        if (track < 0) return
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val file = store.trackFile(track)
                val saved = engine.commitTake(track, file.absolutePath)
                // A recording cancelled during the count-in leaves no take behind.
                if (engine.trackLengthFrames(track) == 0L) file.delete()
                saved
            }
            if (!ok) _state.update { it.copy(message = "Couldn't save the recording.") }
            refreshTake()
        }
    }

    private suspend fun refreshTake() {
        val take = withContext(Dispatchers.Default) {
            val frames = engine.trackLengthFrames(GUITAR_TRACK)
            val peaks = FloatArray((frames / PEAK_FRAMES).toInt() + 1)
            val n = engine.peaks(GUITAR_TRACK, PEAK_FRAMES, live = false, out = peaks)
            TakeUi(frames.toDouble() / sampleRate, peaks.copyOf(n), live = false)
        }
        _state.update { it.copy(take = take) }
    }
}
