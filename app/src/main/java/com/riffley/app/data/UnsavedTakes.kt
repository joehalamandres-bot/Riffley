package com.riffley.app.data

import java.io.File

/**
 * New recordings whose save failed (usually: the phone's storage was full). The
 * engine still holds and plays them, but the disk holds the take or hum from
 * before, so they exist only in memory and closing Riffley loses them. Until each
 * one is saved (Save tries again) or discarded (back to the saved one), nothing
 * may replace, cut, edit or restore over it, or leave the idea.
 *
 * Not a failed continuation: when new bars couldn't be joined to a take, the
 * saved take is shown again and the new bars are dropped (approved 15 Dec).
 */
data class UnsavedTakes(
    /** The guitar take the engine holds isn't saved. */
    val guitar: Boolean = false,
    /** Instrument tracks whose hum the engine holds isn't saved. */
    val parts: Set<Int> = emptySet(),
) {
    val any: Boolean get() = guitar || parts.isNotEmpty()

    /** Engine track [track] (the guitar, or an instrument track's raw hum) holds an unsaved recording. */
    fun holds(track: Int): Boolean =
        if (track == Slots.GUITAR) guitar else Slots.partOfRaw(track).let { it >= 0 && it in parts }

    /** A save of a new recording on [track] failed: the engine holds the only copy now. */
    fun withFailed(track: Int): UnsavedTakes =
        if (track == Slots.GUITAR) copy(guitar = true)
        else Slots.partOfRaw(track).let { if (it >= 0) copy(parts = parts + it) else this }

    /** The recording on [track] is saved now, or was discarded. */
    fun without(track: Int): UnsavedTakes =
        if (track == Slots.GUITAR) copy(guitar = false)
        else copy(parts = parts - Slots.partOfRaw(track))

    /** Engine tracks holding unsaved recordings, guitar first. */
    val tracks: List<Int> get() = (if (guitar) listOf(Slots.GUITAR) else emptyList()) + parts.sorted().map { Slots.raw(it) }

    // ---- what has to wait (each answers false with [BLOCKED] shown) ----

    /** Any recording: a new take or hum would need storage too, and could replace or be heard over the unsaved one. */
    fun mayRecord(): Boolean = !any
    fun mayDeleteTake(): Boolean = !guitar
    fun mayDeletePart(part: Int): Boolean = part !in parts

    /**
     * Instrument track [part] holds an unsaved hum: it stays in the idea and keeps its slot even
     * when nothing of it was ever saved (a first hum shows no notes or analysis). It can't be
     * removed as empty, dropped by an Undo or have its slot given to a new track.
     */
    fun reserves(part: Int): Boolean = part in parts
    fun mayRemovePart(part: Int): Boolean = !reserves(part)

    /** Slots in use for a new instrument track: the tracks there are, plus any reserved here. */
    fun slotsInUse(tracks: Collection<Int>): Set<Int> = tracks.toSet() + parts
    /** Repeat or delete bars: they rewrite every track. */
    fun mayEditBars(): Boolean = !any
    /** The cut belongs to the saved take on disk, not to the unsaved one playing. */
    fun mayCut(): Boolean = !guitar
    /** Another idea (open, new, delete) would empty the engine. */
    fun mayLeaveIdea(): Boolean = !any

    /**
     * An Undo step that puts back the guitar take or its cut ([guitarAudio]) or the hum of
     * instrument tracks [parts] would put the saved one in place of the unsaved one.
     */
    fun mayUndo(guitarAudio: Boolean, parts: Set<Int>): Boolean =
        !(guitarAudio && guitar) && parts.none { it in this.parts }

    /**
     * The warning shown for as long as anything is unsaved. Says what is at risk and
     * how to keep it; never that Undo could bring it back. [partName]: "piano", "melody".
     */
    fun warning(partName: (Int) -> String): String? {
        if (!any) return null
        val what = when {
            guitar && parts.isEmpty() -> "Your new guitar take isn't saved"
            !guitar && parts.size == 1 -> "Your new ${partName(parts.first())} hum isn't saved"
            else -> "Your new recordings aren't saved"
        }
        return "$what: the phone's storage was full. It only exists until Riffley closes. " +
            "Free some space, then tap Save. Discard goes back to the saved version."
    }

    companion object {
        const val BLOCKED =
            "That has to wait: a new recording isn't saved yet. Free some space and tap Save, or Discard it."
        const val SAVED_NOW = "Saved. The recording that couldn't be saved before is safe now."
        const val STILL_NOT_SAVED = "Still couldn't save it. Free some space on the phone and tap Save again."
        const val DISCARDED = "Discarded. The saved version is back."
        const val DISCARD_FAILED =
            "Couldn't read the saved version back completely, so nothing was discarded. Tap Save once there's space."
        const val DISCARDED_WITHOUT_REFERENCE =
            "Discarded. The saved hum is back, but not what played under it, so its guitar clean-up may be weaker."
    }
}

/** Engine steps for putting the saved recordings back in place of unsaved ones. */
class DiscardOps(
    /** Loads a WAV onto an engine track only if all of it can be read; else the engine keeps what it holds. */
    val loadWhole: (track: Int, path: String) -> Boolean,
    /** The same for what played under a hum. */
    val loadReferenceWhole: (track: Int, path: String) -> Boolean,
    /** Drops what played under the hum on a track (its take stays). */
    val clearReference: (track: Int) -> Unit,
    /** Empties an engine track (its take and reference). */
    val clear: (track: Int) -> Unit,
)

enum class DiscardResult {
    /** The saved recording is back in the engine (or none, if there never was one). */
    Discarded,
    /** The saved recording couldn't be read completely: nothing changed, the unsaved one is still there. */
    NotDiscarded,
    /**
     * The saved hum is back, but what played under it couldn't be read (or was never saved):
     * the discarded hum's backing was dropped rather than left with the saved one.
     */
    DiscardedWithoutReference,
}

object UnsavedDiscard {
    /**
     * Puts the saved recording of engine track [track] back in the engine in place of the
     * unsaved one: the take in [file] or nothing if there never was one (a first-ever take or
     * hum). For a hum ([reference] not null) what played under the saved hum comes back with
     * it; the backing captured with the discarded hum is never left with the saved one, so
     * if the saved backing is missing or unreadable the track ends up with none. Touches no
     * file. The unsaved recording is only let go once the saved one has been read completely.
     */
    fun run(track: Int, file: File, reference: File?, ops: DiscardOps): DiscardResult {
        if (!file.exists()) {
            ops.clear(track) // take and backing both go: there is nothing saved to go back to
            return DiscardResult.Discarded
        }
        if (!ops.loadWhole(track, file.absolutePath)) return DiscardResult.NotDiscarded
        if (reference == null) return DiscardResult.Discarded
        if (reference.exists() && ops.loadReferenceWhole(track, reference.absolutePath)) return DiscardResult.Discarded
        ops.clearReference(track)
        return DiscardResult.DiscardedWithoutReference
    }
}
