package com.riffley.app.audio

import com.riffley.app.data.ChordChart
import com.riffley.app.data.DetectedChords
import com.riffley.app.data.HumNote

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
    private var handle: Long = nativeCreate()
    private val statusBuffer = DoubleArray(10)

    /** Opens the audio streams. [withInput] needs the RECORD_AUDIO permission. */
    /** [phoneEchoCancel] opens the mic in voice-call mode, which turns on the phone's own echo canceller. */
    fun start(withInput: Boolean, phoneEchoCancel: Boolean = false): Boolean =
        nativeStart(handle, withInput, phoneEchoCancel)
    fun stop() = nativeStop(handle)
    val hasInput: Boolean get() = nativeHasInput(handle)

    fun setTempo(bpm: Double) = nativeSetTempo(handle, bpm)
    fun setBeatsPerBar(beats: Int) = nativeSetBeatsPerBar(handle, beats)
    fun setCountInBars(bars: Int) = nativeSetCountInBars(handle, bars)
    fun setClickVolume(volume: Float) = nativeSetClickVolume(handle, volume)
    fun setClickWhileRecording(on: Boolean) = nativeSetClickWhileRecording(handle, on)
    fun setClickWhilePlaying(on: Boolean) = nativeSetClickWhilePlaying(handle, on)
    fun setInputGainDb(db: Float) = nativeSetInputGainDb(handle, db)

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
    ): Boolean = nativeStartRecording(handle, track, latencyOffsetMs, maxSeconds, captureReference, stopAtSongFrame, songStartFrame)
    fun startPlayback(fromFrame: Long = 0): Boolean = nativeStartPlayback(handle, fromFrame)
    fun startClickOnly(): Boolean = nativeStartClickOnly(handle)
    fun stopTransport() = nativeStopTransport(handle)

    fun status(): EngineStatus {
        nativeGetStatus(handle, statusBuffer)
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
    fun trackLengthFrames(track: Int): Long = nativeTrackLength(handle, track)

    /**
     * Whether the last recording on [track] really replaced its take: it got past the
     * count-in, however briefly. Asked of the engine itself, so it is right even if the
     * app never saw the Recording state between two status polls.
     */
    fun takeReplaced(track: Int): Boolean = nativeTakeReplaced(handle, track)
    /** Length of the whole recording, ignoring the trim. */
    fun fullLengthFrames(track: Int): Long = nativeFullLength(handle, track)
    /** Trim: play the take only up to [frames]; -1 plays all of it. */
    fun setPlayEnd(track: Int, frames: Long) = nativeSetPlayEnd(handle, track, frames)

    /** Waveform peaks, one per [framesPerBucket] frames. Returns the number of filled values. */
    fun peaks(track: Int, framesPerBucket: Long, live: Boolean, out: FloatArray): Int =
        nativeGetPeaks(handle, track, framesPerBucket, live, out)

    /**
     * After a recording: trims latency and frees memory, then saves the take as a WAV file, but only if the
     * recording really replaced it ([takeReplaced]). A cancelled one writes nothing and returns true.
     * False only when a new take couldn't be written (the file is then as it was).
     */
    fun commitTake(track: Int, path: String): Boolean = nativeCommitTake(handle, track, path)
    /**
     * Writes the take the engine holds on [track] to [path], replaced just now or not: the retry of a
     * save that failed. True only if all of it was written (an empty take is never written).
     */
    fun saveTake(track: Int, path: String): Boolean = nativeSaveTake(handle, track, path)
    /**
     * Loads [path] onto [track] (as its reference with [reference]) only if all of it can be read;
     * otherwise the engine keeps what it holds. For discarding an unsaved take.
     */
    fun loadWhole(track: Int, path: String, reference: Boolean = false): Boolean = nativeLoadWhole(handle, track, path, reference)
    /** Drops what played under the hum on [track]; its take stays. */
    fun clearReference(track: Int) = nativeClearReference(handle, track)
    fun loadTrack(track: Int, path: String): Boolean = nativeLoadTrack(handle, track, path)
    /** Plays song frames [start, end) of a track [times] times in a row; later audio moves on. Stops the transport. */
    fun repeatFrames(track: Int, start: Long, end: Long, times: Int) = nativeRepeatFrames(handle, track, start, end, times)
    /** Takes song frames [start, end) out of a track; later audio moves earlier. Stops the transport. */
    fun deleteFrames(track: Int, start: Long, end: Long) = nativeDeleteFrames(handle, track, start, end)
    /** After a take that continued the song: the old take ([oldPath]) up to [startFrame], then the new one. Saves to [outPath]. */
    fun spliceTake(track: Int, oldPath: String, startFrame: Long, outPath: String): Boolean =
        nativeSpliceTake(handle, track, oldPath, startFrame, outPath)
    fun clearTrack(track: Int) = nativeClearTrack(handle, track)
    fun saveTrack(track: Int, path: String): Boolean = nativeSaveTrack(handle, track, path)
    fun saveReference(track: Int, path: String): Boolean = nativeSaveReference(handle, track, path)
    fun loadReference(track: Int, path: String): Boolean = nativeLoadReference(handle, track, path)

    /**
     * Like [loadTrack] (a damaged file is loaded as far as it goes, so it can still be opened), but true only
     * if the whole file was there. For putting a saved take back, where a part is not good enough.
     */
    fun loadTrackChecked(track: Int, path: String): Boolean = nativeLoadTrackChecked(handle, track, path)
    /** As [loadTrackChecked], for what played while a hum was recorded. */
    fun loadReferenceChecked(track: Int, path: String): Boolean = nativeLoadReferenceChecked(handle, track, path)
    fun setTrackMuted(track: Int, audioMuted: Boolean, notesMuted: Boolean) =
        nativeSetTrackMuted(handle, track, audioMuted, notesMuted)
    /** One velocity layer (0 = softest) of a drum piece, mono at 48 kHz. Stops the transport. */
    /** One recorded note of a sampled instrument (engine index 3+). Safe while playing. */
    fun loadInstrumentZone(instrument: Int, layer: Int, root: Float, sourceRate: Int, samples: FloatArray) =
        nativeLoadInstrumentZone(handle, instrument, layer, root, sourceRate, samples)

    fun loadDrumSample(piece: Int, layer: Int, samples: FloatArray) = nativeLoadDrumSample(handle, piece, layer, samples)
    /** Drum hits as (seconds, piece, velocity 0..1) triples. Stops the transport. */
    fun setDrumHits(track: Int, hits: FloatArray) = nativeSetDrumHits(handle, track, hits)
    /** The pitch the mic hears now in Hz, 0 when there is none (tuner). */
    fun tunerPitch(): Float = nativeTunerPitch(handle)
    /** Plays a drum now (tap pads), even when stopped. */
    fun tapDrum(piece: Int, velocity: Float) = nativeTapDrum(handle, piece, velocity)
    /** Where in the song the listener is right now, in seconds. */
    fun heardSongSeconds(): Double = nativeHeardSongSeconds(handle)

    /**
     * The whole song mixed down for export, as Play sounds without the click
     * (mute, solo and volumes apply), plus [tailSeconds] for the last notes to
     * ring. Interleaved stereo 16-bit at the engine's sample rate; empty when
     * there is nothing to play. Stops the transport and takes a moment: call
     * off the main thread.
     */
    fun bounce(tailSeconds: Double = 8.0): ShortArray = nativeBounce(handle, tailSeconds)

    /** Playback level of a track's audio and of its notes (1 = as recorded). Live. */
    fun setTrackGain(track: Int, audioGain: Float, notesGain: Float) =
        nativeSetTrackGain(handle, track, audioGain, notesGain)

    /** A track's effects (TrackFx.toEngine order). Live; also used by the export render. */
    fun setTrackFx(track: Int, values: FloatArray) = nativeSetTrackFx(handle, track, values)

    /**
     * Notes as (start s, end s, MIDI pitch) triples. Overlapping notes (chords)
     * need a sampled instrument. Stops the transport.
     */
    fun setNotes(track: Int, notes: FloatArray, instrument: Int) = nativeSetNotes(handle, track, notes, instrument)

    /** Like [setNotes] but while playing: the track switches to these notes and sound at once, no stop. */
    fun queueNotes(track: Int, notes: FloatArray, instrument: Int) = nativeQueueNotes(handle, track, notes, instrument)

    /**
     * Removes the playback from the hum take on [rawTrack], puts the cleaned
     * audio on [cleanTrack] and finds the notes. Takes a few seconds: call off
     * the main thread.
     */
    fun analyzeHum(rawTrack: Int, cleanTrack: Int, cancelEcho: Boolean): HumAnalysis? {
        val a = nativeAnalyzeHum(handle, rawTrack, cleanTrack, cancelEcho)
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

    /**
     * The chords of [track] (the part that plays), one per beat from bar 1.
     * [drones]: open-string pitch classes of an open tuning. [examples]: what
     * the player taught it (ChordLearning.forDetector). Takes a second or
     * two: call off the main thread.
     */
    fun detectChords(track: Int, bpm: Int, beatsPerBar: Int, drones: IntArray, examples: FloatArray): DetectedChords? =
        ChordChart.parseNative(nativeDetectChords(handle, track, bpm.toDouble(), beatsPerBar, drones, examples))

    fun release() {
        if (handle != 0L) {
            nativeDestroy(handle)
            handle = 0L
        }
    }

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
    private external fun nativeSpliceTake(h: Long, track: Int, oldPath: String, startFrame: Long, outPath: String): Boolean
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
    private external fun nativeLoadDrumSample(h: Long, piece: Int, layer: Int, samples: FloatArray)
    private external fun nativeSetDrumHits(h: Long, track: Int, hits: FloatArray)
    private external fun nativeTapDrum(h: Long, piece: Int, velocity: Float)
    private external fun nativeTunerPitch(h: Long): Float
    private external fun nativeHeardSongSeconds(h: Long): Double
    private external fun nativeLoadInstrumentZone(h: Long, instrument: Int, layer: Int, root: Float, sourceRate: Int, samples: FloatArray)
    private external fun nativeSetNotes(h: Long, track: Int, notes: FloatArray, instrument: Int)
    private external fun nativeQueueNotes(h: Long, track: Int, notes: FloatArray, instrument: Int)
    private external fun nativeDetectChords(
        h: Long, track: Int, bpm: Double, beatsPerBar: Int, drones: IntArray, examples: FloatArray,
    ): FloatArray
    private external fun nativeBounce(h: Long, tailSeconds: Double): ShortArray
    private external fun nativeAnalyzeHum(h: Long, rawTrack: Int, cleanTrack: Int, cancelEcho: Boolean): FloatArray

    companion object {
        init {
            System.loadLibrary("riffley")
        }
    }
}
