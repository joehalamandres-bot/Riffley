package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Instrument tracks whose recovery backup must stay as it is: a Delete failed and the track could not
 * be fully put back, so the backup folder holds the only complete copy. While a track is held, nothing
 * may replace its backup (Delete, a new recording, a bar edit, a new track in its slot) until an Undo
 * has brought the track back. The hold is a marker file beside the backup folder, so it survives the
 * app closing; [held] also remembers it in memory in case the marker itself couldn't be written.
 */
class RecoveryHold(private val dir: File) {
    private val inMemory = ConcurrentHashMap.newKeySet<Int>()

    private fun marker(part: Int) = File(dir, (if (part == 0) "hum_previous" else "hum_previous_p$part") + ".incomplete")

    /** Keep [part]'s recovery backup as it is. */
    fun hold(part: Int) {
        inMemory += part
        runCatching { marker(part).writeText("The track was only partly put back; its backup is kept for Undo.") }
    }

    /** [part] is whole again (or was never at risk): its backup may be replaced. */
    fun release(part: Int) {
        inMemory -= part
        marker(part).delete()
    }

    fun isHeld(part: Int): Boolean = part in inMemory || marker(part).exists()

    /** The held tracks among [parts], in order. */
    fun held(parts: Iterable<Int>): List<Int> = parts.filter(::isHeld)

    /** Throws if [part]'s backup is held: the last line of defence for whatever would replace it. */
    fun requireFree(part: Int) {
        if (isHeld(part)) throw IOException("The recovery copy of track ${part + 1} is being kept")
    }
}
