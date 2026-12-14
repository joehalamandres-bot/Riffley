package com.riffley.app.data

/**
 * How the guitar is tuned, saved with each idea. [strings] are the open
 * strings low to high (MIDI) before any detune. [drones]: open tunings whose
 * open strings ring under most chords, which the chord detector expects.
 */
enum class GuitarTuning(val label: String, val strings: List<Int>, val drones: Boolean) {
    Standard("Standard (EADGBE)", listOf(40, 45, 50, 55, 59, 64), false),
    DropD("Drop D (DADGBE)", listOf(38, 45, 50, 55, 59, 64), false),
    DoubleDropD("Double drop D (DADGBD)", listOf(38, 45, 50, 55, 59, 62), false),
    Dadgad("DADGAD", listOf(38, 45, 50, 55, 57, 62), true),
    OpenG("Open G (DGDGBD)", listOf(38, 43, 50, 55, 59, 62), true),
    OpenD("Open D (DADF#AD)", listOf(38, 45, 50, 54, 57, 62), true),
    OpenE("Open E (EBEG#BE)", listOf(40, 47, 52, 56, 59, 64), true),
    OpenC("Open C (CGCGCE)", listOf(36, 43, 48, 55, 60, 64), true),
    DropC("Drop C (CGCFAD)", listOf(36, 43, 48, 53, 57, 62), false);

    companion object {
        fun fromName(name: String?): GuitarTuning = entries.firstOrNull { it.name == name } ?: Standard
    }
}

/** Detune choices in semitones (whole guitar), with labels. */
val DETUNE_OPTIONS = listOf(0 to "None", -1 to "½ step down", -2 to "1 step down", -3 to "1½ steps down", 1 to "½ step up")

/** Capo frets offered. */
val CAPO_OPTIONS = (0..9).toList()

object GuitarSetup {
    /** The open strings as they sound, after the detune (what the tuner tunes to; no capo). */
    fun tunedStrings(tuning: GuitarTuning, detune: Int): List<Int> = tuning.strings.map { it + detune }

    /** Pitch classes of the open strings as they ring under chords (detune and capo applied), for drone tunings only. */
    fun drones(tuning: GuitarTuning, detune: Int, capo: Int): IntArray =
        if (!tuning.drones) IntArray(0)
        else tuning.strings.map { Math.floorMod(it + detune + capo, 12) }.distinct().toIntArray()

    /** Learning key: takes in the same tuning teach the detector most. */
    fun key(tuning: GuitarTuning, detune: Int): String = "${tuning.name}$detune"

    /**
     * How far chord shapes sound from their names in [tuning], before detune
     * and capo: 0 for standard and drop D (shapes as in standard on the top
     * strings), -2 for drop C (drop D a whole step down). Null for tunings
     * whose intervals differ (DADGAD, open tunings): there a fingering can't
     * be read off the sounding chord.
     */
    fun shapeOffset(tuning: GuitarTuning): Int? = when (tuning) {
        GuitarTuning.Standard, GuitarTuning.DropD -> 0
        GuitarTuning.DropC -> -2
        else -> null
    }

    /**
     * The shape the player fingers for [chord] (which is the sounding chord,
     * as the detector hears it and the bass plays it): a capo-2 "D" is a C
     * shape, and so is a capo-2 "C#" half a step down. Null when the shape
     * is the chord itself, or the tuning has no standard shapes.
     */
    fun shapeName(chord: Chord, tuning: GuitarTuning, detune: Int, capo: Int): String? {
        val offset = shapeOffset(tuning) ?: return null
        val shift = capo + detune + offset
        if (Math.floorMod(shift, 12) == 0) return null
        return Chord(Math.floorMod(chord.root - shift, 12), chord.quality, chord.bass?.let { Math.floorMod(it - shift, 12) }).name
    }
}
