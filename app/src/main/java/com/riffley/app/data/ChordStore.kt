package com.riffley.app.data

import android.content.Context
import java.io.File

/**
 * Where the learning lives on the phone: one labelled take per idea (its
 * latest corrected chart) in the app's private files. Labels are chroma
 * numbers per beat, not audio.
 *
 * Test copies (off unless switched on, for measuring the detector): each
 * corrected take's audio, cut where the take is cut, and both charts, where a
 * computer can read them over USB (Android/data/com.riffley.app/files/
 * chord-takes), for tools/chords/score_takes.py. Forgetting what was learned
 * and deleting test copies are separate; deleting an idea deletes its test
 * copies.
 */
class ChordLearningStore(
    private val learnDir: File,
    /** Where test copies go (the app's external files), null if there is none. */
    private val testRootDir: () -> File?,
    /** Present while test copies are switched on. */
    private val collectFlag: File,
) {
    constructor(context: Context) : this(
        File(context.filesDir, "chord-learning"),
        { context.getExternalFilesDir("chord-takes") },
        File(context.filesDir, "chord-test-copies-on"),
    )

    private val dir get() = learnDir.apply { mkdirs() }
    private val testRoot: File? get() = testRootDir()

    /** Learning key for one detected take of an idea. */
    fun key(ideaId: String, detectedAt: Long) = "$ideaId-$detectedAt"

    fun save(key: String, take: LabelledTake) {
        if (take.beats.isEmpty()) {
            // Nothing the player said is left (e.g. the fix was undone): drop the old labels.
            forget(key)
            return
        }
        File(dir, "$key.txt").writeText(ChordLearning.encode(take))
        val all = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        all.drop(ChordLearning.MAX_TAKES).forEach { it.delete() }
    }

    fun forget(key: String) {
        File(dir, "$key.txt").delete()
    }

    fun all(): List<LabelledTake> =
        dir.listFiles()?.mapNotNull { runCatching { ChordLearning.decode(it.readText()) }.getOrNull() } ?: emptyList()

    /** How many beats the player has taught it. */
    fun beatCount(): Int = all().sumOf { it.beats.size }

    /** Forget everything learned. Test copies are not touched (see [deleteTestTakes]). */
    fun reset() {
        dir.deleteRecursively()
    }

    /** Keep test copies of corrected takes. Off unless switched on. */
    var collectTestTakes: Boolean
        get() = collectFlag.exists()
        set(on) {
            if (on) collectFlag.apply { parentFile?.mkdirs() }.writeText("on") else collectFlag.delete()
        }

    /** How many test copies are kept. */
    fun testTakeCount(): Int = testRoot?.listFiles()?.count { it.isDirectory } ?: 0

    /** Deletes every test copy (audio and charts). */
    fun deleteTestTakes() {
        testRoot?.listFiles()?.forEach { it.deleteRecursively() }
    }

    /** Deletes an idea's test copies and what was learned from it. */
    fun forgetIdea(ideaId: String) {
        testRoot?.listFiles()?.filter { it.name.startsWith("$ideaId-") }?.forEach { it.deleteRecursively() }
        dir.listFiles()?.filter { it.name.startsWith("$ideaId-") }?.forEach { it.delete() }
    }

    /**
     * Copies a corrected take for the test set, only when [collectTestTakes]
     * is on: take.wav (cut at [trimFrames], -1 = not cut), detected.txt,
     * corrected.txt, meta.txt. The audio is copied once per detected take.
     */
    fun exportTestTake(
        ideaId: String, detectedAt: Long, take: File, trimFrames: Long,
        detected: ChordChart?, corrected: ChordChart, bpm: Int, settings: SongSettings,
    ) {
        if (!collectTestTakes) return
        val root = testRoot ?: return
        val folder = File(root, key(ideaId, detectedAt)).apply { mkdirs() }
        val wav = File(folder, "take.wav")
        if (!wav.exists() && take.exists()) WavTrim.copy(take, wav, trimFrames)
        detected?.let { File(folder, "detected.txt").writeText(ChordChart.encode(it)) }
        File(folder, "corrected.txt").writeText(ChordChart.encode(corrected))
        File(folder, "meta.txt").writeText(
            "bpm $bpm\nbeatsPerBar ${settings.beatsPerBar}\ntrimFrames $trimFrames\n" +
                "tuning ${settings.tuning.name}\ndetune ${settings.detune}\ncapo ${settings.capo}\n",
        )
    }
}

/**
 * The open idea's chord chart, the detector's own version of it, and the bass it wrote. Each is a text
 * file saved by staged replacement ([SafeFiles.writeTextAtomically]): a full phone or a killed app leaves
 * the previous contents, never half a file.
 */
class ChordStore(private val dir: File) {
    constructor(context: Context, songId: String) : this(File(context.filesDir, "songs/$songId").apply { mkdirs() })

    private val chartFile = File(dir, "chords.txt")
    private val detectedFile = File(dir, "chords_detected.txt")
    private val chromaFile = File(dir, "chords_chroma.txt")
    private val metaFile = File(dir, "chords_meta.txt")

    /** Every file the chord chart, what it was learned from and the bass memory live in (what a backup holds). */
    fun files(): List<File> = listOf(chartFile, detectedFile, chromaFile, metaFile)

    fun loadChart(): ChordChart? = chartFile.takeIf { it.exists() }?.let { ChordChart.decode(it.readText()) }
    fun saveChart(c: ChordChart?) = write(chartFile, c?.let(ChordChart::encode))

    fun loadDetected(): ChordChart? = detectedFile.takeIf { it.exists() }?.let { ChordChart.decode(it.readText()) }
    fun saveDetected(c: ChordChart?) = write(detectedFile, c?.let(ChordChart::encode))

    fun loadChroma(): List<FloatArray> = chromaFile.takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() }
        ?.map { l -> l.trim().split(" ").map { it.toFloatOrNull() ?: 0f }.toFloatArray() } ?: emptyList()
    fun saveChroma(c: List<FloatArray>) =
        write(chromaFile, c.joinToString("\n") { x -> x.joinToString(" ") { "%.4f".format(java.util.Locale.ROOT, it) } })

    /** The bass written from the chart and where it lives (see [ChordMeta]). */
    fun loadMeta(): ChordMeta = if (metaFile.exists()) ChordMeta.decode(metaFile.readText()) else ChordMeta()
    fun saveMeta(m: ChordMeta) = write(metaFile, ChordMeta.encode(m))

    /** null deletes the file (there is nothing to keep). */
    private fun write(file: File, text: String?) {
        if (text == null) {
            file.delete()
            return
        }
        file.parentFile?.mkdirs()
        SafeFiles.writeTextAtomically(file, text)
    }
}
