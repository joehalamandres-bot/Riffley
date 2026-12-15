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
    /**
     * This track's own id, new for every track made (0 = not given one yet).
     * Slots are reused, so links to a track (the written bass) check this too.
     */
    val partId: Long = 0L,
    /** Key and scale follow the key heard in the guitar's chords, until one is picked by hand. */
    val keyFromChords: Boolean = true,
)

/**
 * Saves one instrument track's settings, hum analysis and notes next to the
 * song's track files. Part 0 uses the names the single melody track had.
 */
class HumStore(context: Context, songId: String = "current", part: Int = 0) {
    private val suffix = if (part == 0) "" else "_p$part"
    private val prefs = context.getSharedPreferences(prefsName(songId, part), Context.MODE_PRIVATE)
    private val file = File(context.filesDir, "songs/$songId/hum$suffix.txt")
    private val notesFile = File(context.filesDir, "songs/$songId/notes$suffix.txt")
    private val baseFile = File(context.filesDir, "songs/$songId/notes_base$suffix.txt")

    companion object {
        fun prefsName(songId: String, part: Int) = if (part == 0) "hum_$songId" else "hum_${songId}_p$part"
    }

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
        partId = prefs.getLong("partId", 0L),
        keyFromChords = prefs.getBoolean("keyFromChords", true),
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
            .remove("phoneEchoCancel")  // voice-call mic mode is gone: guitar removal is automatic
            .putLong("partId", s.partId)
            .putBoolean("keyFromChords", s.keyFromChords)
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

    /** Where hand-edited notes are saved (for backups). Absent when the notes are as made from the hum. */
    fun notesFile(): File = notesFile

    /**
     * Saves hand-edited notes, one "start end midi" line each, plus the velocity
     * when it was set by hand; null forgets them.
     */
    fun saveNotes(notes: List<PlayedNote>?) {
        baseFile.delete() // new notes are their own base until the key next changes
        if (notes == null) {
            notesFile.delete()
            return
        }
        notesFile.parentFile?.mkdirs()
        notesFile.writeText(
            notes.joinToString("") {
                if (it.velocity == PlayedNote.DEFAULT_VELOCITY) "${it.start} ${it.end} ${it.midi}\n"
                else "${it.start} ${it.end} ${it.midi} ${it.velocity}\n"
            },
        )
    }

    /** Where the notes' key base is saved (for backups). Absent until a key change has moved edited notes. */
    fun keyBaseFile(): File = baseFile

    /** The notes as last edited and their key, so key changes never drift; saved after [saveNotes]. */
    fun saveKeyBase(base: KeyBase?) {
        if (base == null) {
            baseFile.delete()
            return
        }
        baseFile.parentFile?.mkdirs()
        baseFile.writeText(base.encode())
    }

    fun loadKeyBase(): KeyBase? = if (baseFile.exists()) runCatching { KeyBase.decode(baseFile.readText()) }.getOrNull() else null

    /** Hand-edited notes, or null when there are none (use the notes made from the hum). */
    fun loadNotes(): List<PlayedNote>? = runCatching {
        if (!notesFile.exists()) return null
        notesFile.readLines().filter { it.isNotBlank() }.map { line ->
            val p = line.split(' ')
            PlayedNote(
                p[0].toDouble(), p[1].toDouble(), p[2].toInt(),
                p.getOrNull(3)?.toFloatOrNull() ?: PlayedNote.DEFAULT_VELOCITY,
            )
        }
    }.getOrNull()

    fun clear() {
        file.delete()
        notesFile.delete()
        baseFile.delete()
    }
}
