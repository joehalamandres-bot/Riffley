package com.riffley.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.riffley.app.audio.DemoExporter
import com.riffley.app.audio.EngineStatus
import com.riffley.app.audio.HumAnalysis
import com.riffley.app.audio.HumAnalysisOutcome
import com.riffley.app.audio.NativeEngine
import com.riffley.app.audio.Transport
import com.riffley.app.data.AnalysisHold
import com.riffley.app.data.Arrange
import com.riffley.app.data.RecordArm
import com.riffley.app.data.BassStyle
import com.riffley.app.data.BassStyleChange
import com.riffley.app.data.BassWriter
import com.riffley.app.data.Chord
import com.riffley.app.data.ChordChart
import com.riffley.app.data.ChordLearning
import com.riffley.app.data.ChordLearningStore
import com.riffley.app.data.ChordStore
import com.riffley.app.data.GuitarSetup
import com.riffley.app.data.GuitarTuning
import com.riffley.app.data.BackgroundGate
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
import com.riffley.app.data.MAX_PARTS
import com.riffley.app.data.Parts
import com.riffley.app.data.PartRemoval
import com.riffley.app.data.PendingTakes
import com.riffley.app.data.Slots
import com.riffley.app.data.BassLink
import com.riffley.app.data.ChordMeta
import com.riffley.app.data.ShareFiles
import com.riffley.app.data.Levels
import com.riffley.app.data.Mix
import com.riffley.app.data.Effects
import com.riffley.app.data.TrackFx
import com.riffley.app.data.HumStore
import com.riffley.app.data.NoteEdit
import com.riffley.app.data.NoteShaper
import com.riffley.app.data.PlayedNote
import com.riffley.app.data.SongSettings
import com.riffley.app.data.EditRecovery
import com.riffley.app.data.BackupDisplaced
import com.riffley.app.data.PartDeleteFailed
import com.riffley.app.data.PartFiles
import com.riffley.app.data.CombinedGuards
import com.riffley.app.data.MusicEdits
import com.riffley.app.data.RecordingStart
import com.riffley.app.data.RecoveryHold
import com.riffley.app.data.UndoHistory
import com.riffley.app.data.UndoRef
import com.riffley.app.data.Restoration
import com.riffley.app.data.TakeFinish
import com.riffley.app.data.TakeFinishOps
import com.riffley.app.data.TakePlan
import com.riffley.app.data.TakeSave
import com.riffley.app.data.BassContinuation
import com.riffley.app.data.BassUndo
import com.riffley.app.data.ChartArrangement
import com.riffley.app.data.ChordContinuation
import com.riffley.app.data.ChordFollowUp
import com.riffley.app.data.ChordJobs
import com.riffley.app.data.ChordRequest
import com.riffley.app.data.ContinuationUndo
import com.riffley.app.data.FollowingBass
import com.riffley.app.data.GridLock
import com.riffley.app.data.TakeGrid
import com.riffley.app.data.TakeStart
import com.riffley.app.data.TakeSaveOps
import com.riffley.app.data.TakeSaveTrouble
import com.riffley.app.data.FailedRestoreOps
import com.riffley.app.data.TrackOps
import com.riffley.app.data.SaveQueue
import com.riffley.app.data.SafeFiles
import com.riffley.app.data.SongStore
import com.riffley.app.data.Sound
import com.riffley.app.data.SoundLibrary
import com.riffley.app.data.TakeTrim
import com.riffley.app.data.DiscardOps
import com.riffley.app.data.DiscardResult
import com.riffley.app.data.UnsavedDiscard
import com.riffley.app.data.UnsavedReplacement
import com.riffley.app.data.UnsavedTakes
import com.riffley.app.data.Additions
import com.riffley.app.data.AdditionApart
import com.riffley.app.data.FinishedTake
import com.riffley.app.data.JoinResult
import com.riffley.app.data.JoinedFinish
import com.riffley.app.data.JoinedFinishAction
import com.riffley.app.data.JoinedFinishRule
import com.riffley.app.data.OriginalId
import com.riffley.app.data.PendingAddition
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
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

const val GUITAR_TRACK = Slots.GUITAR
/** Drums from the drum finder. Instrument tracks' slots: see [Slots]. */
const val DRUM_TRACK = Slots.DRUMS
/** Folder in the app's cache for the files being shared (see res/xml/share_paths.xml). */
private const val SHARE_DIR = "shared"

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
/** The recovery information is unreadable: nothing is restored, the old copies are kept (see RecoveryHold.unverified). */
private const val UNVERIFIED_LABEL = "Keep current, set old copies aside"
private const val UNVERIFIED_MESSAGE = "Saved recovery information couldn't be read, so nothing was restored and your " +
    "current recordings are untouched. The old copies are kept safe. Tap \"$UNVERIFIED_LABEL\" to carry on."
private const val SAVE_FAILED = "Couldn't save the last change. Is the phone's storage full?"
private const val NOT_SAVED = "Couldn't save the new recording. Is the phone's storage full?"
private const val LISTENING_MESSAGE = "One moment, Riffley is still listening for chords."

class RiffleyViewModel(app: Application) : AndroidViewModel(app), RecorderActions {
    private val ideaStore = IdeaStore(app)

    /**
     * The open idea's stores. Opening another idea replaces the whole set, so
     * work started for one idea keeps writing to that idea's files (and its
     * follow-up is skipped once another idea is open).
     */
    private class IdeaFiles(
        val song: SongStore,
        /** Each instrument track's settings, hum analysis and notes, by part index. */
        val hums: List<HumStore>,
        /** The idea's chord chart and written bass; the learning is shared by every idea. */
        val chords: ChordStore,
        /** Backups that must be kept until an Undo has put things back (a failed Delete or arrangement edit). */
        val recovery: RecoveryHold,
    )

    private fun ideaFiles(id: String): IdeaFiles {
        val song = SongStore(getApplication(), id)
        return IdeaFiles(
            song,
            List(MAX_PARTS) { HumStore(getApplication(), id, it) },
            ChordStore(getApplication(), id),
            RecoveryHold(song.trackFile(GUITAR_TRACK).parentFile!!, song.backupFile(GUITAR_TRACK), Slots.parts.toList()),
        )
    }

    private var files = ideaFiles(ideaStore.currentId())
    private val store: SongStore get() = files.song
    private val humStores: List<HumStore> get() = files.hums
    private val chordStore: ChordStore get() = files.chords
    private val engine = NativeEngine()
    // Restoring must be complete: these load what a damaged file holds, but say it wasn't all there.
    private val trackOps = TrackOps(engine::loadTrackChecked, engine::loadReferenceChecked, engine::clearTrack)

    /** Every write to the idea's files, in order and one at a time (see [save]). */
    private val saves = SaveQueue(viewModelScope, Dispatchers.IO)
    private val learning = ChordLearningStore(app)
    private val _state = MutableStateFlow(
        RecorderUiState(
            settings = store.load(),
            mix = store.loadMix(),
            fx = store.loadEffects(),
            ideas = ideasUi(ideaStore, listOpen = false),
        )
    )
    val state: StateFlow<RecorderUiState> = _state.asStateFlow()

    private var pollJob: Job? = null
    private var lastTransport = Transport.Idle
    private var recordingTrack = -1
    /** The poll saw the recording asked for count in or record (else it never began). */
    private var sawRun = false
    /** The musician pressed Stop (Record or Play) for the recording under way. */
    private var stopAsked = false
    /** Instrument tracks whose notes changed while the transport ran; sent to the engine once it stops. */
    private val notesDirty = mutableSetOf<Int>()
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
    /** The chord detection under way (see [ChordJobs]): an answer it set aside is never applied. */
    private val chordJobs = ChordJobs()
    /**
     * Background work (the drum kit, the drum hits, notes whose sound just loaded) waits here while a recording
     * is on its way: the engine refuses it then (R02), and it runs once the recording is over.
     */
    private val backgroundGate = BackgroundGate()
    /** The drum hits couldn't go on the drum track (a recording was on its way): put on once it is over. */
    private var drumHitsDeferred = false
    /**
     * The cut the last deferred drum hits were worked out for (the one shown then, which a take that failed to save
     * doesn't share with the saved cut): the flush uses it with the take's length and the settings as they are then.
     */
    private var drumHitsDeferredTrim = -1L

    init {
        applySettingsToEngine(_state.value.settings)
        applyGains()
        applyEffects()
        loadSong()
        viewModelScope.launch { loadDrums() }
    }

    /**
     * Loads the open idea's takes and instrument tracks into the engine. On the
     * save queue, so a load still running for an idea left a moment ago always
     * finishes before this one starts (and can't leave its audio behind).
     */
    private fun loadSong() {
        save(
            work = { f ->
                val file = f.song.trackFile(GUITAR_TRACK)
                val hasGuitar = file.exists()
                if (hasGuitar) engine.loadTrack(GUITAR_TRACK, file.absolutePath) else engine.clearTrack(GUITAR_TRACK)
                val finish = Additions.loadFinish(file)
                SongLoad(
                    hasGuitar, Slots.parts.map { loadPartFiles(f, it) }, Additions.load(file), finish,
                    takeNow = finish?.let { OriginalId.of(file) },
                    backupNow = finish?.let { OriginalId.of(f.song.backupFile(GUITAR_TRACK)) },
                )
            },
            failMessage = "Couldn't open this idea's recordings.",
        ) { load ->
            val hasGuitar = load.hasGuitar
            val parts = load.parts
            // Bars that were joined to the take whose finishing didn't happen (W1-A): the take loaded is the joined one,
            // never joined again; only its cut, chords and bass are still to do (see [finishJoinedTake]).
            val finishAction = load.finish?.let {
                JoinedFinishRule.onReopen(it, load.takeNow, engine.fullLengthFrames(GUITAR_TRACK), load.backupNow)
            }
            val finishing = finishAction as? JoinedFinishAction.Finish
            // The engine now holds what this idea's files hold. New bars that couldn't be joined to the take before
            // Riffley closed are kept beside it (W1): the take shows as saved, and they are on offer again. A record
            // left behind by a join that did complete is not an offer: it goes with the finishing.
            unsaved = load.addition?.takeIf { finishing == null }?.let { UnsavedTakes().withAddition(it) } ?: UnsavedTakes()
            pendingTakes = PendingTakes() // no recording of this idea is on its way
            // The take is being finished: nothing pads or listens under the chart until that is done.
            if (finishing != null) pendingTakes = pendingTakes.accepted(GUITAR_TRACK)
            analysisWaiting.clear() // nor an analysis of one
            if (hasGuitar) refreshTake()
            for (part in Slots.parts) {
                val loaded = parts[part] ?: continue
                setHumLoaded(part, loaded.first, loaded.second, add = true)
            }
            // Something left half done before the app closed is still on offer for Undo.
            refreshUndoLabel()
            if (files.recovery.unverified()) _state.update { it.copy(message = UNVERIFIED_MESSAGE) }
            loadChords()
            when (finishAction) {
                is JoinedFinishAction.Finish -> finishJoinedTake(load.finish!!, finishAction.pushUndo, staleAddition = load.addition != null)
                JoinedFinishAction.Wait -> _state.update { it.copy(message = UnsavedTakes.ADDITION_FINISH_STILL_NOT_SHOWN) }
                JoinedFinishAction.Drop -> save(work = { f -> Additions.clearFinish(f.song.trackFile(GUITAR_TRACK)) })
                null -> Unit
            }
        }
    }

    /** What reading an idea's files found ([loadSong]). */
    private class SongLoad(
        val hasGuitar: Boolean,
        val parts: List<Pair<HumAnalysis?, List<PlayedNote>?>?>,
        val addition: PendingAddition?,
        val finish: JoinedFinish?,
        val takeNow: OriginalId?,
        val backupNow: OriginalId?,
    )

    /** The chord detection that finishes a joined take (W1-A): its answer is saved with the bass, then the marker goes. */
    private var finishRequest: ChordRequest? = null

    /**
     * Finishes bars that were joined to the take and saved, but could not be loaded into the engine then (W1-A): the take
     * is already the joined one and is never joined again. As after any bars added: the cut is reset and set where the
     * bars end, the chords of the bars that stayed are kept as they are (hand changes too) and the new bars' chords are
     * found, and the bass that follows the chords follows them. The marker goes only once the chords, the bass and its
     * link are all saved ([applyFinishedChart]); if anything stops or fails before, the next opening does it again (it
     * changes nothing twice).
     */
    private fun finishJoinedTake(m: JoinedFinish, pushUndo: Boolean, staleAddition: Boolean) {
        val started = m.pending.toTakeStart()
        val plan = TakePlan.of(replaced = true, guitar = true, part = -1, continueFrom = m.pending.startFrame).copy(pushUndo = pushUndo)
        // As when Record was pressed: the chart the bars that stay keep their chords from is the one saved with the take.
        continueChordsBefore = _state.value.chords.chart
        finishRequest = null
        _state.update { it.copy(message = UnsavedTakes.ADDITION_FINISH_NOTE) }
        save(
            work = { f ->
                Restoration.requireSaved(f.song.saveTrimEnd(GUITAR_TRACK, -1L), "the cut")
                if (staleAddition) Additions.clear(f.song.trackFile(GUITAR_TRACK))
                Unit
            },
            failMessage = UnsavedTakes.ADDITION_FINISH_CUT_FAILED,
            onError = {
                pendingTakes = pendingTakes.settled(GUITAR_TRACK) // the marker stays: the next opening tries again
            },
        ) {
            TakeFinish.run(
                plan, guitar = true, part = -1, hasHum = false,
                ops = takeFinishOps(GUITAR_TRACK, -1, m.pending.startFrame, started, null),
            )
            // The detection TakeFinish just started is the one whose answer finishes the take.
            finishRequest = chordJobs.running as? ChordRequest.Continued
            pendingTakes = pendingTakes.settled(GUITAR_TRACK)
            refreshUndoLabel()
        }
    }

    /** The finishing's detection answered with nothing to show or save: nothing is left to finish. */
    private fun finishDone() {
        finishRequest = null
        save(work = { f -> Additions.clearFinish(f.song.trackFile(GUITAR_TRACK)) })
    }

    /**
     * The chords answered for the take being finished: shown with the bass that follows them, and saved in one ordered
     * step that removes the marker last ([FinishedTake.persist]). A write that fails leaves the marker, and the files
     * as the next finishing recognises them; a recovery that would put saved chords or the bass back waits the same way.
     */
    private fun applyFinishedChart(chart: ChordChart?) {
        finishRequest = null
        val s = _state.value
        val newNotes = chart?.let { bassFor(it) }
        val bass = FinishedTake.bassToWrite(
            chordMeta, s.partIdentities, newNotes, fromSavedChart = continueChordsBefore?.let { bassFor(it) },
            bassBusy = trackBusy(s.bassTrack),
        )
        _state.update { it.copy(chords = it.chords.copy(chart = chart)) }
        if (bass != null) {
            setEditedNotes(bass.part, bass.notes, toDisk = false)
            setBassMeta(chordMeta.copy(written = bass.notes))
        }
        followSongKey()
        if (files.recovery.restorable(listOf(RecoveryHold.CHORDS) + listOfNotNull(bass?.part)).isNotEmpty()) {
            _state.update { it.copy(message = UnsavedTakes.ADDITION_FINISH_NOT_SAVED) }
            return
        }
        val detected = detectedChart
        val chroma = chordChroma
        val meta = chordMeta
        save(
            work = { f ->
                FinishedTake.persist(
                    f.chords, chart, detected, chroma, meta, bass,
                    writeNotes = { part, notes -> f.hums[part].saveNotes(notes) },
                    clearMarker = { Additions.clearFinish(f.song.trackFile(GUITAR_TRACK)) },
                )
            },
            failMessage = UnsavedTakes.ADDITION_FINISH_NOT_SAVED,
        )
    }

    /** The files that make up an instrument track. */
    /** What a new hum replaces besides its take: the old hum's cleaned audio, reference, analysis and edited notes. */
    private fun oldHumFiles(f: IdeaFiles, part: Int) = listOf(
        f.song.trackFile(Slots.notes(part)), f.song.referenceFile(Slots.raw(part)),
        f.hums[part].analysisFile(), f.hums[part].notesFile(),
    )

    private fun partFiles(f: IdeaFiles, part: Int) = listOf(
        f.song.trackFile(Slots.notes(part)), f.song.trackFile(Slots.raw(part)), f.song.referenceFile(Slots.raw(part)),
        f.hums[part].analysisFile(), f.hums[part].notesFile(),
    )

    /**
     * Loads an instrument track's audio into the engine (clearing what isn't
     * there) and returns its analysis and hand-edited notes, or null when the
     * track has nothing saved. Save queue.
     */
    private fun loadPartFiles(f: IdeaFiles, part: Int): Pair<HumAnalysis?, List<PlayedNote>?>? {
        for (t in listOf(Slots.notes(part), Slots.raw(part))) {
            val file = f.song.trackFile(t)
            if (file.exists()) engine.loadTrack(t, file.absolutePath) else engine.clearTrack(t)
        }
        val ref = f.song.referenceFile(Slots.raw(part))
        if (ref.exists()) engine.loadReference(Slots.raw(part), ref.absolutePath)
        if (partFiles(f, part).none { it.exists() }) return null
        return f.hums[part].loadAnalysis() to f.hums[part].loadNotes()
    }

    // ---- saving ----

    /**
     * Runs [work] on the save queue with the open idea's files, then [after]
     * on the main thread, but only if that idea is still open. A failed write
     * shows [failMessage], runs [onError] and never crashes the app.
     */
    private fun <T> save(
        work: (IdeaFiles) -> T,
        failMessage: String = SAVE_FAILED,
        /** When the message depends on what [onError] found out. */
        failText: (() -> String)? = null,
        onError: suspend () -> Unit = {},
        /**
         * What must reach the disk because [work] succeeded (a cut, the chord chart that
         * follows an edit): runs on the save queue right after [work], so it survives the
         * app closing. [after] is only for what the screen shows and may be dropped then.
         */
        persist: (IdeaFiles, T) -> Unit = { _, _ -> },
        /** [persist] failed: the work itself is done (so [after] still runs). */
        onPersistError: suspend () -> Unit = {},
        persistFailMessage: String = SAVE_FAILED,
        after: suspend (T) -> Unit = {},
    ): Job {
        val f = files
        return saves.launch(
            stillOpen = { f === files },
            work = { work(f) },
            onError = {
                onError()
                _state.update { it.copy(message = failText?.invoke() ?: failMessage) }
            },
            persist = { persist(f, it) },
            onPersistError = {
                onPersistError()
                _state.update { it.copy(message = persistFailMessage) }
            },
            after = after,
        )
    }

    /**
     * Something is still being saved (or a hum analysed): wait before anything
     * that reads or replaces the idea's files, so it can't race that work.
     */
    private fun stillSaving(alsoAnalysing: Boolean = true): Boolean {
        val s = _state.value
        if (!saves.busy && !(alsoAnalysing && s.parts.any { it.analysing })) return false
        _state.update { it.copy(message = "One moment, Riffley is still saving.") }
        return true
    }

    /** Changes instrument track [part] in the state (if it is there). */
    private fun updatePart(part: Int, change: (HumUiState) -> HumUiState) {
        _state.update { s -> s.copy(parts = s.parts.map { if (it.index == part) change(it) else it }) }
    }

    private fun partState(part: Int): HumUiState? = _state.value.part(part)

    /**
     * Shows an instrument track just loaded (or restored): its analysis and any
     * hand-edited notes. [add]: put it in the track list if it isn't there.
     */
    private fun setHumLoaded(part: Int, analysis: HumAnalysis?, edited: List<PlayedNote>?, add: Boolean) {
        val hasTake = engine.trackLengthFrames(Slots.raw(part)) > 0
        _state.update { s ->
            val old = s.part(part)
            if (old == null && !add) return@update s
            val base = old ?: HumUiState(index = part, settings = settingsWithId(part))
            val next = base.copy(
                analysis = analysis,
                hasTake = hasTake,
                edited = edited != null,
                notes = edited ?: if (analysis == null) emptyList() else base.notes,
            )
            s.copy(parts = (s.parts.filter { it.index != part } + next).sortedBy { it.index })
        }
        reshapeNotes(part)
        applyMutes()
    }

    /** A track's saved settings; one saved before tracks had ids gets its id now. */
    private fun settingsWithId(part: Int): HumSettings {
        val loaded = humStores[part].loadSettings()
        if (loaded.partId != 0L) return loaded
        return loaded.copy(partId = BassLink.newPartId()).also { humStores[part].saveSettings(it) }
    }

    // ---- ideas ----

    private fun refreshIdeas(listOpen: Boolean = _state.value.ideas.listOpen) {
        _state.update { it.copy(ideas = ideasUi(ideaStore, listOpen)) }
    }

    private fun idle(): Boolean {
        if (recordingUnderWay()) return false
        if (_state.value.transport == Transport.Idle) return true
        _state.update { it.copy(message = "Stop first.") }
        return false
    }

    /**
     * A recording was accepted and the engine hasn't yet confirmed how it ended (it may not even
     * have begun counting in): only Stop may touch the transport, the tracks or the idea until then.
     */
    private fun recordingUnderWay(): Boolean {
        if (!RecordingStart.underWay(recordingTrack)) return false
        _state.update {
            it.copy(message = if (it.transport == Transport.Idle) RecordingStart.WAIT_MESSAGE else "Stop first.")
        }
        return true
    }

    /**
     * Another idea may be opened (or this one deleted): stopped, and nothing
     * still working on this idea in the background (a save, a hum being
     * analysed, an export), which would otherwise land in the other idea's files.
     */
    private fun canLeaveIdea(): Boolean {
        if (!idle()) return false
        // Opening another idea empties the engine: a recording only it holds would be lost.
        if (unsavedBlocks(unsaved.mayLeaveIdea())) return false
        val s = _state.value
        // A new guitar take still being finished (reloaded, cut, its chords found): leaving now would drop its chords
        // and reopen the new audio with the chart of the take before it. Released once they are found, fail or are
        // set aside (ChordJobs), never later.
        if (saves.busy || s.parts.any { it.analysing } || s.exporting || guitarFinishing) {
            _state.update { it.copy(message = "One moment, Riffley is still working on this idea.") }
            return false
        }
        return true
    }

    override fun saveIdea(name: String?) {
        val id = ideaStore.currentId()
        if (name != null) ideaStore.rename(id, name)
        ideaStore.touch(id, System.currentTimeMillis())
        refreshIdeas()
        // A recording whose save failed: Save tries again (and says how it went).
        if (unsaved.any) {
            retryUnsaved()
            return
        }
        // Everything saves as it happens: only say so once it has, and never after a failed write.
        val message = when {
            saves.failed -> "Some changes couldn't be saved. Is the phone's storage full?"
            saves.busy -> "Still saving “${_state.value.ideas.currentName}”…"
            else -> "Saved “${_state.value.ideas.currentName}”"
        }
        _state.update { it.copy(message = message) }
    }

    override fun newIdea() {
        if (!canLeaveIdea()) return
        ideaStore.touch(ideaStore.currentId(), System.currentTimeMillis())
        switchTo(ideaStore.create(System.currentTimeMillis()).id)
    }

    override fun openIdeas() = refreshIdeas(listOpen = true)
    override fun closeIdeas() = refreshIdeas(listOpen = false)

    override fun openIdea(id: String) {
        if (ideaStore.get(id) == null) return
        if (id != ideaStore.currentId()) {
            if (!canLeaveIdea()) return
            switchTo(id)
        }
        refreshIdeas(listOpen = false)
    }

    override fun renameIdea(id: String, name: String) {
        ideaStore.rename(id, name)
        refreshIdeas()
    }

    override fun deleteIdea(id: String) {
        if (!canLeaveIdea()) return
        val wasOpen = id == ideaStore.currentId()
        if (wasOpen) {
            val next = ideaStore.list().firstOrNull { it.id != id }?.id ?: ideaStore.create(System.currentTimeMillis()).id
            switchTo(next)
        }
        ideaStore.delete(id)
        // Its test copies (audio) and what was learned from it go with it.
        viewModelScope.launch(Dispatchers.IO) { learning.forgetIdea(id) }
        refreshIdeas()
    }

    /** Empties the engine and loads another idea. Only when stopped. */
    private fun switchTo(id: String) {
        tunerJob?.cancel()
        ideaStore.setCurrent(id)
        files = ideaFiles(id)
        saves.clearFailure()
        stopChords()
        chordChroma = emptyList()
        detectedChart = null
        chordMeta = ChordMeta()
        for (t in 0 until Slots.COUNT) engine.clearTrack(t)
        for (part in Slots.parts) engine.setNotes(Slots.notes(part), FloatArray(0), 0)
        engine.setDrumHits(DRUM_TRACK, FloatArray(0))
        undoSteps.clear()
        continuationHolds = emptySet()
        finishRequest = null
        drumTaps.clear()
        notesDirty.clear()
        guitarBoost = 1f
        val drumsReady = _state.value.drums.ready
        _state.update {
            RecorderUiState(
                settings = store.load(),
                engineReady = it.engineReady,
                micReady = it.micReady,
                mix = store.loadMix(),
                fx = store.loadEffects(),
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
        applyEffects()
        applyMutes()
        loadSong()
    }

    // ---- lifecycle, called by the activity ----

    fun startEngine(micPermission: Boolean) {
        this.micPermission = micPermission
        micOpen = wantMic(_state.value)
        val ok = engine.start(withInput = micOpen)
        val mic = ok && micPermission && (!micOpen || engine.hasInput)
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

    /** Whether the input stream is open (asked for); see [syncMic]. */
    private var micOpen = false

    /** The mic is only open while something needs it: an armed track or the tuner. */
    private fun wantMic(s: RecorderUiState) = RecordArm.micNeeded(micPermission, s.armed, s.tuner.open)

    /**
     * Open or close the mic to match [wantMic]. Reopening the streams stops the
     * transport, so this only runs while nothing is playing or recording.
     */
    private fun syncMic() {
        val s = _state.value
        if (!s.engineReady || s.transport != Transport.Idle) return
        // A recording on its way (Record pressed, count-in not yet seen) would be dropped by a reopen.
        if (!RecordingStart.mayReopenStreams(recordingTrack)) return
        val want = wantMic(s)
        if (want == micOpen) return
        micOpen = want
        val ok = engine.start(withInput = want)
        val mic = ok && micPermission && (!want || engine.hasInput)
        _state.update {
            it.copy(
                engineReady = ok,
                micReady = mic,
                message = when {
                    !ok -> "Couldn't start audio. Close other music apps and try again."
                    want && !mic -> "Couldn't open the microphone."
                    else -> it.message
                },
            )
        }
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
        // A take still being written as the app closes needs the engine: free it once that's done.
        // A hum analysis, chord detection or export still running in the engine is waited for too
        // (NativeEngine.release); its result isn't kept (a hum analysed only partly reopens without notes).
        saves.whenIdle { engine.release() }
    }

    // ---- transport ----

    override fun onRecordPressed() {
        val s = _state.value
        if (s.exporting) return
        // A recording already accepted is stopped, never started again: Stop stays immediate, even
        // before the engine has begun its count-in (a second start would compete with the first).
        if (RecordingStart.pressStops(recordingTrack, s.transport == Transport.CountIn || s.transport == Transport.Recording)) {
            stopAsked = true
            engine.stopTransport()
            return
        }
        // A new hum's notes are being found: the engine won't start a recording until that's done.
        if (analysisHolds()) return
        // The last take may still be on its way to disk: a new recording would cut it short.
        if (stillSaving(alsoAnalysing = false)) return
        // A new take (or bars added to one) would replace, or be heard over, a recording only the engine holds.
        if (unsavedBlocks(unsaved.mayRecord())) return
        if (!s.micReady) {
            _state.update { it.copy(message = "Riffley needs the microphone to record.") }
            return
        }
        val armed = s.armed
        if (armed == null) {
            _state.update { it.copy(message = "Nothing is armed. Tap a track's red dot to record onto it.") }
            return
        }
        if (armed is Lane.Part) {
            startHumRecording(armed.index)
            return
        }
        if (recoveryHeld(listOf(RecoveryHold.GUITAR))) return
        // Chords still being found belong to the take as it is now: a new take (or new bars) waits for them.
        if (chordJobs.busy) {
            _state.update { it.copy(message = LISTENING_MESSAGE) }
            return
        }
        val bar = barFrames()
        // Continue: start at the first bar line after the take, worked out now from the take the engine holds
        // and the grid as it is now (never from a bar count remembered under another tempo or time signature);
        // the count-in plays the bar before.
        val point = if (s.continueTake && s.take.hasAudio) TakeGrid.continuePointAt(engine.trackLengthFrames(GUITAR_TRACK), bar) else null
        // Chords fixed by hand must still line up with the song once bars are added: if they can't, nothing is
        // recorded (a chart is never moved, cut or dropped to make room).
        if (point != null) {
            val refusal = ChordContinuation.refusal(s.chords.chart, detectedChart, s.settings.bpm, s.settings.beatsPerBar, point.bars)
            if (refusal != null) {
                _state.update { it.copy(message = refusal) }
                return
            }
        }
        // Everything the end of this recording needs, kept as it is now until it has been saved and shown.
        val start = TakeStart(
            bpm = s.settings.bpm, beatsPerBar = s.settings.beatsPerBar, sampleRate = sampleRate, recordBars = s.settings.recordBars,
            startFrame = point?.startFrame ?: 0L, keepUntil = point?.keepUntil ?: 0L, keepBars = point?.bars ?: 0,
        )
        // The chart as it is now: the bars that stay keep its chords once the new bars' chords are found. It can't
        // change until then (see chordsBusy).
        continueChordsBefore = if (point != null) s.chords.chart else null
        recordingStart = start
        // Only now, once nothing above has refused it, does background work wait for this recording (R02): a
        // refused Record never leaves the drum kit, drum hits or notes held back.
        backgroundGate.recordingRequested()
        val ok = engine.startRecording(
            GUITAR_TRACK, s.settings.latencyOffsetMs, MAX_RECORD_SECONDS, stopAtSongFrame = start.stopFrame,
            songStartFrame = start.startFrame,
        )
        if (ok) beginRecording(GUITAR_TRACK) else micNotReady()
    }

    /**
     * The tempo, meter, bars to record and continuation point of the guitar recording last started. The save and the
     * cut and chords that follow it read these, never the settings as they are by then (a retried save of a take whose
     * first save failed does too: nothing else can be recorded until it is saved or discarded).
     */
    private var recordingStart = TakeStart(90, 4, 48_000, 0, 0L, 0L, 0)

    /** The chord chart when the guitar recording last started continued a take (null: a new take, or no chart). */
    private var continueChordsBefore: ChordChart? = null

    override fun setContinueTake(on: Boolean) {
        if (_state.value.transport != Transport.Idle || RecordingStart.underWay(recordingTrack)) return
        _state.update { it.copy(continueTake = on, armed = Lane.Guitar) }
    }

    /**
     * What a Repeat or Delete of bars does with the chord chart, on the grid the take's bars are edited on; null (and
     * says why) if it can't be done: chords still being found, or a chart fixed by hand on another or unknown grid.
     */
    private fun chartForBarEdit(): ChartArrangement? {
        if (chordsBusy()) return null
        val s = _state.value
        val plan = ChartArrangement.of(s.chords.chart, s.settings.bpm, s.settings.beatsPerBar)
        if (plan is ChartArrangement.Refuse) {
            _state.update { it.copy(message = plan.message) }
            return null
        }
        return plan
    }

    override fun repeatBars(fromBar: Int, toBar: Int, times: Int) {
        val s = _state.value
        if (!idle() || !s.take.hasAudio || times < 2 || stillSaving()) return
        val chartPlan = chartForBarEdit() ?: return
        val from = fromBar.coerceIn(1, s.songBars)
        val to = toBar.coerceIn(from, s.songBars)
        val bar = barFrames()
        val start = TakeGrid.barLine(from - 1, bar)
        val end = TakeGrid.barLine(to, bar)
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
            chartPlan = chartPlan,
            editChart = { it.repeatBars(from, to, times) },
            editBeats = { Arrange.repeatBeats(it, (from - 1) * s.settings.beatsPerBar, to * s.settings.beatsPerBar, times) },
        )
    }

    override fun deleteBars(fromBar: Int, toBar: Int) {
        val s = _state.value
        if (!idle() || !s.take.hasAudio || stillSaving()) return
        val chartPlan = chartForBarEdit() ?: return
        val fullFrames = engine.fullLengthFrames(GUITAR_TRACK)
        val bar = barFrames()
        val lastBar = TakeGrid.barsCovering(fullFrames, bar)
        val from = fromBar.coerceIn(1, lastBar)
        val to = toBar.coerceIn(from, lastBar)
        val start = TakeGrid.barLine(from - 1, bar)
        val end = minOf(TakeGrid.barLine(to, bar), fullFrames)
        // Nothing would be left: that's deleting the take (its chords go with it).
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
            chartPlan = chartPlan,
            editChart = { it.deleteBars(from, to) },
            editBeats = { Arrange.deleteBeats(it, (from - 1) * s.settings.beatsPerBar, to * s.settings.beatsPerBar) },
        )
    }

    /**
     * An edit in song time that every track follows (repeating or deleting
     * bars): applies [editAudio] to each recorded track and [editAnalysis] and
     * [editNotes] to every instrument track's notes, moves the cut, and keeps
     * the old idea for Undo.
     */
    private fun editAllTracks(
        undoLabel: String,
        editAudio: (track: Int) -> Unit,
        editAnalysis: (HumAnalysis) -> HumAnalysis,
        editNotes: (List<PlayedNote>) -> List<PlayedNote>,
        newTrim: (Long) -> Long,
        /** [ChartArrangement.Edit]: the chart follows the edit bar for bar; [ChartArrangement.Relisten]: it is heard again after. */
        chartPlan: ChartArrangement,
        editChart: (ChordChart) -> ChordChart = { it },
        editBeats: (List<FloatArray>) -> List<FloatArray> = { it },
    ) {
        val chartEdited = chartPlan == ChartArrangement.Edit
        if (recoveryHeld()) return
        // Every track is rewritten from what the engine holds: not while a recording exists only there.
        if (unsavedBlocks(unsaved.mayEditBars())) return
        val s = _state.value
        val trim = store.trimEnd(GUITAR_TRACK)
        val chordsBefore = chordSnapshot()
        val follows = s.bassFollowsChords
        // The chord chart follows the same edit (keeping hand changes); so does the chroma it
        // learns from. Worked out now, so the files can be written with the edit itself.
        val chartBefore = s.chords.chart
        // A chart on another grid isn't edited bar for bar (its bars aren't the take's): the detector's own chart
        // is left as it is and heard again once the take is edited.
        val chartAfter = if (chartEdited) chartBefore?.let(editChart) else chartBefore
        val detectedAfter = if (chartEdited) detectedChart?.let(editChart) else detectedChart
        val chromaAfter = if (chartBefore != null && chartEdited) editBeats(chordChroma) else chordChroma
        val metaBefore = chordMeta
        // The bass already moved with the notes: the chart's memory of it follows.
        fun metaAfter(notesOf: (Int) -> List<PlayedNote>?) =
            if (follows) metaBefore.copy(written = notesOf(metaBefore.bassPart) ?: metaBefore.written) else metaBefore
        // Set if the edit failed: what could and couldn't be put back.
        var rollback: Rollback? = null
        // The whole arrangement: the guitar take and its cut, the chord files, every track (audio, analysis, notes).
        val editKeys = listOf(RecoveryHold.GUITAR, RecoveryHold.CHORDS) + Slots.parts
        save(
            work = { f ->
                backUpGuitarTake(f)
                for (part in Slots.parts) backUpHum(f, part)
                backUpChords(f)
                // From here the backups are the complete copy until the edit is whole: held first, so that if
                // that can't be written nothing is touched, and so a failed rollback survives the app closing.
                // The hold is kept through the cut and chord writes below (persist) and released when they are saved.
                f.recovery.guarded(
                    keys = editKeys,
                    releaseWhenDone = false,
                    // Never leave half an edit: every track goes back as it was, on disk and in the engine. Only if all
                    // of it came back are the backups ordinary ones again; otherwise they stay held.
                    rollBack = { rollBack(f).also { rollback = it }.failed.isEmpty() },
                ) {
                    val slots = listOf(GUITAR_TRACK) + Slots.parts.flatMap { listOf(Slots.notes(it), Slots.raw(it)) }
                    for (t in slots) {
                        if (engine.fullLengthFrames(t) <= 0) continue
                        editAudio(t)
                        if (!engine.saveTrack(t, f.song.trackFile(t).absolutePath)) throw IOException("Couldn't save track ${t + 1}")
                    }
                    s.parts.associate { p ->
                        val raw = Slots.raw(p.index)
                        val refFile = f.song.referenceFile(raw)
                        // A reference that was saved earlier has been edited with its track: it must be saved again.
                        val hadReference = refFile.exists()
                        if (engine.fullLengthFrames(raw) > 0) {
                            if (!engine.saveReference(raw, refFile.absolutePath) && hadReference) {
                                throw IOException("Couldn't save the reference of track ${raw + 1}")
                            }
                        }
                        val a = p.analysis?.let(editAnalysis)
                        a?.let { f.hums[p.index].saveAnalysis(it) }
                        // Hand-edited (or written) notes follow the same edit.
                        val notes = if (p.edited) editNotes(p.notes).also { f.hums[p.index].saveNotes(it) } else null
                        p.index to (a to notes)
                    }
                }
            },
            failText = { EditRecovery.message(rollback?.failed ?: emptyList()) },
            persistFailMessage = "The edit is made, but its cut or chords couldn't be saved. Is the phone's storage full? " +
                "Tap Undo to put the idea back as it was.",
            persist = { f, edited ->
                // The edit is on disk: its cut and the chords that follow it must be too, even if the app closes now.
                Restoration.requireSaved(f.song.saveTrimEnd(GUITAR_TRACK, newTrim(trim)), "the cut")
                if (chartBefore != null) {
                    writeChords(f, chartAfter, detectedAfter, chromaAfter, metaAfter { edited[it]?.second ?: partState(it)?.notes })
                }
                // Everything the edit needs is saved: only now are its backups ordinary ones again. If anything above
                // failed they stay held, and Undo offers to put the whole arrangement back.
                f.recovery.releaseOrThrow(editKeys)
            },
            onPersistError = { refreshUndoLabel() },
            onError = {
                val r = rollback
                refreshTake()
                if (r != null) for ((part, l) in r.loaded) setHumLoaded(part, l?.first, l?.second, add = false)
                if (r == null || r.failed.isEmpty()) {
                    // The backups now hold the idea as it is: steps that relied on them can't be undone.
                    forgetBackups(take = true, parts = Slots.parts.toSet())
                } else {
                    // Some of it couldn't be put back: the backups hold the idea as it was before the edit.
                    // They are held and Undo offers the recovery first, whatever the history holds; steps that
                    // relied on the old backups are gone.
                    forgetBackups(take = true, parts = Slots.parts.toSet())
                }
            },
        ) { edited ->
            for ((part, e) in edited) {
                updatePart(part) { it.copy(analysis = e.first, notes = e.second ?: it.notes) }
            }
            refreshTake()
            for (part in edited.keys) reshapeNotes(part)
            applyDrumsToEngine()
            applyMutes()
            pushUndo(UndoStep.RestoreAll(undoLabel, chordsBefore))
            if (chartBefore != null) {
                chordChroma = chromaAfter
                detectedChart = detectedAfter
                setChart(chartAfter, followBass = false)
                val meta = metaAfter { partState(it)?.notes }
                if (follows) setBassMeta(meta)
                // Already saved with the edit; only a bass line re-shaped on the way needs writing again.
                if (meta != metaAfter { edited[it]?.second ?: partState(it)?.notes }) saveChords()
            }
            if (!chartEdited) findChordsNow(followRequest())
            ideaStore.touch(ideaStore.currentId(), System.currentTimeMillis())
        }
    }

    override fun arm(lane: Lane) {
        val s = _state.value
        if (s.transport != Transport.Idle || lane == Lane.Drums || RecordingStart.underWay(recordingTrack)) return
        if (lane is Lane.Part) {
            if (s.part(lane.index) == null) return
            if (!s.take.hasAudio) {
                _state.update { it.copy(message = "Record a guitar take first, then hum over it.") }
                return
            }
        }
        // Tapping the armed track's dot again disarms it (and closes the mic).
        _state.update { it.copy(armed = RecordArm.tap(it.armed, lane)) }
    }

    /**
     * Hum over the song playing out loud (headphone-free) onto instrument
     * track [part]. Replaces that track's hum; Undo brings it back.
     */
    private fun startHumRecording(part: Int) {
        val s = _state.value
        val p = s.part(part) ?: return
        if (!s.take.hasAudio) {
            _state.update { it.copy(message = "Record a guitar take first, then hum over it.") }
            return
        }
        if (p.analysing || recoveryHeld(listOf(part))) return
        // The other tracks play as mixed (what plays is kept and removed from
        // the hum afterwards); the track being hummed onto stays silent.
        humRecordingPart = part
        applyMutes()
        backgroundGate.recordingRequested()
        val ok = engine.startRecording(
            Slots.raw(part), s.settings.latencyOffsetMs, MAX_RECORD_SECONDS, captureReference = true,
        )
        if (ok) {
            beginRecording(Slots.raw(part))
            startLiveHum(part)
        } else {
            humRecordingPart = -1
            applyMutes()
            micNotReady()
        }
    }

    /**
     * Record was pressed but the engine couldn't start: the mic isn't open yet (it opens once a track is
     * armed, a moment later) or it was lost. Say so, never nothing, and open it if it is wanted.
     */
    private fun micNotReady() {
        _state.update { it.copy(message = "The mic isn't ready yet. Tap Record again in a moment.") }
        micOpen = false // make syncMic look again, whatever it last asked for
        syncMic()
    }

    /** The instrument track a hum is being recorded onto (kept silent), -1 if none. */
    private var humRecordingPart = -1

    private var liveHumJob: Job? = null

    /** Reads the pitch the mic hears while a hum is recorded, for the live piano roll. */
    private fun startLiveHum(part: Int) {
        liveHumJob?.cancel()
        updatePart(part) { it.copy(livePitch = emptyList(), liveNotes = emptyList()) }
        liveHumJob = viewModelScope.launch {
            val points = ArrayList<LivePitch>()
            val recent = ArrayDeque<Float>()
            while (isActive && recordingTrack == Slots.raw(part)) {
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
                        updatePart(part) { it.copy(livePitch = snapshot, liveNotes = notes) }
                    }
                }
                delay((LiveHum.STEP_SECONDS * 1000).toLong())
            }
        }
    }

    /** Part 0 keeps the folder the single melody track used. */
    private fun humBackupDir(f: IdeaFiles, part: Int) = f.recovery.backupDir(part)

    /**
     * Keeps instrument track [part] as it is now so it can be brought back.
     * The old backup is only replaced once the new one is complete. Save queue.
     */
    private fun backUpHum(f: IdeaFiles, part: Int) {
        f.recovery.requireFree(part) // never over the only complete copy of a track that was only partly put back
        SafeFiles.copyIntoDir(partFiles(f, part), humBackupDir(f, part))
    }

    /** Keeps the chord files as they are, so a half-saved arrangement edit can put them back. Save queue. */
    private fun backUpChords(f: IdeaFiles) {
        f.recovery.requireFree(RecoveryHold.CHORDS)
        SafeFiles.copyIntoDir(f.chords.files(), f.recovery.chordsBackupDir())
    }

    /**
     * True (and says why) if one of [keys] (the guitar, the chords or instrument tracks) is left half changed by
     * a failed Delete or arrangement edit: its backup is the only complete copy, so nothing that would replace
     * it, or change what a recovery would put back over it, may start until Undo has put everything back.
     * [writesBackups]: the caller makes or replaces backups (recording, Delete, bar edits). Those are also
     * refused while the recovery information can't be read, because every backup is then kept as it is.
     */
    private fun recoveryHeld(
        keys: Iterable<Int> = listOf(RecoveryHold.GUITAR, RecoveryHold.CHORDS) + Slots.parts,
        writesBackups: Boolean = true,
    ): Boolean {
        val rec = files.recovery
        if (writesBackups && rec.unverified()) {
            _state.update { it.copy(message = UNVERIFIED_MESSAGE) }
            return true
        }
        // Held by a new hum on its way (saving, analysed, or unsaved after a failed save): wait for it. Otherwise
        // Undo puts it back, and the message says Undo only when Undo would do that now.
        val message = UnsavedReplacement.heldMessage(keys, rec, humsInProgress(), unsaved) ?: return false
        _state.update { it.copy(message = message) }
        return true
    }

    /**
     * True (and says why) if a pending recovery would put back saved notes, chords or the cut over what this
     * edit is about to write: the edit is refused until Undo has put the idea back. Only what is really affected:
     * the instrument tracks in [parts], the chord files, the guitar cut. Everything else stays usable.
     */
    private fun editBlocked(keys: List<Int>): Boolean = recoveryHeld(keys, writesBackups = false)

    /** The instrument track holding the written bass, as a list (empty: none). */
    private fun bassParts(): List<Int> = listOfNotNull(_state.value.bassTrack.takeIf { it >= 0 })

    /** What an Undo must recover first: the guitar and tracks left half changed, whatever the Undo history holds. */
    private fun recoveryStep(): UndoStep.Recover? {
        // Never from an unreadable marker: nothing says what to restore. A new hum still saving or being analysed
        // holds its track's backup too, but that is work under way, not a change left half done.
        val held = UnsavedReplacement.recoverKeys(files.recovery, humsInProgress())
        if (held.isEmpty()) return null
        return UndoStep.Recover(
            guitar = RecoveryHold.GUITAR in held, chords = RecoveryHold.CHORDS in held, partList = held.filter { it >= 0 },
        )
    }

    /** The Undo button's label: a recovery first, else the newest step. */
    private fun currentUndoLabel(): String? = recoveryStep()?.label
        ?: UNVERIFIED_LABEL.takeIf { files.recovery.unverified() }
        ?: undoSteps.lastOrNull()?.label

    private fun refreshUndoLabel() = _state.update { it.copy(undoLabel = currentUndoLabel()) }

    /** The files and engine slots of instrument track [part]. */
    private fun partSpec(f: IdeaFiles, part: Int) = PartFiles(
        Slots.notes(part), f.song.trackFile(Slots.notes(part)), Slots.raw(part), f.song.trackFile(Slots.raw(part)),
        f.song.referenceFile(Slots.raw(part)), partFiles(f, part),
    )

    /**
     * Puts the backed-up instrument track back (or none, if it was empty), on
     * disk and in the engine, and returns what [loadPartFiles] does. Keeps the
     * backup. Save queue.
     */
    private fun restoreHumFiles(f: IdeaFiles, part: Int): Pair<HumAnalysis?, List<PlayedNote>?>? {
        // Every step is checked: a track that didn't come back whole throws and keeps its backup.
        // No backup at all is never "the track was empty": nothing is deleted then.
        Restoration.restorePart(trackOps, partSpec(f, part), humBackupDir(f, part))
        if (partFiles(f, part).none { it.exists() }) return null
        return f.hums[part].loadAnalysis() to f.hums[part].loadNotes()
    }

    private fun beginRecording(track: Int) {
        recordingTrack = track
        // Its track is reserved from here until the save answers (see settleTake).
        pendingTakes = pendingTakes.accepted(track)
        sawRun = false
        stopAsked = false
        takeShownBefore = _state.value.take
        _state.update { it.copy(recordingTrack = track) }
    }

    override fun onPlayPressed() {
        if (_state.value.exporting) return
        // Like Play during the count-in: a recording on its way is stopped, not joined by playback.
        if (RecordingStart.underWay(recordingTrack)) {
            stopAsked = true
            engine.stopTransport()
            return
        }
        when (_state.value.transport) {
            Transport.Playing -> engine.stopTransport()
            Transport.Idle, Transport.ClickOnly -> {
                if (analysisHolds()) return
                if (notesDirty.isNotEmpty()) applyDirtyNotes()
                val from = (_state.value.playFromSeconds * sampleRate).toLong()
                if (!engine.startPlayback(from)) {
                    _state.update { it.copy(message = "Record something first.") }
                }
            }
            else -> engine.stopTransport()
        }
    }

    override fun setPlayFrom(seconds: Double) {
        val st = _state.value
        if (st.transport == Transport.Recording || st.transport == Transport.CountIn) return
        if (RecordingStart.underWay(recordingTrack)) return
        // Snap to the nearest beat so playback starts in time with the click.
        val snapped = com.riffley.app.data.Timeline.snapToBeat(seconds, st.settings.bpm, st.take.seconds)
        _state.update { it.copy(playFromSeconds = snapped) }
        // Tapping while playing jumps there, like a DAW.
        if (st.transport == Transport.Playing) {
            if (notesDirty.isNotEmpty()) applyDirtyNotes()
            engine.startPlayback((snapped * sampleRate).toLong())
        }
    }

    /** Tapping the metronome starts or stops the click on its own. */
    override fun onMetronomePressed() {
        when (_state.value.transport) {
            Transport.Idle -> if (!recordingUnderWay() && !analysisHolds()) engine.startClickOnly()
            Transport.ClickOnly -> engine.stopTransport()
            else -> Unit
        }
    }

    override fun deleteTake() {
        if (recordingUnderWay() || stillSaving(alsoAnalysing = false)) return
        if (recoveryHeld(listOf(RecoveryHold.GUITAR))) return
        if (unsavedBlocks(unsaved.mayDeleteTake())) return
        val meta = chordMeta
        // The earlier backup (and the Undo steps relying on it) couldn't be left as it was.
        var backupDisplaced = false
        save(
            work = { f ->
                val file = f.song.trackFile(GUITAR_TRACK)
                if (!file.exists()) {
                    engine.clearTrack(GUITAR_TRACK) // nothing saved to delete or to bring back
                    return@save false
                }
                f.recovery.requireFree(RecoveryHold.GUITAR)
                // The take moves into the backup in one step: gone and backed up, or nothing changed.
                try {
                    Restoration.moveIntoBackup(
                        file, f.song.backupFile(GUITAR_TRACK),
                        cutNow = f.song.trimEnd(GUITAR_TRACK), backupCutBefore = f.song.backupTrimEnd(GUITAR_TRACK),
                        saveBackupCut = { f.song.saveBackupTrimEnd(GUITAR_TRACK, it) },
                    )
                } catch (e: BackupDisplaced) {
                    backupDisplaced = true
                    throw e
                }
                engine.clearTrack(GUITAR_TRACK)
                true
            },
            failMessage = "Couldn't delete the take safely, so it was kept. Is the phone's storage full?",
            failText = {
                if (backupDisplaced) {
                    "Couldn't delete the take, so it was kept. Some earlier steps can't be undone any more. Is the phone's storage full?"
                } else {
                    "Couldn't delete the take safely, so it was kept. Is the phone's storage full?"
                }
            },
            onError = {
                if (backupDisplaced) forgetBackups(take = true, parts = emptySet())
            },
            // The chords of a take that is gone go with it, even if the app closes now.
            persist = { f, _ ->
                writeChords(f, null, null, emptyList(), meta)
                Restoration.requireSaved(f.song.saveTrimEnd(GUITAR_TRACK, -1L), "the cut")
            },
            persistFailMessage = "The take is deleted, but its chords or cut couldn't be saved. Is the phone's storage full?",
        ) {
            if (it) pushUndo(UndoStep.RestoreTake("Undo delete", chordSnapshot()))
            refreshTake()
            clearChords(save = false)
        }
    }

    // ---- undo for the guitar take ----

    private sealed class UndoStep(val label: String) : UndoRef {
        /** Put the cut back where it was ([frames], -1 = no cut). */
        class Cut(val frames: Long) : UndoStep("Undo cut")
        /** Bring back the take kept in the backup file. */
        class RestoreTake(
            label: String,
            val chords: ChordSnapshot? = null,
            val bass: FollowingBass? = null,
            /** Bars were added: undone as one held, recoverable arrangement (see [ContinuationUndo]). */
            val continuation: Boolean = false,
        ) : UndoStep(label)
        /**
         * Bring back instrument track [part] as kept in its hum backup folder.
         * [dropIfEmpty]: the track was made by the step being undone, so take it away.
         */
        class RestoreHum(val part: Int, label: String, val dropIfEmpty: Boolean = false, val bass: ChordMeta? = null) : UndoStep(label)
        /** Guitar and every instrument track: after an edit to the whole idea (repeating bars). */
        class RestoreAll(label: String, val chords: ChordSnapshot? = null) : UndoStep(label)
        /** Put the chord chart back as it was before a change by hand. */
        class ChartEdit(label: String, val chart: ChordChart) : UndoStep(label)
        /** Put instrument track [part]'s notes back as they were before a drag, delete, quantize or rewrite. */
        class Notes(
            val part: Int,
            label: String,
            val notes: List<PlayedNote>,
            val edited: Boolean,
            val quantizeBeats: Double,
            /** A bass write: the chart's memory of the bass (style, written notes, track) before it. */
            val bass: ChordMeta? = null,
        ) : UndoStep(label)

        /**
         * What a failed Delete or arrangement edit left half done: put the guitar ([guitar]) and tracks
         * [partList] back from their backups. Not on the Undo list: it is worked out from the held backups,
         * so no amount of Undo history can push it out.
         */
        class Recover(val guitar: Boolean, val chords: Boolean, val partList: List<Int>) :
            UndoStep(if (guitar || chords) "Undo failed edit" else "Undo failed delete")

        /** Uses the one guitar take backup. */
        override val usesTakeBackup: Boolean get() = this is RestoreTake || this is RestoreAll
        /** Never relies on an instrument track's backup folder. */
        override val ignoresPartBackups: Boolean get() = this is Cut || this is RestoreTake
        /** Puts back notes it carries itself, on the performance they were made on (see [UndoHistory.withoutBackedUpBy]). */
        override val ownNotes: Boolean get() = this is Notes
        /** The instrument tracks whose hum backup this step uses (or whose notes it belongs to). */
        override val parts: Set<Int> get() = when (this) {
            is RestoreHum -> setOf(part)
            is Notes -> setOf(part)
            is RestoreAll -> Slots.parts.toSet()
            is Recover -> partList.toSet()
            else -> emptySet()
        }
    }

    private val undoSteps = ArrayDeque<UndoStep>()
    private var lastCutStepAt = 0L

    private fun pushUndo(step: UndoStep) {
        val humBackups = if (step is UndoStep.RestoreHum || step is UndoStep.RestoreAll) step.parts else emptySet()
        forgetBackups(step.usesTakeBackup, humBackups)
        undoSteps.addLast(step)
        while (undoSteps.size > 20) undoSteps.removeFirst()
        refreshUndoLabel()
    }

    /**
     * Backups hold one version each, so steps that rely on an overwritten
     * backup go: the guitar take's ([take]) and those of instrument tracks
     * [parts]. Note edits belong to the hum they were made on, so a new backup
     * of that track ends them too.
     */
    private fun forgetBackups(take: Boolean, parts: Set<Int>, notesStay: Set<Int> = emptySet()) {
        val keep = UndoHistory.withoutBackedUpBy(undoSteps, take, parts, notesStay)
        undoSteps.clear()
        undoSteps.addAll(keep)
        refreshUndoLabel()
    }

    /**
     * Keeps the current guitar take (file and cut) so it can be brought back.
     * The old backup is only replaced once the new one is complete. Save queue.
     */
    private fun backUpGuitarTake(f: IdeaFiles) {
        f.recovery.requireFree(RecoveryHold.GUITAR) // never over the only complete copy of a half-changed arrangement
        val file = f.song.trackFile(GUITAR_TRACK)
        val backup = f.song.backupFile(GUITAR_TRACK)
        if (file.exists()) SafeFiles.copyReplacing(file, backup) else backup.delete()
        Restoration.requireSaved(f.song.saveBackupTrimEnd(GUITAR_TRACK, f.song.trimEnd(GUITAR_TRACK)), "the cut of the take before")
    }

    /** The guitar as the saved file holds it (see [Restoration.showSaved]); true only if it was all there. Save queue. */
    private fun showSavedGuitar(file: java.io.File): Boolean =
        runCatching { Restoration.showSaved(trackOps, GUITAR_TRACK, file) }.getOrDefault(false)

    /**
     * Instrument tracks held by an Undo of added bars this session that is still to be recovered: their recovery puts
     * the same bass performance back, so the track's note steps stay on the Undo list (see [forgetBackups]).
     */
    private var continuationHolds: Set<Int> = emptySet()

    /** What [rollBack] put back, and what it couldn't. */
    private class Rollback(val failed: List<String>, val loaded: Map<Int, Pair<HumAnalysis?, List<PlayedNote>?>?>)

    /**
     * After an edit that couldn't be saved: puts every track back from the
     * backups taken just before it. A track that can't be put back is named,
     * never hidden, and its backup is kept. Save queue.
     */
    private fun rollBack(f: IdeaFiles): Rollback {
        val failed = ArrayList<String>()
        if (f.song.backupFile(GUITAR_TRACK).exists()) {
            runCatching { restoreGuitarFiles(f) }.onFailure { failed += "the guitar" }
        }
        val loaded = HashMap<Int, Pair<HumAnalysis?, List<PlayedNote>?>?>()
        for (part in Slots.parts) {
            runCatching { restoreHumFiles(f, part) }
                .onSuccess { loaded[part] = it }
                .onFailure { failed += "track ${part + 1}" }
        }
        return Rollback(failed, loaded)
    }

    /**
     * Puts the backed-up guitar take back, on disk and in the engine (or no
     * take, if there was none before). Returns the cut it had. Keeps the
     * backup. Save queue.
     */
    private fun restoreGuitarFiles(f: IdeaFiles): Long {
        // No backup = there was no take before: undoing the first take leaves none.
        Restoration.restoreGuitar(trackOps, GUITAR_TRACK, f.song.trackFile(GUITAR_TRACK), f.song.backupFile(GUITAR_TRACK))
        return f.song.backupTrimEnd(GUITAR_TRACK)
    }

    /**
     * The recovery information couldn't be read, so no old copy is known to be unfinished: none is restored.
     * This moves them (not deletes them) into a folder of their own, so the idea carries on from what it holds now.
     */
    private fun setOldCopiesAside() {
        save(
            work = { f -> f.recovery.setAside() },
            failMessage = "Couldn't set the old copies aside. They are still kept safe, and nothing was changed. Is the phone's storage full?",
            onError = { refreshUndoLabel() },
        ) {
            // Their steps relied on those copies.
            continuationHolds = emptySet()
            forgetBackups(take = true, parts = Slots.parts.toSet())
            refreshUndoLabel()
            _state.update { it.copy(message = "Done. The old copies are set aside on the phone, not deleted. Your current recordings are as they were.") }
        }
    }

    override fun undo() {
        // A take or edit still on its way to disk would race the restore of the same files.
        val recover = recoveryStep()
        if (recover == null && files.recovery.unverified()) {
            if (!recordingUnderWay() && !stillSaving()) setOldCopiesAside() // restores nothing: no recording is touched
            return
        }
        if ((recover == null && undoSteps.isEmpty()) || recordingUnderWay() || stillSaving()) return
        if (recover != null) {
            // A recovery puts saved copies back over the guitar and tracks: never over a recording only the engine holds.
            // (A track holding an unsaved hum isn't part of it: Save carries that hum's replacement on, see UnsavedReplacement.)
            if (UnsavedReplacement.undo(files.recovery, humsInProgress(), unsaved) is UnsavedReplacement.UndoChoice.Blocked) {
                unsavedBlocks(false)
                return
            }
            // Whatever the Undo history holds, a half-done change is put right first. Chords still being found
            // belong to what is put back over, so their answer is dropped.
            stopChordsForUndo(recover.guitar || recover.chords)
            restoreFromBackups(recover, guitar = recover.guitar, parts = recover.partList, chordFiles = recover.chords) {}
            return
        }
        // Undo can't bring back a recording that was never saved: it would only put the saved one over it.
        undoSteps.lastOrNull()?.let { last ->
            val guitarAudio = last is UndoStep.RestoreTake || last is UndoStep.RestoreAll || last is UndoStep.Cut
            val hums = if (last is UndoStep.RestoreHum || last is UndoStep.RestoreAll) last.parts else emptySet()
            if (unsavedBlocks(unsaved.mayUndo(guitarAudio, hums))) return
            // Taking back a chord change writes the bass again: not while only the engine holds new bars (W1-B).
            if (last is UndoStep.ChartEdit && musicBlocked()) return
        }
        // The bass that followed the chords goes back with added bars, as part of the same Undo: decided now, before
        // anything is put back. A bass track whose new recording isn't finished makes the whole Undo wait.
        val bassPlan = (undoSteps.lastOrNull() as? UndoStep.RestoreTake)?.let { step ->
            if (step.chords == null) BassUndo.Leave
            else BassContinuation.undoPlan(step.bass, chordMeta.written, _state.value.partIdentities, ::trackBusy)
        } ?: BassUndo.Leave
        if (bassPlan is BassUndo.Wait) {
            _state.update { it.copy(message = BassContinuation.WAIT_MESSAGE) }
            return
        }
        val step = undoSteps.removeLastOrNull() ?: return
        refreshUndoLabel()
        // A step that puts back the chart or the guitar take drops the answer of chords still being found for them.
        stopChordsForUndo(step is UndoStep.ChartEdit || step is UndoStep.RestoreTake || step is UndoStep.RestoreAll)
        when (step) {
            is UndoStep.Recover -> Unit // never on the list
            is UndoStep.Cut -> applyTrim(step.frames, auto = false)
            is UndoStep.RestoreHum -> restoreFromBackups(
                step, guitar = false, parts = listOf(step.part),
                persistChords = { f -> step.bass?.let { f.chords.saveMeta(it) } },
            ) {
                step.bass?.let { restoreBassMeta(it, save = false) }
            }
            is UndoStep.RestoreAll -> restoreFromBackups(
                step, guitar = true, parts = Slots.parts.toList(),
                persistChords = { f -> step.chords?.let { writeChords(f, it.chart, it.detected, it.chroma, it.meta) } },
            ) {
                step.chords?.let { restoreChords(it, save = false) }
            }
            is UndoStep.RestoreTake -> {
                val snap = step.chords
                if (step.continuation && snap != null) undoAddedBars(step, snap, bassPlan)
                else restoreFromBackups(
                    step, guitar = true, parts = emptyList(),
                    persistChords = { f -> snap?.let { writeChords(f, it.chart, it.detected, it.chroma, it.meta) } },
                ) {
                    snap?.let { restoreChords(it, save = false) }
                }
            }
            is UndoStep.ChartEdit -> {
                changeChart(step.chart, undoLabel = null)
            }
            is UndoStep.Notes -> {
                val h = partState(step.part) ?: return
                if (h.settings.quantizeBeats != step.quantizeBeats) {
                    val next = h.settings.copy(quantizeBeats = step.quantizeBeats)
                    updatePart(step.part) { it.copy(settings = next) }
                    humStores[step.part].saveSettings(next)
                }
                setEditedNotes(step.part, if (step.edited) step.notes else null)
                step.bass?.let(::restoreBassMeta)
            }
        }
    }

    /**
     * Undo of bars added to a take: the guitar take, the chord files and (per [bassPlan]) the bass that followed the
     * chords go back as one arrangement. Everything it brings back is first put in the backups and held
     * ([ContinuationUndo.prepare]); the restore then reads only those. If it stops halfway (a failed write, the app
     * closing) the holds stay and Undo offers to finish it from the same backups, after reopening too. What is shown
     * afterwards is read back from the files, so a failed save step never leaves the screen ahead of the disk.
     */
    private fun undoAddedBars(step: UndoStep.RestoreTake, snap: ChordSnapshot, bassPlan: BassUndo) {
        val parts = listOfNotNull((bassPlan as? BassUndo.Restore)?.part)
        val meta = ContinuationUndo.metaAfter(bassPlan, snap.meta)
        // Set on the save queue, read once it has answered.
        val backupReplaced = AtomicBoolean(false)
        val held = AtomicBoolean(false)
        restoreFromBackups(
            step, guitar = true, parts = parts, chordFiles = true,
            answered = {
                // Only steps that read the bass track's old backup folder go, and only if it was replaced: its note
                // steps (a hand edit, a rewrite) carry their own notes for the same performance and stay.
                val keep = ContinuationUndo.stepsAfter(undoSteps, bassPlan, backupReplaced.get())
                if (keep.size != undoSteps.size) {
                    undoSteps.clear()
                    undoSteps.addAll(keep)
                    refreshUndoLabel()
                }
                // Left to recover: that recovery puts the same performance back, so the note steps survive it too.
                continuationHolds = if (held.get() && files.recovery.restorable(parts).isNotEmpty()) parts.toSet() else emptySet()
            },
            prepare = { f ->
                ContinuationUndo.prepare(
                    f.recovery, f.song.backupFile(GUITAR_TRACK),
                    writeChords = { cs -> writeChords(cs, snap.chart, snap.detected, snap.chroma, meta) },
                    plan = bassPlan,
                    partFiles = { partFiles(f, it) },
                    notesFileName = { f.hums[it].notesFile().name },
                    staging = File(f.song.trackFile(GUITAR_TRACK).parentFile, "undo_target.tmp"),
                    bassBackupReplaced = { backupReplaced.set(true) },
                )
                held.set(true)
            },
        ) {
            // The chart, the bass memory and the bass notes as the files now hold them.
            loadChords()
        }
    }

    /**
     * Undo of [step], kept in backup files: puts the guitar take ([guitar])
     * and instrument tracks [parts] back, then runs [then]. The backups are
     * deleted only once everything is back and its cut and chord files are
     * saved; if anything fails, nothing is lost and [step] stays on the Undo
     * list to try again.
     */
    private fun restoreFromBackups(
        step: UndoStep, guitar: Boolean, parts: List<Int>,
        /** The chord files the step brings back (saved with the tracks, so the app closing can't separate them). */
        persistChords: (IdeaFiles) -> Unit = {},
        /** A recovery of an arrangement edit: the chord files go back from their backup too. */
        chordFiles: Boolean = false,
        /** Save queue, before anything is restored (see [ContinuationUndo.prepare]); throwing fails the Undo with nothing changed. */
        prepare: (IdeaFiles) -> Unit = {},
        /** Once the save queue has answered, whichever way (before the screen is updated or the step offered again). */
        answered: () -> Unit = {},
        then: suspend () -> Unit,
    ) {
        engine.stopTransport()
        val failMessage = "Couldn't fully put that back (storage full, or a saved recording is damaged). " +
            "Nothing was deleted: tap Undo to try again."
        // The backups are still there, so the step goes back on the Undo list.
        // What the engine holds now may differ from before the attempt: show it as it is, but only what the step
        // restores (an instrument-only one never reloads the guitar, its cut or its chords).
        suspend fun retryable() = Restoration.afterFailedRestore(guitar, parts, object : FailedRestoreOps {
            override fun requeue() {
                if (step !is UndoStep.Recover) undoSteps.addLast(step) // a recovery is worked out again from the held backups
            }
            override fun refreshUndoLabel() = this@RiffleyViewModel.refreshUndoLabel()
            override suspend fun reloadTake() = refreshTake()
            override fun showPart(part: Int) =
                updatePart(part) { it.copy(hasTake = engine.trackLengthFrames(Slots.raw(part)) > 0) }
        })
        save(
            work = { f ->
                prepare(f)
                val trim = if (guitar) restoreGuitarFiles(f) else null
                val loaded = parts.associateWith { restoreHumFiles(f, it) }
                if (chordFiles) SafeFiles.restoreFromDir(f.chords.files(), f.recovery.chordsBackupDir())
                // The backups stay until everything the Undo writes has reached storage (see persist below).
                trim to loaded
            },
            failMessage = failMessage,
            persist = { f, (trim, _) ->
                Restoration.finishUndo(
                    saveCut = trim?.let { t -> { f.song.saveTrimEnd(GUITAR_TRACK, t) } },
                    writeChords = { persistChords(f) },
                    dropBackups = {
                        // The holds go first: if one can't be removed, nothing is dropped and the Undo can be tried again.
                        val keys = (if (guitar) listOf(RecoveryHold.GUITAR) else emptyList()) +
                            (if (chordFiles) listOf(RecoveryHold.CHORDS) else emptyList()) + parts
                        f.recovery.finishRecovery(keys) {
                            if (guitar) f.song.backupFile(GUITAR_TRACK).delete()
                            if (chordFiles) f.recovery.chordsBackupDir().deleteRecursively()
                            for (part in parts) humBackupDir(f, part).deleteRecursively()
                        }
                    },
                )
            },
            persistFailMessage = failMessage,
            // The files are back but the cut or chords weren't saved: the backups are still there, so try again.
            onPersistError = {
                answered()
                retryable()
            },
            onError = {
                answered()
                // Nothing was lost: the backups are still there, so the step can be tried again.
                retryable()
            },
        ) { (trim, loaded) ->
            answered()
            if (trim != null) refreshTake()
            if (step is UndoStep.Recover) {
                // The backups are consumed: steps that relied on them (the half-done change's own, for one) are gone.
                // A recovery of an Undo of added bars puts the bass track's same performance back: its note steps stay.
                val notesStay = step.partList.filter { it in continuationHolds }.toSet()
                if (files.recovery.restorableKeys().isEmpty()) continuationHolds = emptySet()
                forgetBackups(take = step.guitar, parts = step.partList.toSet(), notesStay = notesStay)
                if (step.chords) loadChords() // the chart on screen is the one the restored files hold
            }
            refreshUndoLabel() // a recovery that worked is no longer on offer
            val dropIfEmpty = (step as? UndoStep.RestoreHum)?.dropIfEmpty == true
            for ((part, l) in loaded) {
                // A track that comes back with something in it reappears even if it was cancelled since.
                setHumLoaded(part, l?.first, l?.second, add = l != null)
                if (l == null && dropIfEmpty && partState(part)?.hasContent == false) dropPart(part)
            }
            then()
        }
    }

    override fun dismissMessage() = _state.update { it.copy(message = null) }

    // ---- share ----

    override fun shareIdea() {
        val s = _state.value
        if (s.exporting) return
        // The export would leave out the notes of a hum still being analysed.
        if (analysisHolds()) return
        if (s.transport == Transport.ClickOnly) engine.stopTransport()
        else if (!idle()) return
        _state.update { it.copy(exporting = true) }
        val ideaId = s.ideas.currentId
        viewModelScope.launch {
            // Every instrument track must play with its chosen sound, not the stand-in synth.
            for (p in _state.value.parts) {
                val sound = p.settings.sound
                if (sound.folder != null) loadSound(sound)
            }
            for (part in Slots.parts) applyNotesToEngine(part)
            val title = s.ideas.currentName.ifBlank { "Riffley idea" }
            var empty = false
            val request = withContext(Dispatchers.Default) {
                val pcm = engine.bounce()
                if (pcm.isEmpty()) {
                    empty = true
                    return@withContext null
                }
                // Its own folder: an export another app is still reading is never replaced.
                val dir = ShareFiles.newExportDir(File(getApplication<Application>().cacheDir, SHARE_DIR), System.currentTimeMillis())
                val name = ShareFiles.fileName(title)
                val m4a = File(dir, "$name.m4a")
                val wav = File(dir, "$name.wav")
                when {
                    DemoExporter.writeM4a(pcm, sampleRate, 2, m4a) -> ShareRequest(m4a.absolutePath, DemoExporter.M4A_MIME, title)
                    DemoExporter.writeWav(pcm, sampleRate, 2, wav) -> ShareRequest(wav.absolutePath, DemoExporter.WAV_MIME, title)
                    else -> {
                        dir.deleteRecursively()  // no half-written file left behind
                        null
                    }
                }
            }
            // Another idea was opened meanwhile: don't offer this one under its name.
            val stillOpen = _state.value.ideas.currentId == ideaId
            _state.update {
                it.copy(
                    exporting = false,
                    share = request?.takeIf { stillOpen },
                    message = when {
                        !stillOpen -> null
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
        get() = GridLock.locked(
            transportBusy = _state.value.transport.let { it != Transport.Idle && it != Transport.ClickOnly },
            // From Record until the take is saved, cut and its chords found: the grid it was recorded on stays put.
            guitarFinishing = guitarFinishing || unsaved.addition != null,
        )

    /** From Record until the guitar take is saved, reloaded, cut and its own chords are found (or failed, or set aside). */
    private val guitarFinishing: Boolean
        get() = GUITAR_TRACK in pendingTakes.tracks || chordJobs.finishingTake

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
        // The tuning and capo the chords are heard in: not changed while the engine holds only new bars (W1-B).
        if ((next.tuning != tempoBefore.tuning || next.detune != tempoBefore.detune || next.capo != tempoBefore.capo) &&
            !unsaved.mayChangeTuning()
        ) {
            _state.update { it.copy(message = UnsavedTakes.ADDITION_ONLY_BLOCKS_CHORDS) }
            return
        }
        _state.update { it.copy(settings = next) }
        applySettingsToEngine(next)
        store.save(next)
        if (next.bpm != tempoBefore.bpm) reshapeAllNotes() // quantize grid moved
        // The take covers a different number of bars on a new grid, and Continue starts at a different bar.
        if (next.bpm != tempoBefore.bpm || next.beatsPerBar != tempoBefore.beatsPerBar) refreshBarCounts()
        if (next.bpm != tempoBefore.bpm || next.beatsPerBar != tempoBefore.beatsPerBar) applyDrumsToEngine()
        // A new grid or tuning: listen again, unless the chart was fixed by hand.
        val chordsChanged = next.bpm != tempoBefore.bpm || next.beatsPerBar != tempoBefore.beatsPerBar ||
            next.tuning != tempoBefore.tuning || next.detune != tempoBefore.detune || next.capo != tempoBefore.capo
        val chart = _state.value.chords.chart
        if (chordsChanged && _state.value.take.hasAudio) {
            // A Listen again still running heard the take on the grid (or tuning) before: it starts again on this one,
            // and its old answer is dropped. The chart fixed by hand stays until the new one is in.
            // A new take's own chords are listened for again as the same request: the take keeps the grid and the idea
            // until they are found, never handed over to a background follow-up.
            val again = ChordFollowUp.restartOnSettings(chordJobs.running, next.bpm, next.beatsPerBar)
            if (again != null) findChordsNow(again)
            else if (chart == null || !chart.edited) findChordsNow(followRequest())
        }
    }

    override fun setTuning(tuning: GuitarTuning) = updateSettings { it.copy(tuning = tuning) }
    override fun setDetune(semitones: Int) = updateSettings { it.copy(detune = semitones.coerceIn(-3, 2)) }
    override fun setCapo(fret: Int) = updateSettings { it.copy(capo = fret.coerceIn(0, 12)) }

    // ---- instrument tracks ----

    override fun addPart(sound: Sound): Int {
        val s = _state.value
        if (s.transport != Transport.Idle || RecordingStart.underWay(recordingTrack)) return -1
        if (!s.take.hasAudio) {
            _state.update { it.copy(message = "Record a guitar take first, then hum over it.") }
            return -1
        }
        val part = newPart(sound) ?: return -1
        _state.update { it.copy(armed = Lane.Part(part)) }
        followSongKey(only = part)
        return part
    }

    /**
     * Makes an empty instrument track playing [sound], with the key, scale and
     * timing of the tracks already there and a fresh mix lane. Returns its
     * index, or null when all MAX_PARTS are in use.
     */
    private fun newPart(sound: Sound): Int? {
        val s = _state.value
        // A slot whose recovery backup is held is not free, even if its track is gone from the list; nor is a
        // track holding an unsaved hum, even if nothing of it was ever saved.
        val part = Parts.freeIndex(CombinedGuards.slotsInUse(unsaved, s.parts.map { it.index }, files.recovery))
        if (part < 0) {
            _state.update { it.copy(message = "That's the most instrument tracks an idea can have ($MAX_PARTS).") }
            return null
        }
        val settings = Parts.newSettings(sound, s.parts.firstOrNull()?.settings)
        humStores[part].saveSettings(settings)
        val mix = s.mix.reset(Lane.Part(part))
        store.saveMix(mix)
        // A reused slot must not keep the sound (pan, room, echo) of the track that was there.
        val fx = s.fx.reset(Lane.Part(part))
        store.saveEffects(fx)
        _state.update {
            it.copy(
                parts = (it.parts + HumUiState(index = part, settings = settings)).sortedBy { p -> p.index },
                mix = mix,
                fx = fx,
            )
        }
        applyEffects()
        applyGains()
        applyMutes()
        return part
    }

    override fun removeEmptyPart(part: Int) {
        val p = partState(part) ?: return
        val why = PartRemoval.check(
            part, hasContent = p.hasContent, idle = _state.value.transport == Transport.Idle,
            underWay = RecordingStart.underWay(recordingTrack), pending = pendingTakes, unsaved = unsaved,
        )
        when (why) {
            PartRemoval.Allowed -> dropPart(part)
            PartRemoval.HasContent, PartRemoval.NotIdle -> Unit
            PartRemoval.RecordingUnderWay -> recordingUnderWay() // says why
            // A first hum shows nothing until its save answers: the track isn't empty, just not shown yet.
            PartRemoval.Saving -> _state.update { it.copy(message = "One moment, Riffley is still saving.") }
            PartRemoval.Unsaved -> unsavedBlocks(false)
        }
    }

    private fun dropPart(part: Int) {
        // Never the only copy of a hum: the track stays until it is saved or discarded.
        if (unsavedBlocks(unsaved.mayRemovePart(part))) return
        // Nor a track whose recording is still being saved.
        if (!PartRemoval.mayDrop(part, pendingTakes, unsaved)) return
        val mix = _state.value.mix.reset(Lane.Part(part))
        store.saveMix(mix)
        _state.update {
            it.copy(
                parts = it.parts.filter { x -> x.index != part },
                mix = mix,
                armed = if (it.armed == Lane.Part(part)) Lane.Guitar else it.armed,
            )
        }
        applyMutes()
    }

    /**
     * For features that write a part rather than hum it (e.g. a bass line
     * that follows the guitar's chords): a new instrument track playing
     * [sound] with these [notes] (song time, like a hum's). They are saved as
     * the track's hand-edited notes, so the note graph edits them like a hum's.
     * Undo removes the track. Returns its index, or -1 when there is no room.
     */
    fun addNotePart(
        sound: Sound, notes: List<PlayedNote>, undoLabel: String = "Undo new ${sound.label.lowercase()}",
        undoMeta: ChordMeta? = null,
    ): Int {
        if (!idle()) return -1
        val part = newPart(sound) ?: return -1
        save(
            work = { f -> backUpHum(f, part) }, // empty: Undo takes the track away again
            persist = { f, _ -> f.hums[part].saveNotes(notes) },
        ) {
            pushUndo(UndoStep.RestoreHum(part, undoLabel, dropIfEmpty = true, bass = undoMeta))
            setEditedNotes(part, notes, toDisk = false)
            ideaStore.touch(ideaStore.currentId(), System.currentTimeMillis())
        }
        return part
    }

    /** Replaces the notes of instrument track [part] (a hum's or written ones) with [notes]. Undo puts them back. */
    fun setPartNotes(part: Int, notes: List<PlayedNote>, undoLabel: String, undoMeta: ChordMeta? = null) {
        if (partState(part) == null || notesBeingFound(part) || editBlocked(MusicEdits.notes(part))) return
        pushNotesUndo(part, undoLabel, undoMeta)
        setEditedNotes(part, notes)
    }

    override fun updateHum(part: Int, change: (HumSettings) -> HumSettings) {
        val p = partState(part) ?: return
        val before = p.settings
        val next = change(before)
        if (next == before) return
        // A new hum is on its way to this track: its notes will be made with the settings it has then.
        if (AnalysisHold.changesNotes(before, next) && notesBeingFound(part)) return
        // What would be written to the track's saved notes or analysis (a recovery would put them back over it).
        val rewrites = (p.edited && (next.octaveShift != before.octaveShift || next.keyRoot != before.keyRoot || next.scale != before.scale)) ||
            (next.removeEcho != before.removeEcho && p.hasTake)
        if (rewrites && editBlocked(MusicEdits.notes(part))) return
        updatePart(part) { it.copy(settings = next) }
        humStores[part].saveSettings(next)
        if (p.edited) {
            // Hand-edited notes: move them into the new key or octave rather than
            // remaking them from the hum (which would lose the edits).
            var notes = p.notes
            if (next.octaveShift != before.octaveShift) {
                notes = notes.map { it.copy(midi = (it.midi + 12 * (next.octaveShift - before.octaveShift)).coerceIn(0, 127)) }
            }
            if (next.keyRoot != before.keyRoot || next.scale != before.scale) {
                notes = NoteShaper.rekey(
                    notes, p.analysis?.notes, next.octaveShift,
                    before.keyRoot, before.scale, next.keyRoot, next.scale,
                )
            }
            if (notes != p.notes) setEditedNotes(part, notes)
        }
        if (next.keyRoot != before.keyRoot || next.scale != before.scale || next.quantizeBeats != before.quantizeBeats ||
            next.octaveShift != before.octaveShift || next.sound != before.sound ||
            next.chords != before.chords || next.chordShape != before.chordShape
        ) {
            reshapeNotes(part)
        }
        applyMutes()
        if (next.removeEcho != before.removeEcho && p.hasTake) analyseHum(part)
    }

    override fun guessKey(part: Int) {
        val analysis = partState(part)?.analysis ?: return
        val (root, scale) = NoteShaper.guessKey(analysis.notes)
        updateHum(part) { it.copy(keyRoot = root, scale = scale, keyFromChords = false) }
    }

    /**
     * Instrument tracks left on "Song key" take the key heard in the guitar's
     * chords ([only]: just that track). The written bass is left alone: its
     * notes are the chords' roots, not a melody to snap.
     */
    private fun followSongKey(only: Int = -1) {
        val chart = _state.value.chords.chart ?: return
        if (chart.isEmpty) return
        val bass = _state.value.bassTrack
        for (p in _state.value.parts) {
            if (only >= 0 && p.index != only) continue
            if (p.index == bass || !p.settings.keyFromChords) continue
            if (trackBusy(p.index)) continue // a new hum on its way: it follows once its notes are found
            updateHum(p.index) { it.copy(keyRoot = chart.keyRoot, scale = chart.scale) }
        }
    }

    override fun deleteHum(part: Int) {
        val p = partState(part) ?: return
        if (recordingUnderWay() || stillSaving()) return
        if (recoveryHeld(listOf(part))) return
        if (unsavedBlocks(unsaved.mayDeletePart(part))) return
        // Set once the backup of this attempt replaced the earlier one, and if the delete failed.
        var backupReplaced = false
        var failure: PartDeleteFailed? = null
        // What the track really holds after a failed delete, so the screen shows that.
        var shown: Pair<HumAnalysis?, List<PlayedNote>?>? = null
        save(
            work = { f ->
                // Nothing is deleted unless the backup Undo needs was made.
                backUpHum(f, part)
                backupReplaced = true
                // The backup is the complete copy from here until the track is gone (or back) for certain: held
                // first, so if that can't be written nothing is deleted, and so a half-done delete survives the app closing.
                f.recovery.guarded(
                    keys = listOf(part),
                    rollBack = { e ->
                        failure = e as? PartDeleteFailed
                        // Whatever came back, the screen shows exactly that (and no more).
                        shown = f.hums[part].loadAnalysis() to f.hums[part].loadNotes()
                        // Fully back: an ordinary backup again. Only partly back: held, and Undo recovers it first.
                        failure?.restored == true
                    },
                ) {
                    Restoration.deletePart(trackOps, partSpec(f, part), humBackupDir(f, part)) { f.hums[part].clear() }
                    engine.setNotes(Slots.notes(part), FloatArray(0), 0)
                }
            },
            failText = {
                if (failure?.restored == false) {
                    "Couldn't delete the track, and couldn't fully put it back. Nothing was lost: tap Undo to try again."
                } else {
                    "Couldn't delete the track safely, so it was kept. Is the phone's storage full?"
                }
            },
            onError = {
                // The backup now holds this track as it is, not what earlier steps expect: they can't be trusted.
                if (backupReplaced) forgetBackups(take = false, parts = setOf(part))
                // What the engine and the files hold is what the track is now: show exactly that.
                shown?.let { (analysis, notes) -> setHumLoaded(part, analysis, notes, add = false) }
                refreshUndoLabel() // a half-done delete is on offer (Undo recovers it first)
            },
        ) {
            updatePart(part) { it.copy(hasTake = false, analysis = null, notes = emptyList(), edited = false) }
            pushUndo(UndoStep.RestoreHum(part, "Undo delete ${_state.value.partNames[part]?.lowercase() ?: p.settings.sound.label.lowercase()}"))
        }
    }

    private fun analyseHum(part: Int) {
        val p = partState(part) ?: return
        // No recovery check: a new hum's own save holds this track's backup until this analysis is saved
        // (TakeSave). Every other caller checks before (updateHum).
        if (p.analysing) return
        updatePart(part) { it.copy(analysing = true) }
        runAnalysis(part)
    }

    /**
     * Analyses the hum on instrument track [part], already shown as analysing. The engine does it
     * only while nothing plays or records, and meanwhile refuses Record, Play and the click (see
     * [AnalysisHold]), so it never cuts anything short. If something was playing it does nothing:
     * [onStatus] tries again once the transport is idle.
     */
    private fun runAnalysis(part: Int) {
        val p = partState(part) ?: return
        analysisWaiting -= part
        val removeEcho = p.settings.removeEcho
        // Work for this idea only (canLeaveIdea waits for this anyway).
        val f = files
        analysisJobs[part] = viewModelScope.launch {
            val outcome = withContext(Dispatchers.Default) {
                engine.analyzeHum(Slots.raw(part), Slots.notes(part), cancelEcho = removeEcho)
            }
            if (f !== files) return@launch
            if (outcome is HumAnalysisOutcome.Busy) {
                // Nothing was analysed or changed; the track keeps showing that its notes are on the way.
                analysisWaiting += part
                return@launch
            }
            val analysis = (outcome as? HumAnalysisOutcome.Done)?.analysis
            if (analysis != null) {
                save(
                    work = { idea ->
                        if (!engine.saveTrack(Slots.notes(part), idea.song.trackFile(Slots.notes(part)).absolutePath)) {
                            throw IOException("Couldn't save the cleaned hum")
                        }
                        idea.hums[part].saveAnalysis(analysis)
                        idea.hums[part].saveNotes(null) // a new hum: notes come fresh from it
                        // The new hum is whole on disk: its old hum's backup is an ordinary one again. If anything
                        // above failed it stays held, and Undo offers the old hum back.
                        idea.recovery.release(listOf(part))
                    },
                    onError = { refreshUndoLabel() },
                ) { refreshUndoLabel() }
            } else {
                // Nothing to save: the new hum stays without notes, which is whole too.
                releaseHumHold(part)
            }
            updatePart(part) { it.copy(analysing = false, analysis = analysis, hasTake = true, edited = false) }
            // A track left on "Song key" that couldn't follow a chord change meanwhile catches up now.
            followSongKey(only = part)
            if (analysis == null) _state.update { it.copy(message = "Couldn't analyse the hum.") }
            else if (analysis.notes.isEmpty()) _state.update { it.copy(message = "No notes found. Try humming louder or closer.") }
            reshapeNotes(part)
            applyMutes()
        }
    }

    /** Running hum analyses, by instrument track. */
    private val analysisJobs = HashMap<Int, Job>()

    /** Instrument tracks whose analysis found something playing: analysed once the transport is idle. */
    private val analysisWaiting = LinkedHashSet<Int>()

    private fun analysingParts(): List<Int> = _state.value.parts.filter { it.analysing }.map { it.index }

    /** True (and says so) if Record, Play, the click or a drum preview must wait for a hum's notes. */
    private fun analysisHolds(): Boolean {
        if (!AnalysisHold.blocksStart(analysingParts(), pendingTakes)) return false
        _state.update { it.copy(message = AnalysisHold.MESSAGE) }
        return true
    }

    /** True if [part]'s musical data is about to be replaced by a new hum (see [AnalysisHold.trackBusy]). */
    private fun trackBusy(part: Int): Boolean = AnalysisHold.trackBusy(part, analysingParts(), pendingTakes, unsaved)

    /** True (and says so) if [part]'s notes are about to be replaced by its new hum's analysis. */
    private fun notesBeingFound(part: Int): Boolean {
        if (!trackBusy(part)) return false
        _state.update { it.copy(message = AnalysisHold.MESSAGE) }
        return true
    }

    /** Instrument tracks with a new hum saving, being analysed or held unsaved: their recovery hold isn't a leftover. */
    private fun humsInProgress(): Set<Int> = AnalysisHold.inProgress(analysingParts(), pendingTakes, unsaved)

    /** A new hum on [part] is whole (or won't be analysed): its old hum's backup is an ordinary one again. */
    private fun releaseHumHold(part: Int) {
        save(work = { f -> f.recovery.release(listOf(part)) }, onError = { refreshUndoLabel() }) { refreshUndoLabel() }
    }

    /** Analyses that found the transport running, run again now that it is idle. */
    private fun retryWaitingAnalyses() {
        if (RecordingStart.underWay(recordingTrack)) return
        for (part in analysisWaiting.toList()) {
            if (analysisJobs[part]?.isActive == true) continue
            if (partState(part)?.analysing != true) analysisWaiting -= part else runAnalysis(part)
        }
    }

    /** Recomputes instrument track [part]'s playable notes from the hummed ones and its settings. */
    private fun reshapeNotes(part: Int) {
        val s = _state.value
        val p = s.part(part) ?: return
        val analysis = p.analysis
        val notes = if (p.edited) p.notes else if (analysis == null) emptyList() else NoteShaper.shape(
            analysis.notes, p.settings.keyRoot, p.settings.scale, p.settings.quantizeBeats,
            s.settings.bpm, p.settings.octaveShift,
        )
        updatePart(part) { it.copy(notes = notes) }
        // While playing, the new notes (or sound) take over at once; while
        // recording, setting notes would stop the take, so wait until idle.
        when (s.transport) {
            Transport.Idle -> applyNotesToEngine(part)
            Transport.Playing -> applyNotesToEngine(part, live = true)
            else -> notesDirty += part
        }
    }

    private fun reshapeAllNotes() {
        for (p in _state.value.parts) reshapeNotes(p.index)
    }

    /** Hand-edited (or written) notes become the track's notes (null: back to the notes made from the hum). */
    private fun setEditedNotes(part: Int, notes: List<PlayedNote>?, toDisk: Boolean = true) {
        // Every way in is checked first; this is the last line: never write what a recovery would put back over.
        if (toDisk && files.recovery.restorable(listOf(part)).isNotEmpty()) return
        updatePart(part) { it.copy(edited = notes != null, notes = notes ?: it.notes) }
        if (toDisk) save(work = { f -> f.hums[part].saveNotes(notes) })
        reshapeNotes(part)
    }

    private fun pushNotesUndo(part: Int, label: String, bass: ChordMeta? = null) {
        val h = partState(part) ?: return
        pushUndo(UndoStep.Notes(part, label, h.notes, h.edited, h.settings.quantizeBeats, bass))
    }

    override fun editNote(part: Int, index: Int, note: PlayedNote) {
        val h = partState(part) ?: return
        if (notesBeingFound(part) || editBlocked(MusicEdits.notes(part))) return
        if (index !in h.notes.indices || h.notes[index] == note) return
        pushNotesUndo(part, "Undo note change")
        setEditedNotes(part, NoteEdit.replace(h.notes, index, note))
    }

    override fun deleteNote(part: Int, index: Int) {
        val h = partState(part) ?: return
        if (notesBeingFound(part) || editBlocked(MusicEdits.notes(part))) return
        if (index !in h.notes.indices) return
        pushNotesUndo(part, "Undo delete note")
        setEditedNotes(part, NoteEdit.remove(h.notes, index))
    }

    override fun evenNoteVelocities(part: Int) {
        val h = partState(part) ?: return
        if (notesBeingFound(part) || editBlocked(MusicEdits.notes(part))) return
        val even = NoteEdit.evenVelocities(h.notes)
        if (even == h.notes) return
        pushNotesUndo(part, "Undo even out")
        setEditedNotes(part, even)
    }

    override fun quantizeNotes(part: Int, beats: Double) {
        val h = partState(part) ?: return
        if (notesBeingFound(part) || editBlocked(MusicEdits.notes(part))) return
        if (h.analysis == null && !h.edited) return
        if (!h.edited) {
            // Untouched notes are remade from the hum's own timing, so any grid (or none) works.
            if (beats == h.settings.quantizeBeats) return
            pushNotesUndo(part, "Undo quantize")
            updateHum(part) { it.copy(quantizeBeats = beats) }
            return
        }
        val q = NoteShaper.quantize(h.notes, beats, _state.value.settings.bpm)
        if (q == h.notes) return
        pushNotesUndo(part, "Undo quantize")
        setEditedNotes(part, q)
        val next = h.settings.copy(quantizeBeats = beats)
        updatePart(part) { it.copy(settings = next) }
        humStores[part].saveSettings(next)
    }

    /** [live]: the transport is playing; swap the notes in without stopping it. */
    private fun applyNotesToEngine(part: Int, live: Boolean = false) {
        notesDirty -= part
        val p = _state.value.part(part)
        if (p == null) {
            if (live) { engine.queueNotes(Slots.notes(part), FloatArray(0), 0); notesDirty += part }
            else if (!engine.setNotesInBackground(Slots.notes(part), FloatArray(0), 0)) notesDirty += part
            return
        }
        val h = p.settings
        val sound = h.sound
        val played = if (sound.canChord && h.chords) Chords.build(p.notes, h.keyRoot, h.scale, h.chordShape) else p.notes
        if (live) {
            engine.queueNotes(Slots.notes(part), NoteShaper.toEngine(played), sound.engineIndex)
            // Set them once more after the stop, so the song's length fits the new notes exactly.
            notesDirty += part
        } else if (!engine.setNotesInBackground(Slots.notes(part), NoteShaper.toEngine(played), sound.engineIndex)) {
            // Setting them stops the transport: refused while a recording is on its way (even one the poll still
            // shows as idle). Set once it is over.
            notesDirty += part
        }
        if (sound.folder != null && sound !in loadedSounds) {
            // Load the samples once (playing on meanwhile), then set the notes again.
            viewModelScope.launch {
                if (!loadSound(sound)) return@launch
                when {
                    // Accepted, perhaps not yet counting in: never stop it. Set once it is over.
                    RecordingStart.underWay(recordingTrack) -> notesDirty += part
                    _state.value.transport == Transport.Idle -> applyNotesToEngine(part)
                    _state.value.transport == Transport.Playing -> applyNotesToEngine(part, live = true)
                    else -> notesDirty += part
                }
            }
        }
    }

    private fun applyDirtyNotes() {
        for (part in notesDirty.toList()) applyNotesToEngine(part)
    }

    private val loadedSounds = mutableSetOf<Sound>()
    /** Loads in progress, shared by every track that waits for the same sound. */
    private val soundLoads = mutableMapOf<Sound, kotlinx.coroutines.Deferred<Boolean>>()

    /** Loads a sampled sound into the engine once (a few MB, off the main thread). True when it is loaded. */
    private suspend fun loadSound(sound: Sound): Boolean {
        if (sound in loadedSounds) return true
        val assets = getApplication<Application>().assets
        val load = soundLoads.getOrPut(sound) {
            viewModelScope.async(Dispatchers.IO) {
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
        }
        val ok = load.await()
        if (soundLoads[sound] === load) {
            soundLoads.remove(sound)
            if (ok) loadedSounds.add(sound) else _state.update { it.copy(message = "Couldn't load the ${sound.label.lowercase()} sound.") }
        }
        return ok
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

    override fun setEffects(lane: Lane, fx: TrackFx) = changeEffects(_state.value.fx.with(lane, fx))
    override fun resetEffects(lane: Lane) = changeEffects(_state.value.fx.reset(lane))

    private fun changeEffects(fx: Effects) {
        _state.update { it.copy(fx = fx) }
        store.saveEffects(fx)
        applyEffects()
    }

    /**
     * Each lane's sound to the engine slots that play it. Live (atomics in the engine).
     * An instrument track's sound goes on its notes slot and on its raw-hum slot, so
     * the "Hum" source sounds the same as the notes.
     */
    private fun applyEffects() {
        val fx = _state.value.fx
        engine.setTrackFx(GUITAR_TRACK, fx[Lane.Guitar].toEngine())
        engine.setTrackFx(DRUM_TRACK, fx[Lane.Drums].toEngine())
        for (p in Slots.parts) {
            val v = fx[Lane.Part(p)].toEngine()
            engine.setTrackFx(Slots.notes(p), v)
            engine.setTrackFx(Slots.raw(p), v)
        }
    }

    /** Track levels: the guitar's automatic boost and each instrument's level, times each fader. Live. */
    private fun applyGains() {
        val mix = _state.value.mix
        val guitar = mix[Lane.Guitar].volume
        engine.setTrackGain(GUITAR_TRACK, guitarBoost * guitar, notesGain = 0f)
        for (part in Slots.parts) {
            val v = mix[Lane.Part(part)].volume
            engine.setTrackGain(Slots.notes(part), v, notesGain = Levels.NOTES_GAIN * v)
            engine.setTrackGain(Slots.raw(part), v, notesGain = 0f)
        }
        engine.setTrackGain(DRUM_TRACK, 1f, notesGain = mix[Lane.Drums].volume)
    }

    private fun changeMix(mix: Mix) {
        _state.update { it.copy(mix = mix) }
        store.saveMix(mix)
        // Mutes are atomic in the engine, so this works while playing (and humming) too.
        applyMutes()
    }

    /**
     * Sends the mix to the engine: every lane plays unless muted or soloed
     * out. The instrument track a hum is being recorded onto stays silent.
     */
    private fun applyMutes() {
        val s = _state.value
        val mix = s.mix
        engine.setTrackMuted(GUITAR_TRACK, audioMuted = !mix.audible(Lane.Guitar), notesMuted = true)
        for (part in Slots.parts) {
            val p = s.part(part)
            val on = p != null && mix.audible(Lane.Part(part)) && part != humRecordingPart
            // The hum test's extra listening options only play with their track.
            engine.setTrackMuted(Slots.notes(part), audioMuted = !(on && p!!.settings.hearCleanHum), notesMuted = !on)
            engine.setTrackMuted(Slots.raw(part), audioMuted = !(on && p!!.settings.hearRawHum), notesMuted = true)
        }
        // While tapping a new beat, the old drums would only get in the way.
        val d = s.drums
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
        // The bar counter reads the song frame, the same position shown as the time: where a recording that
        // continues a take starts, the counter starts at that bar, not at 1. The count-in has no bar yet.
        val bar = if (st.transport == Transport.Recording || st.transport == Transport.Playing) {
            TakeGrid.barAtFrame(st.songFrame, TakeGrid.barFrames(bpb, _state.value.settings.bpm, st.sampleRate))
        } else 0

        // Meter falls back slowly so short peaks stay visible.
        level = max(st.inputPeak, level * 0.85f)

        if (st.transport == Transport.CountIn || st.transport == Transport.Recording) sawRun = true
        // Background changes stop the transport: only once no recording is on its way (R02).
        backgroundGate.observe(st.transport == Transport.Idle, st.armedTrack, recordingTrack)
        if (backgroundGate.open && notesDirty.isNotEmpty()) applyDirtyNotes()
        if (backgroundGate.open && drumHitsDeferred) applyDrumsToEngine(drumHitsDeferredTrim)
        if (st.transport == Transport.Idle && analysisWaiting.isNotEmpty()) retryWaitingAnalyses()
        if (st.transport == Transport.Idle && lastTransport != Transport.Idle) onStoppedForDrums()
        if (lastTransport == Transport.Recording || lastTransport == Transport.CountIn) {
            if (st.transport != Transport.Recording && st.transport != Transport.CountIn) {
                commitTake()
            }
        } else if (RecordingStart.isOver(recordingTrack, st.transport == Transport.Idle, st.armedTrack)) {
            // The recording ended without the poll ever seeing it run: the audio streams closed before
            // its count-in began, so the engine dropped it. Clear it up (nothing is written) so the
            // track it was for isn't left silent and no later stop commits against it.
            val sayIt = RecordingStart.sayDidNotStart(sawRun, stopAsked)
            commitTake()
            if (sayIt) _state.update { it.copy(message = "Recording didn't start because the audio changed. Tap Record again.") }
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
        // Catches every way the arm or the tuner can change, once playback has stopped.
        if (st.transport == Transport.Idle) syncMic()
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
        // Only the engine knows whether the take was replaced: a Stop in the first poll after the count-in
        // already replaced it, and a Stop before any usable audio arrived didn't (RS01). Never the poll.
        val plan = TakePlan.of(
            replaced = track >= 0 && engine.takeReplaced(track),
            guitar = track == GUITAR_TRACK, part = Slots.partOfRaw(track), continueFrom = recordingStart.startFrame,
        )
        val recorded = plan.replaced
        val part = Slots.partOfRaw(track)
        recordingTrack = -1
        humRecordingPart = -1
        liveHumJob?.cancel()
        _state.update {
            it.copy(recordingTrack = -1, parts = it.parts.map { p -> p.copy(livePitch = emptyList(), liveNotes = emptyList()) })
        }
        if (track < 0) return
        if (plan.touchIdea) ideaStore.touch(ideaStore.currentId(), System.currentTimeMillis())
        val started = recordingStart
        val from = started.startFrame
        val keepUntil = started.keepUntil
        val trouble = TakeSaveTrouble()
        // Bars that can't be joined to the take are kept (W1): what they need is known here, at the end of the recording.
        val addedFrames = java.util.concurrent.atomic.AtomicLong()
        val additionTemplate = { PendingAddition(
            startFrame = from, keepUntil = keepUntil, keepBars = started.keepBars, bpm = started.bpm,
            beatsPerBar = started.beatsPerBar, sampleRate = started.sampleRate, recordBars = started.recordBars,
            addedFrames = addedFrames.get(), original = null,
        ) }
        save(
            work = { f ->
                if (plan.splice) addedFrames.set(engine.trackLengthFrames(track)) // the new bars alone, before anything else
                TakeSave.run(plan, f.song.trackFile(track), f.song.backupFile(GUITAR_TRACK), f.song.referenceFile(track), from, takeSaveOps(f, track, part, engine::commitTake, if (plan.splice) additionTemplate() else null), trouble, keepUntil)
            },
            failMessage = NOT_SAVED,
            failText = {
                if (trouble.continueFailed) {
                    additionFailedText(trouble)
                } else if (trouble.referenceNotSaved) "The hum is saved, but not what played under it. Once its notes are found, Undo brings the old hum back."
                else if (files.recovery.unverified()) UNVERIFIED_MESSAGE // its backup can't be made while every old copy is kept
                else NOT_SAVED
            },
            onError = {
                if (trouble.referenceNotSaved) {
                    // The new hum is on disk (only its reference isn't): treat it as recorded, so it can be undone.
                    val name = _state.value.partNames[part]?.lowercase() ?: "melody"
                    pushUndo(UndoStep.RestoreHum(part, "Undo new $name"))
                    if (engine.trackLengthFrames(track) > 0) analyseHum(part) else applyMutes()
                } else {
                    // The backup may now hold the take before this one: older steps can't rely on it.
                    forgetBackups(take = track == GUITAR_TRACK, parts = if (part >= 0) setOf(part) else emptySet())
                    // The new recording exists only in the engine now (a failed continuation instead keeps the new
                    // bars beside the take, which is shown as it was: see [PendingAddition]). It is kept, played and
                    // protected until it is saved (Save tries again) or discarded; the warning stays up meanwhile.
                    if (trouble.continueFailed) {
                        unsaved = unsaved.withAddition(additionTemplate().copy(original = trouble.original, durable = trouble.additionKept))
                        if (unsaved.holdsAdditionOnly) stopChords() // nothing heard from the new bars alone may land (W1-B)
                    } else {
                        unsaved = unsaved.withFailed(track)
                    }
                    if (track == GUITAR_TRACK) refreshTake(saved = !unsaved.guitar) else {
                        // A first hum has no notes or analysis yet: the track still holds it, so it isn't empty.
                        updatePart(part) { it.copy(hasTake = engine.trackLengthFrames(track) > 0) }
                        applyMutes()
                    }
                }
                settleTake(track, part)
            },
            // A new take starts untrimmed: the old cut must not apply to it, even if the app closes now.
            persist = { f, _ ->
                if (plan.resetCut) Restoration.requireSaved(f.song.saveTrimEnd(GUITAR_TRACK, -1L), "the cut")
            },
            persistFailMessage = "The new take is saved, but its cut couldn't be reset. Is the phone's storage full?",
        ) {
            if (recorded) unsaved = unsaved.without(track) // the take on screen is the saved one
            TakeFinish.run(
                plan, guitar = track == GUITAR_TRACK, part = part, hasHum = part >= 0 && engine.trackLengthFrames(track) > 0,
                ops = takeFinishOps(track, part, from, started, takeShownBefore),
            )
            settleTake(track, part)
        }
    }

    /** What to tell the musician when new bars couldn't be joined to the take. */
    private fun additionFailedText(trouble: TakeSaveTrouble): String = when {
        trouble.originalChanged -> UnsavedTakes.ADDITION_ORIGINAL_CHANGED
        trouble.additionKept && trouble.engineKeptTake ->
            "Couldn't add the new bars to the take. Your take is as it was and the new bars are kept on the phone. " +
                "Is the phone's storage full? Retry, save them as a new idea, or discard them."
        trouble.additionKept ->
            "Couldn't add the new bars to the take, and the take can't be read completely. It was left untouched, " +
                "and the new bars are kept on the phone: save them as a new idea, or discard them."
        else ->
            "Couldn't add the new bars, and couldn't keep them on the phone either: is its storage full? They exist " +
                "only until Riffley closes. Free some space, then retry or save them as a new idea."
    }

    /**
     * The save of the recording on [track] answered: its instrument track ([part]) is no longer reserved
     * by [pendingTakes], and shows whether the engine holds a hum there, so a first hum (saved, or held
     * unsaved) is never taken for an empty track, and a recording that replaced nothing leaves it empty.
     */
    private fun settleTake(track: Int, part: Int) {
        pendingTakes = pendingTakes.settled(track)
        if (part >= 0 && engine.trackLengthFrames(track) > 0) updatePart(part) { it.copy(hasTake = true) }
    }

    /** The engine and file steps of saving the recording on [track] ([commit] writes the take). Save queue. */
    private fun takeSaveOps(
        f: IdeaFiles, track: Int, part: Int, commit: (Int, String) -> Boolean,
        /** Bars being joined to the take: what to keep of them if they can't be (see [PendingAddition]). */
        addition: PendingAddition? = null,
        /** The bars are already saved beside the take: the join is made from that file, not from the engine. */
        fromDisk: Boolean = false,
    ) = object : TakeSaveOps {
        override fun backUpTake() = backUpGuitarTake(f)
        override fun backUpHum() = backUpHum(f, part)
        override fun commit(path: String) = commit(track, path)
        private var joined: JoinResult? = null
        override fun splice(backupPath: String, from: Long, keepUntil: Long, outPath: String): Boolean {
            if (!fromDisk) return engine.spliceTake(GUITAR_TRACK, backupPath, from, keepUntil, outPath)
            val bars = Additions.audioFor(f.song.trackFile(GUITAR_TRACK)).absolutePath
            val result = engine.joinTakeFiles(backupPath, bars, from, keepUntil, outPath)
            joined = result
            return result == JoinResult.Ok // the joined take is on disk; the engine is a separate step ([loadJoined])
        }
        override fun lastJoin() = joined
        override fun loadJoined(file: java.io.File): Boolean {
            if (!fromDisk) return true // the engine's own join left it holding the joined take
            if (engine.loadWhole(GUITAR_TRACK, file.absolutePath)) return true
            // Not the take, and not what it held before: nothing, so nothing is finished from the wrong audio.
            engine.clearTrack(GUITAR_TRACK)
            return false
        }
        override fun keepFinish(): Boolean {
            val pending = addition ?: return false
            val take = f.song.trackFile(GUITAR_TRACK)
            val now = OriginalId.of(take) ?: return false
            return Additions.keepFinish(take, JoinedFinish(pending.copy(durable = true), now))
        }
        override fun originalId() = OriginalId.of(f.song.trackFile(GUITAR_TRACK))
        override fun stageAddition(path: String) = engine.saveTake(track, path)
        override fun recordAddition(original: OriginalId?) =
            addition != null && Additions.keep(f.song.trackFile(GUITAR_TRACK), addition.copy(original = original, durable = true))
        override fun dropAddition() {
            Additions.clear(f.song.trackFile(GUITAR_TRACK))
        }
        override fun length() = engine.trackLengthFrames(track)
        override fun saveReference(path: String) = engine.saveReference(track, path)
        override fun holdHum() = f.recovery.begin(listOf(part))
        override fun clearOldNotes() {
            for (file in oldHumFiles(f, part)) Restoration.remove(file)
        }
        override fun restoreOldNotes(): Boolean =
            runCatching { SafeFiles.restoreFromDir(oldHumFiles(f, part), humBackupDir(f, part)) }.isSuccess
        override fun releaseHum() {
            f.recovery.release(listOf(part))
        }
        override fun showSaved(file: java.io.File) = showSavedGuitar(file)
    }

    /** What follows the save of the recording on [track]; [shownBefore]: the waveform before Record. */
    private fun takeFinishOps(track: Int, part: Int, from: Long, started: TakeStart, shownBefore: TakeUi?) = object : TakeFinishOps {
        override suspend fun reloadTake() = refreshTake()
        // Nothing was recorded: only the live waveform goes. No cut is written or moved.
        override fun showTakeAsBefore() = _state.update { it.copy(take = shownBefore ?: it.take.copy(live = false)) }
        override fun pushUndo() = this@RiffleyViewModel.pushUndo(
            if (track == GUITAR_TRACK) {
                UndoStep.RestoreTake(
                    if (from > 0) "Undo new bars" else "Undo new take", chordSnapshot(),
                    // The bass that followed the chords is extended with the bars: Undo puts the old one back with them.
                    // Taken with the chart's snapshot, so the two always agree.
                    bass = if (from > 0) BassContinuation.before(chordMeta, _state.value.partIdentities) else null,
                    continuation = from > 0,
                )
            } else {
                UndoStep.RestoreHum(part, "Undo new ${partName(part)}")
            },
        )
        override fun autoTrim() = autoTrimGuitar(started)
        // On the grid the take was recorded on (a retried save too, whatever the settings are now). Bars added to a
        // take keep the chords of the bars that stayed, as the chart was when Record was pressed.
        override fun findChords() = findChordsNow(
            if (from > 0) ChordRequest.Continued(started.bpm, started.beatsPerBar, continueChordsBefore, started.keepBars)
            else ChordRequest.NewTake(started.bpm, started.beatsPerBar),
        )
        override fun analyseHum() = this@RiffleyViewModel.analyseHum(part)
        override fun applyMutes() = this@RiffleyViewModel.applyMutes()
        override fun releaseHum() = releaseHumHold(part)
    }

    private fun partName(part: Int): String = _state.value.partNames[part]?.lowercase() ?: "melody"

    // ---- recordings whose save failed (they exist only in the engine) ----

    /** Recordings accepted whose save hasn't answered yet: their instrument tracks stay (see [PendingTakes]). */
    private var pendingTakes = PendingTakes()

    /** New recordings the engine holds whose save failed. Shown as a warning for as long as there are any. */
    private var unsaved = UnsavedTakes()
        set(value) {
            field = value
            val warning = value.warning(::partName)
            _state.update {
                it.copy(
                    unsaved = warning?.let { text ->
                        UnsavedUi(text, canSaveAsNewIdea = value.canSaveAsNewIdea, saveLabel = if (value.addition != null) "Retry" else "Save")
                    },
                )
            }
        }

    /** [allowed] false: say why it has to wait (a recording isn't saved yet). True if blocked. */
    private fun unsavedBlocks(allowed: Boolean): Boolean {
        if (allowed) return false
        _state.update { it.copy(message = UnsavedTakes.BLOCKED) }
        return true
    }

    /**
     * Save, while a recording exists only in the engine: writes it again, as its first save would
     * have (backup first, so Undo can bring back what was saved before; a new take's cut reset,
     * its chords found; a new hum analysed). It stays unsaved, and protected, if this fails too.
     */
    private fun retryUnsaved() {
        if (recordingUnderWay() || !idle() || stillSaving()) return
        // New bars that couldn't be joined to the take go on from their own record, never as a whole take.
        unsaved.addition?.let { retryAddition(it); return }
        val stillUnsaved = unsaved
        for (track in unsaved.tracks) {
            val part = Slots.partOfRaw(track)
            val trouble = TakeSaveTrouble()
            // Record, Play, the click and previews wait from here, through this save, into the new hum's analysis
            // (settled only once TakeFinish has marked it analysing, or the save failed).
            pendingTakes = pendingTakes.accepted(track)
            save(
                work = { f ->
                    // A hum whose first save failed partway may still hold its old hum's backup: Save carries that
                    // replacement on instead of backing up again over the only complete copy.
                    val plan = UnsavedReplacement.retryPlan(track, stillUnsaved, f.recovery)
                    TakeSave.run(
                        plan, f.song.trackFile(track), f.song.backupFile(GUITAR_TRACK), f.song.referenceFile(track), 0L,
                        takeSaveOps(f, track, part, engine::saveTake), trouble,
                    )
                    plan
                },
                failText = {
                    if (trouble.referenceNotSaved) "The hum is saved, but not what played under it. Once its notes are found, Undo brings the old hum back."
                    else if (files.recovery.unverified()) UNVERIFIED_MESSAGE
                    else UnsavedTakes.STILL_NOT_SAVED
                },
                onError = {
                    if (trouble.referenceNotSaved) {
                        // The hum itself is saved now: it is no longer only in the engine.
                        unsaved = unsaved.without(track)
                        pushUndo(UndoStep.RestoreHum(part, "Undo new ${partName(part)}"))
                        analyseHum(part)
                    }
                    // Otherwise it stays unsaved, kept and protected; the backup may hold the saved take now.
                    else forgetBackups(take = track == GUITAR_TRACK, parts = if (part >= 0) setOf(part) else emptySet())
                    pendingTakes = pendingTakes.settled(track)
                    refreshUndoLabel()
                },
                persist = { f, plan ->
                    if (plan.resetCut) Restoration.requireSaved(f.song.saveTrimEnd(GUITAR_TRACK, -1L), "the cut")
                },
                persistFailMessage = "The take is saved, but its cut couldn't be reset. Is the phone's storage full?",
            ) { plan ->
                unsaved = unsaved.without(track)
                ideaStore.touch(ideaStore.currentId(), System.currentTimeMillis())
                refreshIdeas()
                _state.update { it.copy(message = UnsavedTakes.SAVED_NOW) }
                TakeFinish.run(
                    plan, guitar = track == GUITAR_TRACK, part = part, hasHum = part >= 0 && engine.trackLengthFrames(track) > 0,
                    ops = takeFinishOps(track, part, 0L, recordingStart.asNewTake(), null),
                )
                pendingTakes = pendingTakes.settled(track) // the new hum is analysing now (or isn't analysed)
                refreshUndoLabel()
            }
        }
    }

    /**
     * Save again of new bars that couldn't be joined to the take (W1). Joins them to the take they were recorded onto
     * (checked first: a take changed since is never joined to them), from the take before and the bars as saved, so no
     * bar is added twice however often it is tried. On success the take, its cut and chords follow as for any bars
     * added; on failure the bars stay kept and the take stays as it was.
     */
    private fun retryAddition(pending: PendingAddition) {
        val started = pending.toTakeStart()
        val trouble = TakeSaveTrouble()
        val plan = TakePlan.of(replaced = true, guitar = true, part = -1, continueFrom = pending.startFrame)
            .copy(additionOnDisk = pending.durable)
        // As when Record was pressed: the chart the bars that stay keep their chords from.
        continueChordsBefore = _state.value.chords.chart
        pendingTakes = pendingTakes.accepted(GUITAR_TRACK)
        var cutSaved = true
        save(
            work = { f ->
                TakeSave.run(
                    plan, f.song.trackFile(GUITAR_TRACK), f.song.backupFile(GUITAR_TRACK), f.song.referenceFile(GUITAR_TRACK),
                    pending.startFrame,
                    takeSaveOps(f, GUITAR_TRACK, -1, engine::saveTake, pending, fromDisk = pending.durable), trouble, pending.keepUntil,
                    retryOf = pending,
                )
            },
            failText = {
                when {
                    trouble.originalChanged && pending.original == null -> UnsavedTakes.ADDITION_ORIGINAL_UNKNOWN
                    trouble.originalChanged -> UnsavedTakes.ADDITION_ORIGINAL_CHANGED
                    trouble.joinResult == JoinResult.OldUnusable -> UnsavedTakes.ADDITION_ORIGINAL_UNUSABLE
                    trouble.additionKept -> UnsavedTakes.ADDITION_STILL_NOT_SAVED
                    else -> UnsavedTakes.ADDITION_STILL_ONLY_IN_MEMORY
                }
            },
            onError = {
                if (!trouble.originalChanged) {
                    // The backup may now hold the take before: older steps can't rely on it.
                    forgetBackups(take = true, parts = emptySet())
                    if (trouble.additionKept && !pending.durable) {
                        // The bars reached storage this time: they no longer exist only in the engine.
                        unsaved = unsaved.withAddition(pending.copy(durable = true))
                        refreshTake()
                    }
                }
                pendingTakes = pendingTakes.settled(GUITAR_TRACK)
                refreshUndoLabel()
            },
            persist = { f, _ -> Restoration.requireSaved(f.song.saveTrimEnd(GUITAR_TRACK, -1L), "the cut") },
            onPersistError = { cutSaved = false },
            persistFailMessage = "The new bars are added, but the cut couldn't be reset. Is the phone's storage full?",
        ) {
            // The bars are in the take now, whatever the engine can show of it.
            unsaved = unsaved.withoutAddition()
            ideaStore.touch(ideaStore.currentId(), System.currentTimeMillis())
            refreshIdeas()
            // A warning that the cut couldn't be saved stays (the message is only replaced when nothing went wrong).
            UnsavedTakes.retrySucceededMessage(cutSaved, shown = !trouble.joinedNotShown, finishKept = trouble.finishKept)?.let { m -> _state.update { it.copy(message = m) } }
            if (trouble.joinedNotShown) forgetBackups(take = true, parts = emptySet()) // the backup now holds the take before
            TakeFinish.run(
                plan, guitar = true, part = -1, hasHum = false,
                ops = takeFinishOps(GUITAR_TRACK, -1, pending.startFrame, started, null),
                engineShowsTake = !trouble.joinedNotShown,
            )
            pendingTakes = pendingTakes.settled(GUITAR_TRACK)
            refreshUndoLabel()
        }
    }

    /**
     * Keeps the new bars that couldn't be joined as an idea of their own (W1): the take they were recorded onto, with
     * them added, if it is still the same take; otherwise the bars alone, where they were played. The idea they were
     * recorded for is not changed. Nothing is forgotten here until the new idea is saved whole.
     */
    override fun saveUnsavedAsNewIdea() {
        val pending = unsaved.addition ?: return
        if (recordingUnderWay() || !idle() || stillSaving()) return
        val settings = _state.value.settings.copy(bpm = pending.bpm, beatsPerBar = pending.beatsPerBar)
        val now = System.currentTimeMillis()
        var apartFailure: String? = null
        val ops = DiscardOps(
            loadWhole = { t, path -> engine.loadWhole(t, path) },
            loadReferenceWhole = { t, path -> engine.loadWhole(t, path, reference = true) },
            clearReference = engine::clearReference,
            clear = engine::clearTrack,
        )
        save(
            work = { f ->
                val take = f.song.trackFile(GUITAR_TRACK)
                val bars = Additions.audioFor(take)
                // Bars that only the engine holds are written first: that is what makes them copyable at all.
                if (!pending.durable && !engine.saveTake(GUITAR_TRACK, bars.absolutePath)) throw IOException("Couldn't write the new bars")
                val idea = ideaStore.create(now)
                val withTake = try {
                    val song = SongStore(getApplication(), idea.id)
                    // The saved take under them if it is still theirs and usable; otherwise they are saved on their own,
                    // where they were played (W1-C). An output that can't be written is a failure, never a reason to
                    // leave the take out.
                    val outcome = AdditionApart.save(Additions.joinSource(pending, take)) { old ->
                        engine.joinTakeFiles(old, bars.absolutePath, pending.startFrame, pending.keepUntil, song.trackFile(GUITAR_TRACK).absolutePath)
                    }
                    if (outcome.result != JoinResult.Ok) {
                        val why = if (outcome.result == JoinResult.WriteFailed) UnsavedTakes.ADDITION_NOT_SAVED_APART_WRITE else UnsavedTakes.ADDITION_NOT_SAVED_APART
                        apartFailure = why
                        throw IOException(why)
                    }
                    song.save(settings)
                    outcome.withTake
                } catch (e: Exception) {
                    ideaStore.delete(idea.id) // nothing half made is left in the list; the bars and the take are untouched
                    throw e
                }
                // The new idea holds them now: here they are let go (the take of this idea was never touched).
                val letGo = Additions.clear(take).forgotten
                val reloaded = pending.durable || UnsavedDiscard.run(GUITAR_TRACK, take, null, ops) != DiscardResult.NotDiscarded
                Triple(idea, withTake, letGo && reloaded)
            },
            failMessage = UnsavedTakes.ADDITION_NOT_SAVED_APART,
            failText = { apartFailure ?: UnsavedTakes.ADDITION_NOT_SAVED_APART },
        ) { (idea, withTake, letGo) ->
            if (letGo) {
                unsaved = unsaved.withoutAddition()
                if (!pending.durable) refreshTake()
            }
            refreshIdeas()
            refreshUndoLabel()
            val what = if (withTake) "Saved this take with the new bars as “${idea.name}”." else "Saved the new bars as “${idea.name}”."
            _state.update {
                it.copy(message = what + if (letGo) " This idea's take is as it was." else " They are still kept here too.")
            }
        }
    }

    /**
     * Discard (confirmed on screen): the saved version of each unsaved recording goes back in the
     * engine, or none if there never was one. Writes no file. A saved version that can't be read
     * completely leaves the unsaved recording where it is.
     */
    override fun discardUnsaved() {
        if (!unsaved.any || recordingUnderWay() || !idle() || stillSaving()) return
        val tracks = unsaved.tracks
        val addition = unsaved.addition
        val ops = DiscardOps(
            loadWhole = { t, path -> engine.loadWhole(t, path) },
            loadReferenceWhole = { t, path -> engine.loadWhole(t, path, reference = true) },
            clearReference = engine::clearReference,
            clear = engine::clearTrack,
        )
        save(
            work = { f ->
                // Kept bars: their record goes first (without it they are nothing), so a discard that stops halfway
                // never leaves a half-kept addition. The saved take is not touched.
                // Only a record that can't be removed means they weren't discarded; a leftover file of bars nothing can
                // find any more is not worth refusing a discard for (it is cleaned away when the idea is next opened).
                if (addition != null && !Additions.clear(f.song.trackFile(GUITAR_TRACK)).forgotten) throw IOException("Couldn't remove the new bars")
                tracks.associateWith { t ->
                    UnsavedDiscard.run(t, f.song.trackFile(t), if (t == GUITAR_TRACK) null else f.song.referenceFile(t), ops)
                }
            },
            failMessage = if (addition != null) UnsavedTakes.ADDITION_DISCARD_FAILED else UnsavedTakes.DISCARD_FAILED,
        ) { results ->
            if (addition != null && GUITAR_TRACK !in results) unsaved = unsaved.withoutAddition() // the engine held the saved take already
            for ((t, r) in results) if (r != DiscardResult.NotDiscarded) unsaved = unsaved.without(t)
            if (results[GUITAR_TRACK].let { it != null && it != DiscardResult.NotDiscarded }) refreshTake()
            for ((t, r) in results) {
                val part = Slots.partOfRaw(t)
                if (part >= 0 && r != DiscardResult.NotDiscarded) {
                    updatePart(part) { it.copy(hasTake = engine.trackLengthFrames(t) > 0) }
                }
            }
            applyMutes()
            // A hum whose failed save had started removing its old hum's files: Undo now offers them back.
            val discardedParts = results.filterValues { it != DiscardResult.NotDiscarded }.keys
                .map { Slots.partOfRaw(it) }.filter { it >= 0 }
            val heldAfterDiscard = UnsavedReplacement.afterDiscard(discardedParts, files.recovery)
            refreshUndoLabel()
            _state.update {
                it.copy(
                    message = when {
                        results.values.any { r -> r == DiscardResult.NotDiscarded } -> UnsavedTakes.DISCARD_FAILED
                        heldAfterDiscard != null -> heldAfterDiscard
                        results.values.any { r -> r == DiscardResult.DiscardedWithoutReference } ->
                            UnsavedTakes.DISCARDED_WITHOUT_REFERENCE
                        addition != null -> UnsavedTakes.ADDITION_DISCARDED
                        else -> UnsavedTakes.DISCARDED
                    },
                )
            }
        }
    }

    /** The guitar waveform as it was when Record was pressed, to put back if nothing is recorded. */
    private var takeShownBefore: TakeUi? = null

    /**
     * Shows (and sets the level of) the guitar take the engine holds. [saved] false: a new take whose
     * save failed; it plays uncut (the saved cut belongs to the take on disk) and nothing is written.
     */
    private suspend fun refreshTake(saved: Boolean = true) {
        val take = withContext(Dispatchers.Default) {
            val frames = engine.fullLengthFrames(GUITAR_TRACK)
            val peaks = FloatArray((frames / PEAK_FRAMES).toInt() + 1)
            val n = engine.peaks(GUITAR_TRACK, PEAK_FRAMES, live = false, out = peaks)
            TakeUi(frames.toDouble() / sampleRate, peaks = peaks.copyOf(n), live = false)
        }
        _state.update { it.copy(take = take) }
        guitarBoost = Levels.takeGain(take.peaks)
        applyGains()
        if (saved) applyTrim(store.trimEnd(GUITAR_TRACK), auto = false) else showTrim(-1L, auto = false)
    }

    // ---- trimming the end of the guitar take ----

    private fun barFrames(): Double {
        val s = _state.value.settings
        return TakeGrid.barFrames(s.beatsPerBar, s.bpm, sampleRate)
    }

    /**
     * After a take: cut at the bar line where the playing ended, or after the N bars asked for, all by the grid and
     * settings the recording was [started] with (not those of the moment it finishes saving). N counts the new bars,
     * so the end is N bars after the bars of an older take this one continued, and those bars are never cut into.
     */
    private fun autoTrimGuitar(started: TakeStart) {
        val take = _state.value.take
        val cut = started.cutFor(take.peaks, PEAK_FRAMES, engine.fullLengthFrames(GUITAR_TRACK))
        if (cut != null) changeCut(cut, auto = started.recordBars == 0)
    }

    /** Drag on the waveform: move the end to the nearest bar line. */
    override fun trimAt(seconds: Double) {
        val take = _state.value.take
        if (!take.hasAudio || _state.value.transport == Transport.Recording || RecordingStart.underWay(recordingTrack)) return
        if (unsavedBlocks(unsaved.mayCut())) return
        val cut = TakeTrim.snapToBar(seconds * sampleRate, barFrames(), engine.fullLengthFrames(GUITAR_TRACK))
        changeCut(cut ?: -1L, auto = false)
    }

    override fun undoTrim() {
        if (!recordingUnderWay() && !unsavedBlocks(unsaved.mayCut())) changeCut(-1L, auto = false)
    }

    /** Moves the cut, remembering where it was so Undo can put it back. */
    private fun changeCut(frames: Long, auto: Boolean) {
        val before = store.trimEnd(GUITAR_TRACK)
        if (frames == before) return
        if (editBlocked(MusicEdits.CUT)) return // a recovery would put the saved cut back over this
        // One drag makes many small moves: keep one undo step for the whole drag.
        val now = System.currentTimeMillis()
        val top = undoSteps.lastOrNull()
        if (!(top is UndoStep.Cut && now - lastCutStepAt < 1500)) pushUndo(UndoStep.Cut(before))
        lastCutStepAt = now
        applyTrim(frames, auto)
    }

    private fun applyTrim(frames: Long, auto: Boolean) {
        // The cut changes only when a drag crosses a bar line, so a checked write here is cheap.
        if (!store.saveTrimEnd(GUITAR_TRACK, frames)) {
            saves.noteFailure() // Save must not say Saved
            _state.update { it.copy(message = "Couldn't save the cut. Is the phone's storage full?") }
        }
        showTrim(frames, auto)
        // Undoing a cut can make the take longer than its chart. Not while chords are being found or a new take is
        // being finished: that work decides the chart (empty bars added now would be taken for the player's own).
        val busy = chordJobs.busy || GUITAR_TRACK in pendingTakes.tracks
        when (val next = ChordFollowUp.afterLength(_state.value.chords.chart, _state.value.songBars, _state.value.settings.beatsPerBar, busy)) {
            ChordFollowUp.Length.Keep -> Unit
            is ChordFollowUp.Length.Fit -> setChart(next.chart, followBass = false)
            ChordFollowUp.Length.Listen -> findChordsNow(followRequest())
        }
    }

    /**
     * The cut of the guitar the engine holds: the saved cut belongs to the take on disk, so a recording the engine holds
     * instead (its save failed) plays uncut. Bars, drums and the Continue point follow this, never the saved cut alone.
     */
    private fun engineCut(): Long = unsaved.effectiveCut(store.trimEnd(GUITAR_TRACK))

    /** The cut in the engine and on screen only: writes nothing, changes no chords. */
    private fun showTrim(frames: Long, auto: Boolean) {
        engine.setPlayEnd(GUITAR_TRACK, frames)
        // Hits still waiting for a recording to end are worked out again for this cut (the one shown from now on).
        if (drumHitsDeferred || drumHitsBars != songBars(frames)) applyDrumsToEngine(frames)
        _state.update {
            it.copy(
                take = it.take.copy(
                    trimSeconds = if (frames >= 0) frames.toDouble() / sampleRate else null,
                    autoTrimmed = auto,
                ),
            )
        }
        refreshBarCounts(frames)
    }

    /**
     * The bars the take covers and the bar Continue starts at, worked out again from the take and the grid as they
     * are now. Called whenever the cut moves and whenever the tempo or time signature changes: a count kept from
     * before would map the old bar line to the wrong frame.
     */
    private fun refreshBarCounts(trimFrames: Long = engineCut()) {
        val has = _state.value.take.hasAudio
        val bars = if (has) songBars(trimFrames) else 0
        _state.update { it.copy(songBars = bars, continueFromBar = bars + 1) }
    }

    // ---- chords and bass ----

    /** The chart, what it was learned from, and the bass meta, as they were before an edit (for Undo). */
    data class ChordSnapshot(
        val chart: ChordChart?,
        val detected: ChordChart?,
        val chroma: List<FloatArray>,
        val meta: ChordMeta,
    )

    private var chordChroma: List<FloatArray> = emptyList()
    private var detectedChart: ChordChart? = null
    private var chordMeta = ChordMeta()
    private var chordJob: Job? = null

    private fun chordSnapshot() = ChordSnapshot(_state.value.chords.chart, detectedChart, chordChroma, chordMeta)

    /** [save]: false when the files were already written with the restore (see [restoreFromBackups]). */
    private fun restoreChords(snap: ChordSnapshot, save: Boolean = true) {
        stopChords()
        detectedChart = snap.detected
        chordChroma = snap.chroma
        setBassMeta(snap.meta)
        setChart(snap.chart, followBass = false)
        if (save) saveChords()
    }

    private suspend fun loadChords() {
        val cs = chordStore
        val loaded = withContext(Dispatchers.IO) {
            Triple(cs.loadChart(), cs.loadDetected(), cs.loadChroma()) to
                (cs.loadMeta() to Triple(learning.beatCount(), learning.collectTestTakes, learning.testTakeCount()))
        }
        detectedChart = loaded.first.second
        chordChroma = loaded.first.third
        // The tracks are loaded first, so a link saved before tracks had ids can be checked now.
        val meta = BassLink.migrate(loaded.second.first, _state.value.partIdentities)
        val counts = loaded.second.second
        _state.update {
            it.copy(
                chords = it.chords.copy(
                    chart = loaded.first.first, learnedBeats = counts.first,
                    collectTestTakes = counts.second, testTakes = counts.third,
                ),
            )
        }
        setBassMeta(meta)
        if (meta != loaded.second.first) saveChords()
        followSongKey()
        // A take from before chord detection existed: listen now.
        if (loaded.first.first == null && _state.value.take.hasAudio) findChordsNow(followRequest())
    }

    private fun clearChords(save: Boolean = true) {
        stopChords()
        detectedChart = null
        chordChroma = emptyList()
        _state.update { it.copy(chords = it.chords.copy(chart = null)) }
        if (save) saveChords()
    }

    private fun saveChords() {
        if (files.recovery.restorable(listOf(RecoveryHold.CHORDS)).isNotEmpty()) return // a recovery would put the saved chords back
        val chart = _state.value.chords.chart
        val detected = detectedChart
        val chroma = chordChroma
        val meta = chordMeta
        save(work = { f -> writeChords(f, chart, detected, chroma, meta) })
    }

    /** The idea's chord files, as they are now. Save queue. */
    private fun writeChords(f: IdeaFiles, chart: ChordChart?, detected: ChordChart?, chroma: List<FloatArray>, meta: ChordMeta) =
        writeChords(f.chords, chart, detected, chroma, meta)

    private fun writeChords(cs: ChordStore, chart: ChordChart?, detected: ChordChart?, chroma: List<FloatArray>, meta: ChordMeta) {
        cs.saveChart(chart)
        cs.saveDetected(detected)
        cs.saveChroma(chroma)
        cs.saveMeta(meta)
    }

    /** Beats in the song as it plays (to the cut). */
    private fun songBeats(): Int = _state.value.songBars * _state.value.settings.beatsPerBar

    /** Listen again (the player asked): the Undo step, if the chart was fixed by hand, is made once the new chart is in. */
    override fun findChords() {
        if (!_state.value.take.hasAudio || chordsBusy() || editBlocked(MusicEdits.chordFiles(bassParts()))) return
        val st = _state.value.settings
        findChordsNow(ChordRequest.ListenAgain(st.bpm, st.beatsPerBar))
    }

    /** The detector's own chart following the take on the song's grid as it is now. */
    private fun followRequest(): ChordRequest {
        val st = _state.value.settings
        return ChordRequest.Follow(st.bpm, st.beatsPerBar)
    }

    private fun showChordsBusy() = _state.update { it.copy(chords = it.chords.copy(detecting = chordJobs.busy)) }

    /** Drops the detection under way, if any: its answer is never applied. */
    private fun stopChords() {
        chordJob?.cancel()
        chordJobs.cancel()
        showChordsBusy()
    }

    /** Undo was pressed: see [ChordJobs.onUndo]. A Listen again the player asked for says it was stopped. */
    private fun stopChordsForUndo(touchesChart: Boolean) {
        val stopped = chordJobs.onUndo(touchesChart) ?: return
        chordJob?.cancel()
        showChordsBusy()
        if (stopped is ChordRequest.ListenAgain) _state.update { it.copy(message = ChordFollowUp.STOPPED) }
    }

    /**
     * True (and says why) if the chart can't be changed now: its chords are being found (the answer would land
     * over the change), or a guitar take is being recorded or finished (its chords are worked out from the chart
     * as it was when Record was pressed).
     */
    private fun chordsBusy(): Boolean {
        val message = when {
            chordJobs.busy -> LISTENING_MESSAGE
            recordingTrack == GUITAR_TRACK || GUITAR_TRACK in pendingTakes.tracks -> "One moment, the new take isn't finished yet."
            else -> return false
        }
        _state.update { it.copy(message = message) }
        return true
    }

    /** Listens to the guitar take for chords, for [request] (which says what the answer does, see [ChordFollowUp]). */
    private fun findChordsNow(request: ChordRequest) {
        // New bars that reached no storage are all the engine's guitar holds: its chords are not the take's, and the
        // chart and the bass that follows it are left as the take has them (W1-B).
        if (!unsaved.mayDetectChords()) {
            _state.update { it.copy(message = UnsavedTakes.ADDITION_ONLY_BLOCKS_CHORDS) }
            return
        }
        if (editBlocked(MusicEdits.chordFiles(bassParts()))) return
        val s = _state.value
        if (!s.take.hasAudio) {
            clearChords()
            return
        }
        chordJob?.cancel()
        val ticket = chordJobs.start(request)
        showChordsBusy()
        val st = s.settings
        chordJob = viewModelScope.launch {
            // A detector that throws counts as one that found nothing: the answer is still taken (and the guards a
            // take's chords hold, on the grid and on leaving the idea, released), never left running for good.
            val d = try {
                withContext(Dispatchers.Default) {
                    val examples = ChordLearning.forDetector(learning.all(), GuitarSetup.key(st.tuning, st.detune))
                    engine.detectChords(GUITAR_TRACK, request.bpm, request.beatsPerBar, GuitarSetup.drones(st.tuning, st.detune, st.capo), examples)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            // Set aside meanwhile (Undo, another detection, another idea): its answer belongs to nothing any more.
            if (!chordJobs.finish(ticket)) return@launch
            showChordsBusy()
            if (!unsaved.mayDetectChords()) return@launch // heard from audio that turned out not to be the take's
            val found = d?.let { ChordChart.fromDetected(it, request.beatsPerBar, request.bpm) }
            val grid = _state.value.settings
            // Heard on a grid the song no longer has (only a take's own chords may be): never applied.
            val out = if (!ChordFollowUp.onSongGrid(request, grid.bpm, grid.beatsPerBar)) null
            else ChordFollowUp.outcome(request, found, _state.value.chords.chart, songBeats())
            if (out != null) {
                if (d != null && found != null) {
                    detectedChart = found
                    chordChroma = d.chroma
                    chordMeta = chordMeta.copy(detectedAt = System.currentTimeMillis())
                } else if (out.heardBeats >= 0) {
                    // New bars nothing was found for: what the detector heard of the old audio there goes with it.
                    detectedChart = ChordFollowUp.keepHeard(detectedChart, out.heardBeats, out.chart?.totalBeats ?: 0)
                    chordChroma = chordChroma.take(out.heardBeats)
                }
                // Only now, with the new chart going in: a detection that changes nothing uses no Undo step.
                out.undoChart?.let { pushUndo(UndoStep.ChartEdit(ChordFollowUp.UNDO_LABEL, it)) }
                if (request === finishRequest) {
                    applyFinishedChart(out.chart) // saves the chords, the bass and the end of the finishing in one order
                } else {
                    setChart(out.chart, followBass = true)
                    saveChords()
                }
            } else if (request === finishRequest) {
                finishDone() // nothing to show or save (the grid has moved on): nothing is left to finish
            }
            // A take's chords were found on the grid it was recorded on; if the song's has moved since (a retried
            // save), the detector's chart follows it as after any tempo change.
            val now = _state.value.settings
            if (request.finishesTake && ChordFollowUp.relistenOnSongGrid(_state.value.chords.chart, request, now.bpm, now.beatsPerBar)) {
                findChordsNow(followRequest())
            }
        }
    }

    /**
     * Shows [chart]. [followBass]: if the bass track still plays exactly what
     * was written, rewrite it to the new chords (no separate Undo step).
     */
    private fun setChart(chart: ChordChart?, followBass: Boolean) {
        // A new hum on the bass track replaces what was written: it isn't rewritten under it.
        val follows = followBass && _state.value.bassFollowsChords && !trackBusy(_state.value.bassTrack)
        _state.update { it.copy(chords = it.chords.copy(chart = chart)) }
        if (follows && chart != null) {
            val notes = bassFor(chart)
            setEditedNotes(_state.value.bassTrack, notes)
            setBassMeta(chordMeta.copy(written = notes))
        }
        followSongKey()
    }

    /** A change by hand: Undo-able, saved, follows the bass, and teaches the detector. */
    private fun changeChart(next: ChordChart, undoLabel: String?) {
        val before = _state.value.chords.chart ?: return
        if (next == before) return
        if (musicBlocked()) return
        if (chordsBusy()) return
        // A recovery would put the saved chords (and the bass that follows them) back over this.
        if (editBlocked(MusicEdits.chart(_state.value.bassFollowsChords, bassParts()))) return
        if (undoLabel != null) pushUndo(UndoStep.ChartEdit(undoLabel, before))
        setChart(next, followBass = true)
        saveChords()
        learnFrom(next)
    }

    override fun setChord(span: Int, chord: Chord?) {
        val c = _state.value.chords.chart ?: return
        changeChart(c.setChord(span, chord), "Undo chord change")
    }

    override fun splitChord(span: Int) {
        val c = _state.value.chords.chart ?: return
        changeChart(c.split(span), "Undo split")
    }

    override fun joinChord(span: Int) {
        val c = _state.value.chords.chart ?: return
        changeChart(c.mergeWithNext(span), "Undo join")
    }

    /**
     * Teaches the detector what the player said in [chart]: the beats they
     * changed, or every beat once they confirmed the chart. An undone fix
     * takes its labels away again. Test copies only when switched on.
     */
    private fun learnFrom(chart: ChordChart) {
        if (chordChroma.isEmpty()) return
        val st = _state.value.settings
        val id = ideaStore.currentId()
        val meta = chordMeta
        val detected = detectedChart
        val take = ChordLearning.labelled(chart, detected, chordChroma, GuitarSetup.key(st.tuning, st.detune))
        val trim = store.trimEnd(GUITAR_TRACK)
        val takeFile = store.trackFile(GUITAR_TRACK)
        viewModelScope.launch {
            val counts = withContext(Dispatchers.IO) {
                learning.save(learning.key(id, meta.detectedAt), take)
                if (take.beats.isNotEmpty()) runCatching {
                    learning.exportTestTake(id, meta.detectedAt, takeFile, trim, detected, chart, st.bpm, st)
                }
                learning.beatCount() to learning.testTakeCount()
            }
            _state.update { it.copy(chords = it.chords.copy(learnedBeats = counts.first, testTakes = counts.second)) }
        }
    }

    override fun confirmChart() {
        val c = _state.value.chords.chart ?: return
        if (c.confirmed) return
        changeChart(c.confirm(), "Undo all right")
    }

    override fun resetChordLearning() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { learning.reset() }
            _state.update { it.copy(chords = it.chords.copy(learnedBeats = 0), message = "Riffley forgot what it learned about your chords.") }
        }
    }

    override fun setCollectTestTakes(on: Boolean) {
        learning.collectTestTakes = on
        _state.update { it.copy(chords = it.chords.copy(collectTestTakes = on)) }
    }

    override fun deleteTestTakes() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { learning.deleteTestTakes() }
            _state.update { it.copy(chords = it.chords.copy(testTakes = 0), message = "Test copies deleted.") }
        }
    }

    override fun setBassStyle(style: BassStyle) {
        if (style == chordMeta.style) return
        if (musicBlocked()) return // before the style, the bass or anything saved changes
        val before = chordMeta
        // Everything is checked before the style changes: a bass that follows the chords is rewritten in the new
        // style, and if that write must wait, the style stays as it is too (nothing saved).
        val change = BassStyleChange.decide(
            current = chordMeta.style, next = style, follows = _state.value.bassFollowsChords,
            styleRefused = editBlocked(MusicEdits.chordFiles(bassParts())),
        ) { bassWriteRefused(_state.value) }
        if (change == BassStyleChange.Unchanged) return
        setBassMeta(chordMeta.copy(style = style))
        saveChords()
        // A bass that still plays what was written changes style straight away.
        // Undo puts the old line AND the old style back together, so the bass keeps following.
        if (change == BassStyleChange.StyleAndBass) writeBass(before)
    }

    /**
     * True (and says why) if the written bass can't be written now: its track's new hum is on its way, a pending
     * recovery would put saved chord files or bass notes back, or the transport is busy (a bass track that is
     * there is rewritten live while playing; a new one needs the transport stopped).
     */
    private fun bassWriteRefused(s: RecorderUiState): Boolean {
        if (s.bassTrack >= 0 && notesBeingFound(s.bassTrack)) return true
        if (editBlocked(MusicEdits.chordFiles(bassParts()))) return true
        val live = s.transport == Transport.Playing && s.bassTrack >= 0
        return !live && !idle()
    }

    /** The chord chart's memory of the bass, in the VM and on screen. */
    private fun setBassMeta(meta: ChordMeta) {
        chordMeta = meta
        _state.update {
            it.copy(
                chords = it.chords.copy(
                    bassPart = meta.bassPart, bassPartId = meta.bassPartId, bassStyle = meta.style, written = meta.written,
                ),
            )
        }
    }

    /** Undo of a bass write: the chart's memory of the bass goes back with the notes. */
    private fun restoreBassMeta(meta: ChordMeta, save: Boolean = true) {
        setBassMeta(meta)
        if (save) saveChords()
    }

    private fun bassFor(chart: ChordChart): List<PlayedNote> {
        val beats = songBeats()
        val fitted = if (beats > 0) chart.fitTo(beats) else chart
        return BassWriter.write(fitted, _state.value.settings.bpm, chordMeta.style, kicks = kickBeats())
    }

    /** The chosen groove's kick hits, as beats in its 2-bar cycle (no drums: a plain rock kick). */
    private fun kickBeats(): List<Double> {
        val groove = _state.value.drums.chosen?.id?.let { grooves.getOrNull(it) }
        if (groove == null || _state.value.settings.beatsPerBar != 4) return BassWriter.DEFAULT_KICKS
        return groove.hits.filter { it.piece == DrumPiece.Kick }.map { (it.step + it.offset) / 4.0 }
            .ifEmpty { BassWriter.DEFAULT_KICKS }
    }

    override fun writeBass() {
        if (musicBlocked()) return
        writeBass(chordMeta)
    }

    /**
     * True (and says why) while only the engine holds new bars that couldn't be joined (W1-B): the bass is worked out from
     * the length the engine holds, which is then only the new bars'. Checked before any Undo step, chord file or bass
     * note is touched; mixing, notes and the rest are not held up.
     */
    private fun musicBlocked(): Boolean {
        if (unsaved.mayChangeMusic()) return false
        _state.update { it.copy(message = UnsavedTakes.ADDITION_ONLY_BLOCKS_MUSIC) }
        return true
    }

    /**
     * Writes the bass onto the track that holds the written bass, or a new
     * Bass track. Only a track whose id matches is written over: a slot the
     * bass once used may now hold another track. [undoMeta]: the chart's
     * memory of the bass that Undo puts back with the notes.
     */
    private fun writeBass(undoMeta: ChordMeta) {
        val s = _state.value
        val chart = s.chords.chart ?: return
        if (bassWriteRefused(s)) return
        val notes = bassFor(chart)
        if (notes.isEmpty()) {
            _state.update { it.copy(message = "No chords to follow yet.") }
            return
        }
        val existing = s.bassTrack.takeIf { it >= 0 }
        val part = if (existing != null) {
            setPartNotes(existing, notes, "Undo bass", undoMeta)
            existing
        } else {
            // New bass tracks start on Soft bass (no string rattle); any sound can be picked on the track.
            addNotePart(Sound.SoftBass, notes, "Undo bass track", undoMeta)
        }
        if (part < 0) {
            _state.update { it.copy(message = "There's no room for another track. Remove one to add the bass.") }
            return
        }
        val id = _state.value.part(part)?.settings?.partId ?: 0L
        setBassMeta(chordMeta.copy(bassPart = part, bassPartId = id, written = notes))
        saveChords()
    }

    // ---- drums ----

    /** One decoded velocity layer of a drum piece, ready to install. */
    private class DrumLayer(val piece: Int, val layer: Int, val samples: FloatArray)

    /**
     * Loads the groove library and the drum kit, then the song's chosen groove. Reading and decoding run at
     * once, whatever the transport does; installing a layer stops the transport, so while a recording is on its
     * way (Record may be pressed as soon as the song is loaded) each layer waits until it is over (R02). The
     * drums show as ready only once the whole kit is in.
     */
    private suspend fun loadDrums() {
        val assets = getApplication<Application>().assets
        val layers = withContext(Dispatchers.IO) {
            runCatching {
                grooves = GrooveLibrary.parse(assets.open(GrooveLibrary.ASSET).use { it.readBytes() })
                DrumPiece.entries.flatMap { piece ->
                    (0 until piece.layers).map { layer ->
                        val wav = assets.open("drums/kit/${piece.fileName}_$layer.wav").use { it.readBytes() }
                        DrumLayer(piece.ordinal, layer, decodeWav16(wav))
                    }
                }
            }.getOrNull()
        }
        if (layers == null) {
            _state.update { it.copy(message = "Couldn't load the drum sounds.") }
            return
        }
        withContext(Dispatchers.IO) {
            backgroundGate.runEachWhenAllowed(layers) { l -> engine.loadDrumSample(l.piece, l.layer, l.samples, background = true) }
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
    private fun songBars(trimFrames: Long = engineCut()): Int {
        val take = _state.value.take
        // Frames, not seconds rounded back to frames; a take still being recorded is measured as shown.
        val full = if (take.live) Math.round(take.seconds * sampleRate) else engine.fullLengthFrames(GUITAR_TRACK)
        return TakeGrid.barsFor(full, trimFrames, barFrames())
    }

    /** Puts the groove being auditioned, or else the chosen one, on the drum track. */
    private fun applyDrumsToEngine(trimFrames: Long = engineCut()) {
        if (!_state.value.drums.ready) return
        val d = _state.value.drums
        val groove = (d.auditioningId ?: d.chosen?.id)?.let { grooves.getOrNull(it) }
        val bars = songBars(trimFrames)
        val hits = if (groove == null || _state.value.settings.beatsPerBar != 4) FloatArray(0)
        else DrumFinder.hits(groove, _state.value.settings.bpm, bars)
        // Putting the hits on stops the transport: refused while a recording is on its way. They are worked out
        // again from what is current (idea, groove, tempo, cut) once it is over, never an old idea's.
        drumHitsDeferred = !engine.setDrumHitsInBackground(DRUM_TRACK, hits)
        if (drumHitsDeferred) drumHitsDeferredTrim = trimFrames else drumHitsBars = bars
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
        if (recordingUnderWay()) return // tapping would stop the recording
        if (analysisHolds()) return // the engine won't start playing while a hum is analysed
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
        if (recordingUnderWay()) return // a preview would stop the recording
        val st = _state.value
        if (st.drums.auditioningId == id && st.transport == Transport.Playing) {
            engine.stopTransport()
            return
        }
        if (analysisHolds()) return // the engine won't start playing while a hum is analysed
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
        bassFollowsKick()
    }

    /** A bass written to follow the kick (and left as written) moves with a new groove. */
    private fun bassFollowsKick() {
        if (chordMeta.style != BassStyle.FollowKick) return
        val chart = _state.value.chords.chart ?: return
        if (!unsaved.mayChangeMusic()) return // the bass keeps its notes until the new bars are saved or discarded (W1-B)
        if (editBlocked(MusicEdits.chordFiles(bassParts()))) return
        setChart(chart, followBass = true)
        saveChords()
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
        bassFollowsKick()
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
                    it.copy(tuner = it.tuner.copy(reading = reading, nearestString = reading?.let { r ->
                        val st = _state.value.settings
                        Tuning.nearestString(r.midi, GuitarSetup.tunedStrings(st.tuning, st.detune))
                    } ?: -1))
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
