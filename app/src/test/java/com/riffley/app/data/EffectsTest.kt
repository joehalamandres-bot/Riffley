package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EffectsTest {
    @Test
    fun untouchedLanesUseTheirSmartDefaults() {
        val fx = Effects()
        assertEquals(TrackFx.defaultFor(Lane.Guitar), fx[Lane.Guitar])
        assertTrue(fx.isDefault(Lane.Drums))
        // Every kind of track gets some room so the demo doesn't sound dry.
        for (lane in listOf(Lane.Guitar, Lane.Melody, Lane.Drums)) assertTrue(fx[lane].room > 0f)
        // Guitar and melody sit on opposite sides of centre.
        assertTrue(fx[Lane.Guitar].pan < 0f && fx[Lane.Melody].pan > 0f)
    }

    @Test
    fun changesAreClampedAndResetGoesBackToDefault() {
        val changed = Effects().with(Lane.Guitar, TrackFx(bass = 40f, pan = -3f, room = 2f))
        assertEquals(TrackFx.MAX_DB, changed[Lane.Guitar].bass)
        assertEquals(-1f, changed[Lane.Guitar].pan)
        assertEquals(1f, changed[Lane.Guitar].room)
        assertFalse(changed.isDefault(Lane.Guitar))
        assertEquals(TrackFx.defaultFor(Lane.Guitar), changed.reset(Lane.Guitar)[Lane.Guitar])
    }

    @Test
    fun savedEffectsComeBackTheSame() {
        val fx = Effects()
            .with(Lane.Guitar, TrackFx(bass = -3.5f, middle = 1f, treble = 2f, evenOut = 0.4f, pan = -0.25f, room = 0.3f, echo = 0.05f, lowCut = 80f))
            .with(Lane.Drums, TrackFx(room = 0f))
        assertEquals(fx, Effects.decode(fx.encode()))
        assertEquals(Effects(), Effects.decode(null))
        assertEquals(Effects(), Effects.decode("garbage"))
    }

    @Test
    fun engineOrderMatchesTheNativeSide() {
        // FxSettings::fromArray: low cut, bass, middle, treble, squash, pan, reverb, echo.
        val v = TrackFx(bass = 1f, middle = 2f, treble = 3f, evenOut = 0.4f, pan = 0.5f, room = 0.6f, echo = 0.7f, lowCut = 80f).toEngine()
        assertEquals(listOf(80f, 1f, 2f, 3f, 0.4f, 0.5f, 0.6f, 0.7f), v.toList())
    }

    @Test
    fun labelsReadLikeAMusicianTalks() {
        assertEquals("Centre", FxLabels.pan(0.01f))
        assertEquals("Left 15", FxLabels.pan(-0.15f))
        assertEquals("+2 dB", FxLabels.db(2f))
        assertEquals("−1.5 dB", FxLabels.db(-1.5f))
        assertEquals("Reverb 22% · Left 15", FxLabels.summary(TrackFx.defaultFor(Lane.Guitar)))
    }
}
