package com.riffley.app.data

import java.io.File
import java.io.IOException

/** What restoring a track needs from the audio engine (so recovery can be tested without it). */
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
    /** The engine slot holds exactly what [file] holds (nothing left of what was there). */
    fun loadSlot(ops: TrackOps, slot: Int, file: File) {
        ops.clear(slot)
        if (file.exists() && !ops.load(slot, file.absolutePath)) throw IOException("Couldn't load ${file.name}")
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
            throw IOException("Couldn't load ${part.reference.name}")
        }
    }
}
