package com.riffley.app.data

import java.io.File
import java.io.IOException

/**
 * Recovery backups that must stay as they are. Before anything that could leave a track (or the whole
 * arrangement) only partly changed, the backups of what it touches are *held*: the marker is written
 * first, while there is still room and nothing has been touched, and removed only once the change is whole
 * (or whole again after a rollback). If the marker can't be written the change doesn't start. If the app
 * closes or the change fails halfway, the marker is still there: nothing may replace those backups (Delete,
 * a new recording, a bar edit, a new track in the slot) until an Undo has brought everything back, and that
 * recovery is always on offer (see [heldKeys]), however much Undo history has come and gone since.
 *
 * The marker is ONE file listing every held key, replaced atomically. So a hold set can never be released
 * halfway: a change to it either happens whole or not at all, and a failure always leaves *more* held, never
 * less.
 *
 * A marker that can't be read is different: nothing says which backups are the unfinished ones, and a
 * backup is older than what has been recorded since, so restoring any of them could overwrite newer work.
 * So that state ([unverified]) *protects* every backup (nothing replaces one, no hold is begun or released,
 * the unreadable marker is never rewritten into a readable one) but offers NO automatic restore. The way out
 * is [setAside]: every old copy is moved, not deleted, into a folder of its own and the marker with it.
 *
 * Keys: [GUITAR] for the guitar take (its backup file and the cut kept with it), [CHORDS] for the chord files,
 * or an instrument track's part index (its backup folder: audio, analysis and edited notes).
 */
class RecoveryHold(private val dir: File, private val guitarBackup: File, private val parts: List<Int>) {
    companion object {
        const val GUITAR = -1
        const val CHORDS = -2
        const val SET_ASIDE_DIR = "recovery_set_aside"
    }

    private val marker = File(dir, "recovery.incomplete")

    /** Part 0 keeps the folder the single melody track used. */
    private fun partName(part: Int) = if (part == 0) "hum_previous" else "hum_previous_p$part"

    /** Where instrument track [part]'s backup folder is. */
    fun backupDir(part: Int) = File(dir, partName(part))

    /** Where the chord files of an arrangement edit are kept. */
    fun chordsBackupDir() = File(dir, "chords_previous")

    private val everyKey get() = listOf(GUITAR, CHORDS) + parts

    private fun backupPresent(key: Int) = when (key) {
        GUITAR -> guitarBackup.exists()
        CHORDS -> chordsBackupDir().exists()
        else -> backupDir(key).exists()
    }

    private sealed interface Marker {
        object None : Marker
        class Keys(val keys: Set<Int>) : Marker
        object Unreadable : Marker
    }

    private fun read(): Marker {
        if (!marker.exists()) return Marker.None
        return try {
            Marker.Keys(marker.readLines().filter { it.isNotBlank() }.map { it.trim().toInt() }.toSet())
        } catch (e: Exception) {
            Marker.Unreadable
        }
    }

    private fun anyBackup() = everyKey.any(::backupPresent)

    /**
     * The keys the readable marker lists. An unreadable marker lists none: with backups around, nothing may be
     * written over it (see [begin]); without any, it has nothing to protect and is plain junk.
     */
    private fun listed(): Set<Int> = (read() as? Marker.Keys)?.keys ?: emptySet()

    /**
     * True if the marker can't be read and some backup exists: those backups are kept as they are, but which
     * of them (if any) belong to an unfinished change is unknown, so none is ever restored automatically.
     */
    fun unverified(): Boolean {
        if (read() !is Marker.Unreadable) return false
        if (anyBackup()) return true
        runCatching { marker.delete() } // nothing left to protect: an unreadable marker is just junk
        return false
    }

    /** Replaces the marker with [keys] (or removes it when empty), whole or not at all. Throws on failure. */
    private fun write(keys: Set<Int>) {
        if (keys.isEmpty()) {
            if (marker.exists() && !marker.delete() && marker.exists()) throw IOException("Couldn't remove the recovery marker")
        } else {
            SafeFiles.writeTextAtomically(marker, keys.sorted().joinToString("\n"))
        }
    }

    /**
     * Holds [keys] (as well as whatever is held). Throws, changing nothing, if the marker can't be written: the
     * caller must then not start the change, because it couldn't be recovered after the app closed.
     */
    fun begin(keys: Collection<Int>) {
        // Never replace an unreadable marker with a readable one: that would make every backup look unfinished.
        if (unverified()) throw IOException("The recovery information can't be read, so nothing can be changed safely")
        write(listed() + keys)
    }

    /**
     * Stops holding [keys], all of them or none. Returns the keys that are still held because the marker
     * couldn't be changed (empty = released); nothing is ever half released.
     */
    fun release(keys: Collection<Int>): List<Int> {
        if (unverified()) return keys.filter(::backupPresent) // can't be told apart from the rest: stays as it is
        val now = listed()
        if (now.none { it in keys }) return emptyList()
        return try {
            write(now - keys.toSet())
            emptyList()
        } catch (e: Exception) {
            keys.filter { it in now }
        }
    }

    /** The held keys that still have a backup. A key whose backup is gone has nothing left to protect: it is dropped. */
    private fun live(): Set<Int> {
        val listed = listed()
        val live = listed.filter(::backupPresent).toSet()
        if (live.size != listed.size && read() is Marker.Keys) runCatching { write(live) } // best effort; stale keys never count as held either way
        return live
    }

    /** Protected: the key's backup must not be replaced (listed in the marker, or the marker can't be read). */
    fun isHeld(key: Int): Boolean = backupPresent(key) && (key in live() || unverified())

    /** The protected keys among [keys], in order. */
    fun held(keys: Iterable<Int>): List<Int> = keys.filter(::isHeld)

    /** Everything protected: the guitar, the chords and the instrument tracks. */
    fun heldKeys(): List<Int> = held(everyKey)

    /** The keys among [keys] a readable marker says are unfinished: what Undo may recover. Never any if it is unreadable. */
    fun restorable(keys: Iterable<Int>): List<Int> = live().let { l -> keys.filter { it in l } }

    /** What Undo recovers first: the guitar, the chords and the tracks left unfinished, in a fixed order. */
    fun restorableKeys(): List<Int> = restorable(everyKey)

    /**
     * Moves every old copy (and the marker) into a new folder of its own, so the idea carries on from what is
     * recorded now. Nothing is deleted: the copies stay on the phone, in the folder this returns. Throws if
     * something couldn't be moved (what was already moved stays moved, the rest stays protected).
     */
    fun setAside(rename: (File, File) -> Boolean = { from, to -> from.renameTo(to) }): File {
        val root = File(dir, SET_ASIDE_DIR)
        var n = 1
        while (File(root, "set_aside_$n").exists()) n++
        val target = File(root, "set_aside_$n")
        if (!target.mkdirs() && !target.isDirectory) throw IOException("Couldn't make the folder for the old copies")
        fun move(from: File, name: String = from.name) {
            if (!from.exists()) return
            if (!rename(from, File(target, name))) throw IOException("Couldn't move ${from.name} aside")
        }
        move(guitarBackup)
        move(chordsBackupDir())
        for (part in parts) move(backupDir(part))
        move(marker) // last: until every copy is out of the way, they all stay protected
        return target
    }

    /**
     * Runs [change] with [keys] held. If they can't be held, [change] never starts. One that throws is rolled
     * back by [rollBack] (told what went wrong); only if that put everything back are they released, otherwise
     * they stay held and the recovery stays on offer. A change that works releases them, unless
     * [releaseWhenDone] is false: then the caller releases them once everything that goes with the change is
     * saved too (see [releaseOrThrow]). Rethrows what [change] threw.
     */
    fun <T> guarded(keys: Collection<Int>, rollBack: (Exception) -> Boolean, releaseWhenDone: Boolean = true, change: () -> T): T {
        begin(keys)
        val result = try {
            change()
        } catch (e: Exception) {
            if (rollBack(e)) release(keys)
            throw e
        }
        if (releaseWhenDone) release(keys) // a marker that can't be changed only leaves a recovery on offer
        return result
    }

    /** Releases [keys] once the change and everything saved with it is whole. Throws (they stay held) if it can't. */
    fun releaseOrThrow(keys: Collection<Int>) {
        if (release(keys).isNotEmpty()) throw IOException("Couldn't clear the recovery marker")
    }

    /**
     * A recovery worked: the holds go first (if they can't, nothing is dropped, so it can be tried again),
     * then the backups they protected.
     */
    fun finishRecovery(keys: Collection<Int>, dropBackups: () -> Unit) {
        releaseOrThrow(keys)
        dropBackups()
    }

    /** Throws if [key]'s backup is held: the last line of defence for whatever would replace it. */
    fun requireFree(key: Int) {
        if (isHeld(key)) {
            val what = when (key) {
                GUITAR -> "the guitar take"
                CHORDS -> "the chords"
                else -> "track ${key + 1}"
            }
            throw IOException("The recovery copy of $what is being kept")
        }
    }
}
