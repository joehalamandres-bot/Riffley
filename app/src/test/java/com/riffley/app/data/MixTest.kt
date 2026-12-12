package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MixTest {
    @Test
    fun everythingPlaysByDefault() {
        val mix = Mix()
        assertTrue(mix.audible(Lane.Guitar))
        assertTrue(mix.audible(Lane.Melody))
    }

    @Test
    fun muteSilencesOnlyThatLane() {
        val mix = Mix().toggleMute(Lane.Guitar)
        assertFalse(mix.audible(Lane.Guitar))
        assertTrue(mix.audible(Lane.Melody))
        assertTrue(mix.toggleMute(Lane.Guitar).audible(Lane.Guitar))
    }

    @Test
    fun soloPlaysOnlySoloedLanes() {
        val mix = Mix().toggleSolo(Lane.Melody)
        assertFalse(mix.audible(Lane.Guitar))
        assertTrue(mix.audible(Lane.Melody))
        val both = mix.toggleSolo(Lane.Guitar)
        assertTrue(both.audible(Lane.Guitar))
        assertTrue(both.audible(Lane.Melody))
    }

    @Test
    fun muteWinsOverSolo() {
        val mix = Mix().toggleSolo(Lane.Guitar).toggleMute(Lane.Guitar)
        assertFalse(mix.audible(Lane.Guitar))
        assertFalse(mix.audible(Lane.Melody))
    }

    @Test
    fun volumeIsPerLaneAndKeptInRange() {
        val mix = Mix().setVolume(Lane.Melody, 0.5f)
        assertEquals(0.5f, mix[Lane.Melody].volume, 0f)
        assertEquals(1f, mix[Lane.Guitar].volume, 0f)
        assertEquals(MAX_VOLUME, mix.setVolume(Lane.Guitar, 9f)[Lane.Guitar].volume, 0f)
        assertEquals(0f, mix.setVolume(Lane.Guitar, -1f)[Lane.Guitar].volume, 0f)
        // Changing the volume leaves mute and solo alone.
        assertTrue(mix.toggleMute(Lane.Melody).setVolume(Lane.Melody, 1.2f)[Lane.Melody].muted)
    }

    @Test
    fun quietTakesAreBoostedUpToFourTimes() {
        assertEquals(1f, Levels.takeGain(floatArrayOf()), 0f)
        assertEquals(1f, Levels.takeGain(floatArrayOf(0.9f)), 0f) // never turned down
        assertEquals(2f, Levels.takeGain(floatArrayOf(0.1f, 0.3f)), 1e-4f)
        assertEquals(4f, Levels.takeGain(floatArrayOf(0.01f)), 0f)
        assertEquals(1f, Levels.takeGain(floatArrayOf(0f)), 0f) // silence stays as it is
    }
}
