package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartsTest {
    @Test
    fun slotsDontOverlap() {
        val used = listOf(Slots.GUITAR, Slots.DRUMS) + Slots.parts.flatMap { listOf(Slots.notes(it), Slots.raw(it)) }
        assertEquals(used.size, used.toSet().size)
        assertTrue(used.all { it in 0 until Slots.COUNT })
        // Part 0 keeps the single melody track's slots, so old ideas load.
        assertEquals(2, Slots.notes(0))
        assertEquals(3, Slots.raw(0))
        for (p in Slots.parts) assertEquals(p, Slots.partOfRaw(Slots.raw(p)))
        assertEquals(-1, Slots.partOfRaw(Slots.GUITAR))
        assertEquals(-1, Slots.partOfRaw(Slots.notes(1)))
    }

    @Test
    fun tappingATrackHeadingOnlyOpensOrFoldsIt() {
        // Strings just added (open); a tap on its heading, the "Hum it" hint included, folds it.
        assertEquals(-1, Parts.openAfterTap(open = 1, tapped = 1))
        assertEquals(1, Parts.openAfterTap(open = -1, tapped = 1))
        assertEquals(2, Parts.openAfterTap(open = 1, tapped = 2))
    }

    @Test
    fun freeIndexFillsGaps() {
        assertEquals(0, Parts.freeIndex(emptyList()))
        assertEquals(1, Parts.freeIndex(listOf(0, 2)))
        assertEquals(-1, Parts.freeIndex(listOf(0, 1, 2, 3)))
    }

    @Test
    fun namesNumberRepeatedSounds() {
        val names = Parts.names(listOf(0 to Sound.Piano, 1 to Sound.Bass, 3 to Sound.Piano, 2 to Sound.Strings))
        assertEquals("Piano", names[0])
        assertEquals("Bass", names[1])
        assertEquals("Strings", names[2])
        assertEquals("Piano 2", names[3])
    }

    @Test
    fun newPartSharesKeyButNotSound() {
        val first = HumSettings(keyRoot = 7, scale = Scale.Minor, quantizeBeats = 0.25, octaveShift = 1, sound = Sound.Piano, chords = true)
        val s = Parts.newSettings(Sound.Bass, first)
        assertEquals(Sound.Bass, s.sound)
        assertEquals(7, s.keyRoot)
        assertEquals(Scale.Minor, s.scale)
        assertEquals(0.25, s.quantizeBeats, 0.0)
        assertEquals(0, s.octaveShift)
        assertFalse(s.chords)
        assertEquals(HumSettings(sound = Sound.Strings, partId = 5L), Parts.newSettings(Sound.Strings, null, partId = 5L))
    }

    @Test
    fun eachPartHasItsOwnLane() {
        val mix = Mix().toggleSolo(Lane.Part(2)).setVolume(Lane.Part(1), 0.5f)
        assertTrue(mix.audible(Lane.Part(2)))
        assertFalse(mix.audible(Lane.Part(1)))
        assertFalse(mix.audible(Lane.Melody))
        assertEquals(0.5f, mix[Lane.Part(1)].volume, 0f)
        assertEquals(Lane.Part(0), Lane.Melody)
        assertEquals("Melody", Lane.Melody.key) // the old saved name
        assertEquals(Lane.all.size, Lane.all.map { it.key }.toSet().size)
        // A removed track's solo doesn't keep silencing the others.
        val after = mix.reset(Lane.Part(2))
        assertTrue(after.audible(Lane.Part(1)))
        assertTrue(after.audible(Lane.Melody))
        assertEquals(0.5f, after[Lane.Part(1)].volume, 0f)
    }
}
