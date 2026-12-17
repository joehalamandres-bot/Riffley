package com.riffley.app.data

import com.riffley.app.audio.HumAnalysis
import java.io.File
import java.io.IOException

/**
 * An instrument track's two text files: the hum analysis and the hand-edited notes. Saved with
 * [SafeFiles.writeTextAtomically], so a full phone or a killed app leaves the previous contents
 * (never half a file). Names and formats are those of [HumStore], which keeps the settings.
 */
class HumTextFiles(private val file: File, private val notesFile: File) {
    /** Where the analysis is saved (for backups). */
    fun analysisFile(): File = file

    /** Plain text: a header line, one line per note, then the pitch track. */
    fun saveAnalysis(a: HumAnalysis) {
        val sb = StringBuilder()
        sb.append("${a.frameSeconds} ${a.echoReductionDb} ${a.delayMs} ${if (a.echoCancelled) 1 else 0} ${a.notes.size}\n")
        for (n in a.notes) sb.append("${n.start} ${n.end} ${n.pitch}\n")
        sb.append(a.pitchTrack.joinToString(" ")).append('\n')
        file.parentFile?.mkdirs()
        SafeFiles.writeTextAtomically(file, sb.toString())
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
        if (notes == null) {
            notesFile.delete()
            return
        }
        notesFile.parentFile?.mkdirs()
        SafeFiles.writeTextAtomically(
            notesFile,
            notes.joinToString("") {
                if (it.velocity == PlayedNote.DEFAULT_VELOCITY) "${it.start} ${it.end} ${it.midi}\n"
                else "${it.start} ${it.end} ${it.midi} ${it.velocity}\n"
            },
        )
    }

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

    /** Deletes both files; throws if one is still there (so a delete is never reported done when it isn't). */
    fun clear() {
        val left = listOf(file, notesFile).filter { it.exists() && !it.delete() && it.exists() }
        if (left.isNotEmpty()) throw IOException("Couldn't remove ${left.joinToString { it.name }}")
    }
}
