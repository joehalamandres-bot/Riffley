package com.riffley.app.data

import java.io.File
import java.io.IOException

/**
 * Recovery backups that must stay as they are. Before anything that could leave a track (or the whole
 * arrangement) only partly changed, the backups of what it touches are *held*: a marker file is written
 * first, while there is still room and nothing has been touched, and removed only once the change is whole
 * (or whole again after a rollback). If the marker can't be written the change doesn't start. If the app
 * closes or the change fails halfway, the marker is still there: nothing may replace those backups (Delete,
 * a new recording, a bar edit, a new track in the slot) until an Undo has brought everything back, and that
 * recovery is always on offer (see [heldKeys]), however much Undo history has come and gone since.
 *
 * Keys: [GUITAR] for the guitar take (its backup file and the cut kept with it), or an instrument track's
 * part index (its backup folder: audio, analysis and edited notes).
 */
class RecoveryHold(private val dir: File, private val guitarBackup: File) {
    companion object {
        const val GUITAR = -1
    }

    /** Part 0 keeps the folder the single melody track used. */
    private fun partName(part: Int) = if (part == 0) "hum_previous" else "hum_previous_p$part"

    /** Where instrument track [part]'s backup folder is. */
    fun backupDir(part: Int) = File(dir, partName(part))

    private fun marker(key: Int) = File(dir, (if (key == GUITAR) "take_previous" else partName(key)) + ".incomplete")

    private fun backupPresent(key: Int) = if (key == GUITAR) guitarBackup.exists() else backupDir(key).exists()

    /**
     * Holds [keys]. Throws (and holds none of them) if a marker can't be written: the caller must then not
     * start the change, because it couldn't be recovered after the app closed.
     */
    fun begin(keys: Collection<Int>) {
        val written = ArrayList<Int>()
        try {
            for (k in keys) {
                marker(k).writeText("The backup is the complete copy until an Undo has put everything back.")
                if (!marker(k).exists()) throw IOException("Couldn't write the recovery marker")
                written += k
            }
        } catch (e: Exception) {
            for (k in written) marker(k).delete()
            throw if (e is IOException) e else IOException("Couldn't write the recovery marker", e)
        }
    }

    /** Stops holding [keys]; returns the ones whose marker could not be removed (they stay held). */
    fun release(keys: Collection<Int>): List<Int> = keys.filter { k ->
        val m = marker(k)
        m.exists() && !m.delete() && m.exists()
    }

    /**
     * Whether [key]'s backup is held. A marker whose backup is gone has nothing left to protect: it is
     * cleared, so it can never block the operations that were legitimate.
     */
    fun isHeld(key: Int): Boolean {
        val m = marker(key)
        if (!m.exists()) return false
        if (backupPresent(key)) return true
        m.delete()
        return false
    }

    /** The held keys among [keys], in order. */
    fun held(keys: Iterable<Int>): List<Int> = keys.filter(::isHeld)

    /** The guitar and the instrument tracks [parts] that are held: what Undo must recover. */
    fun heldKeys(parts: Iterable<Int>): List<Int> = held(listOf(GUITAR) + parts)

    /**
     * Runs [change] with [keys] held. If it can't be held, [change] never starts. A change that works releases them.
     * One that throws is rolled back by [rollBack] (told what went wrong); only if that put everything back are they
     * released, otherwise they stay held and the recovery stays on offer. Rethrows what [change] threw.
     */
    fun <T> guarded(keys: Collection<Int>, rollBack: (Exception) -> Boolean, change: () -> T): T {
        begin(keys)
        val result = try {
            change()
        } catch (e: Exception) {
            if (rollBack(e)) release(keys)
            throw e
        }
        release(keys) // a marker that can't be removed only leaves a recovery on offer
        return result
    }

    /**
     * A recovery worked: the holds go first (if one can't be removed nothing is dropped, so it can be
     * tried again), then the backups they protected.
     */
    fun finishRecovery(keys: Collection<Int>, dropBackups: () -> Unit) {
        val stuck = release(keys)
        if (stuck.isNotEmpty()) throw IOException("Couldn't clear the recovery marker")
        dropBackups()
    }

    /** Throws if [key]'s backup is held: the last line of defence for whatever would replace it. */
    fun requireFree(key: Int) {
        if (isHeld(key)) throw IOException("The recovery copy of ${if (key == GUITAR) "the guitar take" else "track ${key + 1}"} is being kept")
    }
}
