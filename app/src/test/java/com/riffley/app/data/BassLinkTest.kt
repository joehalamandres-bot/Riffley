package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class BassLinkTest {
    private val bass = listOf(PlayedNote(0.0, 0.5, 40), PlayedNote(0.5, 1.0, 47))
    private val piano = listOf(PlayedNote(0.0, 1.0, 60))

    @Test
    fun aReusedSlotIsNotTheBass() {
        // Bass written on slot 1, undone, a piano added: it gets slot 1 again but a new id.
        val bassId = BassLink.newPartId(Random(1))
        val meta = ChordMeta(bassPart = 1, written = bass, bassPartId = bassId)
        assertEquals(1, BassLink.bassTrack(meta, listOf(PartIdentity(1, bassId, bass))))
        assertEquals(1, Parts.freeIndex(listOf(0)))
        val pianoId = BassLink.newPartId(Random(2))
        assertNotEquals(bassId, pianoId)
        val now = listOf(PartIdentity(0, 7L, emptyList()), PartIdentity(1, pianoId, piano))
        assertEquals(-1, BassLink.bassTrack(meta, now))  // Write bass makes a new track, the piano is untouched
        assertFalse(BassLink.follows(meta, now))
        // Even a piano that happens to hold the same notes is not the bass.
        assertEquals(-1, BassLink.bassTrack(meta, listOf(PartIdentity(1, pianoId, bass))))
    }

    @Test
    fun aSecondBassTrackIsToldApartById() {
        // Review: an instrument name can't tell two Bass tracks apart; the id can.
        val written = ChordMeta(bassPart = 2, written = bass, bassPartId = 11L)
        val parts = listOf(PartIdentity(1, 22L, bass), PartIdentity(2, 11L, bass))
        assertEquals(2, BassLink.bassTrack(written, parts))
        assertTrue(BassLink.follows(written, parts))
        assertFalse(BassLink.follows(written, listOf(PartIdentity(2, 11L, piano))))  // edited by hand
    }

    @Test
    fun metaSavesItsTrackId() {
        val m = ChordMeta(bassPart = 3, style = BassStyle.Walking, detectedAt = 99L, written = bass, bassPartId = -1234567890123L)
        assertEquals(m, ChordMeta.decode(ChordMeta.encode(m)))
        // Saved by PR 24 (no id): loads with id 0.
        val old = ChordMeta.decode("1 RootFifth 5\n0.0 0.5 40\n0.5 1.0 47")
        assertEquals(1, old.bassPart)
        assertEquals(0L, old.bassPartId)
        assertEquals(bass, old.written)
    }

    @Test
    fun oldLinksAreKeptOnlyWhenTheSlotStillPlaysTheWrittenBass() {
        val old = ChordMeta(bassPart = 1, written = bass)
        val kept = BassLink.migrate(old, listOf(PartIdentity(1, 5L, bass)))
        assertEquals(5L, kept.bassPartId)
        assertEquals(1, BassLink.bassTrack(kept, listOf(PartIdentity(1, 5L, bass))))
        // Slot reused (or bass edited): the link goes, nothing is written over.
        assertEquals(-1, BassLink.migrate(old, listOf(PartIdentity(1, 5L, piano))).bassPart)
        assertEquals(-1, BassLink.migrate(old, emptyList()).bassPart)
        // Already has an id: untouched.
        val withId = old.copy(bassPartId = 9L)
        assertEquals(withId, BassLink.migrate(withId, emptyList()))
    }

    @Test
    fun newPartsGetFreshIds() {
        val a = Parts.newSettings(Sound.Bass, null)
        val b = Parts.newSettings(Sound.Piano, a)
        assertNotEquals(0L, a.partId)
        assertNotEquals(a.partId, b.partId)
    }
}
