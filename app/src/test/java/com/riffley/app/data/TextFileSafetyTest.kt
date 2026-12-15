package com.riffley.app.data

import com.riffley.app.audio.HumAnalysis
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The idea's text files (hum analysis, hand-edited notes, chord chart, detected chart, chroma, bass link)
 * are saved by staged replacement: a write that fails or is cut short leaves the previous contents,
 * and a leftover temporary file is never read.
 */
class TextFileSafetyTest {
    private fun tmp(): File = Files.createTempDirectory("textsafety").toFile()

    /** Makes the next write of [file] fail the way a full phone does: its temporary file can't be created. */
    private fun blockTemp(file: File) {
        File(file.path + ".tmp").apply { mkdirs() }.also { File(it, "in-the-way").writeText("x") }
    }

    private fun unblockTemp(file: File) {
        File(file.path + ".tmp").deleteRecursively()
    }

    // ---- the helper ----

    @Test
    fun writesTheNewTextAndLeavesNoTemporaryFile() {
        val dir = tmp()
        val f = File(dir, "notes.txt")
        SafeFiles.writeTextAtomically(f, "first\n")
        assertEquals("first\n", f.readText())
        SafeFiles.writeTextAtomically(f, "second é\n")
        assertEquals("second é\n", f.readText())
        assertArrayEquals("second é\n".toByteArray(Charsets.UTF_8), f.readBytes())
        assertFalse(File(dir, "notes.txt.tmp").exists())
    }

    @Test
    fun aWriteThatCantBeStartedKeepsThePreviousContents() {
        val f = File(tmp(), "notes.txt").apply { writeText("previous") }
        blockTemp(f)
        val failed = runCatching { SafeFiles.writeTextAtomically(f, "new") }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals("previous", f.readText())
    }

    @Test
    fun aReplacementThatFailsKeepsThePreviousContentsAndRemovesItsTemporaryFile() {
        val dir = tmp()
        val f = File(dir, "notes.txt").apply { writeText("previous") }
        val failed = runCatching { SafeFiles.writeTextAtomically(f, "new") { _, _ -> false } }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals("previous", f.readText())
        assertFalse(File(dir, "notes.txt.tmp").exists())
    }

    @Test
    fun aKilledAppLeavesTheOldFileWholeAndTheNextSaveClearsTheLeftover() {
        val dir = tmp()
        val f = File(dir, "notes.txt").apply { writeText("previous") }
        // The app died part-way through writing the temporary file.
        File(dir, "notes.txt.tmp").writeText("half writ")
        assertEquals("previous", f.readText())
        SafeFiles.writeTextAtomically(f, "new")
        assertEquals("new", f.readText())
        assertFalse(File(dir, "notes.txt.tmp").exists())
    }

    // ---- the hum's analysis and notes ----

    private fun analysis(pitch: Float) = HumAnalysis(
        notes = listOf(HumNote(0.5, 1.0, pitch), HumNote(1.0, 1.5, pitch + 2)),
        frameSeconds = 0.01, pitchTrack = floatArrayOf(pitch, pitch, 0f), echoReductionDb = 3f, delayMs = 12f,
        echoCancelled = true,
    )

    private fun hum(dir: File) = HumTextFiles(File(dir, "hum.txt"), File(dir, "notes.txt"))

    @Test
    fun aFailedAnalysisSaveKeepsThePreviousAnalysis() {
        val dir = tmp()
        val h = hum(dir)
        h.saveAnalysis(analysis(60f))
        blockTemp(h.analysisFile())
        assertTrue(runCatching { h.saveAnalysis(analysis(70f)) }.exceptionOrNull() is IOException)
        val kept = h.loadAnalysis()
        assertNotNull(kept)
        assertEquals(listOf(60f, 62f), kept!!.notes.map { it.pitch })
        unblockTemp(h.analysisFile())
        h.saveAnalysis(analysis(70f))
        assertEquals(70f, h.loadAnalysis()!!.notes.first().pitch, 0f)
    }

    @Test
    fun aFailedNotesSaveKeepsTheHandEditedNotes() {
        val dir = tmp()
        val h = hum(dir)
        val before = listOf(PlayedNote(0.0, 0.5, 60), PlayedNote(0.5, 1.0, 64, 0.5f))
        h.saveNotes(before)
        blockTemp(h.notesFile())
        assertTrue(runCatching { h.saveNotes(listOf(PlayedNote(0.0, 2.0, 72))) }.exceptionOrNull() is IOException)
        assertEquals(before, h.loadNotes())
    }

    @Test
    fun theNotesFileKeepsItsFormat() {
        val dir = tmp()
        val h = hum(dir)
        h.saveNotes(listOf(PlayedNote(0.0, 0.5, 60), PlayedNote(0.5, 1.0, 64, 0.5f)))
        assertEquals("0.0 0.5 60\n0.5 1.0 64 0.5\n", File(dir, "notes.txt").readText())
        // A file written by an earlier build still loads.
        File(dir, "notes.txt").writeText("1.0 2.0 67\n")
        assertEquals(listOf(PlayedNote(1.0, 2.0, 67)), h.loadNotes())
    }

    @Test
    fun leftoverTemporaryFilesAreNeverLoadedAsTheAnalysisOrNotes() {
        val dir = tmp()
        val h = hum(dir)
        File(dir, "hum.txt.tmp").writeText("0.01 3.0 12.0 1 1\n0.5 1.0 60.0\n0 0\n")
        File(dir, "notes.txt.tmp").writeText("0.0 9.0 99\n")
        // Nothing saved yet: the leftovers don't count as saved.
        assertNull(h.loadAnalysis())
        assertNull(h.loadNotes())
        h.saveNotes(listOf(PlayedNote(0.0, 0.5, 60)))
        assertEquals(listOf(PlayedNote(0.0, 0.5, 60)), h.loadNotes())
    }

    @Test
    fun forgettingTheNotesStillRemovesTheFile() {
        val dir = tmp()
        val h = hum(dir)
        h.saveNotes(listOf(PlayedNote(0.0, 0.5, 60)))
        h.saveNotes(null)
        assertFalse(h.notesFile().exists())
        assertNull(h.loadNotes())
    }

    // ---- the chord chart, detected chart, chroma and bass link ----

    private fun chart(vararg beats: Chord?) = ChordChart.fromDetected(DetectedChords(beats.toList(), 0, false), 4)
    private val c = Chord(0, ChordQuality.Major)
    private val g = Chord(7, ChordQuality.Major)

    @Test
    fun aFailedChartSaveKeepsThePreviousChart() {
        val dir = tmp()
        val s = ChordStore(dir)
        val before = chart(c, c, c, c, g, g, g, g)
        s.saveChart(before)
        blockTemp(File(dir, "chords.txt"))
        assertTrue(runCatching { s.saveChart(chart(g, g, g, g)) }.exceptionOrNull() is IOException)
        assertEquals(ChordChart.encode(before), ChordChart.encode(s.loadChart()!!))
    }

    @Test
    fun aFailedDetectedChartSaveKeepsThePreviousOne() {
        val dir = tmp()
        val s = ChordStore(dir)
        val before = chart(c, c, c, c)
        s.saveDetected(before)
        blockTemp(File(dir, "chords_detected.txt"))
        assertTrue(runCatching { s.saveDetected(chart(g, g, g, g)) }.exceptionOrNull() is IOException)
        assertEquals(ChordChart.encode(before), ChordChart.encode(s.loadDetected()!!))
    }

    @Test
    fun aFailedChromaSaveKeepsThePreviousChroma() {
        val dir = tmp()
        val s = ChordStore(dir)
        s.saveChroma(listOf(FloatArray(12) { 0.25f }, FloatArray(12) { 0.5f }))
        blockTemp(File(dir, "chords_chroma.txt"))
        assertTrue(runCatching { s.saveChroma(listOf(FloatArray(12) { 1f })) }.exceptionOrNull() is IOException)
        val kept = s.loadChroma()
        assertEquals(2, kept.size)
        assertEquals(0.5f, kept[1][3], 0f)
    }

    @Test
    fun aFailedBassLinkSaveKeepsThePreviousLink() {
        val dir = tmp()
        val s = ChordStore(dir)
        val before = ChordMeta(bassPart = 2, style = BassStyle.RootFifth, detectedAt = 5L, written = listOf(PlayedNote(0.0, 0.5, 40)), bassPartId = 77L)
        s.saveMeta(before)
        blockTemp(File(dir, "chords_meta.txt"))
        assertTrue(runCatching { s.saveMeta(ChordMeta()) }.exceptionOrNull() is IOException)
        assertEquals(before, s.loadMeta())
    }

    @Test
    fun chordFilesKeepTheirNamesAndAClearedChartIsStillDeleted() {
        val dir = tmp()
        val s = ChordStore(dir)
        s.saveChart(chart(c, c, c, c))
        s.saveDetected(chart(c, c, c, c))
        s.saveChroma(listOf(FloatArray(12)))
        s.saveMeta(ChordMeta())
        assertEquals(
            setOf("chords.txt", "chords_detected.txt", "chords_chroma.txt", "chords_meta.txt"),
            dir.list()!!.toSet(),
        )
        s.saveChart(null)
        s.saveDetected(null)
        assertFalse(File(dir, "chords.txt").exists())
        assertNull(s.loadChart())
        assertNull(s.loadDetected())
    }

    @Test
    fun leftoverTemporaryChordFilesAreNeverLoaded() {
        val dir = tmp()
        val s = ChordStore(dir)
        File(dir, "chords.txt.tmp").writeText("riffley-chords 1\n4 0 Major 0\n")
        File(dir, "chords_meta.txt.tmp").writeText("3 FollowKick 9\n")
        assertNull(s.loadChart())
        assertEquals(ChordMeta(), s.loadMeta())
        // A saved file next to an interrupted one is the one that loads.
        s.saveMeta(ChordMeta(bassPart = 1))
        File(dir, "chords_meta.txt.tmp").writeText("3 FollowKick 9\n")
        assertEquals(1, s.loadMeta().bassPart)
    }
}
