package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ChordKeyTest {
    private fun maj(root: Int) = Chord(root, ChordQuality.Major)
    private fun min(root: Int) = Chord(root, ChordQuality.Minor)
    private fun dom7(root: Int) = Chord(root, ChordQuality.Dominant7)

    private val G = maj(7)
    private val C = maj(0)
    private val D = maj(2)
    private val A = maj(9)
    private val E = maj(4)
    private val F = maj(5)
    private val Am = min(9)
    private val Dm = min(2)
    private val Em = min(4)

    /** One chord a bar, 4 beats a bar, detector said [key]. */
    private fun chart(vararg bars: Chord?, key: SongKey = SongKey(0, Scale.Major)): ChordChart {
        val beats = bars.flatMap { b -> List(4) { b } }
        return ChordChart(4, ChordChart.spansFrom(beats, 4), key.root, key.scale)
    }

    private val gMajor = chart(G, C, D, G, G, C, D, G, key = SongKey(7, Scale.Major))

    // ---- a clear change of key ----

    @Test
    fun fixingTheChordsFromGToAMovesTheKey() {
        var c = gMajor
        assertEquals(SongKey(7, Scale.Major), c.withKeyFromChords().key)
        // Fix every bar by hand: G C D G G C D G -> A D E A A D E A.
        val fixes = listOf(A, D, E, A, A, D, E, A)
        for ((i, f) in fixes.withIndex()) {
            // spans = one per bar, so the span index is the bar
            c = c.setChord(i, f)
        }
        assertEquals(SongKey(9, Scale.Major), c.key)
        assertTrue(c.edited)
    }

    @Test
    fun anIsolatedCorrectionDoesNotSwitchTheKey() {
        // One bar fixed to a chord outside the key (E major in G major): still G.
        var c = gMajor.setChord(2, E)
        assertEquals(SongKey(7, Scale.Major), c.key)
        // Two bars changed to chords that are still mostly G major: still G.
        c = c.setChord(1, Am).setChord(5, Em)
        assertEquals(SongKey(7, Scale.Major), c.key)
        // Not one key flip per fix on the way to A: the first fix alone stays in G.
        assertEquals(SongKey(7, Scale.Major), gMajor.setChord(0, A).key)
    }

    @Test
    fun theKeyOfAFreshChartComesFromItsChords() {
        // The detector said C major, but the chords it wrote are plainly G major.
        val c = ChordChart.fromDetected(DetectedChords(listOf(G, C, D, G, G, C, D, G).flatMap { b -> List(4) { b } }, 0, false), 4)
        assertEquals(SongKey(7, Scale.Major), c.key)
    }

    // ---- relative major / minor ----

    @Test
    fun relativeMinorIsToldApartByWhereTheChordsGoHome() {
        val noHint: SongKey? = null
        fun key(vararg bars: Chord) = ChordKey.infer(chart(*bars).spans, noHint)
        // Same notes, different home chord.
        assertEquals(SongKey(0, Scale.Major), key(C, Am, F, G, C, Am, F, G, C))
        assertEquals(SongKey(9, Scale.Minor), key(Am, F, C, G, Am, F, C, G, Am))
        assertEquals(SongKey(9, Scale.Minor), key(Am, Dm, dom7(4), Am, Am, Dm, dom7(4), Am))
        assertEquals(SongKey(0, Scale.Major), key(C, Am, Dm, dom7(7), C))
        assertEquals(SongKey(4, Scale.Minor), key(Em, C, G, D, Em, C, G, D, Em))
    }

    @Test
    fun anAmbiguousProgressionKeepsTheKeyItHad() {
        // C Am F G ... is C major or A minor depending on where you stop it. Whichever
        // the chart had, a fix inside it does not flip to the relative key.
        val loop = chart(C, Am, F, G, C, Am, F, G)
        val asMajor = loop.copy(keyRoot = 0, scale = Scale.Major)
        val asMinor = loop.copy(keyRoot = 9, scale = Scale.Minor)
        assertEquals(SongKey(0, Scale.Major), asMajor.setChord(1, Am).key)
        assertEquals(SongKey(9, Scale.Minor), asMinor.setChord(1, Am).key)
        // Same notes, so the key picked for a minor-sounding loop stays minor after a fix inside it.
        val minorLoop = chart(Am, F, C, G, Am, F, C, G).copy(keyRoot = 9, scale = Scale.Minor)
        assertEquals(SongKey(9, Scale.Minor), minorLoop.setChord(1, Dm).key)
    }

    // ---- changing a progression and restoring it ----

    @Test
    fun changingAProgressionAndPuttingItBackRestoresTheKey() {
        val start = gMajor
        var c = start
        val a = listOf(A, D, E, A, A, D, E, A)
        for ((i, f) in a.withIndex()) c = c.setChord(i, f)
        assertEquals(SongKey(9, Scale.Major), c.key)
        val g = listOf(G, C, D, G, G, C, D, G)
        for ((i, f) in g.withIndex()) c = c.setChord(i, f)
        assertEquals(SongKey(7, Scale.Major), c.key)
        assertEquals(start.chordPerBeat(), c.chordPerBeat())
        // Going back and forth never creeps: ten round trips end where they began.
        repeat(10) {
            for ((i, f) in a.withIndex()) c = c.setChord(i, f)
            assertEquals(SongKey(9, Scale.Major), c.key)
            for ((i, f) in g.withIndex()) c = c.setChord(i, f)
            assertEquals(SongKey(7, Scale.Major), c.key)
        }
    }

    @Test
    fun undoGetsTheEarlierChartAndItsKeyBack() {
        // Undo puts the chart as it was back (ChartEdit): the key is part of the chart.
        val before = gMajor
        var after = before
        for ((i, f) in listOf(A, D, E, A, A, D, E, A).withIndex()) after = after.setChord(i, f)
        assertNotEquals(before.key, after.key)
        assertEquals(SongKey(7, Scale.Major), before.key)
        // Every one of the eight fixes has its own undo step that returns exactly the chart before it.
        var c = before
        val steps = ArrayList<ChordChart>()
        for ((i, f) in listOf(A, D, E, A, A, D, E, A).withIndex()) { steps.add(c); c = c.setChord(i, f) }
        assertEquals(before, steps.first())
        assertEquals(SongKey(7, Scale.Major), steps.first().key)
    }

    @Test
    fun editingBarsOfTheChartAlsoMovesTheKey() {
        // 4 bars of A major, then 4 bars of G major: repeating the A bars makes A the home.
        val c = chart(A, D, E, A, G, C, D, G, key = SongKey(7, Scale.Major))
        assertEquals(SongKey(9, Scale.Major), c.repeatBars(1, 4, 3).key)
        // Taking the A bars out leaves G.
        assertEquals(SongKey(7, Scale.Major), c.deleteBars(1, 4).key)
    }

    // ---- not enough to go on ----

    @Test
    fun withTooFewChordsTheKeyStaysAsItWas() {
        val empty = chart(null, null, null, key = SongKey(2, Scale.Minor))
        assertSame(empty, empty.withKeyFromChords())
        assertEquals(SongKey(2, Scale.Minor), empty.key)
        // One chord only (an Em could be anything): no change either.
        val one = chart(Em, Em, key = SongKey(7, Scale.Major))
        assertEquals(SongKey(7, Scale.Major), one.setChord(0, Em).key)
        // Fixing the only chord of a chart to another chord is still one chord.
        assertEquals(SongKey(7, Scale.Major), one.setChord(0, A).setChord(1, A).key)
        // Less than a bar of chords.
        val short = ChordChart(4, listOf(ChordSpan(0, 2, G), ChordSpan(2, 2, D)), 0, Scale.Major)
        assertEquals(SongKey(0, Scale.Major), short.withKeyFromChords().key)
        assertNull(ChordKey.infer(emptyList(), null))
    }

    @Test
    fun clearingAChordLeavesTheRestToDecide() {
        val c = gMajor.setChord(3, null)
        assertEquals(SongKey(7, Scale.Major), c.key)
    }

    // ---- listening again with edits kept ----

    @Test
    fun listeningAgainKeepsEditsAndGivesTheKeyOfTheResultingChart() {
        // The player fixed the whole song to A major. The detector, listening again, hears G major.
        val fixed = listOf(A, D, E, A, A, D, E, A).foldIndexed(gMajor) { i, c, f -> c.setChord(i, f) }
        val heardAgain = chart(G, C, D, G, G, C, D, G, G, C, D, G, key = SongKey(7, Scale.Major)) // longer take
        val merged = fixed.keepingEditsOver(heardAgain)
        assertEquals(12, merged.barCount)
        assertEquals(fixed.chordPerBeat(), merged.chordPerBeat().take(32))
        assertTrue(merged.edited)
        // 8 bars of A and 4 new bars of G: the key is what the chords now say, whatever the history.
        assertEquals(SongKey(9, Scale.Major), merged.key)
        assertEquals(merged.key, merged.copy(keyRoot = 7, scale = Scale.Major).withKeyFromChords(heardAgain.key).key)
        // The same fixes and take always give the same key, wherever the chart started.
        assertEquals(merged.key, fixed.copy(keyRoot = 0, scale = Scale.Minor).keepingEditsOver(heardAgain).key)
    }

    @Test
    fun listeningAgainWithoutNewBarsKeepsTheFixedKey() {
        val fixed = listOf(A, D, E, A, A, D, E, A).foldIndexed(gMajor) { i, c, f -> c.setChord(i, f) }
        val heardAgain = chart(G, C, D, G, G, C, D, G, key = SongKey(7, Scale.Major))
        assertEquals(SongKey(9, Scale.Major), fixed.keepingEditsOver(heardAgain).key)
    }

    // ---- saved ideas ----

    @Test
    fun theKeySurvivesSavingAndReopening() {
        val c = listOf(A, D, E, A, A, D, E, A).foldIndexed(gMajor) { i, c, f -> c.setChord(i, f) }
        val back = ChordChart.decode(ChordChart.encode(c))!!
        assertEquals(c, back)
        assertEquals(SongKey(9, Scale.Major), back.key)
        // A minor key too.
        val m = chart(Am, F, C, G, Am, F, C, G, key = SongKey(9, Scale.Minor))
        assertEquals(SongKey(9, Scale.Minor), ChordChart.decode(ChordChart.encode(m))!!.key)
    }

    @Test
    fun anIdeaSavedBeforeThisChangeOpensWithItsStoredKey() {
        // A chart saved by an older build: key is whatever it stored, nothing is recalculated on opening.
        val old = "riffley-chords 1\n4 0 Major 1 0\n0 4 7 0 -1\n4 4 0 0 -1\n8 4 2 0 -1\n12 4 7 0 -1\n"
        val c = ChordChart.decode(old)!!
        assertEquals(SongKey(0, Scale.Major), c.key)
        // The next fix works it out from the chords.
        assertEquals(SongKey(7, Scale.Major), c.setChord(1, C).key)
    }

    // ---- tracks that follow the key ----

    @Test
    fun linkedTracksFollowAndManualKeysStay() {
        val linked = HumSettings(keyRoot = 7, scale = Scale.Major, keyFromChords = true)
        val manual = HumSettings(keyRoot = 2, scale = Scale.Minor, keyFromChords = false)
        val a = SongKey(9, Scale.Major)
        assertEquals(linked.copy(keyRoot = 9, scale = Scale.Major), linked.followingKey(a))
        assertEquals(manual, manual.followingKey(a))
    }

    // ---- hand-edited notes do not drift ----

    private fun hum(vararg pitches: Float) = pitches.mapIndexed { i, p -> HumNote(i * 0.5, i * 0.5 + 0.4, p) }

    @Test
    fun editedNotesDoNotDriftWhenTheKeyChangesAgainAndAgain() {
        val keys = listOf(
            7 to Scale.Major, 9 to Scale.Major, 2 to Scale.Major, 9 to Scale.Minor, 6 to Scale.Major, 1 to Scale.Minor, 7 to Scale.Major,
        )
        // Notes the player placed by hand: some off the hum's pitches.
        val notes = listOf(PlayedNote(0.0, 0.5, 67), PlayedNote(0.5, 1.0, 71), PlayedNote(1.0, 1.5, 64), PlayedNote(1.5, 2.0, 69))
        val base = KeyBase(notes, 7, Scale.Major, 0)
        val humNotes = hum(67.2f, 70.9f, 61f, 69.1f)
        // Chained (the old way): move from one key to the next every time.
        var chained = notes
        var fromRoot = 7; var fromScale = Scale.Major
        repeat(5) {
            for ((r, s) in keys) { chained = NoteShaper.rekey(chained, humNotes, 0, fromRoot, fromScale, r, s); fromRoot = r; fromScale = s }
        }
        // From the base (the new way): each key worked out from the notes as edited.
        for ((r, s) in keys.shuffled(java.util.Random(3)) + keys) {
            val moved = NoteShaper.rekeyFromBase(base, humNotes, r, s, 0)
            assertEquals(notes.size, moved.size)
            for (n in moved) assertTrue(SongKey(r, s).contains(n.midi))
        }
        // Back to the key they were edited in: exactly the notes the player left, however many keys in between.
        assertEquals(notes, NoteShaper.rekeyFromBase(base, humNotes, 7, Scale.Major, 0))
        // The old chain was not safe: it ends somewhere else. (Documents what the base fixes.)
        assertNotEquals("chained rekeying drifts", notes, chained)
    }

    @Test
    fun editedNotesKeepTheirOctaveShiftAndHumTimingWhenRekeyed() {
        val base = KeyBase(listOf(PlayedNote(0.0, 0.5, 60), PlayedNote(0.5, 1.0, 62, 0.4f)), 0, Scale.Major, 0)
        val up = NoteShaper.rekeyFromBase(base, null, 0, Scale.Major, 1)
        assertEquals(listOf(72, 74), up.map { it.midi })
        assertEquals(0.4f, up[1].velocity, 0f)
        assertEquals(base.notes.map { it.start to it.end }, up.map { it.start to it.end })
    }

    @Test
    fun theKeyBaseSurvivesSavingAndReopening() {
        val base = KeyBase(listOf(PlayedNote(0.0, 0.5, 67), PlayedNote(0.5, 1.0, 71, 0.6f)), 7, Scale.Minor, -1)
        assertEquals(base, KeyBase.decode(base.encode()))
        assertNull(KeyBase.decode("garbage"))
    }

    // ---- for the In Key keyboard later ----

    @Test
    fun theSongKeyKnowsItsNotes() {
        val a = SongKey(9, Scale.Minor)
        assertEquals(setOf(9, 11, 0, 2, 4, 5, 7), a.pitchClasses)
        assertTrue(a.contains(57))
        assertFalse(a.contains(58))
        assertEquals("A minor", a.name)
        assertEquals("G major", gMajor.key.name)
    }
}
