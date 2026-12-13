package com.riffley.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.riffley.app.audio.DemoExporter
import com.riffley.app.audio.EngineStatus
import com.riffley.app.audio.HumAnalysis
import com.riffley.app.audio.NativeEngine
import com.riffley.app.audio.Transport
import com.riffley.app.data.Arrange
import com.riffley.app.data.Chords
import com.riffley.app.data.DrumFinder
import com.riffley.app.data.DrumPad
import com.riffley.app.data.DrumPiece
import com.riffley.app.data.DrumTap
import com.riffley.app.data.Groove
import com.riffley.app.data.GrooveLibrary
import com.riffley.app.data.HumSettings
import com.riffley.app.data.IdeaStore
import com.riffley.app.data.Tuning
import com.riffley.app.data.decodeWav16
import com.riffley.app.data.Lane
import com.riffley.app.data.LiveHum
import com.riffley.app.data.LivePitch
import com.riffley.app.data.Levels
import com.riffley.app.data.Mix
import com.riffley.app.data.HumStore
import com.riffley.app.data.NoteEdit
import com.riffley.app.data.NoteShaper
import com.riffley.app.data.PlayedNote
import com.riffley.app.data.SongSettings
import com.riffley.app.data.SongStore
import com.riffley.app.data.Sound
import com.riffley.app.data.SoundLibrary
import com.riffley.app.data.TakeTrim
import java.io.File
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
/** Instrument track 3 (track 5 in the app): drums from the drum finder. */
const val DRUM_TRACK = 4
/** Folder in the app's cache for the file being shared (see res/xml/share_paths.xml). */
private const val SHARE_DIR = "shared"
/** Track slots in the engine (kMaxTracks). */
private const val TRACK_SLOTS = 6

private fun ideasUi(store: IdeaStore, listOpen: Boolean): IdeasUiState {
    val list = store.list()
    val current = store.currentId()
    return IdeasUiState(
        currentId = current,
        currentName = list.firstOrNull { it.id == current }?.name ?: "",
        listOpen = listOpen,
        list = list.map { IdeaUi(it.id, it.name, it.updatedMillis) },
    )
}
/** Touch screens report a tap a little after the finger lands. */
private const val TOUCH_LATENCY_SECONDS = 0.03
private const val PEAK_FRAMES = 480L // 10 ms at 48 kHz
private const val MAX_RECORD_SECONDS = 600

class RiffleyViewModel(app: Application) : AndroidViewModel(app), RecorderActions {
    private val ideaStore = IdeaStore(app)
    private var store = SongStore(app, ideaStore.currentId())
    private var humStore = HumStore(app, ideaStore.currentId())
    private val engine = NativeEngine()
    private val _state = MutableStateFlow(
        RecorderUiState(
            settings = store.load(),
            hum = HumUiState(settings = humStore.loadSettings()),
            mix = store.loadMix(),
            ideas = ideasUi(ideaStore, listOpen = false),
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
    private var grooves: List<Groove> = emptyList()
    private val drumTaps = ArrayList<DrumTap>()
    /** Style label ("Hip-hop") to the library's style name ("hiphop"). */
    private var styleKeys: Map<String, String> = emptyMap()
    private var drumHitsBars = -1

    init {
        applySettingsToEngine(_state.value.settings)
        applyGains()
        viewModelScope.launch { loadSong() }
        viewModelScope.launch { loadDrums() }
    }

    /** Loads the open idea's takes and hum into the engine. */
    private suspend fun loadSong() {
        run {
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
                humStore.loadAnalysis() to humStore.loadNotes()
            }
            setHumLoaded(analysis.first, analysis.second)
        }
    }

    /** Shows a melody part just loaded (or restored): its analysis and any hand-edited notes. */
    private fun setHumLoaded(analysis: HumAnalysis?, edited: List<PlayedNote>?) {
        _state.update {
            it.copy(
                hum = it.hum.copy(
                    analysis = analysis,
                    hasTake = engine.trackLengthFrames(HUM_RAW_TRACK) > 0,
                    edited = edited != null,
                    notes = edited ?: it.hum.notes,
                ),
            )
        }
        reshapeNotes()
        applyMutes()
    }

    // ---- ideas ----

    private fun refreshIdeas(listOpen: Boolean = _state.value.ideas.listOpen) {
        _state.update { it.copy(ideas = ideasUi(ideaStore, listOpen)) }
    }

    private fun idle(): Boolean {
        if (_state.value.transport == Transport.Idle) return true
        _state.update { it.copy(message = "Stop first.") }
        return false
    }

    override fun saveIdea(name: String?) {
        val id = ideaStore.currentId()
        if (name != null) ideaStore.rename(id, name)
        ideaStore.touch(id, System.currentTimeMillis())
        refreshIdeas()
        _state.update { it.copy(message = "Saved “${it.ideas.currentName}”") }
    }

    override fun newIdea() {
        if (!idle()) return
        ideaStore.touch(ideaStore.currentId(), System.currentTimeMillis())
        switchTo(ideaStore.create(System.currentTimeMillis()).id)
    }

    override fun openIdeas() = refreshIdeas(listOpen = true)
    override fun closeIdeas() = refreshIdeas(listOpen = false)

    override fun openIdea(id: String) {
        if (!idle() || ideaStore.get(id) == null) return
        if (id != ideaStore.currentId()) switchTo(id)
        refreshIdeas(listOpen = false)
    }

    override fun renameIdea(id: String, name: String) {
        ideaStore.rename(id, name)
        refreshIdeas()
    }

    override fun deleteIdea(id: String) {
        if (!idle()) return
        val wasOpen = id == ideaStore.currentId()
        if (wasOpen) {
            val next = ideaStore.list().firstOrNull { it.id != id }?.id ?: ideaStore.create(System.currentTimeMillis()).id
            switchTo(next)
        }
        ideaStore.delete(id)
        refreshIdeas()
    }

    /** Empties the engine and loads another idea. Only when stopped. */
    private fun switchTo(id: String) {
        tunerJob?.cancel()
        ideaStore.setCurrent(id)
        store = SongStore(getApplication(), id)
        humStore = HumStore(getApplication(), id)
        for (t in 0 until TRACK_SLOTS) engine.clearTrack(t)
        engine.setNotes(HUM_TRACK, FloatArray(0), 0)
        engine.setDrumHits(DRUM_TRACK, FloatArray(0))
        undoSteps.clear()
        drumTaps.clear()
        notesDirty = false
        guitarBoost = 1f
        val drumsReady = _state.value.drums.ready
        _state.update {
            RecorderUiState(
                settings = store.load(),
                engineReady = it.engineReady,
                micReady = it.micReady,
                hum = HumUiState(settings = humStore.loadSettings()),
                mix = store.loadMix(),
                drums = DrumUiState(
                    ready = drumsReady,
                    chosen = grooves.getOrNull(store.grooveId())?.let { g -> grooveUi(g, null) },
                ),
                ideas = ideasUi(ideaStore, it.ideas.listOpen),
            )
        }
        applySettingsToEngine(_state.value.settings)
        applyDrumsToEngine()
        applyGains()
        applyMutes()
        viewModelScope.launch { loadSong() }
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
        if (s.exporting) return
        when (s.transport) {
            Transport.CountIn, Transport.Recording -> engine.stopTransport()
            else -> {
                if (!s.micReady) {
                    _state.update { it.copy(message = "Riffley needs the microphone to record.") }
                    return
                }
                if (s.armed == Lane.Melody) {
                    startHumRecording()
                    return
                }
                val stopAt = if (s.settings.recordBars > 0) (s.settings.recordBars * barFrames()).toLong() else -1L
                // Continue: start at the first bar after the take; the count-in plays the bar before.
                continueFrom = if (s.continueTake && s.take.hasAudio) ((s.continueFromBar - 1) * barFrames()).toLong() else 0L
                val ok = engine.startRecording(
                    GUITAR_TRACK, s.settings.latencyOffsetMs, MAX_RECORD_SECONDS, stopAtSongFrame = stopAt,
                    songStartFrame = continueFrom,
                )
                if (ok) beginRecording(GUITAR_TRACK)
            }
        }
    }

    /** Song frame the guitar take being recorded starts at (0 = a new take from bar 1). */
    private var continueFrom = 0L

    override fun setContinueTake(on: Boolean) {
        if (_state.value.transport != Transport.Idle) return
        _state.update { it.copy(continueTake = on, armed = Lane.Guitar) }
    }

    override fun repeatBars(fromBar: Int, toBar: Int, times: Int) {
        val s = _state.value
        if (!idle() || !s.take.hasAudio || times < 2) return
        val from = fromBar.coerceIn(1, s.songBars)
        val to = toBar.coerceIn(from, s.songBars)
        val bar = barFrames()
        val start = ((from - 1) * bar).toLong()
        val end = (to * bar).toLong()
        val added = (end - start) * (times - 1)
        val secS = start.toDouble() / sampleRate
        val secE = end.toDouble() / sampleRate
        editAllTracks(
            undoLabel = if (to == from) "Undo repeat bar $from" else "Undo repeat bars $from–$to",
            editAudio = { t -> engine.repeatFrames(t, start, end, times) },
            editAnalysis = { a ->
                a.copy(
                    notes = Arrange.repeatNotes(a.notes, secS, secE, times),
                    pitchTrack = Arrange.repeatFrames(a.pitchTrack, a.frameSeconds, secS, secE, times),
                )
            },
            editNotes = { Arrange.repeatPlayed(it, secS, secE, times) },
            newTrim = { trim -> if (trim >= end) trim + added else trim },
        )
    }

    override fun deleteBars(fromBar: Int, toBar: Int) {
        val s = _state.value
        if (!idle() || !s.take.hasAudio) return
        val fullFrames = engine.fullLengthFrames(GUITAR_TRACK)
        val bar = barFrames()
        val lastBar = kotlin.math.ceil(fullFrames / bar).toInt().coerceAtLeast(1)
        val from = fromBar.coerceIn(1, lastBar)
        val to = toBar.coerceIn(from, lastBar)
        val start = ((from - 1) * bar).toLong()
        val end = minOf((to * bar).toLong(), fullFrames)
        // Nothing would be left: that's deleting the take.
        if (start <= 0 && end >= fullFrames) {
            deleteTake()
            return
        }
        val secS = start.toDouble() / sampleRate
        val secE = end.toDouble() / sampleRate
        val newFull = fullFrames - (end - start)
        editAllTracks(
            undoLabel = if (to == from) "Undo delete bar $from" else "Undo delete bars $from–$to",
            editAudio = { t -> engine.deleteFrames(t, start, end) },
            editAnalysis = { a ->
                a.copy(
                    notes = Arrange.deleteNotes(a.notes, secS, secE),
                    pitchTrack = Arrange.deleteFrames(a.pitchTrack, a.frameSeconds, secS, secE),
                )
            },
            editNotes = { Arrange.deletePlayed(it, secS, secE) },
            newTrim = { trim ->
                val moved = when {
                    trim < 0 -> -1L
                    trim >= end -> trim - (end - start)
                    trim > start -> start
                    else -> trim
                }
                // A cut at (or past) the new end is no cut.
                if (moved >= newFull || moved <= 0) -1L else moved
            },
        )
    }

    /**
     * An edit in song time that every track follows (repeating or deleting
     * bars): applies [editAudio] to each recorded track and [editAnalysis] to
     * the melody's notes, moves the cut, and keeps the old idea for Undo.
     */
    private fun editAllTracks(
        undoLabel: String,
        editAudio: (track: Int) -> Unit,
        editAnalysis: (HumAnalysis) -> HumAnalysis,
        editNotes: (List<PlayedNote>) -> List<PlayedNote>,
        newTrim: (Long) -> Long,
    ) {
        val s = _state.value
        val trim = store.trimEnd(GUITAR_TRACK)
        viewModelScope.launch {
            val analysis = withContext(Dispatchers.IO) {
                backUpGuitarTake()
                backUpHum()
                for (t in listOf(GUITAR_TRACK, HUM_TRACK, HUM_RAW_TRACK)) {
                    if (engine.fullLengthFrames(t) <= 0) continue
                    editAudio(t)
                    engine.saveTrack(t, store.trackFile(t).absolutePath)
                }
                if (engine.fullLengthFrames(HUM_RAW_TRACK) > 0) {
                    engine.saveReference(HUM_RAW_TRACK, store.referenceFile(HUM_RAW_TRACK).absolutePath)
                }
                val a = s.hum.analysis?.let(editAnalysis)
                a?.let { humStore.saveAnalysis(it) }
                // Hand-edited notes follow the same edit.
                val edited = if (s.hum.edited) editNotes(s.hum.notes).also { humStore.saveNotes(it) } else null
                a to edited
            }
            store.saveTrimEnd(GUITAR_TRACK, newTrim(trim))
            _state.update {
                it.copy(hum = it.hum.copy(analysis = analysis.first, notes = analysis.second ?: it.hum.notes))
            }
            refreshTake()
            reshapeNotes()
            applyDrumsToEngine()
            applyMutes()
            pushUndo(UndoStep.RestoreAll(undoLabel))
            ideaStore.touch(ideaStore.currentId(), System.currentTimeMillis())
        }
    }

    override fun arm(lane: Lane) {
        val s = _state.value
        if (s.transport != Transport.Idle || lane == Lane.Drums) return
        if (lane == Lane.Melody && !s.take.hasAudio) {
            _state.update { it.copy(message = "Record a guitar take first, then hum over it.") }
            return
        }
        _state.update { it.copy(armed = lane) }
    }

    /** Hum over the guitar playing out loud (headphone-free). Replaces the melody; Undo brings it back. */
    private fun startHumRecording() {
        val s = _state.value
        if (!s.take.hasAudio) {
            _state.update { it.copy(message = "Record a guitar take first, then hum over it.") }
            return
        }
        if (s.hum.analysing) return
        // Only the guitar plays while humming: that's what gets removed later.
        engine.setTrackMuted(GUITAR_TRACK, audioMuted = false, notesMuted = true)
        engine.setTrackMuted(HUM_TRACK, audioMuted = true, notesMuted = true)
        val ok = engine.startRecording(
            HUM_RAW_TRACK, s.settings.latencyOffsetMs, MAX_RECORD_SECONDS, captureReference = true,
        )
        if (ok) {
            beginRecording(HUM_RAW_TRACK)
            startLiveHum()
        } else applyMutes()
    }

    private var liveHumJob: Job? = null

    /** Reads the pitch the mic hears while a hum is recorded, for the live piano roll. */
    private fun startLiveHum() {
        liveHumJob?.cancel()
        _state.update { it.copy(hum = it.hum.copy(livePitch = emptyList(), liveNotes = emptyList())) }
        liveHumJob = viewModelScope.launch {
            val points = ArrayList<LivePitch>()
            val recent = ArrayDeque<Float>()
            while (isActive && recordingTrack == HUM_RAW_TRACK) {
                if (_state.value.transport == Transport.Recording) {
                    val (hz, heard) = withContext(Dispatchers.Default) { engine.tunerPitch() to engine.heardSongSeconds() }
                    recent.addLast(hz)
                    if (recent.size > 3) recent.removeFirst()
                    // The pitch window is the last 100 ms the mic heard: date it to its middle.
                    val seconds = heard - 0.05
                    if (seconds >= 0) {
                        points += LivePitch(seconds, LiveHum.midiOf(Tuning.smooth(recent.toList())))
                        val snapshot = points.toList()
                        val notes = withContext(Dispatchers.Default) { LiveHum.notes(snapshot) }
                        _state.update { it.copy(hum = it.hum.copy(livePitch = snapshot, liveNotes = notes)) }
                    }
                }
                delay((LiveHum.STEP_SECONDS * 1000).toLong())
            }
        }
    }

    /** Files that make up the melody part, kept in hum_previous/ for Undo. */
    private fun humFiles() = listOf(
        store.trackFile(HUM_TRACK), store.trackFile(HUM_RAW_TRACK), store.referenceFile(HUM_RAW_TRACK), humStore.analysisFile(),
        humStore.notesFile(),
    )

    private fun humBackupDir() = java.io.File(store.trackFile(HUM_TRACK).parentFile, "hum_previous")

    /** Keeps the current melody part so it can be brought back. IO thread. */
    private fun backUpHum() {
        val dir = humBackupDir()
        dir.deleteRecursively()
        dir.mkdirs()
        for (f in humFiles()) if (f.exists()) f.copyTo(java.io.File(dir, f.name), overwrite = true)
    }

    /** Puts the backed-up melody part back (or none, if there was none). */
    private fun restoreHum() = viewModelScope.launch {
        engine.stopTransport()
        val analysis = withContext(Dispatchers.IO) {
            val dir = humBackupDir()
            for (f in humFiles()) {
                val b = java.io.File(dir, f.name)
                if (b.exists()) b.copyTo(f, overwrite = true) else f.delete()
            }
            dir.deleteRecursively()
            for (t in listOf(HUM_TRACK, HUM_RAW_TRACK)) {
                val f = store.trackFile(t)
                if (f.exists()) engine.loadTrack(t, f.absolutePath) else engine.clearTrack(t)
            }
            val ref = store.referenceFile(HUM_RAW_TRACK)
            if (ref.exists()) engine.loadReference(HUM_RAW_TRACK, ref.absolutePath)
            humStore.loadAnalysis() to humStore.loadNotes()
        }
        setHumLoaded(analysis.first, analysis.second)
    }

    private fun beginRecording(track: Int) {
        recordingTrack = track
        reachedRecording = false
        _state.update { it.copy(recordingTrack = track) }
    }

    override fun onPlayPressed() {
        if (_state.value.exporting) return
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
        /** Bring back the melody part kept in hum_previous/. */
        class RestoreHum(label: String) : UndoStep(label)
        /** Both: after an edit to the whole idea (repeating bars). */
        class RestoreAll(label: String) : UndoStep(label)
        /** Put the melody's notes back as they were before a drag, delete or quantize. */
        class Notes(
            label: String,
            val notes: List<PlayedNote>,
            val edited: Boolean,
            val quantizeBeats: Double,
        ) : UndoStep(label)
    }

    private val undoSteps = ArrayDeque<UndoStep>()
    private var lastCutStepAt = 0L

    private fun pushUndo(step: UndoStep) {
        // A take backup only holds one take, so older take steps can't be undone any more.
        // Backups hold one version each, so steps that rely on an overwritten backup go.
        val takeBackup = step is UndoStep.RestoreTake || step is UndoStep.RestoreAll
        val humBackup = step is UndoStep.RestoreHum || step is UndoStep.RestoreAll
        // Note edits belong to the melody they were made on, so a new melody backup ends them too.
        undoSteps.removeAll {
            (takeBackup && (it is UndoStep.RestoreTake || it is UndoStep.RestoreAll)) ||
                (humBackup && (it is UndoStep.RestoreHum || it is UndoStep.RestoreAll || it is UndoStep.Notes))
        }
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
            is UndoStep.RestoreHum -> restoreHum()
            is UndoStep.RestoreAll -> {
                restoreGuitarTake()
                restoreHum()
            }
            is UndoStep.RestoreTake -> restoreGuitarTake()
            is UndoStep.Notes -> {
                val h = _state.value.hum
                if (h.settings.quantizeBeats != step.quantizeBeats) {
                    val next = h.settings.copy(quantizeBeats = step.quantizeBeats)
                    _state.update { it.copy(hum = it.hum.copy(settings = next)) }
                    humStore.saveSettings(next)
                }
                setEditedNotes(if (step.edited) step.notes else null)
            }
        }
    }

    private fun restoreGuitarTake() = viewModelScope.launch {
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

    override fun dismissMessage() = _state.update { it.copy(message = null) }

    // ---- share ----

    override fun shareIdea() {
        val s = _state.value
        if (s.exporting) return
        if (s.transport == Transport.ClickOnly) engine.stopTransport()
        else if (!idle()) return
        _state.update { it.copy(exporting = true) }
        viewModelScope.launch {
            // The melody must play with its chosen sound, not the stand-in synth.
            val sound = _state.value.hum.settings.sound
            if (sound.folder != null) {
                loadSound(sound)
                while (sound in loadingSounds) delay(50)
            }
            applyNotesToEngine()
            val title = s.ideas.currentName.ifBlank { "Riffley idea" }
            var empty = false
            val request = withContext(Dispatchers.Default) {
                val pcm = engine.bounce()
                if (pcm.isEmpty()) {
                    empty = true
                    return@withContext null
                }
                val dir = File(getApplication<Application>().cacheDir, SHARE_DIR)
                dir.deleteRecursively()  // only the newest export is kept
                dir.mkdirs()
                val name = title.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(60).ifEmpty { "Riffley idea" }
                val m4a = File(dir, "$name.m4a")
                if (DemoExporter.writeM4a(pcm, sampleRate, 2, m4a)) {
                    ShareRequest(m4a.absolutePath, DemoExporter.M4A_MIME, title)
                } else {
                    val wav = File(dir, "$name.wav")
                    if (DemoExporter.writeWav(pcm, sampleRate, 2, wav)) ShareRequest(wav.absolutePath, DemoExporter.WAV_MIME, title) else null
                }
            }
            _state.update {
                it.copy(
                    exporting = false,
                    share = request,
                    message = when {
                        request != null -> null
                        empty -> "Record something first."
                        else -> "Couldn't make the audio file."
                    },
                )
            }
        }
    }

    override fun shareOpened() = _state.update { it.copy(share = null) }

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
        if (next.bpm != tempoBefore.bpm || next.beatsPerBar != tempoBefore.beatsPerBar) applyDrumsToEngine()
    }

    // ---- hum test ----

    override fun updateHum(change: (HumSettings) -> HumSettings) {
        val before = _state.value.hum.settings
        val next = change(before)
        if (next == before) return
        _state.update { it.copy(hum = it.hum.copy(settings = next)) }
        humStore.saveSettings(next)
        if (_state.value.hum.edited) {
            // Hand-edited notes: move them into the new key or octave rather than
            // remaking them from the hum (which would lose the edits).
            var notes = _state.value.hum.notes
            if (next.octaveShift != before.octaveShift) {
                notes = notes.map { it.copy(midi = (it.midi + 12 * (next.octaveShift - before.octaveShift)).coerceIn(0, 127)) }
            }
            if (next.keyRoot != before.keyRoot || next.scale != before.scale) {
                notes = NoteShaper.snapToKey(notes, next.keyRoot, next.scale)
            }
            if (notes != _state.value.hum.notes) setEditedNotes(notes)
        }
        if (next.keyRoot != before.keyRoot || next.scale != before.scale || next.quantizeBeats != before.quantizeBeats ||
            next.octaveShift != before.octaveShift || next.sound != before.sound ||
            next.chords != before.chords || next.chordShape != before.chordShape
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
                backUpHum()
                for (t in listOf(HUM_TRACK, HUM_RAW_TRACK)) {
                    engine.clearTrack(t)
                    store.trackFile(t).delete()
                }
                store.referenceFile(HUM_RAW_TRACK).delete()
                engine.setNotes(HUM_TRACK, FloatArray(0), 0)
                humStore.clear()
            }
            _state.update { it.copy(hum = it.hum.copy(hasTake = false, analysis = null, notes = emptyList(), edited = false)) }
            pushUndo(UndoStep.RestoreHum("Undo delete melody"))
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
                    humStore.saveNotes(null) // a new hum: notes come fresh from it
                }
                a
            }
            _state.update { it.copy(hum = it.hum.copy(analysing = false, analysis = analysis, hasTake = true, edited = false)) }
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
        val notes = if (s.hum.edited) s.hum.notes else if (analysis == null) emptyList() else NoteShaper.shape(
            analysis.notes, s.hum.settings.keyRoot, s.hum.settings.scale, s.hum.settings.quantizeBeats,
            s.settings.bpm, s.hum.settings.octaveShift,
        )
        _state.update { it.copy(hum = it.hum.copy(notes = notes)) }
        // Changing the notes stops the transport, so wait until it is idle.
        if (s.transport == Transport.Idle) applyNotesToEngine() else notesDirty = true
    }

    /** Hand-edited notes become the melody (null: back to the notes made from the hum). */
    private fun setEditedNotes(notes: List<PlayedNote>?) {
        _state.update { it.copy(hum = it.hum.copy(edited = notes != null, notes = notes ?: it.hum.notes)) }
        viewModelScope.launch(Dispatchers.IO) { humStore.saveNotes(notes) }
        reshapeNotes()
    }

    private fun pushNotesUndo(label: String) {
        val h = _state.value.hum
        pushUndo(UndoStep.Notes(label, h.notes, h.edited, h.settings.quantizeBeats))
    }

    override fun editNote(index: Int, note: PlayedNote) {
        val h = _state.value.hum
        if (index !in h.notes.indices || h.notes[index] == note) return
        pushNotesUndo("Undo note change")
        setEditedNotes(NoteEdit.replace(h.notes, index, note))
    }

    override fun deleteNote(index: Int) {
        val h = _state.value.hum
        if (index !in h.notes.indices) return
        pushNotesUndo("Undo delete note")
        setEditedNotes(NoteEdit.remove(h.notes, index))
    }

    override fun quantizeNotes(beats: Double) {
        val h = _state.value.hum
        if (h.analysis == null) return
        if (!h.edited) {
            // Untouched notes are remade from the hum's own timing, so any grid (or none) works.
            if (beats == h.settings.quantizeBeats) return
            pushNotesUndo("Undo quantize")
            updateHum { it.copy(quantizeBeats = beats) }
            return
        }
        val q = NoteShaper.quantize(h.notes, beats, _state.value.settings.bpm)
        if (q == h.notes) return
        pushNotesUndo("Undo quantize")
        setEditedNotes(q)
        val next = h.settings.copy(quantizeBeats = beats)
        _state.update { it.copy(hum = it.hum.copy(settings = next)) }
        humStore.saveSettings(next)
    }

    private fun applyNotesToEngine() {
        val s = _state.value
        val sound = s.hum.settings.sound
        notesDirty = false
        val h = s.hum.settings
        val played = if (sound.canChord && h.chords) Chords.build(s.hum.notes, h.keyRoot, h.scale, h.chordShape) else s.hum.notes
        if (sound.folder != null && sound !in loadedSounds) {
            // Load the samples once, then set the notes (the synth stands in meanwhile).
            engine.setNotes(HUM_TRACK, NoteShaper.toEngine(played), sound.engineIndex)
            viewModelScope.launch {
                loadSound(sound)
                if (_state.value.transport == Transport.Idle) applyNotesToEngine() else notesDirty = true
            }
            return
        }
        engine.setNotes(HUM_TRACK, NoteShaper.toEngine(played), sound.engineIndex)
    }

    private val loadedSounds = mutableSetOf<Sound>()
    private val loadingSounds = mutableSetOf<Sound>()

    /** Loads a sampled sound into the engine (a few MB, off the main thread). */
    private suspend fun loadSound(sound: Sound) {
        if (sound in loadedSounds || !loadingSounds.add(sound)) return
        val assets = getApplication<Application>().assets
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val zones = SoundLibrary.parseManifest(
                    assets.open(SoundLibrary.manifestPath(sound)).use { it.readBytes().decodeToString() },
                )
                for (z in zones) {
                    val wav = assets.open(SoundLibrary.samplePath(sound, z)).use { it.readBytes() }
                    engine.loadInstrumentZone(sound.engineIndex, z.layer, z.root, SoundLibrary.SAMPLE_RATE, decodeWav16(wav))
                }
            }.isSuccess
        }
        loadingSounds.remove(sound)
        if (ok) loadedSounds.add(sound) else _state.update { it.copy(message = "Couldn't load the ${sound.label.lowercase()} sound.") }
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
        engine.setTrackGain(DRUM_TRACK, 1f, notesGain = mix[Lane.Drums].volume)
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
        // While tapping a new beat, the old drums would only get in the way.
        val d = _state.value.drums
        // A preview is always heard, even if the drum lane is muted or another lane is soloed.
        val drums = (mix.audible(Lane.Drums) || d.auditioningId != null) && !(d.tapping && d.auditioningId == null)
        engine.setTrackMuted(DRUM_TRACK, audioMuted = true, notesMuted = !drums)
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
        if (st.transport == Transport.Idle && lastTransport != Transport.Idle) onStoppedForDrums()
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
        ideaStore.touch(ideaStore.currentId(), System.currentTimeMillis())
        val track = recordingTrack
        val recorded = reachedRecording
        recordingTrack = -1
        liveHumJob?.cancel()
        _state.update { it.copy(recordingTrack = -1, hum = it.hum.copy(livePitch = emptyList(), liveNotes = emptyList())) }
        if (track < 0) return
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val file = store.trackFile(track)
                if (track == GUITAR_TRACK && recorded) backUpGuitarTake()
                // The old melody part, before the new hum replaces it.
                if (track == HUM_RAW_TRACK && recorded) backUpHum()
                var saved = engine.commitTake(track, file.absolutePath)
                if (track == GUITAR_TRACK && recorded && continueFrom > 0) {
                    saved = engine.spliceTake(GUITAR_TRACK, store.backupFile(GUITAR_TRACK).absolutePath, continueFrom, file.absolutePath)
                }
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
                    pushUndo(UndoStep.RestoreTake(if (continueFrom > 0) "Undo new bars" else "Undo new take"))
                }
                refreshTake()
                if (recorded) autoTrimGuitar()
            }
            if (track == HUM_RAW_TRACK) {
                if (recorded) pushUndo(UndoStep.RestoreHum("Undo new melody"))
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
        if (drumHitsBars != songBars(frames)) applyDrumsToEngine(frames)
        store.saveTrimEnd(GUITAR_TRACK, frames)
        _state.update {
            it.copy(
                take = it.take.copy(
                    trimSeconds = if (frames >= 0) frames.toDouble() / sampleRate else null,
                    autoTrimmed = auto,
                ),
            )
        }
        val bars = if (_state.value.take.hasAudio) songBars(frames) else 0
        _state.update { it.copy(songBars = bars, continueFromBar = bars + 1) }
    }

    // ---- drums ----

    /** Loads the groove library and the drum kit, then the song's chosen groove. */
    private suspend fun loadDrums() {
        val assets = getApplication<Application>().assets
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                grooves = GrooveLibrary.parse(assets.open(GrooveLibrary.ASSET).use { it.readBytes() })
                for (piece in DrumPiece.entries) {
                    for (layer in 0 until piece.layers) {
                        val wav = assets.open("drums/kit/${piece.fileName}_$layer.wav").use { it.readBytes() }
                        engine.loadDrumSample(piece.ordinal, layer, decodeWav16(wav))
                    }
                }
            }.isSuccess
        }
        if (!ok) {
            _state.update { it.copy(message = "Couldn't load the drum sounds.") }
            return
        }
        val chosen = grooves.getOrNull(store.grooveId())
        val styles = DrumFinder.styles(grooves)
        styleKeys = styles.associateBy { GrooveLibrary.styleLabel(it) }
        updateDrums {
            it.copy(ready = true, chosen = chosen?.let { g -> grooveUi(g, null) }, styles = styleKeys.keys.toList())
        }
        applyDrumsToEngine()
        applyGains()
        applyMutes()
    }

    override fun browseDrumStyle(style: String) {
        val key = styleKeys[style] ?: return
        val list = DrumFinder.browse(grooves, key, _state.value.settings.bpm).map { grooveUi(it, null) }
        updateDrums { it.copy(browseStyle = style, browse = list) }
    }

    private fun grooveUi(g: Groove, percent: Int?) =
        GrooveUi(g.id, percent, GrooveLibrary.styleLabel(g.style), g.bpm, g.drummer)

    /** Bars the drums cover: the guitar take, rounded up to whole bars (8 bars before there is one). */
    private fun songBars(trimFrames: Long = store.trimEnd(GUITAR_TRACK)): Int {
        val take = _state.value.take
        val seconds = if (trimFrames >= 0) trimFrames.toDouble() / sampleRate else take.seconds
        if (seconds <= 0.0) return 8
        val s = _state.value.settings
        val barSeconds = s.beatsPerBar * 60.0 / s.bpm
        return kotlin.math.ceil(seconds / barSeconds - 0.01).toInt().coerceAtLeast(1)
    }

    /** Puts the groove being auditioned, or else the chosen one, on the drum track. */
    private fun applyDrumsToEngine(trimFrames: Long = store.trimEnd(GUITAR_TRACK)) {
        if (!_state.value.drums.ready) return
        val d = _state.value.drums
        val groove = (d.auditioningId ?: d.chosen?.id)?.let { grooves.getOrNull(it) }
        val bars = songBars(trimFrames)
        drumHitsBars = bars
        val hits = if (groove == null || _state.value.settings.beatsPerBar != 4) FloatArray(0)
        else DrumFinder.hits(groove, _state.value.settings.bpm, bars)
        engine.setDrumHits(DRUM_TRACK, hits)
    }

    private fun updateDrums(change: (DrumUiState) -> DrumUiState) {
        _state.update { it.copy(drums = change(it.drums)) }
    }

    override fun openDrumFinder() {
        if (!_state.value.drums.ready) return
        if (_state.value.settings.beatsPerBar != 4) {
            updateDrums { it.copy(finderOpen = true, needsFourFour = true) }
            return
        }
        updateDrums { it.copy(finderOpen = true, needsFourFour = false) }
        // Nothing plays until you choose: tap along, or preview a style's grooves.
        if (_state.value.drums.browseStyle == null) {
            _state.value.drums.styles.firstOrNull()?.let { browseDrumStyle(it) }
        }
    }

    private fun startTapping() {
        engine.stopTransport()
        updateDrums { it.copy(tapping = true, auditioningId = null) }
        applyDrumsToEngine()
        applyMutes()
        // Tap along to the song, or to the click if there is nothing to play yet.
        if (!engine.startPlayback()) engine.startClickOnly()
    }

    override fun onDrumTapPlayPressed() {
        val st = _state.value
        if (st.drums.tapping && st.transport != Transport.Idle) engine.stopTransport() else startTapping()
    }

    override fun tapDrum(pad: DrumPad) {
        engine.tapDrum(pad.piece.ordinal, 0.85f)
        val st = _state.value
        if (!st.drums.tapping || (st.transport != Transport.Playing && st.transport != Transport.ClickOnly)) return
        val seconds = engine.heardSongSeconds() - TOUCH_LATENCY_SECONDS
        if (seconds < -0.1) return
        drumTaps.add(DrumTap(seconds.coerceAtLeast(0.0), pad))
        refreshMatches()
    }

    private fun refreshMatches() {
        val bpm = _state.value.settings.bpm
        val pattern = DrumFinder.pattern(drumTaps, bpm)
        val matches = if (pattern == null) emptyList()
        else DrumFinder.rank(grooves, pattern, bpm).map { grooveUi(it.groove, it.percent) }
        updateDrums {
            it.copy(
                kickTaps = drumTaps.count { t -> t.pad == DrumPad.Kick },
                snareTaps = drumTaps.count { t -> t.pad == DrumPad.Snare },
                matches = matches,
            )
        }
    }

    override fun clearDrumTaps() {
        drumTaps.clear()
        refreshMatches()
    }

    override fun auditionGroove(id: Int) {
        if (grooves.getOrNull(id) == null) return
        val st = _state.value
        if (st.drums.auditioningId == id && st.transport == Transport.Playing) {
            engine.stopTransport()
            return
        }
        updateDrums { it.copy(auditioningId = id, tapping = false) }
        applyDrumsToEngine()
        applyMutes()
        if (!engine.startPlayback()) _state.update { it.copy(message = "Couldn't play the groove.") }
    }

    override fun useGroove(id: Int) {
        val g = grooves.getOrNull(id) ?: return
        engine.stopTransport()
        store.saveGrooveId(id)
        drumTaps.clear()
        updateDrums {
            it.copy(
                chosen = grooveUi(g, null), auditioningId = null, tapping = false, finderOpen = false,
                matches = emptyList(), kickTaps = 0, snareTaps = 0, browseStyle = null, browse = emptyList(),
            )
        }
        applyDrumsToEngine()
        applyMutes()
    }

    override fun closeDrumFinder() {
        engine.stopTransport()
        updateDrums { it.copy(finderOpen = false, tapping = false, auditioningId = null) }
        applyDrumsToEngine()
        applyMutes()
    }

    override fun removeDrums() {
        engine.stopTransport()
        store.saveGrooveId(-1)
        updateDrums { it.copy(chosen = null, auditioningId = null) }
        applyDrumsToEngine()
    }

    /** The song stopped: tapping ends there (a preview stays selected so it can be used). */
    private fun onStoppedForDrums() {
        if (_state.value.drums.tapping) {
            updateDrums { it.copy(tapping = false) }
            applyMutes()
        }
    }

    // ---- tuner ----

    private var tunerJob: Job? = null

    override fun openTuner() {
        if (!_state.value.micReady) {
            _state.update { it.copy(message = "The tuner needs the microphone.") }
            return
        }
        engine.stopTransport()
        _state.update { it.copy(tuner = TunerUiState(open = true)) }
        tunerJob?.cancel()
        tunerJob = viewModelScope.launch {
            val recent = ArrayDeque<Float>()
            while (isActive) {
                val hz = withContext(Dispatchers.Default) { engine.tunerPitch() }
                recent.addLast(hz)
                if (recent.size > 5) recent.removeFirst()
                val reading = Tuning.reading(Tuning.smooth(recent.toList()))
                _state.update {
                    it.copy(tuner = it.tuner.copy(reading = reading, nearestString = reading?.let { r -> Tuning.nearestString(r.midi) } ?: -1))
                }
                delay(60)
            }
        }
    }

    override fun closeTuner() {
        tunerJob?.cancel()
        tunerJob = null
        _state.update { it.copy(tuner = TunerUiState()) }
    }
}
