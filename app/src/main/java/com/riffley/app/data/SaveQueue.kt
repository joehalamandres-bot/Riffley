package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Every change to an idea's files goes through here: one at a time, in the
 * order asked, on [io]. While anything is queued or running, [busy] is true,
 * and switching ideas, Undo and recording wait for it. That way a save never
 * lands in another idea's files and never races the restore of the same take.
 *
 * A write that fails (for example when storage is full) never crashes the app.
 * [failed] stays set, so Save can't say everything was saved.
 *
 * Work that has been asked for always runs, even if [scope] is cancelled
 * meanwhile (the app closing right after a take): only its follow-up is
 * dropped then.
 */
class SaveQueue(private val scope: CoroutineScope, private val io: CoroutineDispatcher) {
    /** Finished once the latest piece of work asked for has run: each waits for the one before. */
    private var tail = CompletableDeferred<Unit>().apply { complete(Unit) }
    private val pending = AtomicInteger(0)

    /** Some work is queued or running, or its follow-up hasn't finished yet. */
    val busy: Boolean get() = pending.get() > 0

    /** A save failed since [clearFailure]. */
    @Volatile
    var failed: Boolean = false
        private set

    /** A write made outside the queue (a cut dragged on the screen) failed: Save must not say Saved. */
    fun noteFailure() {
        failed = true
    }

    /** Another idea was opened: what is shown now is read from its own files. */
    fun clearFailure() {
        failed = false
    }

    /**
     * Runs [work] on the queue, then [after] in [scope] with its result. Each
     * follow-up runs only while [stillOpen] says the idea the work was for is
     * still the open one. If [work] throws, [onError] runs instead of [after].
     *
     * [after] is for what the screen shows, and is dropped if the app closes
     * first. Whatever must reach the disk because [work] succeeded (a cut, a
     * chord chart that follows an edit) goes in [persist]: it runs right after
     * [work] on the queue with the same guarantee as [work]. If it throws,
     * [onPersistError] runs (the work itself is done, so [after] still runs).
     */
    fun <T> launch(
        stillOpen: () -> Boolean,
        work: () -> T,
        onError: suspend (Exception) -> Unit = {},
        persist: (T) -> Unit = {},
        onPersistError: suspend (Exception) -> Unit = {},
        after: suspend (T) -> Unit = {},
    ): Job {
        pending.incrementAndGet()
        // ATOMIC: once asked for, the write starts even if the scope is cancelled
        // before it got its turn (the app closing right after a save was queued).
        val before: CompletableDeferred<Unit>
        val mine = CompletableDeferred<Unit>()
        synchronized(this) { before = tail; tail = mine } // the order is fixed here, by the caller
        val job = scope.launch(start = CoroutineStart.ATOMIC) {
            var persistFailure: Exception? = null
            val result = try {
                withContext(NonCancellable) {
                    before.await()
                    try {
                        withContext(io) {
                            val r = work()
                            try {
                                persist(r)
                            } catch (e: Exception) {
                                persistFailure = e
                            }
                            r
                        }
                    } finally {
                        mine.complete(Unit)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                if (isActive && stillOpen()) onError(e)
                return@launch
            }
            // Cleared meanwhile (the app closed): the work is done, nothing left to show.
            persistFailure?.let { e ->
                failed = true
                if (isActive && stillOpen()) onPersistError(e)
            }
            if (isActive && stillOpen()) after(result)
        }
        job.invokeOnCompletion { pending.decrementAndGet() }
        return job
    }

    /**
     * Runs [block] on [io] once every piece of work asked for so far has
     * finished, even after [scope] is cancelled. For freeing what that work
     * uses (the audio engine) only once nothing needs it any more.
     */
    fun whenIdle(block: () -> Unit) {
        val last = synchronized(this) { tail }
        CoroutineScope(io).launch {
            last.await()
            block()
        }
    }
}

/** File copies that never leave half a file behind. */
object SafeFiles {
    /**
     * Copies [src] over [dst]. Afterwards [dst] is either a complete copy or,
     * if the copy failed (and threw), exactly what it was before.
     */
    fun copyReplacing(src: File, dst: File) {
        val tmp = File(dst.path + ".tmp")
        try {
            src.copyTo(tmp, overwrite = true)
            if (!tmp.renameTo(dst)) throw IOException("Couldn't replace ${dst.name}")
        } catch (e: IOException) {
            tmp.delete()
            throw e
        }
    }

    /**
     * Writes [text] to [file] so that it is either the old contents or the new, whole: the text goes
     * to `<file>.tmp` first, is forced to storage, and only then replaces [file]. If anything fails
     * (storage full, the app killed) [file] is as it was, a leftover `.tmp` is ignored by every
     * loader (they read [file] only) and is overwritten by the next save. Throws on failure.
     */
    fun writeTextAtomically(file: File, text: String, rename: (File, File) -> Boolean = { a, b -> a.renameTo(b) }) {
        val tmp = File(file.path + ".tmp")
        try {
            java.io.FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            if (!rename(tmp, file)) throw IOException("Couldn't replace ${file.name}")
        } catch (e: IOException) {
            tmp.delete()
            throw e
        }
    }

    /**
     * Makes [dir] hold copies of those [files] that exist, and nothing else.
     * What [dir] held before is only given up once the new copy is complete
     * and in place: a failure at any step leaves the previous [dir] as it was
     * (if the app is killed mid-swap it is kept beside it as `<dir>.old` and
     * put back by the next call).
     */
    fun copyIntoDir(files: List<File>, dir: File, rename: (File, File) -> Boolean = { a, b -> a.renameTo(b) }) {
        val tmp = File(dir.path + ".tmp")
        val old = File(dir.path + ".old")
        // A swap that was cut short: the complete new copy is `dir`, or the last good one is `old`.
        if (old.exists()) {
            if (dir.exists()) old.deleteRecursively() else if (!rename(old, dir)) throw IOException("Couldn't recover ${dir.name}")
        }
        tmp.deleteRecursively()
        try {
            if (!tmp.mkdirs()) throw IOException("Couldn't make ${tmp.name}")
            for (f in files) if (f.exists()) f.copyTo(File(tmp, f.name))
            if (dir.exists()) {
                if (!rename(dir, old)) throw IOException("Couldn't replace ${dir.name}")
                if (!rename(tmp, dir)) {
                    rename(old, dir) // put the last good copy back
                    throw IOException("Couldn't replace ${dir.name}")
                }
                old.deleteRecursively()
            } else if (!rename(tmp, dir)) {
                throw IOException("Couldn't make ${dir.name}")
            }
        } catch (e: IOException) {
            tmp.deleteRecursively()
            throw e
        }
    }

    /**
     * Puts [files] back from the copies in [dir] (a file with no copy is
     * deleted, and it is an error if it can't be: it didn't exist then). [dir]
     * is never changed, so a failed restore can be tried again. Throws without touching anything when [dir]
     * is missing, which is never the same as "there was nothing".
     */
    fun restoreFromDir(files: List<File>, dir: File) {
        if (!dir.isDirectory) throw IOException("No backup ${dir.name}")
        for (file in files) {
            val b = File(dir, file.name)
            if (b.exists()) copyReplacing(b, file) else Restoration.remove(file)
        }
    }
}

/** What to tell the user after an edit that couldn't be saved was undone again. */
object EditRecovery {
    /** [couldntRestore]: the pieces that could not be put back (empty = everything was). */
    fun message(couldntRestore: List<String>): String =
        if (couldntRestore.isEmpty()) {
            "Couldn't save that change, so the idea was left as it was. Is the phone's storage full?"
        } else {
            "Couldn't save that change, and couldn't put back ${couldntRestore.joinToString(", ")}. " +
                "Your earlier recordings are kept: tap Undo to try again."
        }
}
