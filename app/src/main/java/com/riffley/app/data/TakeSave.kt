package com.riffley.app.data

import java.io.File
import java.io.IOException

/**
 * What saving a finished recording does, decided only by the engine's answer to
 * "did this recording replace the take?" (never by the 16 ms status poll). A
 * recording that didn't (cancelled in the count-in, stopped before any usable
 * audio, or never started) changes nothing: no backup, no write, no delete, no
 * reset cut, no Undo step, no follow-up analysis. The saved take, its cut, its
 * chords and its reference stay exactly as they are.
 */
data class TakePlan(
    /** The recording replaced the take: everything below follows from it. */
    val replaced: Boolean,
    /** Back up the guitar take before anything is written over it. */
    val backUpTake: Boolean,
    /** Back up the instrument track before its hum is replaced. */
    val backUpHum: Boolean,
    /** Join the new bars onto the saved take (Continue recording). */
    val splice: Boolean,
    /** Save what played under a new hum. */
    val saveReference: Boolean,
    /** A new guitar take starts uncut. */
    val resetCut: Boolean,
    /** An Undo step for the new take or hum. */
    val pushUndo: Boolean,
    /** Auto-cut and chords for a new guitar take, analysis for a new hum. */
    val followUp: Boolean,
    /** The idea counts as changed now (its date in the Ideas list). */
    val touchIdea: Boolean = replaced,
    /**
     * A new hum replaces an instrument track (see [TakeSave.run]): its backup is held, the old hum's
     * notes, analysis, cleaned audio and reference are removed, then the new hum is written. The hold
     * stays until the new hum's analysis is saved, so if the app closes first the idea reopens with
     * the hum on disk and no notes (never the old hum's notes on a new hum), and Undo offers to bring
     * the old hum back whole, hand-edited notes included.
     */
    val clearOldNotes: Boolean = saveReference,
    /**
     * Save again of a new hum whose first save failed partway and whose old hum couldn't be put back whole
     * ([UnsavedReplacement.retryPlan]): the track's backup is already the complete old hum and already held.
     * The replacement carries on from there: no new backup (that would replace the only complete copy) and no
     * new hold; the old hum's remaining files go, then the new hum is written.
     */
    val holdKept: Boolean = false,
    /**
     * Save again of bars that couldn't be joined to the take and are already on disk ([Additions.audioFor]): they
     * aren't written again, the take is checked to be the one they were recorded onto, and the join starts from the
     * take before (never from a take already joined), so a retry can't add them twice.
     */
    val additionOnDisk: Boolean = false,
) {
    companion object {
        fun of(replaced: Boolean, guitar: Boolean, part: Int, continueFrom: Long): TakePlan = TakePlan(
            replaced = replaced,
            backUpTake = replaced && guitar,
            backUpHum = replaced && part >= 0,
            splice = replaced && guitar && continueFrom > 0,
            saveReference = replaced && part >= 0,
            resetCut = replaced && guitar,
            pushUndo = replaced,
            followUp = replaced,
        )
    }
}

/** The engine and file steps of a save, so the order can be tested without the engine. */
interface TakeSaveOps {
    /** Backs up the saved guitar take (throws if it can't; nothing is written then). */
    fun backUpTake()
    /** Backs up the saved instrument track (throws if it can't). */
    fun backUpHum()
    /** Engine commit: writes the take to [path] only if the recording replaced it; false if that write failed. */
    fun commit(path: String): Boolean
    /**
     * Joins the new bars onto the take in [backupPath] at song frame [from] and writes the result to [outPath].
     * [keepUntil]: the end of that take as it was shown and played; the join never drops audio before it.
     */
    fun splice(backupPath: String, from: Long, keepUntil: Long, outPath: String): Boolean
    /** Frames the engine holds on the track. */
    fun length(): Long
    /** Saves what played under the hum. */
    fun saveReference(path: String): Boolean
    /**
     * Holds the instrument track's backup ([RecoveryHold.begin]): until released, it is the complete copy
     * of the old hum and a recovery stays on offer, even after the app closes. Throws if it can't be held.
     */
    fun holdHum()
    /** Removes the old hum's notes, analysis, cleaned audio and reference. Throws unless all of them are gone. */
    fun clearOldNotes()
    /** Puts those files back from the backup; true if all of them are back as they were. */
    fun restoreOldNotes(): Boolean
    /** Releases the hold of [holdHum] (best effort: one that can't be released leaves a recovery on offer). */
    fun releaseHum()
    /** After a failed continuation: show the saved take again; true if all of it was read. */
    fun showSaved(file: File): Boolean

    // ---- bars that couldn't be joined to the take are kept (W1); the defaults keep nothing ----

    /** The saved guitar take as it is on disk now (null if it can't be read completely). */
    fun originalId(): OriginalId? = null
    /** Writes the new bars the engine holds to [path] (they hadn't reached it); true if they are there whole. */
    fun stageAddition(path: String): Boolean = false
    /**
     * Keeps the record that makes the bars saved beside the take a pending addition ([Additions.keep]); [original] is
     * the take they were recorded onto. True only if it reached storage.
     */
    fun recordAddition(original: OriginalId?): Boolean = false
    /** The bars were joined: forgets their record and file (best effort; the take is saved either way). */
    fun dropAddition() {}
    /**
     * The joined take is saved: puts it in the engine in place of what the engine holds. False if that failed, which
     * leaves the engine with nothing to show (never the take before, which it would be taken for). Never touches the file.
     * The default: the engine's own join already left it holding the joined take.
     */
    fun loadJoined(file: File): Boolean = true
    /** How the last join of files went, if it was one ([JoinResult]); null if the join wasn't between files. */
    fun lastJoin(): JoinResult? = null
    /**
     * The joined take is saved but the engine couldn't be given it (W1-A): keeps a marker beside it ([JoinedFinish]) so the
     * cut, chords and bass of the added bars are finished when the idea is next opened. True only if it reached storage.
     */
    fun keepFinish(): Boolean = false
}

/** What a failed save found out, for the message and the clean-up. */
class TakeSaveTrouble {
    var referenceNotSaved = false
    var continueFailed = false
    /** After a failed continuation: the saved take is shown in the engine again (the new bars are kept on disk). */
    var engineKeptTake = false
    /** After a failed continuation: the new bars and their record are on disk (they survive closing Riffley). */
    var additionKept = false
    /** The saved take isn't the one the bars were recorded onto: nothing was written, the bars are kept as they are. */
    var originalChanged = false
    /** The saved take as it was when the first save of the bars began (null: not read, or not a continuation). */
    var original: OriginalId? = null
    /**
     * The take is joined and saved, but the engine couldn't be given it, so it shows nothing. Not a failure of the save:
     * the joined take is never removed or joined again, and nothing that follows may use what the engine holds.
     */
    var joinedNotShown = false
    /** [joinedNotShown]: what is left to finish is noted on disk, so reopening finishes it. */
    var finishKept = false
    /** How the join of files that failed went (null: not a join of files, or it didn't fail). */
    var joinResult: JoinResult? = null
}

object TakeSave {
    /**
     * The file work of saving a finished recording, in order. Throws (after recording what went
     * wrong in [trouble]) if a new take or hum couldn't be saved; the take before it is then
     * still on disk (WAV writes replace a file only once complete). Save queue.
     */
    fun run(
        plan: TakePlan, file: File, backup: File, reference: File, from: Long, ops: TakeSaveOps, trouble: TakeSaveTrouble,
        keepUntil: Long = 0L,
        /** A save again of kept bars: the take they were recorded onto is the one they are joined to, or none. */
        retryOf: PendingAddition? = null,
    ) {
        val original = retryOf?.original
        // Continuing: the new bars alone go to a side file, so the whole take before them stays in
        // place until the joined take is complete. The side file is kept if the join fails (W1).
        val added = if (plan.splice) Additions.audioFor(file) else file
        var held = false
        var newHumWritten = false
        var addedWritten = plan.splice && plan.additionOnDisk
        try {
            if (plan.splice) {
                if (retryOf != null) {
                    // Bars are only joined to the take they were recorded onto, checked before anything is written.
                    val now = ops.originalId()
                    if (original == null || now == null || now != original) {
                        trouble.originalChanged = true
                        throw IOException("The saved take isn't the one these bars were recorded onto")
                    }
                } else {
                    trouble.original = ops.originalId()
                }
            }
            // The take before this one is backed up first: if that fails, nothing is written over it.
            if (plan.backUpTake) ops.backUpTake()
            // The track's old hum, before the new one replaces it.
            if (plan.backUpHum) ops.backUpHum()
            if (plan.clearOldNotes) {
                // From here the backup is the only complete copy of the old hum: held first (nothing is touched if
                // that fails), and kept held until the new hum's analysis is saved (see TakeFinish). A save again
                // after a failed one may find it still held ([TakePlan.holdKept]): it stays held.
                if (!plan.holdKept) ops.holdHum()
                held = true
                // The old hum's notes go BEFORE the new hum is written: whenever the app closes, the hum on disk
                // never has another hum's notes, analysis, cleaned audio or reference with it.
                ops.clearOldNotes()
            }
            // Also stops the run and frees its memory when nothing was recorded (then it writes nothing).
            var saved = plan.additionOnDisk || ops.commit(added.absolutePath)
            if (plan.splice) {
                addedWritten = addedWritten || saved
                // The joined take is only made if the new bars were taken over properly, and the splice
                // only writes if the take before them can be read completely.
                if (saved) saved = ops.splice(backup.absolutePath, from, keepUntil, file.absolutePath)
                // Joined: the side file has done its job. Not joined: it is all that is left of the new bars.
                if (saved) {
                    // The join is on disk and stays. Whether the engine took it is a separate matter (W1-A): if not,
                    // it shows nothing rather than the take before, nothing below touches the file, and what is left to
                    // finish is noted before the bars' own record goes (a stop in between loses neither).
                    if (!ops.loadJoined(file)) {
                        trouble.joinedNotShown = true
                        trouble.finishKept = ops.keepFinish()
                    }
                    added.delete()
                    ops.dropAddition()
                } else {
                    trouble.joinResult = ops.lastJoin()
                }
            }
            if (!plan.replaced) return // nothing recorded: no file is touched
            if (!saved) throw IOException("Couldn't save the recording")
            newHumWritten = held
            // Can't happen (no usable audio = not replaced); kept as a guard, never for a joined take: the engine
            // reporting nothing there is no reason to remove audio that was just saved.
            if (!plan.splice && ops.length() == 0L) file.delete()
            if (plan.saveReference && ops.length() > 0) {
                if (!ops.saveReference(reference.absolutePath)) {
                    // The new hum is saved but what played under it is still the old one's: the hum is kept
                    // and can be undone, but the problem is reported.
                    trouble.referenceNotSaved = true
                    throw IOException("Couldn't save what played while the hum was recorded")
                }
            }
        } catch (e: Exception) {
            if (held && !newHumWritten) {
                // The new hum isn't on disk: the old one is still there whole once its notes are back. Only then is
                // the hold released; if they can't all be put back it stays, and Undo offers the old hum.
                if (ops.restoreOldNotes()) ops.releaseHum()
            }
            // A new hum that is written (only what played under it failed) keeps the hold until it is analysed.
            if (plan.splice) {
                trouble.continueFailed = true
                keepNewBars(plan, file, added, addedWritten, trouble, original, ops)
            }
            throw e
        }
    }

    /**
     * A continuation that couldn't be joined (W1, D6): the new bars are kept, the saved take is not touched. They are
     * saved beside it with their record ([Additions]) so they survive closing Riffley, and the saved take is shown
     * again; if they can't reach storage either, the engine keeps them and nothing else is changed (the caller says
     * so). A take that isn't the one they were recorded onto leaves everything as it is.
     */
    private fun keepNewBars(
        plan: TakePlan, file: File, added: File, addedWritten: Boolean, trouble: TakeSaveTrouble,
        original: OriginalId?, ops: TakeSaveOps,
    ) {
        if (trouble.originalChanged) return
        if (plan.additionOnDisk) {
            // Already kept from before and still are; the engine was never changed by this try.
            trouble.additionKept = true
            trouble.engineKeptTake = true
            return
        }
        val onDisk = addedWritten || ops.stageAddition(added.absolutePath)
        val kept = onDisk && ops.recordAddition(trouble.original ?: original)
        if (kept) {
            trouble.additionKept = true
            trouble.engineKeptTake = ops.showSaved(file)
        } else {
            // Only the engine holds them now: it keeps them, shown as they are, and the stray file goes.
            added.delete()
        }
    }
}

/** What the screen and the follow-up steps do once a finished recording has been dealt with. Main thread. */
interface TakeFinishOps {
    /** Reads the new guitar take from the engine: waveform, level and its (reset) cut. */
    suspend fun reloadTake()
    /**
     * Display only: the guitar waveform as it was before Record was pressed (the live
     * waveform drawn while recording goes). Writes nothing and changes no cut, chords or Undo.
     */
    fun showTakeAsBefore()
    fun pushUndo()
    /** Cut a new guitar take at the bar where the playing ended. */
    fun autoTrim()
    /** Listen for the new guitar take's chords. */
    fun findChords()
    /** Analyse a new hum (its analysis releases the hold of [TakeSaveOps.holdHum]). */
    fun analyseHum()
    /** A new hum that won't be analysed: release its hold now. */
    fun releaseHum()
    /** Engine mutes only: the track a hum was recorded onto is heard again. */
    fun applyMutes()
}

object TakeFinish {
    /**
     * After the save of a recording on the guitar ([guitar]) or instrument track [part]
     * (-1 = none). A recording that didn't replace the take (cancelled, no usable audio,
     * never started) only puts the screen back: the saved cut, the automatic-cut flag,
     * the chord chart and its files, the linked bass, Undo and the idea's date stay as
     * they were. [hasHum]: the engine holds audio on the hum's track.
     */
    suspend fun run(plan: TakePlan, guitar: Boolean, part: Int, hasHum: Boolean, ops: TakeFinishOps, engineShowsTake: Boolean = true) {
        if (guitar) {
            if (plan.replaced && !engineShowsTake) {
                // The take is saved but the engine couldn't be given it: what it holds (nothing) is shown, and no step
                // that works from the engine's audio runs (a cut, chords, an Undo step for audio it doesn't hold).
                ops.reloadTake()
            } else if (plan.replaced) {
                if (plan.pushUndo) ops.pushUndo()
                ops.reloadTake()
                if (plan.followUp) {
                    ops.autoTrim()
                    ops.findChords()
                }
            } else {
                ops.showTakeAsBefore()
            }
        }
        if (part >= 0) {
            if (plan.pushUndo) ops.pushUndo()
            if (plan.followUp && hasHum) {
                ops.analyseHum()
            } else {
                ops.applyMutes()
                if (plan.clearOldNotes) ops.releaseHum()
            }
        }
    }
}
