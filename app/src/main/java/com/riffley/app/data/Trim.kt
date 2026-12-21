package com.riffley.app.data

import kotlin.math.floor
import kotlin.math.roundToLong

/** Working out where to cut the end of a take. All positions are in frames from bar 1. */
object TakeTrim {
    /** A cut this close to (or past) the end of the take is not worth making: less than a twentieth of a second. */
    const val NOT_WORTH_CUTTING_FRAMES = 2400L

    /**
     * Where the playing ended: the last stretch clearly louder than the
     * background noise at the end of the take. [peaks] has one value per
     * [framesPerPeak] frames.
     */
    fun soundEndFrames(peaks: FloatArray, framesPerPeak: Long): Long {
        if (peaks.isEmpty()) return 0
        val loudest = peaks.max()
        // Background level: the quiet end of the take (last quarter second).
        val tail = peaks.copyOfRange(maxOf(0, peaks.size - 25), peaks.size).sorted()
        val background = tail[tail.size / 2]
        val threshold = minOf(loudest * 0.5f, maxOf(loudest * 0.08f, background * 2.5f))
        var last = peaks.size - 1
        while (last > 0 && peaks[last] < threshold) last--
        return (last + 1) * framesPerPeak
    }

    /**
     * The bar line to cut at after a take: the one where the playing ended,
     * allowing the last chord to ring up to a third of a bar past it.
     * Returns null when there is nothing worth cutting.
     */
    fun autoTrim(peaks: FloatArray, framesPerPeak: Long, barFrames: Double, fullFrames: Long): Long? {
        if (barFrames <= 0 || fullFrames <= 0) return null
        val soundEnd = soundEndFrames(peaks, framesPerPeak)
        val bars = maxOf(1.0, floor((soundEnd + barFrames * 0.3) / barFrames))
        return cutAt(bars, barFrames, fullFrames)
    }

    /** The bar line nearest to [frames], for dragging the end by hand. Null = keep the whole take. */
    fun snapToBar(frames: Double, barFrames: Double, fullFrames: Long): Long? {
        if (barFrames <= 0) return null
        val bars = maxOf(1.0, Math.round(frames / barFrames).toDouble())
        return cutAt(bars, barFrames, fullFrames)
    }

    private fun cutAt(bars: Double, barFrames: Double, fullFrames: Long): Long? {
        val cut = (bars * barFrames).roundToLong()
        // Less than a twentieth of a second to cut: not worth it.
        return if (cut >= fullFrames - NOT_WORTH_CUTTING_FRAMES) null else cut
    }
}
