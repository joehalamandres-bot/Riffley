package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordArmTest {
    @Test
    fun tappingTheArmedGuitarDisarmsIt() {
        assertNull(RecordArm.tap(Lane.Guitar, Lane.Guitar))
    }

    @Test
    fun tappingAnotherTrackMovesTheArm() {
        assertEquals(Lane.Part(1), RecordArm.tap(Lane.Guitar, Lane.Part(1)))
        assertEquals(Lane.Guitar, RecordArm.tap(Lane.Part(1), Lane.Guitar))
    }

    @Test
    fun tappingWithNothingArmedArmsThatTrack() {
        assertEquals(Lane.Guitar, RecordArm.tap(null, Lane.Guitar))
    }

    @Test
    fun micClosedWhenNothingArmedAndTunerShut() {
        assertFalse(RecordArm.micNeeded(permission = true, armed = null, tunerOpen = false))
    }

    @Test
    fun micOpenForAnArmedTrackOrTheTuner() {
        assertTrue(RecordArm.micNeeded(permission = true, armed = Lane.Guitar, tunerOpen = false))
        assertTrue(RecordArm.micNeeded(permission = true, armed = Lane.Part(0), tunerOpen = false))
        assertTrue(RecordArm.micNeeded(permission = true, armed = null, tunerOpen = true))
    }

    @Test
    fun micNeverOpensWithoutPermission() {
        assertFalse(RecordArm.micNeeded(permission = false, armed = Lane.Guitar, tunerOpen = true))
    }
}
