package com.riffley.app.data

import java.io.File

/**
 * New recordings whose save failed (usually: the phone's storage was full). The
 * engine still holds and plays them, but the disk holds the take or hum from
 * before, so they exist only in memory and closing Riffley loses them. Until each
 * one is saved (Save tries again) or discarded (back to the saved one), nothing
 * may replace, cut, edit or restore over it, or leave the idea.
 *
 * A failed continuation is the other kind (W1, decision D6, reversing the 15 Dec rule): the new bars are kept
 * ([addition]), the saved take stays as it was and is shown, and Save retries, Save as new idea keeps the bars on
 * their own, Discard lets them go. Only when the bars couldn't be written to storage either do they exist just in
 * the engine ([PendingAddition.durable] false, [guitar] true): then nothing may replace them, as for any unsaved take.
 */
data class UnsavedTakes(
    /** The guitar take the engine holds isn't saved. */
    val guitar: Boolean = false,
    /** Instrument tracks whose hum the engine holds isn't saved. */
    val parts: Set<Int> = emptySet(),
    /** New bars that couldn't be joined to the saved take (on disk, or only in the engine). */
    val addition: PendingAddition? = null,
) {
    val any: Boolean get() = guitar || parts.isNotEmpty() || addition != null

    /** The new bars are kept and the musician may put them in an idea of their own. */
    val canSaveAsNewIdea: Boolean get() = addition != null

    /**
     * The engine's guitar is only the new bars (they reached no storage), not the take. Nothing may be worked out
     * from that audio as if it were the take: its chords, and the tuning they are heard in, wait until the bars are
     * saved or discarded.
     */
    val holdsAdditionOnly: Boolean get() = addition?.durable == false
    fun mayDetectChords(): Boolean = !holdsAdditionOnly
    /**
     * Writing the bass again, changing its style, or changing the chords by hand (or taking such a change back) works
     * out the bass from the length of what the engine holds: bars that only the engine holds are not the song's length
     * (W1-B), so these wait. Mixing, notes and the rest stay available.
     */
    fun mayChangeMusic(): Boolean = !holdsAdditionOnly
    fun mayChangeTuning(): Boolean = !holdsAdditionOnly

    fun withAddition(pending: PendingAddition): UnsavedTakes =
        copy(addition = pending, guitar = !pending.durable)

    /** The bars are joined, kept apart or discarded: nothing is pending, and the engine holds the saved take. */
    fun withoutAddition(): UnsavedTakes = copy(addition = null, guitar = false)

    /**
     * What the engine's guitar plays up to, given the cut saved with the take on disk ([savedCut], -1 = whole): the
     * saved cut belongs to the take on disk, so an unsaved recording the engine holds instead plays uncut.
     */
    fun effectiveCut(savedCut: Long): Long = if (guitar) -1L else savedCut

    /** Engine track [track] (the guitar, or an instrument track's raw hum) holds an unsaved recording. */
    fun holds(track: Int): Boolean =
        if (track == Slots.GUITAR) guitar else Slots.partOfRaw(track).let { it >= 0 && it in parts }

    /** A save of a new recording on [track] failed: the engine holds the only copy now. */
    fun withFailed(track: Int): UnsavedTakes =
        if (track == Slots.GUITAR) copy(guitar = true)
        else Slots.partOfRaw(track).let { if (it >= 0) copy(parts = parts + it) else this }

    /** The recording on [track] is saved now, or was discarded. */
    fun without(track: Int): UnsavedTakes =
        if (track == Slots.GUITAR) copy(guitar = false, addition = null)
        else copy(parts = parts - Slots.partOfRaw(track))

    /** Engine tracks holding unsaved recordings, guitar first. */
    val tracks: List<Int> get() = (if (guitar) listOf(Slots.GUITAR) else emptyList()) + parts.sorted().map { Slots.raw(it) }

    // ---- what has to wait (each answers false with [BLOCKED] shown) ----

    /** Any recording: a new take or hum would need storage too, and could replace or be heard over the unsaved one. */
    fun mayRecord(): Boolean = !any
    fun mayDeleteTake(): Boolean = !guitar && addition == null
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
    fun mayCut(): Boolean = !guitar && addition == null
    /**
     * Another idea (open, new, delete) would empty the engine: not while it holds the only copy of a recording. Bars
     * kept on disk are safe to leave: they are found again when the idea is reopened.
     */
    fun mayLeaveIdea(): Boolean = !guitar && parts.isEmpty()

    /**
     * An Undo step that puts back the guitar take or its cut ([guitarAudio]) or the hum of
     * instrument tracks [parts] would put the saved one in place of the unsaved one.
     */
    fun mayUndo(guitarAudio: Boolean, parts: Set<Int>): Boolean =
        !(guitarAudio && (guitar || addition != null)) && parts.none { it in this.parts }

    /**
     * The warning shown for as long as anything is unsaved. Says what is at risk and
     * how to keep it; never that Undo could bring it back. [partName]: "piano", "melody".
     */
    fun warning(partName: (Int) -> String): String? {
        if (!any) return null
        addition?.let { return additionWarning(it) }
        val what = when {
            guitar && parts.isEmpty() -> "Your new guitar take isn't saved"
            !guitar && parts.size == 1 -> "Your new ${partName(parts.first())} hum isn't saved"
            else -> "Your new recordings aren't saved"
        }
        return "$what: the phone's storage was full. It only exists until Riffley closes. " +
            "Free some space, then tap Save. Discard goes back to the saved version."
    }

    /** What to say for bars that couldn't be added to the take: whether they are safe, and the three ways forward. */
    private fun additionWarning(a: PendingAddition): String {
        val bars = if (a.bars == 1) "1 new bar" else "${a.bars} new bars"
        return if (a.durable) {
            "Your $bars couldn't be added to the take yet. They are kept on the phone and your saved take is untouched. " +
                "Retry once there's space, save them as a new idea, or Discard them."
        } else {
            "Your $bars couldn't be added to the take, and couldn't be kept on the phone either: the phone's storage is " +
                "full. They only exist until Riffley closes, and are shown from the start here, not where you played them. " +
                "Free some space, then retry or save them as a new idea. Discard lets them go."
        }
    }

    companion object {
        const val ADDITION_ONLY_BLOCKS_CHORDS =
            "That has to wait: the new bars aren't saved yet, and the chords are heard from the saved take. " +
                "Free some space and tap Retry, or Discard the new bars."
        const val ADDITION_JOINED_NOT_SHOWN =
            "The new bars are added to your take and saved, but Riffley couldn't load the result to show it. " +
                "Close and reopen this idea: Riffley then shows it and finishes its cut, chords and bass."
        const val ADDITION_JOINED_NOT_SHOWN_NO_CUT =
            "The new bars are added to your take and saved, but Riffley couldn't load the result to show it, and " +
                "couldn't save the cut for it either (is the phone's storage full?). Free some space, then close and " +
                "reopen this idea: Riffley then shows it and finishes its cut, chords and bass."
        const val ADDITION_JOINED_NOT_SHOWN_NOT_NOTED =
            "The new bars are added to your take and saved, but Riffley couldn't load the result to show it, and " +
                "couldn't note that its chords and bass are still to do. Close and reopen this idea; its chords and " +
                "bass may still be those of the shorter take, so tap Listen again once it shows."
        const val ADDITION_JOINED_NOT_SHOWN_NOTHING_KEPT =
            "The new bars are added to your take and saved, but Riffley couldn't load the result to show it, and " +
                "couldn't save its cut or note that its chords and bass are still to do (is the phone's storage " +
                "full?). Free some space and reopen this idea: the old cut may still apply, so check the cut, and " +
                "tap Listen again for the chords."
        const val ADDITION_FINISH_NOTE = "The bars you added are in your take. Riffley is finishing their cut, chords and bass."
        const val ADDITION_FINISH_NOT_SAVED =
            "The bars you added are in your take, but Riffley couldn't save their chords and bass. Is the phone's " +
                "storage full? Free some space and reopen this idea: Riffley then finishes it. Nothing is lost."
        const val ADDITION_FINISH_CUT_FAILED =
            "The bars you added are in your take, but Riffley couldn't finish their cut. Is the phone's storage full? " +
                "Free some space and reopen this idea: nothing is lost."
        const val ADDITION_FINISH_STILL_NOT_SHOWN =
            "The bars you added are in your take, but Riffley still can't load it. Close the app and reopen it; " +
                "nothing is lost."
        const val ADDITION_ONLY_BLOCKS_MUSIC =
            "That has to wait: the new bars aren't saved yet, and the chords and bass are written for the whole take. " +
                "Free some space and tap Retry, or Discard the new bars."
        const val ADDITION_ORIGINAL_UNUSABLE =
            "The saved take can't be read completely, so the new bars can't be added to it. It was left untouched. " +
                "Save the new bars as a new idea, or Discard them."
        const val ADDITION_NOT_SAVED_APART_WRITE =
            "Couldn't write the new idea. Your new bars and your take are untouched. Free some space and try again."

        /**
         * What to say once a retry added the bars. Null = say nothing new: the cut couldn't be saved and that warning
         * ([cutSaved] false) must stay on screen. A result that couldn't be shown is always said, and with it what else
         * went wrong (W1-D): both consequences, never one hiding the other. [finishKept]: what is left to finish is noted
         * on the phone, so reopening finishes it.
         */
        fun retrySucceededMessage(cutSaved: Boolean, shown: Boolean, finishKept: Boolean = true): String? = when {
            !shown && !cutSaved && finishKept -> ADDITION_JOINED_NOT_SHOWN_NO_CUT
            !shown && !cutSaved -> ADDITION_JOINED_NOT_SHOWN_NOTHING_KEPT
            !shown && finishKept -> ADDITION_JOINED_NOT_SHOWN
            !shown -> ADDITION_JOINED_NOT_SHOWN_NOT_NOTED
            !cutSaved -> null
            else -> ADDITION_SAVED
        }

        const val ADDITION_SAVED = "Saved. The new bars are part of the take now."
        const val ADDITION_STILL_NOT_SAVED =
            "Still couldn't add the new bars. They are kept, and your saved take is untouched. Free some space and retry."
        const val ADDITION_STILL_ONLY_IN_MEMORY =
            "Still couldn't keep the new bars on the phone. They exist only until Riffley closes. Free some space and retry."
        const val ADDITION_ORIGINAL_CHANGED =
            "The saved take has changed since these bars were recorded, so they can't be added to it. " +
                "Save them as a new idea, or Discard them."
        const val ADDITION_ORIGINAL_UNKNOWN =
            "Riffley couldn't read the saved take when these bars were recorded, so it can't be sure they belong to it. " +
                "Save them as a new idea, or Discard them."
        const val ADDITION_DISCARDED = "Discarded. The saved take is as it was."
        const val ADDITION_DISCARD_FAILED =
            "Couldn't discard the new bars completely, so they were kept. Tap Discard again once there's space."
        const val ADDITION_NOT_SAVED_APART =
            "Couldn't save the new bars as an idea of their own. They are still kept. Free some space and try again."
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
