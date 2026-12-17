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
     * A new hum: the old hum's notes, analysis and cleaned audio are removed once the new hum is
     * saved (they were backed up with it, for Undo). Until the new hum's own analysis is saved, the
     * idea reopens with the new hum and no notes, never with the old hum's notes on it.
     */
    val clearOldNotes: Boolean = saveReference,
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
    /** Joins the new bars onto the take in [backupPath] and writes the result to [outPath]. */
    fun splice(backupPath: String, from: Long, outPath: String): Boolean
    /** Frames the engine holds on the track. */
    fun length(): Long
    /** Saves what played under the hum. */
    fun saveReference(path: String): Boolean
    /** Removes the old hum's notes, analysis and cleaned audio files ([TakePlan.clearOldNotes]). */
    fun clearOldNotes()
    /** After a failed continuation: show the saved take again; true if all of it was read. */
    fun showSaved(file: File): Boolean
}

/** What a failed save found out, for the message and the clean-up. */
class TakeSaveTrouble {
    var referenceNotSaved = false
    var continueFailed = false
    var engineKeptTake = false
}

object TakeSave {
    /**
     * The file work of saving a finished recording, in order. Throws (after recording what went
     * wrong in [trouble]) if a new take or hum couldn't be saved; the take before it is then
     * still on disk (WAV writes replace a file only once complete). Save queue.
     */
    fun run(plan: TakePlan, file: File, backup: File, reference: File, from: Long, ops: TakeSaveOps, trouble: TakeSaveTrouble) {
        // Continuing: the new bars alone go to a side file, so the whole take before them stays in
        // place until the joined take is complete.
        val added = if (plan.splice) File(file.path + ".new") else file
        try {
            // The take before this one is backed up first: if that fails, nothing is written over it.
            if (plan.backUpTake) ops.backUpTake()
            // The track's old hum, before the new one replaces it.
            if (plan.backUpHum) ops.backUpHum()
            // Also stops the run and frees its memory when nothing was recorded (then it writes nothing).
            var saved = ops.commit(added.absolutePath)
            if (plan.splice) {
                // The joined take is only made if the new bars were taken over properly, and the splice
                // only writes if the take before them can be read completely.
                if (saved) saved = ops.splice(backup.absolutePath, from, file.absolutePath)
                added.delete()
            }
            if (!plan.replaced) return // nothing recorded: no file is touched
            if (!saved) throw IOException("Couldn't save the recording")
            if (ops.length() == 0L) file.delete() // can't happen (no usable audio = not replaced); kept as a guard
            if (plan.clearOldNotes) ops.clearOldNotes()
            if (plan.saveReference && ops.length() > 0) {
                if (!ops.saveReference(reference.absolutePath)) {
                    // The new hum is saved but what played under it is still the old one's: the hum is kept
                    // and can be undone, but the problem is reported.
                    trouble.referenceNotSaved = true
                    throw IOException("Couldn't save what played while the hum was recorded")
                }
            }
        } catch (e: Exception) {
            if (plan.splice) {
                // However it failed (even before anything was written), the engine holds only the new
                // bars, which belong to no take: show the saved take instead. The new bars are dropped.
                added.delete()
                trouble.continueFailed = true
                trouble.engineKeptTake = ops.showSaved(file)
            }
            throw e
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
    /** Analyse a new hum. */
    fun analyseHum()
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
    suspend fun run(plan: TakePlan, guitar: Boolean, part: Int, hasHum: Boolean, ops: TakeFinishOps) {
        if (guitar) {
            if (plan.replaced) {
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
            if (plan.followUp && hasHum) ops.analyseHum() else ops.applyMutes()
        }
    }
}
