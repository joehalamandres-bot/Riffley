package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveHumTest {
    private fun line(from: Double, midis: List<Float>) =
        midis.mapIndexed { i, m -> LivePitch(from + i * LiveHum.STEP_SECONDS, m) }

    @Test
    fun midiOfMatchesA4() {
        assertEquals(69f, LiveHum.midiOf(440f), 0.001f)
        assertEquals(0f, LiveHum.midiOf(0f), 0f)
    }

    @Test
    fun steadyHumsBecomeNotes() {
        val points = line(0.0, List(10) { 60.1f }) + line(0.4, List(10) { 64.2f })
        val notes = LiveHum.notes(points)
        assertEquals(listOf(60, 64), notes.map { it.midi })
        assertEquals(0.0, notes[0].start, 1e-9)
        assertEquals(0.4, notes[1].start, 1e-9)
    }

    @Test
    fun wobbleStaysOneNoteAndBlipsAreDropped() {
        val wobble = line(0.0, List(12) { i -> if (i % 2 == 0) 62.4f else 61.7f })
        assertEquals(listOf(62), LiveHum.notes(wobble).map { it.midi })
        val blip = line(0.0, listOf(70f))
        assertEquals(0, LiveHum.notes(blip).size)
    }

    @Test
    fun silenceSplitsARepeatedNote() {
        val points = line(0.0, List(5) { 57f }) + line(0.5, List(5) { 57f })
        assertEquals(2, LiveHum.notes(points).size)
    }
}
