package com.riffley.app.data

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Drum sounds, in the order the groove library and the engine use (Drums.h). */
enum class DrumPiece(val fileName: String, val layers: Int) {
    Kick("kick", 3), Snare("snare", 3), Sidestick("sidestick", 2),
    HihatClosed("hihat_closed", 3), HihatOpen("hihat_open", 3), HihatPedal("hihat_pedal", 2),
    TomHigh("tom_high", 3), TomMid("tom_mid", 3), TomLow("tom_low", 3),
    Crash("crash", 3), Ride("ride", 3), RideBell("ride_bell", 2),
}

/** One hit of a groove on a 16th-note grid, with the drummer's exact timing. */
data class GrooveHit(
    /** 16th note in the 2-bar groove, 0..31. */
    val step: Int,
    /** How far off the grid the drummer played it, in 16ths (-0.5..0.5). */
    val offset: Float,
    val piece: DrumPiece,
    /** 1..127, as played. */
    val velocity: Int,
)

/** Two bars of a real drummer's beat from the Groove MIDI Dataset. */
data class Groove(
    val id: Int,
    val style: String,
    /** The tempo it was played at. */
    val bpm: Int,
    val drummer: Int,
    /** Which recorded performance it was cut from. */
    val performance: Int,
    val hits: List<GrooveHit>,
) {
    companion object {
        const val BARS = 2
        const val STEPS = 32
    }
}

/**
 * Reads the bundled groove library, assets/drums/grooves.bin, written by
 * tools/drums/build_grooves.py (see there for the format).
 */
object GrooveLibrary {
    const val ASSET = "drums/grooves.bin"

    fun parse(bytes: ByteArray): List<Groove> {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = ByteArray(4).also { b.get(it) }
        require(String(magic, Charsets.US_ASCII) == "RGRV") { "Not a groove library" }
        val version = b.short.toInt() and 0xffff
        require(version == 1) { "Unknown groove library version $version" }
        val pieceCount = b.get().toInt() and 0xff
        val styleCount = b.get().toInt() and 0xff
        val styles = List(styleCount) {
            val len = b.get().toInt() and 0xff
            String(ByteArray(len).also { b.get(it) }, Charsets.UTF_8)
        }
        val count = b.short.toInt() and 0xffff
        val pieces = DrumPiece.entries
        return List(count) { id ->
            val style = b.get().toInt() and 0xff
            val bpm = b.short.toInt() and 0xffff
            val drummer = b.get().toInt() and 0xff
            val performance = b.short.toInt() and 0xffff
            val hitCount = b.get().toInt() and 0xff
            val hits = ArrayList<GrooveHit>(hitCount)
            repeat(hitCount) {
                val step = b.get().toInt() and 0xff
                val offset = b.get() / 100f
                val piece = b.get().toInt() and 0xff
                val velocity = b.get().toInt() and 0xff
                if (piece < pieces.size && piece < pieceCount) hits.add(GrooveHit(step, offset, pieces[piece], velocity))
            }
            Groove(id, styles.getOrElse(style) { "" }, bpm, drummer, performance, hits)
        }
    }

    /** "hiphop" -> "Hip-hop" and so on. */
    fun styleLabel(style: String): String = when (style) {
        "hiphop" -> "Hip-hop"
        "neworleans" -> "New Orleans"
        "afrocuban" -> "Afro-Cuban"
        "middleeastern" -> "Middle Eastern"
        else -> style.replaceFirstChar { it.uppercase() }
    }
}

/** 16-bit PCM WAV (as in assets/drums/kit) to floats; mono, or the first channel. */
fun decodeWav16(bytes: ByteArray): FloatArray {
    val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    require(bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF") { "Not a WAV file" }
    var pos = 12
    var channels = 1
    var bits = 16
    while (pos + 8 <= bytes.size) {
        val id = String(bytes, pos, 4, Charsets.US_ASCII)
        val size = b.getInt(pos + 4)
        val body = pos + 8
        if (id == "fmt ") {
            channels = b.getShort(body + 2).toInt()
            bits = b.getShort(body + 14).toInt()
        } else if (id == "data") {
            require(bits == 16) { "Only 16-bit WAV is supported" }
            val frames = minOf(size, bytes.size - body) / (2 * channels)
            return FloatArray(frames) { i -> b.getShort(body + i * 2 * channels) / 32768f }
        }
        pos = body + size + (size and 1)
    }
    error("WAV has no data")
}
