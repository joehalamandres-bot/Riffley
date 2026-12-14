package com.riffley.app.data

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * One track's sound: tone (bass, middle, treble), how much it is evened out
 * (compression), where it sits left to right, and how much of the shared room
 * (reverb) and echo it gets. The engine runs the same chain for Play and for
 * the exported demo.
 *
 * Every track starts from [TrackFx.defaultFor], tuned so a demo sounds finished
 * without touching anything: a little room on everything, the guitar and the
 * melody spread slightly apart, phone-mic boom taken off the guitar.
 */
data class TrackFx(
    /** Low shelf at 120 Hz, in dB (-12..12). */
    val bass: Float = 0f,
    /** Wide bell at 1 kHz, in dB (-12..12). */
    val middle: Float = 0f,
    /** High shelf at 6 kHz, in dB (-12..12). */
    val treble: Float = 0f,
    /** Compression, 0 (off) .. 1 (squashed), with make-up gain. */
    val evenOut: Float = 0f,
    /** -1 left .. 1 right. */
    val pan: Float = 0f,
    /** Send to the shared reverb, 0..1. */
    val room: Float = 0f,
    /** Send to the shared tempo echo (a dotted eighth), 0..1. */
    val echo: Float = 0f,
    /** Rumble filter in Hz, 0 = off. Not shown: set per kind of track. */
    val lowCut: Float = 0f,
) {
    /** The engine's order (see FxSettings in core/Effects.h). */
    fun toEngine(): FloatArray = floatArrayOf(lowCut, bass, middle, treble, evenOut, pan, room, echo)

    fun clamped() = copy(
        bass = bass.coerceIn(-MAX_DB, MAX_DB),
        middle = middle.coerceIn(-MAX_DB, MAX_DB),
        treble = treble.coerceIn(-MAX_DB, MAX_DB),
        evenOut = evenOut.coerceIn(0f, 1f),
        pan = pan.coerceIn(-1f, 1f),
        room = room.coerceIn(0f, 1f),
        echo = echo.coerceIn(0f, 1f),
        lowCut = lowCut.coerceIn(0f, 400f),
    )

    fun encode(): String = toEngine().joinToString(",")

    companion object {
        const val MAX_DB = 12f

        /** Smart defaults for each kind of track. */
        fun defaultFor(lane: Lane): TrackFx = when (lane) {
            // Phone-mic guitar: take off the boom, a touch of sparkle, even out
            // the strumming, a small room, a little left of centre.
            Lane.Guitar -> TrackFx(bass = -2f, treble = 2f, evenOut = 0.35f, pan = -0.15f, room = 0.22f, lowCut = 80f)
            // Kit samples are already produced: a bit of weight, glue and room.
            Lane.Drums -> TrackFx(bass = 1.5f, treble = 1f, evenOut = 0.3f, room = 0.08f, lowCut = 30f)
            // A hummed instrument part: more room and a soft echo so it floats
            // over the guitar, a little right of centre.
            else -> TrackFx(treble = 1f, evenOut = 0.15f, pan = 0.2f, room = 0.3f, echo = 0.1f, lowCut = 50f)
        }

        fun decode(s: String): TrackFx? {
            val v = s.split(",").map { it.toFloatOrNull() ?: return null }
            if (v.size < 8) return null
            return TrackFx(lowCut = v[0], bass = v[1], middle = v[2], treble = v[3], evenOut = v[4], pan = v[5],
                room = v[6], echo = v[7]).clamped()
        }
    }
}

/** Every track's [TrackFx], by lane. Lanes never changed use their defaults. */
data class Effects(val byLane: Map<String, TrackFx> = emptyMap()) {
    operator fun get(lane: Lane): TrackFx = byLane[key(lane)] ?: TrackFx.defaultFor(lane)
    fun with(lane: Lane, fx: TrackFx) = Effects(byLane + (key(lane) to fx.clamped()))
    fun reset(lane: Lane) = Effects(byLane - key(lane))
    fun isDefault(lane: Lane) = key(lane) !in byLane

    /** "Guitar=0,1,2,...;Melody=..." for saving. */
    fun encode(): String = byLane.entries.joinToString(";") { "${it.key}=${it.value.encode()}" }

    companion object {
        fun key(lane: Lane): String = lane.key

        fun decode(s: String?): Effects {
            if (s.isNullOrBlank()) return Effects()
            val map = s.split(";").mapNotNull { entry ->
                val (k, v) = entry.split("=", limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
                TrackFx.decode(v)?.let { k to it }
            }.toMap()
            return Effects(map)
        }
    }
}

/** Words for the controls, so the sheet reads like a musician talks. */
object FxLabels {
    fun pan(p: Float): String {
        val pct = (abs(p) * 100).roundToInt()
        return when {
            pct < 3 -> "Centre"
            p < 0 -> "Left $pct"
            else -> "Right $pct"
        }
    }

    fun db(v: Float): String {
        val r = (v * 2).roundToInt() / 2f
        return when {
            r == 0f -> "0 dB"
            r > 0 -> "+${fmt(r)} dB"
            else -> "−${fmt(-r)} dB"
        }
    }

    fun percent(v: Float) = "${(v * 100).roundToInt()}%"

    /** One line under the track's volume, e.g. "Reverb 22% · Left 15". */
    fun summary(fx: TrackFx): String = buildList {
        if (fx.room > 0.005f) add("Reverb ${percent(fx.room)}")
        if (fx.echo > 0.005f) add("Delay ${percent(fx.echo)}")
        add(pan(fx.pan))
    }.joinToString(" · ")

    private fun fmt(v: Float) = if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString()
}
