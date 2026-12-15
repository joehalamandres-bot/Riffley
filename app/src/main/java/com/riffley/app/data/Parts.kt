package com.riffley.app.data

/**
 * Instrument tracks ("parts"): up to [MAX_PARTS] hummed or generated note
 * tracks, each with its own sound, notes, mute/solo/arm and volume. A part is
 * known by its index (0 until [MAX_PARTS]); its mix lane is [Lane.Part].
 */
const val MAX_PARTS = 4

/** Where each track lives in the engine (its kMaxTracks slots). */
object Slots {
    const val GUITAR = 0
    const val DRUMS = 4
    /** Engine slots (kMaxTracks). */
    const val COUNT = 12

    // Part 0 keeps the slots the single melody track had (2 and 3), so ideas saved before still load.
    private val NOTES = intArrayOf(2, 5, 7, 9)
    private val RAW = intArrayOf(3, 6, 8, 10)

    /** The part's notes and the cleaned hum. */
    fun notes(part: Int): Int = NOTES[part]
    /** The hum as the mic heard it, guitar and all, with what was playing (for echo removal). */
    fun raw(part: Int): Int = RAW[part]
    /** The part whose hum records onto [slot], or -1. */
    fun partOfRaw(slot: Int): Int = RAW.indexOf(slot)

    val parts: IntRange get() = 0 until MAX_PARTS
}

object Parts {
    /**
     * Which track's card is open after a tap on [tapped]'s heading: it opens, or closes if
     * it was the open one. Closing never removes a track (an empty one just added keeps its
     * place and stays the record target; its Cancel button is what drops it).
     */
    fun openAfterTap(open: Int, tapped: Int): Int = if (open == tapped) -1 else tapped

    /** The lowest free part index, or -1 when all [MAX_PARTS] are used. */
    fun freeIndex(used: Collection<Int>): Int = Slots.parts.firstOrNull { it !in used } ?: -1

    /**
     * Track names: the sound, numbered when two parts share it
     * ("Piano", "Bass", "Piano 2"), in part order.
     */
    fun names(sounds: List<Pair<Int, Sound>>): Map<Int, String> {
        val seen = HashMap<Sound, Int>()
        val total = sounds.groupingBy { it.second }.eachCount()
        return sounds.sortedBy { it.first }.associate { (index, sound) ->
            val n = (seen[sound] ?: 0) + 1
            seen[sound] = n
            index to if ((total[sound] ?: 0) > 1 && n > 1) "${sound.label} $n" else sound.label
        }
    }

    /**
     * Settings for a new part: its sound and a fresh [HumSettings.partId], with
     * key, scale and timing taken from a part already there.
     */
    fun newSettings(sound: Sound, like: HumSettings?, partId: Long = BassLink.newPartId()): HumSettings {
        val base = HumSettings(sound = sound, partId = partId)
        return if (like == null) base else base.copy(
            keyRoot = like.keyRoot, scale = like.scale, keyFromChords = like.keyFromChords, quantizeBeats = like.quantizeBeats,
        )
    }
}
