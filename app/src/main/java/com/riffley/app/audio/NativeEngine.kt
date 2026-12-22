package com.riffley.app.audio

import com.riffley.app.data.ChordChart
import com.riffley.app.data.DetectedChords
import com.riffley.app.data.HumNote
import com.riffley.app.data.JoinResult

/** Transport states, matching riffley::TransportState in the native engine. */
enum class Transport { Idle, ClickOnly, CountIn, Recording, Playing;

    companion object {
        fun fromNative(value: Int): Transport = entries.getOrElse(value) { Idle }
    }
}

/** Result of analysing a hum take. */
data class HumAnalysis(
    val notes: List<HumNote>,
    val frameSeconds: Double,
    /** MIDI pitch per frame, 0 where there was no pitch. */
    val pitchTrack: FloatArray,
    val echoReductionDb: Float,
    val delayMs: Float,
    val echoCancelled: Boolean,
)

/** What [NativeEngine.analyzeHum] did. */
sealed interface HumAnalysisOutcome {
    /** Something was playing or recording, so nothing was analysed or changed. */
    data object Busy : HumAnalysisOutcome
    /** Nothing could be analysed. */
    data object Failed : HumAnalysisOutcome
    data class Done(val analysis: HumAnalysis) : HumAnalysisOutcome
}

/** The native analysis result ([NativeEngine.analyzeHum]'s layout), or null if it holds none. */
internal fun parseHumAnalysis(a: FloatArray): HumAnalysis? {
    if (a.size < 5) return null
    val count = a[0].toInt()
    val notes = List(count) { i -> HumNote(a[5 + i * 3].toDouble(), a[6 + i * 3].toDouble(), a[7 + i * 3]) }
    return HumAnalysis(
        notes = notes,
        frameSeconds = a[1].toDouble(),
        pitchTrack = a.copyOfRange(5 + count * 3, a.size),
        echoReductionDb = a[2],
        delayMs = a[3],
        echoCancelled = a[4] > 0.5f,
    )
}

/** A snapshot of the native engine, read many times a second by the UI. */
data class EngineStatus(
    val transport: Transport = Transport.Idle,
    val sampleRate: Int = 48_000,
    /** Beat being heard now, counted from the start of the run; -1 before the first. */
    val beat: Long = -1,
    val beatsPerBar: Int = 4,
    val countInBeats: Int = 0,
    /** Playhead in the song in frames; negative during the count-in. */
    val songFrame: Long = 0,
    val recordedFrames: Long = 0,
    val armedTrack: Int = -1,
    val inputPeak: Float = 0f,
    val latencyFrames: Int = 0,
)

/**
 * Thin Kotlin wrapper over the C++ engine (Oboe + EngineCore). All calls are
 * cheap except [commitTake] and [loadTrack], which do file I/O: call those off
 * the main thread.
 */
class NativeEngine {
    /** The native engine; every call goes through it (see [EngineLease]). */
    private val lease = EngineLease(nativeCreate(), ::nativeDestroy)
    private val statusBuffer = DoubleArray(10)

    /** Opens the audio streams. [withInput] needs the RECORD_AUDIO permission. */
    /** [phoneEchoCancel] opens the mic in voice-call mode, which turns on the phone's own echo canceller. */
    fun start(withInput: Boolean, phoneEchoCancel: Boolean = false): Boolean =
        lease.use(false) { h -> nativeStart(h, withInput, phoneEchoCancel) }
    fun stop() = lease.use(Unit) { h -> nativeStop(h) }
    val hasInput: Boolean get() = lease.use(false) { h -> nativeHasInput(h) }

    fun setTempo(bpm: Double) = lease.use(Unit) { h -> nativeSetTempo(h, bpm) }
    fun setBeatsPerBar(beats: Int) = lease.use(Unit) { h -> nativeSetBeatsPerBar(h, beats) }
    fun setCountInBars(bars: Int) = lease.use(Unit) { h -> nativeSetCountInBars(h, bars) }
    fun setClickVolume(volume: Float) = lease.use(Unit) { h -> nativeSetClickVolume(h, volume) }
    fun setClickWhileRecording(on: Boolean) = lease.use(Unit) { h -> nativeSetClickWhileRecording(h, on) }
    fun setClickWhilePlaying(on: Boolean) = lease.use(Unit) { h -> nativeSetClickWhilePlaying(h, on) }
    fun setInputGainDb(db: Float) = lease.use(Unit) { h -> nativeSetInputGainDb(h, db) }

    /** [captureReference] keeps what was played during the take, so it can be removed from the mic later. */
    /** [stopAtSongFrame]: stop by itself there (e.g. after N bars); -1 to run until stopped. */
    fun startRecording(
        track: Int,
        latencyOffsetMs: Int,
        maxSeconds: Int,
        captureReference: Boolean = false,
        stopAtSongFrame: Long = -1,
        /** Where in the song the take starts; later than 0 continues the song (see [spliceTake]). */
        songStartFrame: Long = 0,
    ): Boolean = lease.use(false) { h -> nativeStartRecording(h, track, latencyOffsetMs, maxSeconds, captureReference, stopAtSongFrame, songStartFrame) }
    fun startPlayback(fromFrame: Long = 0): Boolean = lease.use(false) { h -> nativeStartPlayback(h, fromFrame) }
    fun startClickOnly(): Boolean = lease.use(false) { h -> nativeStartClickOnly(h) }
    fun stopTransport() = lease.use(Unit) { h -> nativeStopTransport(h) }

    fun status(): EngineStatus {
        lease.use(Unit) { h -> nativeGetStatus(h, statusBuffer) }
        val s = statusBuffer
        return EngineStatus(
            transport = Transport.fromNative(s[0].toInt()),
            sampleRate = s[1].toInt(),
            beat = s[2].toLong(),
            beatsPerBar = s[3].toInt(),
            countInBeats = s[4].toInt(),
            songFrame = s[5].toLong(),
            recordedFrames = s[6].toLong(),
            armedTrack = s[7].toInt(),
            inputPeak = s[8].toFloat(),
            latencyFrames = s[9].toInt(),
        )
    }

    /** Length as it plays, after any trim. */
    fun trackLengthFrames(track: Int): Long = lease.use(0L) { h -> nativeTrackLength(h, track) }

    /**
     * Whether the last recording on [track] really replaced its take: it got past the
     * count-in, however briefly. Asked of the engine itself, so it is right even if the
     * app never saw the Recording state between two status polls.
     */
    fun takeReplaced(track: Int): Boolean = lease.use(false) { h -> nativeTakeReplaced(h, track) }
    /** Length of the whole recording, ignoring the trim. */
    fun fullLengthFrames(track: Int): Long = lease.use(0L) { h -> nativeFullLength(h, track) }
    /** Trim: play the take only up to [frames]; -1 plays all of it. */
    fun setPlayEnd(track: Int, frames: Long) = lease.use(Unit) { h -> nativeSetPlayEnd(h, track, frames) }

    /** Waveform peaks, one per [framesPerBucket] frames. Returns the number of filled values. */
    fun peaks(track: Int, framesPerBucket: Long, live: Boolean, out: FloatArray): Int =
        lease.use(0) { h -> nativeGetPeaks(h, track, framesPerBucket, live, out) }

    /**
     * After a recording: trims latency and frees memory, then saves the take as a WAV file, but only if the
     * recording really replaced it ([takeReplaced]). A cancelled one writes nothing and returns true.
     * False only when a new take couldn't be written (the file is then as it was).
     */
    fun commitTake(track: Int, path: String): Boolean = lease.use(false) { h -> nativeCommitTake(h, track, path) }
    /**
     * Writes the take the engine holds on [track] to [path], replaced just now or not: the retry of a
     * save that failed. True only if all of it was written (an empty take is never written).
     */
    fun saveTake(track: Int, path: String): Boolean = lease.use(false) { h -> nativeSaveTake(h, track, path) }
    /**
     * Loads [path] onto [track] (as its reference with [reference]) only if all of it can be read;
     * otherwise the engine keeps what it holds. For discarding an unsaved take.
     */
    fun loadWhole(track: Int, path: String, reference: Boolean = false): Boolean = lease.use(false) { h -> nativeLoadWhole(h, track, path, reference) }
    /** Drops what played under the hum on [track]; its take stays. */
    fun clearReference(track: Int) = lease.use(Unit) { h -> nativeClearReference(h, track) }
    fun loadTrack(track: Int, path: String): Boolean = lease.use(false) { h -> nativeLoadTrack(h, track, path) }
    /** Plays song frames [start, end) of a track [times] times in a row; later audio moves on. Stops the transport. */
    fun repeatFrames(track: Int, start: Long, end: Long, times: Int) = lease.use(Unit) { h -> nativeRepeatFrames(h, track, start, end, times) }
    /** Takes song frames [start, end) out of a track; later audio moves earlier. Stops the transport. */
    fun deleteFrames(track: Int, start: Long, end: Long) = lease.use(Unit) { h -> nativeDeleteFrames(h, track, start, end) }
    /**
     * After a take that continued the song: the old take ([oldPath]) up to [startFrame], then the new one. Saves to [outPath].
     * [keepUntil] is the end of the old take as it was shown (cut or whole): audio before it is never dropped, and a
     * [startFrame] that falls far short of it is refused (false) rather than cutting the old performance.
     */
    fun spliceTake(track: Int, oldPath: String, startFrame: Long, keepUntil: Long, outPath: String): Boolean =
        lease.use(false) { h -> nativeSpliceTake(h, track, oldPath, startFrame, keepUntil, outPath) }
    /**
     * File to file, touching no track: the take at [oldPath] ("" = none) joined with the new bars saved at [addedPath]
     * (read completely), written to [outPath] once complete. The same rule as [spliceTake]; for a retry or a copy of
     * bars whose first join failed. The answer says what failed (see [JoinResult]).
     */
    fun joinTakeFiles(oldPath: String, addedPath: String, startFrame: Long, keepUntil: Long, outPath: String): JoinResult =
        lease.use(JoinResult.WriteFailed) { h ->
            JoinResult.fromNative(nativeJoinFiles(h, oldPath, addedPath, startFrame, keepUntil, outPath))
        }
    fun clearTrack(track: Int) = lease.use(Unit) { h -> nativeClearTrack(h, track) }
    fun saveTrack(track: Int, path: String): Boolean = lease.use(false) { h -> nativeSaveTrack(h, track, path) }
    fun saveReference(track: Int, path: String): Boolean = lease.use(false) { h -> nativeSaveReference(h, track, path) }
    fun loadReference(track: Int, path: String): Boolean = lease.use(false) { h -> nativeLoadReference(h, track, path) }

    /**
     * Like [loadTrack] (a damaged file is loaded as far as it goes, so it can still be opened), but true only
     * if the whole file was there. For putting a saved take back, where a part is not good enough.
     */
    fun loadTrackChecked(track: Int, path: String): Boolean = lease.use(false) { h -> nativeLoadTrackChecked(h, track, path) }
    /** As [loadTrackChecked], for what played while a hum was recorded. */
    fun loadReferenceChecked(track: Int, path: String): Boolean = lease.use(false) { h -> nativeLoadReferenceChecked(h, track, path) }
    fun setTrackMuted(track: Int, audioMuted: Boolean, notesMuted: Boolean) =
        lease.use(Unit) { h -> nativeSetTrackMuted(h, track, audioMuted, notesMuted) }
    /** One recorded note of a sampled instrument (engine index 3+). Safe while playing. */
    fun loadInstrumentZone(instrument: Int, layer: Int, root: Float, sourceRate: Int, samples: FloatArray) =
        lease.use(Unit) { h -> nativeLoadInstrumentZone(h, instrument, layer, root, sourceRate, samples) }

    /**
     * One velocity layer (0 = softest) of a drum piece, mono at 48 kHz. Stops the transport. [background]: work
     * the musician didn't ask for just now, which must never end a recording: while one is accepted (Record
     * pressed, counting in, recording, or ending) nothing changes and false comes back; try again once it is
     * over (see data/BackgroundGate). True: installed. False also when the engine is gone.
     */
    fun loadDrumSample(piece: Int, layer: Int, samples: FloatArray, background: Boolean): Boolean =
        lease.use(false) { h -> nativeLoadDrumSample(h, piece, layer, samples, background) }
    /** Drum hits as (seconds, piece, velocity 0..1) triples. Stops the transport. */
    fun setDrumHits(track: Int, hits: FloatArray) {
        lease.use(false) { h -> nativeSetDrumHits(h, track, hits, false) }
    }
    /** As [setDrumHits], for background work: false (nothing changed) while a recording is accepted; see [loadDrumSample]. */
    fun setDrumHitsInBackground(track: Int, hits: FloatArray): Boolean =
        lease.use(false) { h -> nativeSetDrumHits(h, track, hits, true) }
    /** The pitch the mic hears now in Hz, 0 when there is none (tuner). */
    fun tunerPitch(): Float = lease.use(0f) { h -> nativeTunerPitch(h) }
    /** Plays a drum now (tap pads), even when stopped. */
    fun tapDrum(piece: Int, velocity: Float) = lease.use(Unit) { h -> nativeTapDrum(h, piece, velocity) }
    /** Where in the song the listener is right now, in seconds. */
    fun heardSongSeconds(): Double = lease.use(0.0) { h -> nativeHeardSongSeconds(h) }

    /**
     * The whole song mixed down for export, as Play sounds without the click
     * (mute, solo and volumes apply), plus [tailSeconds] for the last notes to
     * ring. Interleaved stereo 16-bit at the engine's sample rate; empty when
     * there is nothing to play. Stops the transport and takes a moment: call
     * off the main thread.
     */
    fun bounce(tailSeconds: Double = 8.0): ShortArray = lease.use(ShortArray(0)) { h -> nativeBounce(h, tailSeconds) }

    /** Playback level of a track's audio and of its notes (1 = as recorded). Live. */
    fun setTrackGain(track: Int, audioGain: Float, notesGain: Float) =
        lease.use(Unit) { h -> nativeSetTrackGain(h, track, audioGain, notesGain) }

    /** A track's effects (TrackFx.toEngine order). Live; also used by the export render. */
    fun setTrackFx(track: Int, values: FloatArray) = lease.use(Unit) { h -> nativeSetTrackFx(h, track, values) }

    /**
     * Notes as (start s, end s, MIDI pitch) triples. Overlapping notes (chords)
     * need a sampled instrument. Stops the transport.
     */
    fun setNotes(track: Int, notes: FloatArray, instrument: Int) {
        lease.use(false) { h -> nativeSetNotes(h, track, notes, instrument, false) }
    }
    /** As [setNotes], for background work: false (nothing changed) while a recording is accepted; see [loadDrumSample]. */
    fun setNotesInBackground(track: Int, notes: FloatArray, instrument: Int): Boolean =
        lease.use(false) { h -> nativeSetNotes(h, track, notes, instrument, true) }

    /** Like [setNotes] but while playing: the track switches to these notes and sound at once, no stop. */
    fun queueNotes(track: Int, notes: FloatArray, instrument: Int) = lease.use(Unit) { h -> nativeQueueNotes(h, track, notes, instrument) }

    /**
     * Removes the playback from the hum take on [rawTrack], puts the cleaned
     * audio on [cleanTrack] and finds the notes. Takes a few seconds: call off
     * the main thread. Meanwhile the engine refuses to start Record, Play and
     * the click. [HumAnalysisOutcome.Busy]: the transport was running, so
     * nothing was done (analysis never stops it); try again once it is idle.
     */
    fun analyzeHum(rawTrack: Int, cleanTrack: Int, cancelEcho: Boolean): HumAnalysisOutcome {
        val a = lease.use(null) { h -> nativeAnalyzeHum(h, rawTrack, cleanTrack, cancelEcho) }
            ?: return HumAnalysisOutcome.Busy // or the engine is gone (the app closed): nothing to show
        return parseHumAnalysis(a)?.let { HumAnalysisOutcome.Done(it) } ?: HumAnalysisOutcome.Failed
    }

    /**
     * The chords of [track] (the part that plays), one per beat from bar 1.
     * [drones]: open-string pitch classes of an open tuning. [examples]: what
     * the player taught it (ChordLearning.forDetector). Takes a second or
     * two: call off the main thread.
     */
    fun detectChords(track: Int, bpm: Int, beatsPerBar: Int, drones: IntArray, examples: FloatArray): DetectedChords? =
        ChordChart.parseNative(lease.use(FloatArray(0)) { h -> nativeDetectChords(h, track, bpm.toDouble(), beatsPerBar, drones, examples) })

    /**
     * Frees the native engine once every call already inside it has returned (an analysis can
     * take seconds); calls after this do nothing. Waits, so never on the main thread.
     */
    fun release() = lease.release()

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(h: Long)
    private external fun nativeStart(h: Long, withInput: Boolean, phoneEchoCancel: Boolean): Boolean
    private external fun nativeStop(h: Long)
    private external fun nativeHasInput(h: Long): Boolean
    private external fun nativeSetTempo(h: Long, bpm: Double)
    private external fun nativeSetBeatsPerBar(h: Long, beats: Int)
    private external fun nativeSetCountInBars(h: Long, bars: Int)
    private external fun nativeSetClickVolume(h: Long, volume: Float)
    private external fun nativeSetClickWhileRecording(h: Long, on: Boolean)
    private external fun nativeSetClickWhilePlaying(h: Long, on: Boolean)
    private external fun nativeSetInputGainDb(h: Long, db: Float)
    private external fun nativeStartRecording(
        h: Long, track: Int, userOffsetMs: Int, maxSeconds: Int, captureReference: Boolean, stopAtSongFrame: Long,
        songStartFrame: Long,
    ): Boolean
    private external fun nativeRepeatFrames(h: Long, track: Int, start: Long, end: Long, times: Int)
    private external fun nativeDeleteFrames(h: Long, track: Int, start: Long, end: Long)
    private external fun nativeSpliceTake(h: Long, track: Int, oldPath: String, startFrame: Long, keepUntil: Long, outPath: String): Boolean
    private external fun nativeJoinFiles(h: Long, oldPath: String, addedPath: String, startFrame: Long, keepUntil: Long, outPath: String): Int
    private external fun nativeSetPlayEnd(h: Long, track: Int, frames: Long)
    private external fun nativeFullLength(h: Long, track: Int): Long
    private external fun nativeStartPlayback(h: Long, fromFrame: Long): Boolean
    private external fun nativeStartClickOnly(h: Long): Boolean
    private external fun nativeStopTransport(h: Long)
    private external fun nativeGetStatus(h: Long, out: DoubleArray)
    private external fun nativeTrackLength(h: Long, track: Int): Long
    private external fun nativeTakeReplaced(h: Long, track: Int): Boolean
    private external fun nativeGetPeaks(h: Long, track: Int, framesPerBucket: Long, live: Boolean, out: FloatArray): Int
    private external fun nativeCommitTake(h: Long, track: Int, path: String): Boolean
    private external fun nativeSaveTake(h: Long, track: Int, path: String): Boolean
    private external fun nativeLoadWhole(h: Long, track: Int, path: String, reference: Boolean): Boolean
    private external fun nativeClearReference(h: Long, track: Int)
    private external fun nativeLoadTrack(h: Long, track: Int, path: String): Boolean
    private external fun nativeClearTrack(h: Long, track: Int)
    private external fun nativeSaveTrack(h: Long, track: Int, path: String): Boolean
    private external fun nativeSaveReference(h: Long, track: Int, path: String): Boolean
    private external fun nativeLoadReference(h: Long, track: Int, path: String): Boolean
    private external fun nativeLoadTrackChecked(h: Long, track: Int, path: String): Boolean
    private external fun nativeLoadReferenceChecked(h: Long, track: Int, path: String): Boolean
    private external fun nativeSetTrackMuted(h: Long, track: Int, audioMuted: Boolean, notesMuted: Boolean)
    private external fun nativeSetTrackGain(h: Long, track: Int, audioGain: Float, notesGain: Float)
    private external fun nativeSetTrackFx(h: Long, track: Int, values: FloatArray)
    private external fun nativeLoadDrumSample(h: Long, piece: Int, layer: Int, samples: FloatArray, background: Boolean): Boolean
    private external fun nativeSetDrumHits(h: Long, track: Int, hits: FloatArray, background: Boolean): Boolean
    private external fun nativeTapDrum(h: Long, piece: Int, velocity: Float)
    private external fun nativeTunerPitch(h: Long): Float
    private external fun nativeHeardSongSeconds(h: Long): Double
    private external fun nativeLoadInstrumentZone(h: Long, instrument: Int, layer: Int, root: Float, sourceRate: Int, samples: FloatArray)
    private external fun nativeSetNotes(h: Long, track: Int, notes: FloatArray, instrument: Int, background: Boolean): Boolean
    private external fun nativeQueueNotes(h: Long, track: Int, notes: FloatArray, instrument: Int)
    private external fun nativeDetectChords(
        h: Long, track: Int, bpm: Double, beatsPerBar: Int, drones: IntArray, examples: FloatArray,
    ): FloatArray
    private external fun nativeBounce(h: Long, tailSeconds: Double): ShortArray
    private external fun nativeAnalyzeHum(h: Long, rawTrack: Int, cleanTrack: Int, cancelEcho: Boolean): FloatArray?

    companion object {
        init {
            System.loadLibrary("riffley")
        }
    }
}
