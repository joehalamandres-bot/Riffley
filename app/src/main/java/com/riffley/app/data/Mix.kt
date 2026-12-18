package com.riffley.app.data

/** The lanes with their own mute and solo buttons: guitar, drums and each instrument track. */
sealed class Lane(
    /** Saved under this name. */
    val key: String,
) {
    data object Guitar : Lane("Guitar")
    data object Drums : Lane("Drums")
    /** Instrument track [index] (0 until [MAX_PARTS]). Part 0 keeps the old "Melody" key. */
    data class Part(val index: Int) : Lane(if (index == 0) "Melody" else "Part$index")

    companion object {
        /** The first instrument track (the only one before there were several). */
        val Melody: Lane = Part(0)
        val all: List<Lane> get() = listOf(Guitar, Drums) + (0 until MAX_PARTS).map { Part(it) }
    }
}

/** One lane's M and S buttons and its volume fader (0..[MAX_VOLUME], 1 = as recorded). */
data class LaneMix(val muted: Boolean = false, val soloed: Boolean = false, val volume: Float = 1f)

const val MAX_VOLUME = 1.5f

/**
 * Mute and solo for every lane, with the usual DAW rules: when any lane is
 * soloed only soloed lanes play, and a muted lane stays silent even when
 * soloed. With nothing pressed, everything plays.
 */
data class Mix(val lanes: Map<Lane, LaneMix> = emptyMap()) {
    operator fun get(lane: Lane): LaneMix = lanes[lane] ?: LaneMix()

    private val anySoloed: Boolean get() = lanes.values.any { it.soloed }

    /** Whether [lane] is heard when Play is pressed. */
    fun audible(lane: Lane): Boolean {
        val m = this[lane]
        return !m.muted && (!anySoloed || m.soloed)
    }

    fun toggleMute(lane: Lane) = with(lane, this[lane].copy(muted = !this[lane].muted))
    fun toggleSolo(lane: Lane) = with(lane, this[lane].copy(soloed = !this[lane].soloed))
    fun setVolume(lane: Lane, volume: Float) = with(lane, this[lane].copy(volume = volume.coerceIn(0f, MAX_VOLUME)))
    /** Back to unmuted, unsoloed, 100% (a new or removed track must not keep an old solo). */
    fun reset(lane: Lane) = Mix(lanes - lane)

    /** Puts [lane] back exactly as [m] (Undo of a removal that reset it). */
    fun restore(lane: Lane, m: LaneMix) = with(lane, m)

    private fun with(lane: Lane, m: LaneMix) = Mix(lanes + (lane to m))
}

/** Playback levels, so a quiet phone-mic take isn't buried under the synth. */
object Levels {
    /** The melody's synth notes sit under the guitar. */
    const val NOTES_GAIN = 0.35f
    private const val TARGET_PEAK = 0.6f
    private const val MAX_BOOST = 4f

    /**
     * Gain that brings a take's loudest moment up to a shared level. Only
     * boosts, never cuts, and by at most 4x (12 dB) so noise stays down.
     */
    fun takeGain(peaks: FloatArray): Float {
        val loudest = peaks.maxOrNull() ?: return 1f
        if (loudest <= 1e-4f) return 1f
        return (TARGET_PEAK / loudest).coerceIn(1f, MAX_BOOST)
    }
}
