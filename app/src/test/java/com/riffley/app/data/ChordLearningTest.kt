package com.riffley.app.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChordLearningTest {
    private val C = Chord(0, ChordQuality.Major)
    private val Dsus4 = Chord(2, ChordQuality.Sus4)

    private val G = Chord(7, ChordQuality.Major)
    private val Am = Chord(9, ChordQuality.Minor)

    @Test
    fun aConfirmedChartTeachesEveryChordAndSkipsRests() {
        val chart = ChordChart.fromDetected(DetectedChords(listOf(C, C, null, null, Dsus4, Dsus4, Dsus4, Dsus4), 0, false), 4)
        val chroma = List(8) { i -> FloatArray(12) { k -> (i * 12 + k).toFloat() } }
        val t = ChordLearning.labelled(chart.confirm(), chart, chroma, "Dadgad0")
        assertEquals(6, t.beats.size)
        assertEquals(Dsus4, t.beats[2].first)
        assertEquals(48f, t.beats[2].second[0])
    }

    @Test
    fun oneFixTeachesOnlyTheBeatsFixed() {
        // Review: an untouched prediction must not become a label.
        val detected = ChordChart.fromDetected(DetectedChords(List(4) { C } + List(4) { G }, 0, false), 4)
        val chroma = List(8) { i -> FloatArray(12) { i.toFloat() } }
        val fixed = detected.setChord(1, Am)
        val t = ChordLearning.labelled(fixed, detected, chroma, "Standard0")
        assertEquals(4, t.beats.size)
        assertTrue(t.beats.all { it.first == Am })
        assertEquals(4f, t.beats[0].second[0])  // beat 4 onwards
    }

    @Test
    fun splitOrJoinAloneTeachesNothing() {
        val detected = ChordChart.fromDetected(DetectedChords(List(4) { C } + List(4) { G }, 0, false), 4)
        val chroma = List(8) { FloatArray(12) }
        assertEquals(0, ChordLearning.labelled(detected.split(0), detected, chroma, "Standard0").beats.size)
        val split = detected.split(1)
        assertEquals(0, ChordLearning.labelled(split.mergeWithNext(1), detected, chroma, "Standard0").beats.size)
        // Split, then change one half: only that half (2 beats) teaches.
        assertEquals(2, ChordLearning.labelled(split.setChord(2, Am), detected, chroma, "Standard0").beats.size)
    }

    @Test
    fun undoingTheFixLeavesNoLabels() {
        // Undo returns the detector's chart: nothing left to teach, so the store drops the old labels.
        val detected = ChordChart.fromDetected(DetectedChords(List(4) { C } + List(4) { G }, 0, false), 4)
        val chroma = List(8) { FloatArray(12) }
        assertEquals(0, ChordLearning.labelled(detected, detected, chroma, "Standard0").beats.size)
        // Without the detector's chart (nothing to compare with) only a confirmed chart teaches.
        assertEquals(0, ChordLearning.labelled(detected.setChord(0, Am), null, chroma, "Standard0").beats.size)
    }

    @Test
    fun confirmedSurvivesSaving() {
        val chart = ChordChart.fromDetected(DetectedChords(List(4) { C }, 0, false), 4).confirm()
        assertTrue(ChordChart.decode(ChordChart.encode(chart))!!.confirmed)
        // Charts saved before the flag existed load as not confirmed.
        val old = "riffley-chords 1\n4 0 Major 1\n0 4 0 0 -1\n"
        assertFalse(ChordChart.decode(old)!!.confirmed)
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
        val std = GuitarTuning.Standard
        assertEquals("C", GuitarSetup.shapeName(Chord(2, ChordQuality.Major), std, 0, 2))
        assertNull(GuitarSetup.shapeName(C, std, 0, 0))
        // Review: capo 2 half a step down, a sounding C#/Db is a C shape.
        assertEquals("C", GuitarSetup.shapeName(Chord(1, ChordQuality.Major), std, -1, 2))
        // Half a step down, no capo: a sounding Eb is an E shape.
        assertEquals("E", GuitarSetup.shapeName(Chord(3, ChordQuality.Major), std, -1, 0))
        // Slash bass moves with it: sounding D/F# with capo 2 is C/E.
        assertEquals(GuitarSetup.shapeName(Chord(0, ChordQuality.Major, 4), std, 0, 0) ?: "C/E",
            GuitarSetup.shapeName(Chord(2, ChordQuality.Major, 6), std, 0, 2))
        // Drop C is drop D a whole step down: a sounding C is a D shape.
        assertEquals("D", GuitarSetup.shapeName(C, GuitarTuning.DropC, 0, 0))
        // Altered intervals: no shape is guessed.
        assertNull(GuitarSetup.shapeName(C, GuitarTuning.Dadgad, 0, 2))
        assertNull(GuitarSetup.shapeName(C, GuitarTuning.OpenG, -1, 0))
        assertEquals(listOf(2, 9, 7), GuitarSetup.drones(GuitarTuning.Dadgad, 0, 0).toList())
        assertEquals(0, GuitarSetup.drones(GuitarTuning.Standard, 0, 0).size)
        assertEquals(listOf(39, 44, 49, 54, 58, 63), GuitarSetup.tunedStrings(GuitarTuning.Standard, -1))
    }
}
