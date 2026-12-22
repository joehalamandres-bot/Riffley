package com.riffley.app.data

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * The musical grid laid over a guitar take, in whole frames: where bar lines fall, how many bars a take
 * covers, where a recording that continues it starts, and where the bar counter is. One place, so the
 * splice, the cut, the recording stop and the display can never disagree by a frame, and nothing
 * is worked out from a bar count remembered under an older tempo or time signature.
 *
 * All positions are frames from bar 1 (song frame 0). A take is never measured in bars that were
 * counted earlier: [extentFrames] comes from the frames the engine holds and the cut in force, and the
 * bars come from the grid as it is now.
 */
object TakeGrid {
    /**
     * A take that runs less than this fraction of a bar past a bar line still counts as ending on it
     * (the long-standing display rule, so saved ideas keep their bar count).
     */
    const val BAR_TOLERANCE = 0.01

    /** Frames in one bar, not rounded: bar lines are rounded one by one with [barLine], never summed. */
    fun barFrames(beatsPerBar: Int, bpm: Int, sampleRate: Int): Double =
        beatsPerBar * 60.0 / bpm * sampleRate

    /** The frame where bar [bars] + 1 starts (0 = the start of bar 1): the one rounding rule for every bar line. */
    fun barLine(bars: Int, barFrames: Double): Long = (bars * barFrames).roundToLong()

    /**
     * The frames of the take that are shown and played: up to its cut, or all of it. A cut past the end
     * of the take (or none) is the whole take.
     */
    fun extentFrames(fullFrames: Long, cutFrames: Long): Long =
        if (cutFrames in 0 until fullFrames) cutFrames else maxOf(0L, fullFrames)

    /**
     * Bars the drums (and the screen) cover for a guitar of [fullFrames] cut at [cutFrames]: its whole bars, or 8 bars
     * before there is a take. [cutFrames] is the cut of the recording the engine holds (see UnsavedTakes.effectiveCut).
     */
    fun barsFor(fullFrames: Long, cutFrames: Long, barFrames: Double): Int {
        val extent = extentFrames(fullFrames, cutFrames)
        return if (extent <= 0L) 8 else barsCovering(extent, barFrames)
    }

    /**
     * Whole bars a take of [extent] frames covers (at least 1): a take that stops a hair after a bar line
     * ([BAR_TOLERANCE]) ends on it, any more starts another bar.
     */
    fun barsCovering(extent: Long, barFrames: Double): Int {
        if (barFrames <= 0.0) return 1
        return ceil(extent / barFrames - BAR_TOLERANCE).toInt().coerceAtLeast(1)
    }

    /** Where recording that continues a take starts, worked out from the take and the grid as they are now. */
    data class ContinuePoint(
        /** Bars of the take that stay: the new bars start as bar [bars] + 1. */
        val bars: Int,
        /** Song frame the new recording starts at (the bar line after [bars] bars). */
        val startFrame: Long,
        /** The end of the take as shown and played: the audio before it must survive the join. */
        val keepUntil: Long,
    ) {
        /** The bar number the continuation starts at, as shown to the player. */
        val fromBar: Int get() = bars + 1
    }

    /**
     * Where to continue a take of [fullFrames] frames cut at [cutFrames] (-1 = uncut) on a grid of
     * [barFrames]. The start is the first bar line at or after the take's end (give or take
     * [BAR_TOLERANCE]); it never lies before the end by more than that, however the tempo or time
     * signature has changed since the take was recorded.
     */
    fun continuePoint(fullFrames: Long, cutFrames: Long, barFrames: Double): ContinuePoint =
        continuePointAt(extentFrames(fullFrames, cutFrames), barFrames)

    /** [continuePoint] for a take whose shown and played length ([extent], after any cut) is already known. */
    fun continuePointAt(extent: Long, barFrames: Double): ContinuePoint {
        val bars = barsCovering(extent, barFrames)
        return ContinuePoint(bars, barLine(bars, barFrames), extent)
    }

    /**
     * The cut to put on a take that has just been recorded, or null to leave it whole.
     *
     * [recordBars] > 0: the player asked for that many bars. They are counted from where the recording
     * started, so the take should end [recordBars] after the [keepBars] it continued (0 for a new take): the end
     * is absolute. A recording stopped early ends short of it and is left whole.
     * [recordBars] = 0: the bar line where the playing ended ([TakeTrim.autoTrim]); a continuation is never cut
     * back into the [keepBars] bars it continued.
     */
    fun cutForNewTake(
        peaks: FloatArray,
        framesPerPeak: Long,
        barFrames: Double,
        fullFrames: Long,
        recordBars: Int,
        keepBars: Int,
    ): Long? {
        if (recordBars > 0) return TakeTrim.snapToBar((keepBars + recordBars) * barFrames, barFrames, fullFrames)
        val cut = TakeTrim.autoTrim(peaks, framesPerPeak, barFrames, fullFrames)
        if (keepBars <= 0) return cut
        val floorFrames = barLine(keepBars, barFrames)
        if (cut == null || cut >= floorFrames) return cut
        // The playing seems to end inside the bars that were kept: nothing new is hidden by cutting at their end.
        return if (floorFrames >= fullFrames - TakeTrim.NOT_WORTH_CUTTING_FRAMES) null else floorFrames
    }

    /**
     * The bar (1 = the first) that song frame [songFrame] is in; 0 before the song starts. Agrees with
     * [barLine] to the frame: the frame of a bar line is the first frame of its bar.
     */
    fun barAtFrame(songFrame: Long, barFrames: Double): Int {
        if (songFrame < 0 || barFrames <= 0.0) return 0
        var bars = floor(songFrame / barFrames).toInt()
        while (barLine(bars + 1, barFrames) <= songFrame) bars++
        while (bars > 0 && barLine(bars, barFrames) > songFrame) bars--
        return bars + 1
    }
}
