package com.riffley.app.data

import java.io.File
import java.io.IOException

/**
 * What restoring a track needs from the audio engine (so recovery can be tested without it).
 * [load] and [loadReference] load a file as far as it is readable and return true only if all of it was there.
 */
class TrackOps(
    val load: (slot: Int, path: String) -> Boolean,
    val loadReference: (slot: Int, path: String) -> Boolean,
    val clear: (slot: Int) -> Unit,
)

/** The files and engine slots that make up one instrument track. */
class PartFiles(
    val notesSlot: Int,
    val notesAudio: File,
    val rawSlot: Int,
    val rawAudio: File,
    val reference: File,
    /** Every file of the track, audio and text (what a backup folder holds). */
    val all: List<File>,
)

/** The earlier Undo backup (the take's file or its cut) was changed and could not be put back as it was. */
/** What [Restoration.afterFailedRestore] does on screen. */
interface FailedRestoreOps {
    /** Put the step back on the Undo list (a recovery is worked out again from the held backups). */
    fun requeue()
    fun refreshUndoLabel()
    /** Show the guitar take the engine holds, with its saved cut. */
    suspend fun reloadTake()
    /** Show whether instrument track [part] holds a hum in the engine. */
    fun showPart(part: Int)
}

class BackupDisplaced(message: String) : IOException(message)

/** Deleting an instrument track failed; [restored]: it was put back from its backup (false: it wasn't, the backup is kept). */
class PartDeleteFailed(cause: Exception, val restored: Boolean) : IOException(cause.message ?: "Couldn't delete the track", cause)

/**
 * Putting an idea back from its backups (Undo, or a failed edit). Every step
 * is checked: a restore that didn't fully happen throws, so the caller can say
 * so, keeps the backups, and can try again. Nothing here deletes a backup.
 */
object Restoration {
    /**
     * The engine slot holds what [file] holds, and nothing of what was there before. True only if
     * [file] was read completely: a damaged file shows as far as it goes (as when an idea is opened),
     * and a missing or unreadable one leaves the slot empty. [ops].load must say whether it was all there.
     */
    fun showSaved(ops: TrackOps, slot: Int, file: File): Boolean {
        ops.clear(slot)
        return file.exists() && ops.load(slot, file.absolutePath)
    }

    /** As [showSaved], for a file that must be there whole: a partial read throws (the engine shows what was read). */
    fun loadSlot(ops: TrackOps, slot: Int, file: File) {
        if (!file.exists()) ops.clear(slot) else if (!showSaved(ops, slot, file)) throw IOException("Couldn't load ${file.name} completely")
    }

    /** A write that reports whether it reached storage: throws if it didn't, so nothing passes for saved. */
    fun requireSaved(saved: Boolean, what: String) {
        if (!saved) throw IOException("Couldn't save $what")
    }

    /**
     * What an Undo writes once the files and the engine are back: the cut ([saveCut], null when the step
     * doesn't touch it), then the chord files, and only when all of that has reached storage the
     * backups it was restored from ([dropBackups]). If anything throws, the backups are still there
     * and the step can be undone again.
     */
    fun finishUndo(saveCut: (() -> Boolean)?, writeChords: () -> Unit, dropBackups: () -> Unit) {
        if (saveCut != null) requireSaved(saveCut(), "the cut")
        writeChords()
        dropBackups()
    }

    /**
     * The screen after an Undo or recovery that couldn't finish (its backups are all still there): the step
     * is offered again ([ops] requeue), and what the engine holds now is shown, but only for what the step
     * restores. The guitar take is reloaded only when [guitar] is part of it: an instrument-only restore
     * never touches the guitar, so reloading it would only put the saved cut (and the chord work that
     * follows a cut) over whatever the guitar holds now, which may be a newer take not saved yet.
     */
    suspend fun afterFailedRestore(guitar: Boolean, parts: List<Int>, ops: FailedRestoreOps) {
        ops.requeue()
        ops.refreshUndoLabel()
        if (guitar) ops.reloadTake()
        for (part in parts) ops.showPart(part)
    }

    /**
     * Deleting the guitar take: it is moved over [backup] in one step, so the take is gone and the
     * backup holds it, or nothing changed at all. The cut kept with the backup is saved first and put
     * back to [backupCutBefore] if the move fails, so the backup that was there before (and the Undo
     * steps relying on it) stay whole whenever this throws an ordinary [IOException].
     * A [BackupDisplaced] says the earlier backup's cut couldn't be put back or confirmed (a second failed
     * write): those steps can't be trusted and must go.
     */
    fun moveIntoBackup(
        file: File,
        backup: File,
        cutNow: Long,
        backupCutBefore: Long,
        saveBackupCut: (Long) -> Boolean,
        rename: (File, File) -> Boolean = { a, b -> a.renameTo(b) },
    ) {
        if (!saveBackupCut(cutNow)) {
            // The write that failed should have left the earlier cut as it was; writing it again makes sure
            // (and puts the value in memory right). If even that fails, what the backup's cut is can't be known.
            if (!saveBackupCut(backupCutBefore)) throw BackupDisplaced("The backup's cut couldn't be confirmed")
            throw IOException("Couldn't save the cut of the take before")
        }
        val moved = try { rename(file, backup) } catch (e: IOException) { false }
        if (!moved) {
            if (!saveBackupCut(backupCutBefore)) throw BackupDisplaced("The backup's cut doesn't match its take any more")
            throw IOException("Couldn't move ${file.name} aside")
        }
    }

    /**
     * Deleting an instrument track once its backup in [backupDir] is complete. Every removal is
     * checked. If one fails, the track is put back from [backupDir] and [PartDeleteFailed] says
     * whether that worked; the backup is kept either way.
     */
    fun deletePart(ops: TrackOps, part: PartFiles, backupDir: File, clearText: () -> Unit) {
        try {
            for ((slot, audio) in listOf(part.notesSlot to part.notesAudio, part.rawSlot to part.rawAudio)) {
                ops.clear(slot)
                remove(audio)
            }
            remove(part.reference)
            clearText()
        } catch (e: Exception) {
            throw PartDeleteFailed(e, restored = runCatching { restorePart(ops, part, backupDir) }.isSuccess)
        }
    }

    /** Deletes [file]; throws if it is still there. */
    fun remove(file: File) {
        if (file.exists() && !file.delete() && file.exists()) throw IOException("Couldn't remove ${file.name}")
    }

    /**
     * The guitar take as in [backup] (no backup = there was no take before:
     * none is left). Throws if it couldn't be put back, in the files or in the engine.
     */
    fun restoreGuitar(ops: TrackOps, slot: Int, file: File, backup: File) {
        if (backup.exists()) {
            SafeFiles.copyReplacing(backup, file)
            loadSlot(ops, slot, file)
        } else {
            ops.clear(slot)
            remove(file)
        }
    }

    /**
     * Instrument track [part] as in [backupDir], in the files and in the engine.
     * Throws if any step failed; [backupDir] is left whole for another try.
     */
    fun restorePart(ops: TrackOps, part: PartFiles, backupDir: File) {
        SafeFiles.restoreFromDir(part.all, backupDir)
        loadSlot(ops, part.notesSlot, part.notesAudio)
        loadSlot(ops, part.rawSlot, part.rawAudio)
        if (part.reference.exists() && !ops.loadReference(part.rawSlot, part.reference.absolutePath)) {
            throw IOException("Couldn't load ${part.reference.name} completely")
        }
    }
}
