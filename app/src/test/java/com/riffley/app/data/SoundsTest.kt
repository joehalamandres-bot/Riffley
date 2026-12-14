package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SoundsTest {
    @Test
    fun everySampledSoundHasZonesAcrossItsRange() {
        for (sound in Sound.entries.filter { it.folder != null }) {
            val zones = SoundLibrary.parseManifest(File("src/main/assets/${SoundLibrary.manifestPath(sound)}").readText())
            assertTrue("${sound.label} has zones", zones.size >= 10)
            for (z in zones) {
                assertTrue(File("src/main/assets/${SoundLibrary.samplePath(sound, z)}").exists())
                assertTrue(z.root in 20f..110f)
            }
            // Zones no more than an octave apart, so no note is pitched far.
            val roots = zones.map { it.root }.sorted()
            assertTrue(roots.zipWithNext().all { (a, b) -> b - a <= 12f })
        }
    }

    @Test
    fun oldSynthChoicesMapAcross() {
        assertEquals(Sound.Synth, Sound.fromEngineIndex(0))
        assertEquals(Sound.Bass, Sound.fromEngineIndex(1))
        assertEquals(Sound.Piano, Sound.fromEngineIndex(2))
        assertEquals(Sound.Strings, Sound.fromEngineIndex(4))
    }

    @Test
    fun savedSoundPositionsStayPut() {
        // HumStore saves Sound.ordinal: new sounds must only be added at the end.
        assertEquals(
            listOf("Piano", "Strings", "Bass", "Guitar", "Synth", "SoftBass", "UprightBass", "SynthBass"),
            Sound.entries.map { it.name },
        )
        // Each sound has its own engine instrument (0..9).
        assertEquals(Sound.entries.size, Sound.entries.map { it.engineIndex }.toSet().size)
        assertTrue(Sound.entries.all { it.engineIndex in 0..9 })
    }

    @Test
    fun bassDropdownOffersSoftUprightSynthAndKeepsOldBassPlayable() {
        assertEquals(listOf("Soft", "Upright", "Synth"), Sound.BASS_CHOICES.map { it.bassChoiceLabel })
        assertEquals(Sound.SoftBass, Sound.BASS_CHOICES.first())
        // The older Bass is no longer offered, but still counts as a bass and still loads by ordinal and engine index.
        assertTrue(Sound.Bass !in Sound.BASS_CHOICES)
        assertTrue(Sound.Bass.isBass)
        assertEquals(Sound.Bass, Sound.entries[2])
        assertEquals(Sound.Bass, Sound.fromEngineIndex(5))
        assertTrue(Sound.BASS_CHOICES.all { it.isBass })
        assertTrue(listOf(Sound.Piano, Sound.Strings, Sound.Guitar, Sound.Synth).none { it.isBass })
    }
}
