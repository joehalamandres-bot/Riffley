package com.riffley.app.data

import android.content.Context
import com.riffley.app.audio.HumAnalysis
import java.io.File

/** Settings of the hum test, saved with the song. */
data class HumSettings(
    val keyRoot: Int = 0,
    val scale: Scale = Scale.Major,
    val quantizeBeats: Double = 0.5,
    val octaveShift: Int = 0,
    val sound: Sound = Sound.Piano,
    /** Chords toggle (piano, strings): each note becomes a chord in the key. */
    val chords: Boolean = false,
    val chordShape: ChordShape = ChordShape.OnTop,
    /** Test only: also play the cleaned hum, or what the mic heard, under the notes. */
    val hearCleanHum: Boolean = false,
    val hearRawHum: Boolean = false,
    /** Remove the playback from the mic with Riffley's own echo canceller. */
    val removeEcho: Boolean = true,
    /** Record the hum in voice-call mode, which turns on the phone's own echo canceller. */
    val phoneEchoCancel: Boolean = false,
)

/** Saves hum settings and the last analysis next to the song's track files. */
class HumStore(context: Context, songId: String = "current") {
    private val prefs = context.getSharedPreferences("hum_$songId", Context.MODE_PRIVATE)
    private val file = File(context.filesDir, "songs/$songId/hum.txt")

    fun loadSettings() = HumSettings(
        keyRoot = prefs.getInt("keyRoot", 0),
        scale = Scale.entries.getOrElse(prefs.getInt("scale", 0)) { Scale.Major },
        quantizeBeats = prefs.getFloat("quantize", 0.5f).toDouble(),
        octaveShift = prefs.getInt("octave", 0),
        sound = if (prefs.contains("sound")) Sound.entries.getOrElse(prefs.getInt("sound", 0)) { Sound.Piano }
            else Sound.fromEngineIndex(prefs.getInt("instrument", 3)),
        chords = prefs.getBoolean("chords", false),
        chordShape = ChordShape.entries.getOrElse(prefs.getInt("chordShape", 0)) { ChordShape.OnTop },
        // The listen-under-the-notes test aids and the echo-removal switch are
        // no longer in the UI: always load them as off, off, on (an old test
        // setting must not stay stuck).
        hearCleanHum = false,
        hearRawHum = false,
        removeEcho = true,
        phoneEchoCancel = prefs.getBoolean("phoneEchoCancel", false),
    )

    fun saveSettings(s: HumSettings) {
        prefs.edit()
            .putInt("keyRoot", s.keyRoot)
            .putInt("scale", s.scale.ordinal)
            .putFloat("quantize", s.quantizeBeats.toFloat())
            .putInt("octave", s.octaveShift)
            .putInt("sound", s.sound.ordinal)
            .putBoolean("chords", s.chords)
            .putInt("chordShape", s.chordShape.ordinal)
            .putBoolean("hearCleanHum", s.hearCleanHum)
            .putBoolean("hearRawHum", s.hearRawHum)
            .putBoolean("removeEcho", s.removeEcho)
            .putBoolean("phoneEchoCancel", s.phoneEchoCancel)
            .apply()
    }

    /** Where the analysis is saved (for backups). */
    fun analysisFile(): File = file

    /** Plain text: a header line, one line per note, then the pitch track. */
    fun saveAnalysis(a: HumAnalysis) {
        val sb = StringBuilder()
        sb.append("${a.frameSeconds} ${a.echoReductionDb} ${a.delayMs} ${if (a.echoCancelled) 1 else 0} ${a.notes.size}\n")
        for (n in a.notes) sb.append("${n.start} ${n.end} ${n.pitch}\n")
        sb.append(a.pitchTrack.joinToString(" ")).append('\n')
        file.parentFile?.mkdirs()
        file.writeText(sb.toString())
    }

    fun loadAnalysis(): HumAnalysis? = runCatching {
        if (!file.exists()) return null
        val lines = file.readLines()
        val h = lines[0].split(' ')
        val count = h[4].toInt()
        val notes = (1..count).map { i ->
            val p = lines[i].split(' ')
            HumNote(p[0].toDouble(), p[1].toDouble(), p[2].toFloat())
        }
        val track = lines.getOrNull(count + 1)?.split(' ')?.filter { it.isNotBlank() }?.map { it.toFloat() } ?: emptyList()
        HumAnalysis(notes, h[0].toDouble(), track.toFloatArray(), h[1].toFloat(), h[2].toFloat(), h[3] == "1")
    }.getOrNull()

    fun clear() {
        file.delete()
    }
}
