package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val lock = Mutex() // fair: work runs in the order it was asked for
    private val pending = AtomicInteger(0)

    /** Some work is queued or running, or its follow-up hasn't finished yet. */
    val busy: Boolean get() = pending.get() > 0

    /** A save failed since [clearFailure]. */
    @Volatile
    var failed: Boolean = false
        private set

    /** Another idea was opened: what is shown now is read from its own files. */
    fun clearFailure() {
        failed = false
    }

    /**
     * Runs [work] on the queue, then [after] in [scope] with its result. Each
     * follow-up runs only while [stillOpen] says the idea the work was for is
     * still the open one. If [work] throws, [onError] runs instead of [after].
     */
    fun <T> launch(
        stillOpen: () -> Boolean,
        work: () -> T,
        onError: suspend (Exception) -> Unit = {},
        after: suspend (T) -> Unit = {},
    ): Job {
        pending.incrementAndGet()
        val job = scope.launch {
            val result = try {
                withContext(NonCancellable) { lock.withLock { withContext(io) { work() } } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                if (isActive && stillOpen()) onError(e)
                return@launch
            }
            // Cleared meanwhile (the app closed): the work is done, nothing left to show.
            if (isActive && stillOpen()) after(result)
        }
        // Also when the job never got to start.
        job.invokeOnCompletion { pending.decrementAndGet() }
        return job
    }

    /**
     * Runs [block] on [io] once every piece of work asked for so far has
     * finished, even after [scope] is cancelled. For freeing what that work
     * uses (the audio engine) only once nothing needs it any more.
     */
    fun whenIdle(block: () -> Unit) {
        CoroutineScope(io).launch { lock.withLock { block() } }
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
     * Makes [dir] hold copies of those [files] that exist, and nothing else.
     * What [dir] held before is replaced only once every copy is complete.
     */
    fun copyIntoDir(files: List<File>, dir: File) {
        val tmp = File(dir.path + ".tmp")
        tmp.deleteRecursively()
        try {
            if (!tmp.mkdirs()) throw IOException("Couldn't make ${tmp.name}")
            for (f in files) if (f.exists()) f.copyTo(File(tmp, f.name))
            dir.deleteRecursively()
            if (!tmp.renameTo(dir)) throw IOException("Couldn't replace ${dir.name}")
        } catch (e: IOException) {
            tmp.deleteRecursively()
            throw e
        }
    }
}
