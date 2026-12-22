package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * W1 correction round 3: the marker of a joined take whose finishing is outstanding is removed only after the chords,
 * the bass that follows them and its link are all on disk. The real files, [ChordStore], [HumTextFiles], [Additions],
 * [FinishedTake] and [ChordFollowUp] are used; a write is made to fail by putting a directory where its staging file
 * goes ([SafeFiles.writeTextAtomically] then throws and leaves the file as it was).
 */
class FinishedTakeTest {
    private val C = Chord(0, ChordQuality.Major)
    private val G = Chord(7, ChordQuality.Major)
    private val Am = Chord(9, ChordQuality.Minor)
    private val F = Chord(5, ChordQuality.Major)
    private val Dm = Chord(2, ChordQuality.Minor)
    private val E = Chord(4, ChordQuality.Major)

    private fun chart(perBar: List<Chord?>): ChordChart =
        ChordChart.fromDetected(DetectedChords(perBar.flatMap { c -> List(4) { c } }, 0, false), 4, 120)

    private val style = BassStyle.RootFifth
    private fun bassOf(c: ChordChart) = BassWriter.write(c.fitTo(12 * 4), 120, style)

    /** One idea's files as they are when the joined take is reopened, before its finishing. */
    private inner class Idea {
        val dir: File = Files.createTempDirectory("w1c").toFile()
        val take = File(dir, "track1.wav").apply { writeText("ORIG+NEWBARS") }
        val store = ChordStore(dir)
        val hum = HumTextFiles(File(dir, "hum_p1.txt"), File(dir, "notes_p1.txt"))
        val heard = chart(listOf(C, G, Am, F, C, G, Am, F))
        val fixed = heard.setChord(1, E).setChord(6, Dm) // hand changes in bars 2 and 7
        val written = BassWriter.write(fixed.fitTo(8 * 4), 120, style)
        val pending = PendingAddition(
            8 * 96_000L, 8 * 96_000L, 8, 120, 4, 48_000, 4, 4 * 96_000L, OriginalId(4, "a".repeat(64)),
        )
        val joinedBefore: OriginalId

        init {
            store.saveChart(fixed)
            store.saveDetected(heard)
            store.saveChroma(emptyList())
            store.saveMeta(ChordMeta(bassPart = 1, style = style, written = written, bassPartId = 7L))
            hum.saveNotes(written)
            joinedBefore = OriginalId.of(take)!!
            assertTrue(Additions.keepFinish(take, JoinedFinish(pending, joinedBefore)))
        }

        /** The next write of [name] fails (its staging file can't be made) until [repair]. */
        fun failWrite(name: String) { File(dir, "$name.tmp").mkdir() }
        fun repair(name: String) { File(dir, "$name.tmp").delete() }

        fun bassOnDisk(): List<PlayedNote>? = hum.loadNotes()
        fun partsOnDisk() = listOf(PartIdentity(1, 7L, bassOnDisk() ?: emptyList()))

        /**
         * One opening: what `loadSong` and the answer of the finishing's detection do, from the files as they are,
         * with the detector hearing [found]. Returns whether the marker was removed; throws if a write failed.
         */
        fun finish(found: ChordChart, bassBusy: Boolean = false): Boolean {
            val marker = Additions.loadFinish(take)!!
            val onDisk = store.loadChart()!!
            val meta = store.loadMeta()
            val request = ChordRequest.Continued(120, 4, onDisk, marker.pending.keepBars)
            val out = ChordFollowUp.outcome(request, found, onDisk, 12 * 4)!!
            val newNotes = out.chart?.let { bassOf(it) }
            val bass = FinishedTake.bassToWrite(meta, partsOnDisk(), newNotes, fromSavedChart = bassOf(onDisk), bassBusy = bassBusy)
            val metaAfter = if (bass != null) meta.copy(written = bass.notes) else meta
            return FinishedTake.persist(
                store, out.chart, found, emptyList(), metaAfter, bass,
                writeNotes = { _, notes -> hum.saveNotes(notes) },
                clearMarker = { Additions.clearFinish(take) },
            )
        }

        fun heardNow(vararg newBars: Chord) = chart(listOf(C, G, Am, F, C, G, Am, F) + newBars)

        fun assertFinished(newBars: List<Chord>) {
            val chartNow = store.loadChart()!!
            val expected = listOf<Chord?>(C, E, Am, F, C, G, Dm, F) + newBars
            assertEquals(expected, chartNow.chordPerBeat().chunked(4).map { it.first() })
            assertTrue(chartNow.edited)
            val meta = store.loadMeta()
            val bass = bassOnDisk()!!
            assertEquals(bassOf(chartNow), bass)
            assertEquals(bass, meta.written)
            assertTrue(BassLink.follows(meta, partsOnDisk())) // still the chords' own bass
            assertEquals(written, bass.filter { it.start < 16.0 }) // the first eight bars as they were
            assertNull(Additions.loadFinish(take)) // nothing left to finish
            assertEquals(joinedBefore, OriginalId.of(take)) // the joined audio was never touched
        }
    }

    private val newBars = listOf(Dm, Dm, E, E)

    private fun throwsIO(block: () -> Unit) {
        try { block(); fail("the write should have failed") } catch (e: IOException) { }
    }

    @Test
    fun aFinishingThatSavesEverythingRemovesTheMarkerLast() {
        val idea = Idea()
        assertTrue(idea.finish(idea.heardNow(*newBars.toTypedArray())))
        idea.assertFinished(newBars)
        assertNull(idea.run { Additions.loadFinish(take) })
    }

    @Test
    fun aFailedChartWriteLeavesTheMarkerAndEveryFileAsItWas() {
        val idea = Idea()
        idea.failWrite("chords.txt")
        throwsIO { idea.finish(idea.heardNow(*newBars.toTypedArray())) }
        assertNotNull(Additions.loadFinish(idea.take))
        assertEquals(idea.fixed, idea.store.loadChart())
        assertEquals(idea.written, idea.bassOnDisk())
        assertTrue(BassLink.follows(idea.store.loadMeta(), idea.partsOnDisk()))
        // Retried at the next opening, once the write works.
        idea.repair("chords.txt")
        assertTrue(idea.finish(idea.heardNow(*newBars.toTypedArray())))
        idea.assertFinished(newBars)
    }

    @Test
    fun aFailedBassWriteLeavesTheMarkerAndTheBassStillFollowingTheChords() {
        val idea = Idea()
        idea.failWrite("notes_p1.txt")
        throwsIO { idea.finish(idea.heardNow(*newBars.toTypedArray())) }
        assertNotNull(Additions.loadFinish(idea.take))
        // The new chart reached the disk; the bass and its link did not: the bass still is what was written.
        assertEquals(12, idea.store.loadChart()!!.barCount)
        assertEquals(idea.written, idea.bassOnDisk())
        assertTrue(BassLink.follows(idea.store.loadMeta(), idea.partsOnDisk()))
        idea.repair("notes_p1.txt")
        assertTrue(idea.finish(idea.heardNow(*newBars.toTypedArray())))
        idea.assertFinished(newBars)
    }

    @Test
    fun aBassWrittenBesideAnOldLinkIsStillTheChordsOwnBassAndIsCompletedNotTakenForAHandEdit() {
        val idea = Idea()
        idea.failWrite("chords_meta.txt")
        throwsIO { idea.finish(idea.heardNow(*newBars.toTypedArray())) }
        assertNotNull(Additions.loadFinish(idea.take))
        // The dangerous state: the new bass is on disk, its link is not. Read alone it looks like a hand edit.
        assertNotEquals(idea.written, idea.bassOnDisk())
        assertFalse(BassLink.follows(idea.store.loadMeta(), idea.partsOnDisk()))
        // The next opening recognises it, even if the detector hears the new bars differently this time.
        idea.repair("chords_meta.txt")
        val different = listOf(Am, F, G, C)
        assertTrue(idea.finish(idea.heardNow(*different.toTypedArray())))
        idea.assertFinished(different)
    }

    @Test
    fun aHandEditedBassIsLeftAloneAndTheChordsStillFinish() {
        val idea = Idea()
        val edited = idea.written.drop(2) // the musician removed two notes by hand
        idea.hum.saveNotes(edited)
        assertTrue(idea.finish(idea.heardNow(*newBars.toTypedArray())))
        assertEquals(edited, idea.bassOnDisk())
        assertEquals(idea.written, idea.store.loadMeta().written) // the link still names what was written, not this
        assertFalse(BassLink.follows(idea.store.loadMeta(), idea.partsOnDisk()))
        assertEquals(12, idea.store.loadChart()!!.barCount)
        assertNull(Additions.loadFinish(idea.take))
    }

    @Test
    fun aBassTrackWithANewHumOnItsWayIsNotWrittenOver() {
        val idea = Idea()
        assertTrue(idea.finish(idea.heardNow(*newBars.toTypedArray()), bassBusy = true))
        assertEquals(idea.written, idea.bassOnDisk())
        assertEquals(12, idea.store.loadChart()!!.barCount)
    }

    @Test
    fun aMarkerThatCantBeRemovedIsReportedAndTheNextOpeningRepeatsTheSameResult() {
        val idea = Idea()
        val chartNow = idea.heardNow(*newBars.toTypedArray())
        val marker = Additions.finishFor(idea.take)
        val text = marker.readText()
        marker.delete()
        marker.mkdir() // can't be removed (a directory with a file in it stands in for a refused delete)
        File(marker, "x").writeText("x")
        assertFalse(Additions.clearFinish(idea.take))
        marker.listFiles()!!.forEach { it.delete() }
        marker.delete()
        marker.writeText(text)
        // Same result whether it is finished once or twice.
        assertTrue(idea.finish(chartNow))
        val once = idea.store.loadChart() to idea.bassOnDisk()
        assertTrue(Additions.keepFinish(idea.take, JoinedFinish.decode(text)!!))
        assertTrue(idea.finish(chartNow))
        assertEquals(once, idea.store.loadChart() to idea.bassOnDisk())
        idea.assertFinished(newBars)
    }

    @Test
    fun nothingIsWrittenInAnOrderThatCouldLoseTheMarkerEarly() {
        // Whatever write fails, the marker is still there: no failure leaves it removed.
        for (name in listOf("chords.txt", "chords_detected.txt", "chords_chroma.txt", "notes_p1.txt", "chords_meta.txt")) {
            val idea = Idea()
            idea.failWrite(name)
            throwsIO { idea.finish(idea.heardNow(*newBars.toTypedArray())) }
            assertNotNull("marker kept after a failed $name", Additions.loadFinish(idea.take))
            idea.repair(name)
            assertTrue(idea.finish(idea.heardNow(*newBars.toTypedArray())))
            idea.assertFinished(newBars)
        }
    }
}
