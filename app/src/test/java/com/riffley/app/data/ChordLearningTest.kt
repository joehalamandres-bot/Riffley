package com.riffley.app.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChordLearningTest {
    private val C = Chord(0, ChordQuality.Major)
    private val Dsus4 = Chord(2, ChordQuality.Sus4)

    @Test
    fun labelsComeFromTheCorrectedChartAndSkipRests() {
        val chart = ChordChart.fromDetected(DetectedChords(listOf(C, C, null, null, Dsus4, Dsus4, Dsus4, Dsus4), 0, false), 4)
        val chroma = List(8) { i -> FloatArray(12) { k -> (i * 12 + k).toFloat() } }
        val t = ChordLearning.labelled(chart, chroma, "Dadgad0")
        assertEquals(6, t.beats.size)
        assertEquals(Dsus4, t.beats[2].first)
        assertEquals(48f, t.beats[2].second[0])
    }

    @Test
    fun saveLoadAndFlattenWithTuningWeights() {
        val x = FloatArray(12) { it / 10f }
        val a = LabelledTake("Standard0", listOf(C to x))
        val b = LabelledTake("Dadgad0", listOf(Dsus4 to x))
        val back = ChordLearning.decode(ChordLearning.encode(a))!!
        assertEquals("Standard0", back.tuningKey)
        assertEquals(C, back.beats[0].first)
        assertArrayEquals(x, back.beats[0].second, 1e-4f)
        assertNull(ChordLearning.decode("junk"))
        val flat = ChordLearning.forDetector(listOf(a, b), "Dadgad0")
        assertEquals(30, flat.size)
        assertEquals(ChordLearning.OTHER_TUNING_WEIGHT, flat[0])
        assertEquals(1f, flat[15])
        assertEquals(2f, flat[16])
        assertEquals(ChordQuality.Sus4.code.toFloat(), flat[17])
    }

    @Test
    fun capoShapes() {
        assertEquals("C", GuitarSetup.shapeName(Chord(2, ChordQuality.Major), 2))
        assertNull(GuitarSetup.shapeName(C, 0))
        assertEquals(listOf(2, 9, 7), GuitarSetup.drones(GuitarTuning.Dadgad, 0, 0).toList())
        assertEquals(0, GuitarSetup.drones(GuitarTuning.Standard, 0, 0).size)
        assertEquals(listOf(39, 44, 49, 54, 58, 63), GuitarSetup.tunedStrings(GuitarTuning.Standard, -1))
    }
}
