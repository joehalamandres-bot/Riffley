package com.riffley.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.riffley.app.audio.EngineStatus
import com.riffley.app.audio.HumAnalysis
import com.riffley.app.audio.NativeEngine
import com.riffley.app.audio.Transport
import com.riffley.app.data.HumSettings
import com.riffley.app.data.Lane
import com.riffley.app.data.Levels
import com.riffley.app.data.Mix
import com.riffley.app.data.HumStore
import com.riffley.app.data.NoteShaper
import com.riffley.app.data.PlayedNote
import com.riffley.app.data.SongSettings
import com.riffley.app.data.SongStore
import com.riffley.app.data.TakeTrim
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

const val GUITAR_TRACK = 0
/** Instrument track 1 (track 3 in the app): the cleaned hum and its notes. */
const val HUM_TRACK = 2
/** The hum as the mic heard it, guitar and all. A scratch slot for the test. */
const val HUM_RAW_TRACK = 3
private const val PEAK_FRAMES = 480L // 10 ms at 48 kHz
private const val MAX_RECORD_SECONDS = 600

class RiffleyViewModel(app: Application) : AndroidViewModel(app), RecorderActions {
    private val store = SongStore(app)
    private val humStore = HumStore(app)
    private val engine = NativeEngine()
    private val _state = MutableStateFlow(
        RecorderUiState(
            settings = store.load(),
            hum = HumUiState(settings = humStore.loadSettings()),
            mix = store.loadMix(),
        )
    )
    val state: StateFlow<RecorderUiState> = _state.asStateFlow()

    private var pollJob: Job? = null
    private var lastTransport = Transport.Idle
    private var recordingTrack = -1
    private var reachedRecording = false
    private var notesDirty = false
    private var micPermission = false
    private var sampleRate = 48_000
    private var level = 0f
    /** Automatic playback boost of the guitar take (see Levels.takeGain). */
    private var guitarBoost = 1f
    private val tapTimes = ArrayDeque<Long>()

    init {
        applySettingsToEngine(_state.value.settings)
        applyGains()
        viewModelScope.launch {
            val file = store.trackFile(GUITAR_TRACK)
            if (file.exists()) {
                withContext(Dispatchers.IO) { engine.loadTrack(GUITAR_TRACK, file.absolutePath) }
                refreshTake()
            }
            val analysis = withContext(Dispatchers.IO) {
                for (t in listOf(HUM_TRACK, HUM_RAW_TRACK)) {
                    val f = store.trackFile(t)
                    if (f.exists()) engine.loadTrack(t, f.absolutePath)
                }
                val ref = store.referenceFile(HUM_RAW_TRACK)
                if (ref.exists()) engine.loadReference(HUM_RAW_TRACK, ref.absolutePath)
                humStore.loadAnalysis()
            }
            _state.update {
                it.copy(hum = it.hum.copy(analysis = analysis, hasTake = engine.trackLengthFrames(HUM_RAW_TRACK) > 0))
            }
            reshapeNotes()
            applyMutes()
        }
    }

    // ---- lifecycle, called by the activity ----

    fun startEngine(micPermission: Boolean) {
        this.micPermission = micPermission
        val ok = engine.start(withInput = micPermission, phoneEchoCancel = _state.value.hum.settings.phoneEchoCancel)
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

    override fun onRecordPressed() {
        val s = _state.value
        when (s.transport) {
            Transport.CountIn, Transport.Recording -> engine.stopTransport()
            else -> {
                if (!s.micReady) {
                    _state.update { it.copy(message = "Riffley needs the microphone to record.") }
                    return
                }
                val stopAt = if (s.settings.recordBars > 0) (s.settings.recordBars * barFrames()).toLong() else -1L
                val ok = engine.startRecording(
                    GUITAR_TRACK, s.settings.latencyOffsetMs, MAX_RECORD_SECONDS, stopAtSongFrame = stopAt,
                )
                if (ok) beginRecording(GUITAR_TRACK)
            }
        }
    }

    /** Hum over the guitar playing out loud, for the headphone-free test. */
    override fun onHumRecordPressed() {
        val s = _state.value
        when (s.transport) {
            Transport.CountIn, Transport.Recording -> engine.stopTransport()
            else -> {
                if (!s.micReady) {
                    _state.update { it.copy(message = "Riffley needs the microphone to record.") }
                    return
                }
                if (!s.take.hasAudio) {
                    _state.update { it.copy(message = "Record a guitar take first, then hum over it.") }
                    return
                }
                // Only the guitar plays while humming: that's what gets removed later.
                engine.setTrackMuted(GUITAR_TRACK, audioMuted = false, notesMuted = true)
                engine.setTrackMuted(HUM_TRACK, audioMuted = true, notesMuted = true)
                val ok = engine.startRecording(
                    HUM_RAW_TRACK, s.settings.latencyOffsetMs, MAX_RECORD_SECONDS, captureReference = true,
                )
                if (ok) beginRecording(HUM_RAW_TRACK) else applyMutes()
            }
        }
    }

    private fun beginRecording(track: Int) {
        recordingTrack = track
        reachedRecording = false
        _state.update { it.copy(recordingTrack = track) }
    }

    override fun onPlayPressed() {
        when (_state.value.transport) {
            Transport.Playing -> engine.stopTransport()
            Transport.Idle, Transport.ClickOnly -> {
                if (notesDirty) applyNotesToEngine()
                if (!engine.startPlayback()) {
                    _state.update { it.copy(message = "Record something first.") }
                }
            }
            else -> engine.stopTransport()
        }
    }

    /** Tapping the metronome starts or stops the click on its own. */
    override fun onMetronomePressed() {
        when (_state.value.transport) {
            Transport.Idle -> engine.startClickOnly()
            Transport.ClickOnly -> engine.stopTransport()
            else -> Unit
        }
    }

    override fun deleteTake() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                backUpGuitarTake()
                engine.clearTrack(GUITAR_TRACK)
                store.trackFile(GUITAR_TRACK).delete()
                store.saveTrimEnd(GUITAR_TRACK, -1L)
            }
            pushUndo(UndoStep.RestoreTake("Undo delete"))
            refreshTake()
        }
    }

    // ---- undo for the guitar take ----

    private sealed class UndoStep(val label: String) {
        /** Put the cut back where it was ([frames], -1 = no cut). */
        class Cut(val frames: Long) : UndoStep("Undo cut")
        /** Bring back the take kept in the backup file. */
        class RestoreTake(label: String) : UndoStep(label)
    }

    private val undoSteps = ArrayDeque<UndoStep>()
    private var lastCutStepAt = 0L

    private fun pushUndo(step: UndoStep) {
        // A take backup only holds one take, so older take steps can't be undone any more.
        if (step is UndoStep.RestoreTake) undoSteps.removeAll { it is UndoStep.RestoreTake }
        undoSteps.addLast(step)
        while (undoSteps.size > 20) undoSteps.removeFirst()
        _state.update { it.copy(undoLabel = step.label) }
    }

    /** Keeps the current guitar take (file and cut) so it can be brought back. IO thread. */
    private fun backUpGuitarTake() {
        val file = store.trackFile(GUITAR_TRACK)
        val backup = store.backupFile(GUITAR_TRACK)
        backup.delete()
        if (file.exists()) file.copyTo(backup, overwrite = true)
        store.saveBackupTrimEnd(GUITAR_TRACK, store.trimEnd(GUITAR_TRACK))
    }

    override fun undo() {
        val step = undoSteps.removeLastOrNull() ?: return
        _state.update { it.copy(undoLabel = undoSteps.lastOrNull()?.label) }
        when (step) {
            is UndoStep.Cut -> applyTrim(step.frames, auto = false)
            is UndoStep.RestoreTake -> viewModelScope.launch {
                engine.stopTransport()
                val trim = withContext(Dispatchers.IO) {
                    val file = store.trackFile(GUITAR_TRACK)
                    val backup = store.backupFile(GUITAR_TRACK)
                    if (backup.exists()) {
                        backup.copyTo(file, overwrite = true)
                        engine.loadTrack(GUITAR_TRACK, file.absolutePath)
                        backup.delete()
                    } else {
                        // There was no take before: undoing the first take leaves none.
                        engine.clearTrack(GUITAR_TRACK)
                        file.delete()
                    }
                    store.backupTrimEnd(GUITAR_TRACK)
                }
                store.saveTrimEnd(GUITAR_TRACK, trim)
                refreshTake()
            }
        }
    }

    override fun dismissMessage() = _state.update { it.copy(message = null) }

    // ---- settings ----

    val tempoLocked: Boolean
        get() = _state.value.transport.let { it != Transport.Idle && it != Transport.ClickOnly }

    override fun setBpm(bpm: Int) = updateSettings { it.copy(bpm = bpm.coerceIn(40, 240)) }
    override fun nudgeBpm(delta: Int) = setBpm(_state.value.settings.bpm + delta)
    override fun setBeatsPerBar(beats: Int) = updateSettings { it.copy(beatsPerBar = beats) }
    override fun setCountInBars(bars: Int) = updateSettings { it.copy(countInBars = bars) }
    override fun setClickVolume(v: Float) = updateSettings { it.copy(clickVolume = v) }
    override fun setClickWhileRecording(on: Boolean) = updateSettings { it.copy(clickWhileRecording = on) }
    override fun setClickWhilePlaying(on: Boolean) = updateSettings { it.copy(clickWhilePlaying = on) }
    override fun setLatencyOffset(ms: Int) = updateSettings { it.copy(latencyOffsetMs = ms) }
    override fun setRecordBars(bars: Int) = updateSettings { it.copy(recordBars = bars) }
    override fun setMicGain(db: Int) = updateSettings { it.copy(micGainDb = db.coerceIn(0, 30)) }

    /** Tap tempo: averages the gaps between the last few taps. */
    override fun tapTempo(nowMillis: Long) {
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
        if (next.bpm != tempoBefore.bpm) reshapeNotes() // quantize grid moved
    }

    // ---- hum test ----

    override fun updateHum(change: (HumSettings) -> HumSettings) {
        val before = _state.value.hum.settings
        val next = change(before)
        if (next == before) return
        _state.update { it.copy(hum = it.hum.copy(settings = next)) }
        humStore.saveSettings(next)
        if (next.keyRoot != before.keyRoot || next.scale != before.scale || next.quantizeBeats != before.quantizeBeats ||
            next.octaveShift != before.octaveShift || next.instrument != before.instrument
        ) {
            reshapeNotes()
        }
        applyMutes()
        if (next.removeEcho != before.removeEcho && _state.value.hum.hasTake) analyseHum()
        if (next.phoneEchoCancel != before.phoneEchoCancel && _state.value.transport == Transport.Idle) {
            // Reopen the mic in (or out of) voice-call mode.
            engine.stop()
            startEngine(micPermission)
        }
    }

    override fun guessKey() {
        val analysis = _state.value.hum.analysis ?: return
        val (root, scale) = NoteShaper.guessKey(analysis.notes)
        updateHum { it.copy(keyRoot = root, scale = scale) }
    }

    override fun deleteHum() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                for (t in listOf(HUM_TRACK, HUM_RAW_TRACK)) {
                    engine.clearTrack(t)
                    store.trackFile(t).delete()
                }
                store.referenceFile(HUM_RAW_TRACK).delete()
                engine.setNotes(HUM_TRACK, FloatArray(0), 0)
                humStore.clear()
            }
            _state.update { it.copy(hum = it.hum.copy(hasTake = false, analysis = null, notes = emptyList())) }
        }
    }

    private fun analyseHum() {
        if (_state.value.hum.analysing) return
        _state.update { it.copy(hum = it.hum.copy(analysing = true)) }
        val removeEcho = _state.value.hum.settings.removeEcho
        viewModelScope.launch {
            val analysis = withContext(Dispatchers.Default) {
                val a = engine.analyzeHum(HUM_RAW_TRACK, HUM_TRACK, cancelEcho = removeEcho)
                if (a != null) {
                    engine.saveTrack(HUM_TRACK, store.trackFile(HUM_TRACK).absolutePath)
                    humStore.saveAnalysis(a)
                }
                a
            }
            _state.update { it.copy(hum = it.hum.copy(analysing = false, analysis = analysis, hasTake = true)) }
            if (analysis == null) _state.update { it.copy(message = "Couldn't analyse the hum.") }
            else if (analysis.notes.isEmpty()) _state.update { it.copy(message = "No notes found. Try humming louder or closer.") }
            reshapeNotes()
            applyMutes()
        }
    }

    /** Recomputes the playable notes from the hummed ones and the current settings. */
    private fun reshapeNotes() {
        val s = _state.value
        val analysis = s.hum.analysis
        val notes = if (analysis == null) emptyList() else NoteShaper.shape(
            analysis.notes, s.hum.settings.keyRoot, s.hum.settings.scale, s.hum.settings.quantizeBeats,
            s.settings.bpm, s.hum.settings.octaveShift,
        )
        _state.update { it.copy(hum = it.hum.copy(notes = notes)) }
        // Changing the notes stops the transport, so wait until it is idle.
        if (s.transport == Transport.Idle) applyNotesToEngine() else notesDirty = true
    }

    private fun applyNotesToEngine() {
        val s = _state.value
        engine.setNotes(HUM_TRACK, NoteShaper.toEngine(s.hum.notes), s.hum.settings.instrument)
        notesDirty = false
    }

    // ---- mix ----

    override fun toggleMute(lane: Lane) = changeMix(_state.value.mix.toggleMute(lane))
    override fun toggleSolo(lane: Lane) = changeMix(_state.value.mix.toggleSolo(lane))
    override fun setVolume(lane: Lane, volume: Float) {
        val mix = _state.value.mix.setVolume(lane, volume)
        _state.update { it.copy(mix = mix) }
        store.saveMix(mix)
        applyGains()
    }

    /** Track levels: the guitar's automatic boost and the synth's level, times each fader. Live. */
    private fun applyGains() {
        val mix = _state.value.mix
        val guitar = mix[Lane.Guitar].volume
        val melody = mix[Lane.Melody].volume
        engine.setTrackGain(GUITAR_TRACK, guitarBoost * guitar, notesGain = 0f)
        engine.setTrackGain(HUM_TRACK, melody, notesGain = Levels.NOTES_GAIN * melody)
        engine.setTrackGain(HUM_RAW_TRACK, melody, notesGain = 0f)
    }

    private fun changeMix(mix: Mix) {
        _state.update { it.copy(mix = mix) }
        store.saveMix(mix)
        // Mutes are atomic in the engine, so this works while playing too. A hum
        // recording plays only the guitar (that is what gets removed), so wait.
        if (recordingTrack != HUM_RAW_TRACK) applyMutes()
    }

    /** Sends the mix to the engine: every lane plays unless muted or soloed out. */
    private fun applyMutes() {
        val mix = _state.value.mix
        val h = _state.value.hum.settings
        val guitar = mix.audible(Lane.Guitar)
        val melody = mix.audible(Lane.Melody)
        engine.setTrackMuted(GUITAR_TRACK, audioMuted = !guitar, notesMuted = true)
        // The hum test's extra listening options only play with the melody lane.
        engine.setTrackMuted(HUM_TRACK, audioMuted = !(melody && h.hearCleanHum), notesMuted = !melody)
        engine.setTrackMuted(HUM_RAW_TRACK, audioMuted = !(melody && h.hearRawHum), notesMuted = true)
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

        if (st.transport == Transport.Recording) reachedRecording = true
        if (st.transport == Transport.Idle && notesDirty) applyNotesToEngine()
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
        if (st.transport == Transport.Recording && refreshLive && recordingTrack == GUITAR_TRACK) {
            refreshLiveTake(st.recordedFrames)
        }
    }

    private fun refreshLiveTake(recordedFrames: Long) {
        val buckets = (recordedFrames / PEAK_FRAMES).toInt() + 1
        val peaks = FloatArray(buckets)
        val n = engine.peaks(GUITAR_TRACK, PEAK_FRAMES, live = true, out = peaks)
        _state.update {
            it.copy(take = TakeUi(recordedFrames.toDouble() / sampleRate, peaks = peaks.copyOf(n), live = true))
        }
    }

    private fun commitTake() {
        val track = recordingTrack
        val recorded = reachedRecording
        recordingTrack = -1
        _state.update { it.copy(recordingTrack = -1) }
        if (track < 0) return
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val file = store.trackFile(track)
                if (track == GUITAR_TRACK && recorded) backUpGuitarTake()
                val saved = engine.commitTake(track, file.absolutePath)
                // A recording cancelled during the count-in leaves no take behind.
                if (engine.trackLengthFrames(track) == 0L) file.delete()
                if (track == HUM_RAW_TRACK && recorded) {
                    engine.saveReference(track, store.referenceFile(track).absolutePath)
                }
                saved
            }
            if (!ok) _state.update { it.copy(message = "Couldn't save the recording.") }
            if (track == GUITAR_TRACK) {
                if (recorded) {
                    store.saveTrimEnd(GUITAR_TRACK, -1L) // a new take starts untrimmed
                    pushUndo(UndoStep.RestoreTake("Undo new take"))
                }
                refreshTake()
                if (recorded) autoTrimGuitar()
            }
            if (track == HUM_RAW_TRACK) {
                if (recorded && engine.trackLengthFrames(track) > 0) analyseHum() else applyMutes()
            }
        }
    }

    private suspend fun refreshTake() {
        val take = withContext(Dispatchers.Default) {
            val frames = engine.fullLengthFrames(GUITAR_TRACK)
            val peaks = FloatArray((frames / PEAK_FRAMES).toInt() + 1)
            val n = engine.peaks(GUITAR_TRACK, PEAK_FRAMES, live = false, out = peaks)
            TakeUi(frames.toDouble() / sampleRate, peaks = peaks.copyOf(n), live = false)
        }
        _state.update { it.copy(take = take) }
        guitarBoost = Levels.takeGain(take.peaks)
        applyGains()
        applyTrim(store.trimEnd(GUITAR_TRACK), auto = false)
    }

    // ---- trimming the end of the guitar take ----

    private fun barFrames(): Double {
        val s = _state.value.settings
        return s.beatsPerBar * 60.0 / s.bpm * sampleRate
    }

    /** After a take: cut at the bar line where the playing ended (or after the N bars asked for). */
    private fun autoTrimGuitar() {
        val take = _state.value.take
        val full = (take.seconds * sampleRate).toLong()
        val bars = _state.value.settings.recordBars
        val cut = if (bars > 0) {
            TakeTrim.snapToBar(bars * barFrames(), barFrames(), full)
        } else {
            TakeTrim.autoTrim(take.peaks, PEAK_FRAMES, barFrames(), full)
        }
        if (cut != null) changeCut(cut, auto = bars == 0)
    }

    /** Drag on the waveform: move the end to the nearest bar line. */
    override fun trimAt(seconds: Double) {
        val take = _state.value.take
        if (!take.hasAudio || _state.value.transport == Transport.Recording) return
        val cut = TakeTrim.snapToBar(seconds * sampleRate, barFrames(), (take.seconds * sampleRate).toLong())
        changeCut(cut ?: -1L, auto = false)
    }

    override fun undoTrim() = changeCut(-1L, auto = false)

    /** Moves the cut, remembering where it was so Undo can put it back. */
    private fun changeCut(frames: Long, auto: Boolean) {
        val before = store.trimEnd(GUITAR_TRACK)
        if (frames == before) return
        // One drag makes many small moves: keep one undo step for the whole drag.
        val now = System.currentTimeMillis()
        val top = undoSteps.lastOrNull()
        if (!(top is UndoStep.Cut && now - lastCutStepAt < 1500)) pushUndo(UndoStep.Cut(before))
        lastCutStepAt = now
        applyTrim(frames, auto)
    }

    private fun applyTrim(frames: Long, auto: Boolean) {
        engine.setPlayEnd(GUITAR_TRACK, frames)
        store.saveTrimEnd(GUITAR_TRACK, frames)
        _state.update {
            it.copy(
                take = it.take.copy(
                    trimSeconds = if (frames >= 0) frames.toDouble() / sampleRate else null,
                    autoTrimmed = auto,
                ),
            )
        }
    }
}
