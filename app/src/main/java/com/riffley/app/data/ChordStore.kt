package com.riffley.app.data

import android.content.Context
import java.io.File

/**
 * Where the learning lives on the phone: one labelled take per idea (its
 * latest corrected chart) in the app's private files. Also keeps a copy of
 * each corrected take (audio + both charts) where a computer can read it over
 * USB (Android/data/com.riffley.app/files/chord-takes), as a test set for
 * tools/chords/score_takes.py.
 */
class ChordLearningStore(private val context: Context) {
    private val dir get() = File(context.filesDir, "chord-learning").apply { mkdirs() }

    fun save(ideaId: String, take: LabelledTake) {
        File(dir, "$ideaId.txt").writeText(ChordLearning.encode(take))
        val all = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        all.drop(ChordLearning.MAX_TAKES).forEach { it.delete() }
    }

    fun forget(ideaId: String) {
        File(dir, "$ideaId.txt").delete()
    }

    fun all(): List<LabelledTake> =
        dir.listFiles()?.mapNotNull { runCatching { ChordLearning.decode(it.readText()) }.getOrNull() } ?: emptyList()

    /** How many beats the player has taught it. */
    fun beatCount(): Int = all().sumOf { it.beats.size }

    /** Forget everything learned (the test-set copies stay). */
    fun reset() {
        dir.deleteRecursively()
    }

    /** Copies a corrected take for the test set: take.wav, detected.txt, corrected.txt, meta.txt. */
    fun exportTestTake(
        ideaId: String, detectedAt: Long, take: File, trimFrames: Long,
        detected: ChordChart?, corrected: ChordChart, bpm: Int, settings: SongSettings,
    ) {
        val root = context.getExternalFilesDir("chord-takes") ?: return
        val folder = File(root, "$ideaId-$detectedAt").apply { mkdirs() }
        val wav = File(folder, "take.wav")
        if (!wav.exists() && take.exists()) take.copyTo(wav)
        detected?.let { File(folder, "detected.txt").writeText(ChordChart.encode(it)) }
        File(folder, "corrected.txt").writeText(ChordChart.encode(corrected))
        File(folder, "meta.txt").writeText(
            "bpm $bpm\nbeatsPerBar ${settings.beatsPerBar}\ntrimFrames $trimFrames\n" +
                "tuning ${settings.tuning.name}\ndetune ${settings.detune}\ncapo ${settings.capo}\n",
        )
    }
}

/** The open idea's chord chart, the detector's own version of it, and the bass it wrote. */
class ChordStore(context: Context, songId: String) {
    private val dir = File(context.filesDir, "songs/$songId").apply { mkdirs() }
    private val chartFile = File(dir, "chords.txt")
    private val detectedFile = File(dir, "chords_detected.txt")
    private val chromaFile = File(dir, "chords_chroma.txt")
    private val metaFile = File(dir, "chords_meta.txt")

    fun loadChart(): ChordChart? = chartFile.takeIf { it.exists() }?.let { ChordChart.decode(it.readText()) }
    fun saveChart(c: ChordChart?) = if (c == null) chartFile.delete().let {} else chartFile.writeText(ChordChart.encode(c))

    fun loadDetected(): ChordChart? = detectedFile.takeIf { it.exists() }?.let { ChordChart.decode(it.readText()) }
    fun saveDetected(c: ChordChart?) = if (c == null) detectedFile.delete().let {} else detectedFile.writeText(ChordChart.encode(c))

    fun loadChroma(): List<FloatArray> = chromaFile.takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() }
        ?.map { l -> l.trim().split(" ").map { it.toFloatOrNull() ?: 0f }.toFloatArray() } ?: emptyList()
    fun saveChroma(c: List<FloatArray>) =
        chromaFile.writeText(c.joinToString("\n") { x -> x.joinToString(" ") { "%.4f".format(java.util.Locale.ROOT, it) } })

    /** Bass track index (-1 none), style, when the chart was detected, and the bass notes last written. */
    data class Meta(val bassPart: Int = -1, val style: BassStyle = BassStyle.RootFifth, val detectedAt: Long = 0L, val written: List<PlayedNote> = emptyList())

    fun loadMeta(): Meta {
        if (!metaFile.exists()) return Meta()
        val lines = metaFile.readLines()
        val head = lines.firstOrNull()?.split(" ") ?: return Meta()
        val notes = lines.drop(1).mapNotNull { l ->
            val p = l.split(" ")
            if (p.size != 3) null else PlayedNote(p[0].toDoubleOrNull() ?: return@mapNotNull null, p[1].toDoubleOrNull() ?: return@mapNotNull null, p[2].toIntOrNull() ?: return@mapNotNull null)
        }
        return Meta(
            bassPart = head.getOrNull(0)?.toIntOrNull() ?: -1,
            style = BassStyle.entries.firstOrNull { it.name == head.getOrNull(1) } ?: BassStyle.RootFifth,
            detectedAt = head.getOrNull(2)?.toLongOrNull() ?: 0L,
            written = notes,
        )
    }

    fun saveMeta(m: Meta) = metaFile.writeText(
        "${m.bassPart} ${m.style.name} ${m.detectedAt}\n" + m.written.joinToString("\n") { "${it.start} ${it.end} ${it.midi}" },
    )
}
