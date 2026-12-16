package com.riffley.app.data

import android.content.Context
import java.io.File

/** Tempo, metre and click settings of a song. */
data class SongSettings(
    val bpm: Int = 90,
    val beatsPerBar: Int = 4,
    val countInBars: Int = 1,
    val clickVolume: Float = 0.8f,
    /** Off by default: without headphones the phone mic would record the click. */
    val clickWhileRecording: Boolean = false,
    val clickWhilePlaying: Boolean = true,
    /** Manual nudge on top of the measured latency, in ms. Positive moves the take earlier. */
    val latencyOffsetMs: Int = 0,
    /** Mic boost in dB. The raw (unprocessed) mic input is quiet on most phones. */
    val micGainDb: Int = 12,
    /** Stop recording by itself after this many bars; 0 = record until Stop. */
    val recordBars: Int = 0,
    /** How the guitar is tuned (the tuner and chord detection follow it). */
    val tuning: GuitarTuning = GuitarTuning.Standard,
    /** Whole guitar tuned down (negative) or up, in semitones. */
    val detune: Int = 0,
    /** Capo fret; 0 = none. The chord chart can show the shapes played. */
    val capo: Int = 0,
)

/**
 * Stores the current song on the phone: its settings and one WAV file per
 * track. Step 1 has a single song; a song list can be built on this later.
 */
class SongStore(context: Context, songId: String = "current") {
    private val prefs = context.getSharedPreferences("song_$songId", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "songs/$songId").apply { mkdirs() }

    fun trackFile(track: Int): File = File(dir, "track${track + 1}.wav")
    /** The previous take of [track], kept so a delete or a new take can be undone. */
    fun backupFile(track: Int): File = File(dir, "track${track + 1}_previous.wav")
    fun backupTrimEnd(track: Int): Long = prefs.getLong("backupTrimEnd$track", -1L)
    /** True only if it reached storage (a failed write must not pass for a saved one). */
    fun saveBackupTrimEnd(track: Int, frames: Long): Boolean = prefs.edit().putLong("backupTrimEnd$track", frames).commit()

    /** What was playing while [track] was recorded. */
    fun referenceFile(track: Int): File = File(dir, "track${track + 1}_playback.wav")

    /** Where a track's take is cut, in frames; -1 when it plays in full. */
    fun trimEnd(track: Int): Long = prefs.getLong("trimEnd$track", -1L)
    /** True only if it reached storage (a failed write must not pass for a saved one). */
    fun saveTrimEnd(track: Int, frames: Long): Boolean = prefs.edit().putLong("trimEnd$track", frames).commit()

    /** The groove on the drum track (its id in the library), -1 for none. */
    fun grooveId(): Int = prefs.getInt("grooveId", -1)
    fun saveGrooveId(id: Int) = prefs.edit().putInt("grooveId", id).apply()

    fun loadMix(): Mix = Mix(
        Lane.all.associateWith { LaneMix(
                muted = prefs.getBoolean("mute_${it.key}", false),
                soloed = prefs.getBoolean("solo_${it.key}", false),
                volume = prefs.getFloat("volume_${it.key}", 1f),
            ) },
    )

    fun saveMix(mix: Mix) {
        val e = prefs.edit()
        for (lane in Lane.all) {
            e.putBoolean("mute_${lane.key}", mix[lane].muted).putBoolean("solo_${lane.key}", mix[lane].soloed)
                .putFloat("volume_${lane.key}", mix[lane].volume)
        }
        e.apply()
    }

    /** Each lane's sound; lanes never changed are left out (they use the defaults). */
    fun loadEffects(): Effects = Effects.decode(prefs.getString("effects", null))
    fun saveEffects(fx: Effects) = prefs.edit().putString("effects", fx.encode()).apply()

    fun load(): SongSettings = SongSettings(
        bpm = prefs.getInt("bpm", 90),
        beatsPerBar = prefs.getInt("beatsPerBar", 4),
        countInBars = prefs.getInt("countInBars", 1),
        clickVolume = prefs.getFloat("clickVolume", 0.8f),
        clickWhileRecording = prefs.getBoolean("clickWhileRecording", false),
        clickWhilePlaying = prefs.getBoolean("clickWhilePlaying", true),
        latencyOffsetMs = prefs.getInt("latencyOffsetMs", 0),
        micGainDb = prefs.getInt("micGainDb", 12),
        recordBars = prefs.getInt("recordBars", 0),
        tuning = GuitarTuning.fromName(prefs.getString("tuning", null)),
        detune = prefs.getInt("detune", 0),
        capo = prefs.getInt("capo", 0),
    )

    fun save(s: SongSettings) {
        prefs.edit()
            .putInt("bpm", s.bpm)
            .putInt("beatsPerBar", s.beatsPerBar)
            .putInt("countInBars", s.countInBars)
            .putFloat("clickVolume", s.clickVolume)
            .putBoolean("clickWhileRecording", s.clickWhileRecording)
            .putBoolean("clickWhilePlaying", s.clickWhilePlaying)
            .putInt("latencyOffsetMs", s.latencyOffsetMs)
            .putInt("micGainDb", s.micGainDb)
            .putInt("recordBars", s.recordBars)
            .putString("tuning", s.tuning.name)
            .putInt("detune", s.detune)
            .putInt("capo", s.capo)
            .apply()
    }
}
