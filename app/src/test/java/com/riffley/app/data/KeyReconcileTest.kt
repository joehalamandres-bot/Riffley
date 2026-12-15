package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How PR 36 (key follows chords) and PR 42 (Key row sets the song key) behave together.
 *
 * Tests named `current_...` pin what the combined code does TODAY where that is
 * probably not what the musician wants; each names the open decision (D1, D2 ...)
 * in the reconciliation report. When a decision changes the behaviour, update the
 * test with it.
 */
class KeyReconcileTest {
    private fun maj(r: Int) = Chord(r, ChordQuality.Major)
    private fun min(r: Int) = Chord(r, ChordQuality.Minor)
    private val G = maj(7); private val C = maj(0); private val D = maj(2)
    private val Em = min(4)

    private val gMajor = SongKey(7, Scale.Major)
    private val dMajor = SongKey(2, Scale.Major)

    private fun chart(vararg bars: Chord?, key: SongKey = gMajor) =
        ChordChart(4, ChordChart.spansFrom(bars.flatMap { b -> List(4) { b } }, 4), key.root, key.scale)

    /** What PR 42's setSongKey does to the chart: it just replaces the key. */
    private fun pickedByHand(c: ChordChart, k: SongKey) = c.copy(keyRoot = k.root, scale = k.scale)

    private val gChart = chart(G, C, D, G, G, C, D, G)

    // ---- established, wanted behaviour ----

    @Test
    fun octaveOnlyChangeKeepsADeliberateOutOfKeyNote() {
        val notes = listOf(PlayedNote(0.0, 0.5, 67), PlayedNote(0.5, 1.0, 65)) // G4 and a blue F4 in G major
        val base = KeyBase(notes, 7, Scale.Major, 0)
        assertEquals(listOf(79, 77), NoteShaper.rekeyFromBase(base, null, 7, Scale.Major, 1).map { it.midi })
    }

    @Test
    fun anIdeaWithTwoChordsKeepsAKeyPickedByHand() {
        val two = chart(G, C, G, C)
        assertEquals(dMajor, pickedByHand(two, dMajor).setChord(0, C).key)
    }

    // ---- D1: a key picked by hand is not remembered as picked by hand ----

    @Test
    fun current_aChordEditCanMoveAKeyPickedByHand() {
        val picked = pickedByHand(gChart, dMajor)
        assertEquals(dMajor, picked.key)
        // Fixing one chord brings the chart's own key back, with no sign of the manual pick.
        assertEquals(gMajor, picked.setChord(1, Em).key)
    }

    @Test
    fun current_pickingTheChordThatIsAlreadyThereCanStillMoveAKeyPickedByHand() {
        // ChordKeyTest.anIdeaSavedBeforeThisChangeOpensWithItsStoredKey relies on this to refresh an old chart's
        // stored key, so it is not changed on its own: it belongs to decision D1.
        val picked = pickedByHand(gChart, dMajor)
        assertEquals(gMajor, picked.setChord(1, C).key) // bar 2 already is C
    }

    @Test
    fun current_listeningAgainWithEditsKeptIgnoresAKeyPickedByHand() {
        val picked = pickedByHand(gChart, dMajor).copy(edited = true)
        val found = chart(G, C, D, G, G, C, D, G, G, C, D, G)
        // The detector's key is the hint, not the chart's: the manual D major is replaced by G major.
        assertEquals(gMajor, picked.keepingEditsOver(found).key)
    }

    // ---- D2: key changes snap hand-edited notes, and the next note edit makes the snap permanent ----

    @Test
    fun current_aNoteEditAfterAKeyChangeMakesTheKeyChangePermanent() {
        val notes = listOf(PlayedNote(0.0, 0.5, 67), PlayedNote(0.5, 1.0, 71), PlayedNote(1.0, 1.5, 65), PlayedNote(1.5, 2.0, 62))
        val base = KeyBase(notes, 7, Scale.Major, 0)
        val inA = NoteShaper.rekeyFromBase(base, null, 9, Scale.Major, 0)
        // While the base is kept, going back gives every note back, the blue F included.
        assertEquals(notes, NoteShaper.rekeyFromBase(base, null, 7, Scale.Major, 0))
        // Editing any one note drops the base (HumStore.saveNotes): the snapped notes are the new base.
        val edited = inA.toMutableList().also { it[0] = it[0].copy(midi = it[0].midi + 2) }
        val back = NoteShaper.rekeyFromBase(KeyBase(edited, 9, Scale.Major, 0), null, 7, Scale.Major, 0)
        assertNotEquals("blue F4 comes back", 65, back[2].midi)
    }
}
