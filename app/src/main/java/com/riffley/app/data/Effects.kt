package com.riffley.app.data

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * One track's sound: tone (bass, middle, treble), how much it is evened out
 * (compression), where it sits left to right, and how much reverb and delay
 * it gets, each with a type. The engine runs the same chain for Play and for
 * the exported demo.
 *
 * Every track starts from [TrackFx.defaultFor], tuned so a demo sounds finished
 * without touching anything: a little room on everything, every track in the
 * centre, phone-mic boom taken off the guitar.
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
    val reverbType: ReverbType = ReverbType.Room,
    val delayType: DelayType = DelayType.DottedEighth,
    val compType: CompType = CompType.Gentle,
) {
    /** The engine's order (see FxSettings in core/Effects.h); types as their engine index. */
    fun toEngine(): FloatArray = floatArrayOf(lowCut, bass, middle, treble, evenOut, pan, room, echo,
        reverbType.ordinal.toFloat(), delayType.ordinal.toFloat(), compType.ordinal.toFloat())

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
            Lane.Guitar -> TrackFx(bass = -2f, treble = 2f, evenOut = 0.35f, room = 0.22f, lowCut = 80f)
            // Kit samples are already produced: a bit of weight, glue and room.
            Lane.Drums -> TrackFx(bass = 1.5f, treble = 1f, evenOut = 0.3f, room = 0.08f, lowCut = 30f)
            // A hummed instrument part: more room and a soft echo so it floats
            // over the guitar.
            else -> TrackFx(treble = 1f, evenOut = 0.15f, room = 0.3f, echo = 0.1f, lowCut = 50f)
        }

        /**
         * A newly written bass track: centred and dry (no reverb or delay), with the
         * ordinary compression and EQ. Stored explicitly, so changing it never touches
         * the saved settings of bass tracks that already exist.
         */
        fun newBass(): TrackFx = defaultFor(Lane.Part(0)).copy(pan = 0f, room = 0f, echo = 0f)

        fun decode(s: String): TrackFx? {
            val v = s.split(",").map { it.toFloatOrNull() ?: return null }
            if (v.size < 8) return null
            // Ideas saved before the types existed have 8 values: they get the defaults.
            fun <T> type(i: Int, all: List<T>, fallback: T) = v.getOrNull(i)?.toInt()?.let { all.getOrNull(it) } ?: fallback
            return TrackFx(lowCut = v[0], bass = v[1], middle = v[2], treble = v[3], evenOut = v[4], pan = v[5],
                room = v[6], echo = v[7],
                reverbType = type(8, ReverbType.entries, ReverbType.Room),
                delayType = type(9, DelayType.entries, DelayType.DottedEighth),
                compType = type(10, CompType.entries, CompType.Gentle)).clamped()
        }
    }
}

/** Reverb types, in the engine's order (ReverbType in core/Effects.h). */
enum class ReverbType(val label: String) { Room("Room"), Hall("Hall"), Plate("Plate"), Spring("Spring") }

/** Delay types, in the engine's order (EchoType in core/Effects.h). */
enum class DelayType(val label: String) {
    Quarter("1/4"), DottedEighth("Dotted 1/8"), Eighth("1/8"), Slapback("Slapback"), PingPong("Ping-pong")
}

/** Compression types, in the engine's order (CompType in core/Effects.h). */
enum class CompType(val label: String) { Gentle("Gentle"), Punchy("Punchy"), Squash("Squash") }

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

    /** One line under the track's volume, e.g. "Room reverb 22% · Centre". */
    fun summary(fx: TrackFx): String = buildList {
        if (fx.room > 0.005f) add("${fx.reverbType.label} reverb ${percent(fx.room)}")
        if (fx.echo > 0.005f) add("${fx.delayType.label} delay ${percent(fx.echo)}")
        add(pan(fx.pan))
    }.joinToString(" · ")

    private fun fmt(v: Float) = if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString()
}
