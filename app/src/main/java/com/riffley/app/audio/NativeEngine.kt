package com.riffley.app.audio

/** Transport states, matching riffley::TransportState in the native engine. */
enum class Transport { Idle, ClickOnly, CountIn, Recording, Playing;

    companion object {
        fun fromNative(value: Int): Transport = entries.getOrElse(value) { Idle }
    }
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
    private var handle: Long = nativeCreate()
    private val statusBuffer = DoubleArray(10)

    /** Opens the audio streams. [withInput] needs the RECORD_AUDIO permission. */
    fun start(withInput: Boolean): Boolean = nativeStart(handle, withInput)
    fun stop() = nativeStop(handle)
    val hasInput: Boolean get() = nativeHasInput(handle)

    fun setTempo(bpm: Double) = nativeSetTempo(handle, bpm)
    fun setBeatsPerBar(beats: Int) = nativeSetBeatsPerBar(handle, beats)
    fun setCountInBars(bars: Int) = nativeSetCountInBars(handle, bars)
    fun setClickVolume(volume: Float) = nativeSetClickVolume(handle, volume)
    fun setClickWhileRecording(on: Boolean) = nativeSetClickWhileRecording(handle, on)
    fun setClickWhilePlaying(on: Boolean) = nativeSetClickWhilePlaying(handle, on)
    fun setInputGainDb(db: Float) = nativeSetInputGainDb(handle, db)

    fun startRecording(track: Int, latencyOffsetMs: Int, maxSeconds: Int): Boolean =
        nativeStartRecording(handle, track, latencyOffsetMs, maxSeconds)
    fun startPlayback(): Boolean = nativeStartPlayback(handle)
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

    fun trackLengthFrames(track: Int): Long = nativeTrackLength(handle, track)

    /** Waveform peaks, one per [framesPerBucket] frames. Returns the number of filled values. */
    fun peaks(track: Int, framesPerBucket: Long, live: Boolean, out: FloatArray): Int =
        nativeGetPeaks(handle, track, framesPerBucket, live, out)

    /** After a recording: trims latency, frees memory and saves the take as a WAV file. */
    fun commitTake(track: Int, path: String): Boolean = nativeCommitTake(handle, track, path)
    fun loadTrack(track: Int, path: String): Boolean = nativeLoadTrack(handle, track, path)
    fun clearTrack(track: Int) = nativeClearTrack(handle, track)

    fun release() {
        if (handle != 0L) {
            nativeDestroy(handle)
            handle = 0L
        }
    }

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(h: Long)
    private external fun nativeStart(h: Long, withInput: Boolean): Boolean
    private external fun nativeStop(h: Long)
    private external fun nativeHasInput(h: Long): Boolean
    private external fun nativeSetTempo(h: Long, bpm: Double)
    private external fun nativeSetBeatsPerBar(h: Long, beats: Int)
    private external fun nativeSetCountInBars(h: Long, bars: Int)
    private external fun nativeSetClickVolume(h: Long, volume: Float)
    private external fun nativeSetClickWhileRecording(h: Long, on: Boolean)
    private external fun nativeSetClickWhilePlaying(h: Long, on: Boolean)
    private external fun nativeSetInputGainDb(h: Long, db: Float)
    private external fun nativeStartRecording(h: Long, track: Int, userOffsetMs: Int, maxSeconds: Int): Boolean
    private external fun nativeStartPlayback(h: Long): Boolean
    private external fun nativeStartClickOnly(h: Long): Boolean
    private external fun nativeStopTransport(h: Long)
    private external fun nativeGetStatus(h: Long, out: DoubleArray)
    private external fun nativeTrackLength(h: Long, track: Int): Long
    private external fun nativeGetPeaks(h: Long, track: Int, framesPerBucket: Long, live: Boolean, out: FloatArray): Int
    private external fun nativeCommitTake(h: Long, track: Int, path: String): Boolean
    private external fun nativeLoadTrack(h: Long, track: Int, path: String): Boolean
    private external fun nativeClearTrack(h: Long, track: Int)

    companion object {
        init {
            System.loadLibrary("riffley")
        }
    }
}
