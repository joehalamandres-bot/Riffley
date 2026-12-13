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

    /** The shape a capo player fingers for [chord] (a capo-2 "D" is a C shape), or null without a capo. */
    fun shapeName(chord: Chord, capo: Int): String? {
        if (capo <= 0) return null
        return Chord(Math.floorMod(chord.root - capo, 12), chord.quality, chord.bass?.let { Math.floorMod(it - capo, 12) }).name
    }
}
