package com.riffley.app.data

/**
 * The sounds a melody track can play. [engineIndex] is the engine's
 * Instrument number; sampled sounds load from assets/instruments/[folder].
 * [canChord]: offers the Chords toggle (each note becomes a chord in key).
 * Saved settings store the entry's position, so new sounds go at the end.
 */
enum class Sound(val engineIndex: Int, val label: String, val folder: String?, val canChord: Boolean) {
    Piano(3, "Piano", "piano", true),
    Strings(4, "Strings", "strings", true),
    Bass(5, "Bass", "bass", false),
    Guitar(6, "Guitar", "guitar", false),
    Synth(0, "Synth", null, false),
    SoftBass(7, "Soft bass", "softbass", false),
    UprightBass(8, "Upright bass", "upright", false),
    SynthBass(9, "Synth bass", "synthbass", false);

    /** One of the bass voices (including the old "Bass", which is no longer offered). */
    val isBass: Boolean get() = this in BASS_SOUNDS

    /** Name in the bass-sound dropdown: Soft, Upright, Synth. */
    val bassChoiceLabel: String get() = label.removeSuffix(" bass")

    companion object {
        /** The bass voices offered on the bass track, Soft first (the default). The old [Bass] still loads and plays. */
        val BASS_CHOICES: List<Sound> get() = listOf(SoftBass, UprightBass, SynthBass)
        private val BASS_SOUNDS: Set<Sound> get() = setOf(Bass, SoftBass, UprightBass, SynthBass)

        /** Old saves stored 0 lead, 1 bass, 2 keys (synths): map those across. */
        fun fromEngineIndex(i: Int): Sound = when (i) {
            1 -> Bass
            2 -> Piano
            else -> entries.firstOrNull { it.engineIndex == i } ?: Piano
        }
    }
}

/** One recorded note of a sampled sound: "file root_midi layer" in manifest.txt. */
data class SoundZone(val file: String, val root: Float, val layer: Int)

object SoundLibrary {
    /** Rate the build script (tools/instruments) writes the samples at. */
    const val SAMPLE_RATE = 32000

    fun manifestPath(sound: Sound) = "instruments/${sound.folder}/manifest.txt"
    fun samplePath(sound: Sound, zone: SoundZone) = "instruments/${sound.folder}/${zone.file}"

    fun parseManifest(text: String): List<SoundZone> = text.lines().mapNotNull { line ->
        val p = line.trim().split(Regex("\\s+"))
        if (p.size < 3) null else SoundZone(p[0], p[1].toFloat(), p[2].toInt())
    }
}

/** Required credit for the piano (CC BY 3.0); the other sounds are CC0 but credited too. */
const val SOUND_CREDITS = "Piano: Salamander Grand Piano by Alexander Holm (CC BY 3.0). " +
    "Strings: VSCO 2 Community Edition by Versilian Studios (CC0). " +
    "Bass and soft bass: Growlybass, upright bass: Meatbass, and guitar: Black and Green Guitars, " +
    "all by Karoryfer Samples (CC0). Synth bass: made for Riffley."
