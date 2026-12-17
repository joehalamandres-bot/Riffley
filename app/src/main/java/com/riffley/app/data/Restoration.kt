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
