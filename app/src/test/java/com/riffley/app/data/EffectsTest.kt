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
        // Every track starts in the centre.
        for (lane in listOf(Lane.Guitar, Lane.Melody, Lane.Drums)) assertEquals(0f, fx[lane].pan)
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
            .with(Lane.Drums, TrackFx(room = 0f, reverbType = ReverbType.Spring, delayType = DelayType.PingPong, compType = CompType.Squash))
        assertEquals(fx, Effects.decode(fx.encode()))
        assertEquals(Effects(), Effects.decode(null))
        assertEquals(Effects(), Effects.decode("garbage"))
    }

    @Test
    fun ideasSavedBeforeTypesGetTheDefaultTypes() {
        val old = TrackFx.decode("80,-2,0,2,0.35,-0.15,0.22,0")!!
        assertEquals(-0.15f, old.pan)  // what was saved stays
        assertEquals(ReverbType.Room, old.reverbType)
        assertEquals(DelayType.DottedEighth, old.delayType)
        assertEquals(CompType.Gentle, old.compType)
        // An unknown type number falls back too.
        assertEquals(ReverbType.Room, TrackFx.decode("0,0,0,0,0,0,0,0,9,1,0")!!.reverbType)
    }

    @Test
    fun engineOrderMatchesTheNativeSide() {
        // FxSettings::fromArray: low cut, bass, middle, treble, squash, pan, reverb, echo,
        // reverb type, delay type, compression type.
        val v = TrackFx(bass = 1f, middle = 2f, treble = 3f, evenOut = 0.4f, pan = 0.5f, room = 0.6f, echo = 0.7f, lowCut = 80f,
            reverbType = ReverbType.Hall, delayType = DelayType.Slapback, compType = CompType.Punchy).toEngine()
        assertEquals(listOf(80f, 1f, 2f, 3f, 0.4f, 0.5f, 0.6f, 0.7f, 1f, 3f, 1f), v.toList())
        // The engine's enums (core/Effects.h) have the same order and count.
        assertEquals(4, ReverbType.entries.size)
        assertEquals(5, DelayType.entries.size)
        assertEquals(3, CompType.entries.size)
    }

    @Test
    fun labelsReadLikeAMusicianTalks() {
        assertEquals("Centre", FxLabels.pan(0.01f))
        assertEquals("Left 15", FxLabels.pan(-0.15f))
        assertEquals("+2 dB", FxLabels.db(2f))
        assertEquals("−1.5 dB", FxLabels.db(-1.5f))
        assertEquals("Room reverb 22% · Centre", FxLabels.summary(TrackFx.defaultFor(Lane.Guitar)))
        assertEquals("Hall reverb 30% · Dotted 1/8 delay 10% · Centre",
            FxLabels.summary(TrackFx.defaultFor(Lane.Melody).copy(reverbType = ReverbType.Hall)))
    }

    @Test
    fun newBassIsCentredAndDryButKeepsOrdinaryCompressionAndEq() {
        val d = TrackFx.defaultFor(Lane.Part(0))
        val b = TrackFx.newBass()
        assertEquals(0f, b.pan, 0f)
        assertEquals(0f, b.room, 0f)
        assertEquals(0f, b.echo, 0f)
        assertEquals(d.evenOut, b.evenOut, 0f)
        assertEquals(d.compType, b.compType)
        assertEquals(d.bass, b.bass, 0f)
        assertEquals(d.middle, b.middle, 0f)
        assertEquals(d.treble, b.treble, 0f)
    }

    @Test
    fun otherLanesAndStoredBassSettingsAreUnchangedByTheNewBassDefault() {
        // Defaults for existing/unstored lanes still carry their room and echo.
        assertTrue(TrackFx.defaultFor(Lane.Part(2)).room > 0f)
        val stored = Effects().with(Lane.Part(1), TrackFx(room = 0.5f, pan = 0.3f))
        val back = Effects.decode(stored.encode())
        assertEquals(0.5f, back[Lane.Part(1)].room, 1e-6f)
    }
}
