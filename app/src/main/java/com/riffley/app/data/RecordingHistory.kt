package com.riffley.app.data

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.CRC32

/**
 * The guitar recording as it stands on disk, and where it lives: what a generation copies before a
 * recording replaces it, and where Undo puts a generation back. The cut is a number because it is
 * saved in the song's settings, not in a file.
 */
class RecordingFiles(
    /** The take (`track1.wav`); it may not exist (no take yet). */
    val take: File,
    /** The chord files, exactly as [ChordStore.files] lists them. Any of them may not exist. */
    val chordFiles: List<File>,
    /** Where the take is cut, in frames; -1 = plays in full. */
    val cutFrames: Long,
) {
    init {
        val names = chordFiles.map { it.name }
        require(names.toSet().size == names.size) { "Two chord files share a name" }
        require(TAKE !in names && META !in names) { "A chord file can't be called $TAKE or $META" }
    }

    /** The same files with the cut [frames]. */
    fun withCut(frames: Long) = RecordingFiles(take, chordFiles, frames)

    internal companion object {
        const val TAKE = "take.wav"
        const val META = "meta.txt"
    }
}

/** One earlier performance, kept so Undo can bring it back: the take, its cut and the chord files as they were. */
class RecordingGeneration internal constructor(
    /** Rises with every generation of a session; the newest has the highest. */
    val seq: Int,
    internal val dir: File,
    internal val meta: GenerationMeta,
) {
    /** Its description can't be read or is incomplete: it says nothing, least of all that there was no take. */
    val damaged: Boolean get() = meta.unreadable
    /** There was no take before that recording (Undo then removes the take). False, never "no take", when [damaged]. */
    val hadTake: Boolean get() = !meta.unreadable && meta.take != null
    /** The cut that went with it. */
    val cutFrames: Long get() = meta.cutFrames
    /** The files it was listed with are all there at their recorded sizes (a full check reads them: see [RecordingHistory.restore]). */
    val looksIntact: Boolean get() = meta.filesPresent(dir)
}

/** An interrupted change found when a later session began: the copy that was being worked from, kept until the caller decides. */
class InterruptedChange internal constructor(
    /** What was under way when the app stopped. */
    val kind: Kind,
    internal val dir: File,
    internal val meta: GenerationMeta,
) {
    enum class Kind {
        /** A recording was replacing the take: the copy is the performance from before it. */
        REPLACE,
        /** An Undo was putting a generation back: the copy is what it was putting back. */
        RESTORE,
        /** The marker couldn't be trusted: one of the earlier performances it might have been about. */
        UNKNOWN,
    }

    /** Its description can't be read or is incomplete: it can't be restored, only kept or released. */
    val damaged: Boolean get() = meta.unreadable
    val hadTake: Boolean get() = !meta.unreadable && meta.take != null
    val cutFrames: Long get() = meta.cutFrames
    /** Stable name (the folder's), for logs and tests. */
    val name: String get() = dir.name
}

/** History couldn't be made, so the recording must not replace anything (nothing was changed). */
open class HistoryUnavailable(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Not enough free storage for the copy of the old performance plus the new one ([needed] bytes, [free] free). */
class NotEnoughStorage(val needed: Long, val free: Long) :
    HistoryUnavailable("Not enough storage to keep the earlier recording ($needed bytes needed, $free free)")

/** A generation's files are missing or don't match what was copied: it can't be put back. Nothing was changed. */
class DamagedGeneration(message: String) : IOException(message)

/**
 * The file operations the history uses, so tests can make any of them fail (a full phone, a rename refused).
 * Copies are forced to storage before they count.
 */
open class HistoryIo {
    open fun copyFile(src: File, dst: File) {
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { out ->
                input.copyTo(out)
                out.flush()
                out.fd.sync()
            }
        }
    }

    open fun rename(from: File, to: File): Boolean = from.renameTo(to)

    open fun writeText(file: File, text: String) = SafeFiles.writeTextAtomically(file, text) { a, b -> rename(a, b) }

    /** Deletes [file] and, for a folder, everything in it. True if nothing of it is left. */
    open fun deleteTree(file: File): Boolean = file.deleteRecursively() || !file.exists()

    open fun usableSpace(dir: File): Long = dir.usableSpace

    /** The entries of [dir], or null if they couldn't be read. */
    open fun list(dir: File): Array<File>? = dir.listFiles()

    companion object {
        val Real = HistoryIo()
    }
}

/**
 * Five-generation recording Undo for one idea, for one working session (owner decision Q1, 17 Dec: recording Undo
 * does not outlive the session). Before a successful recording replaces the guitar take, the take, its cut and
 * the chord files are copied into a generation; the sixth successful replacement displaces the oldest. A
 * recording that fails or is cancelled uses no generation, and history is never given up to make room for a
 * replacement that hasn't happened.
 *
 * Layout, inside the idea's own folder (so deleting the idea deletes it, and no idea can reach another's):
 * ```
 * songs/<id>/rec_history/
 *   session-<sid>/          one working session's history; only that session ever writes or reads it
 *     g000001/  g000002/    one generation each, visible only when complete (staged as .g000001.tmp, renamed)
 *     .g000001.del          a generation being removed (renamed first, so a half-deleted one is never seen)
 *     pending               "replace|restore <sid> <seq>": this session's one change under way (atomic text). It lives in
 *                           the session's own folder, so whose it is never depends on its text; a folder holding one is
 *                           never cleared until it is settled
 *   interrupted/            emergency copies of changes the app stopped in the middle of (never cleared automatically)
 *     replace-<sid>-g000003/  (or restore-…, or unknown-… when the marker itself couldn't be trusted)
 * ```
 * Nothing else in the idea's folder is read, written or deleted: not `track1_previous.wav`, not the recovery hold's
 * backups, not unknown files inside `rec_history/`.
 *
 * A session is one instance of this class. It need not end cleanly (no shutdown callback is relied on): the next
 * session of the idea finds the earlier one's folder, settles any change left [pending] ([reconcile]), and clears
 * the old history ([clearExpired]) once the caller says the arrangement is saved and nothing depends on it.
 * Backgrounding the app doesn't end a session; only a new instance (a new process, or the caller opening the
 * idea afresh) does.
 *
 * Not thread-safe by design beyond its own lock: the caller runs every call on its single save queue.
 */
class RecordingHistory(
    ideaDir: File,
    private val io: HistoryIo = HistoryIo.Real,
    /** Identifies this session's folder. Must be unique per session; the default is. */
    val sessionId: String = newSessionId(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** The sessions open in this process (tests use one per simulated process). */
    private val sessions: OpenSessions = OpenSessions.Process,
) {
    companion object {
        const val MAX_GENERATIONS = 5
        const val DIR = "rec_history"
        private const val SESSION_PREFIX = "session-"
        private const val PENDING = "pending"
        private const val INTERRUPTED = "interrupted"
        private const val UNKNOWN = "unknown"
        /** Free storage kept back beyond what a recording needs, so the rest of the app can still save. */
        const val STORAGE_MARGIN = 2L * 1024 * 1024

        private val GEN = Regex("g(\\d{6})")
        private val SESSION_ID = Regex("[A-Za-z0-9]+")

        fun newSessionId(): String =
            java.lang.Long.toString(System.currentTimeMillis(), 36) + java.lang.Long.toString(System.nanoTime() and 0xFFFFFF, 36) +
                java.lang.Long.toString((Math.random() * Long.MAX_VALUE).toLong(), 36).take(6)

        private fun genName(seq: Int) = "g%06d".format(java.util.Locale.ROOT, seq)

        /** CRC32 and length of [file], or null when it doesn't exist. */
        internal fun fingerprint(file: File): FileFingerprint? {
            if (!file.isFile) return null
            val crc = CRC32()
            val buf = ByteArray(64 * 1024)
            var len = 0L
            FileInputStream(file).use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    crc.update(buf, 0, n)
                    len += n
                }
            }
            return FileFingerprint(len, crc.value)
        }
    }

    private val ideaDir: File = ideaDir.canonicalFile
    private val root = File(this.ideaDir, DIR)
    private val sessionDir = File(root, SESSION_PREFIX + sessionId)
    /** This session's marker. Each session's marker lives in its own folder, so the folder, not the text, says whose it is. */
    private val pendingFile = File(sessionDir, PENDING)
    private val interruptedDir = File(root, INTERRUPTED)
    private var nextSeq = 1
    /** What each commit recorded, kept in memory too: a meta file that couldn't be updated doesn't lose its Undo. */
    private val afterBySeq = mutableMapOf<Int, Long>()
    private var open: Transaction? = null
    private var ended = false
    /**
     * The history, in memory: the committed generations of this session that are still undoable, newest five at most.
     * Every generation of a session is made by that session (history is session-only), so this is the authority on
     * membership. A generation leaves it for good when it is undone, discarded or displaced by a sixth commit, whatever
     * becomes of its folder; a folder outside it is never offered, counted or restored.
     */
    private val members = sortedSetOf<Int>()
    /** Generations given up whose folder couldn't be removed yet: removal retried later. Never members again. */
    private val dropped = mutableSetOf<Int>()
    /**
     * An Undo of this generation has started and isn't verified complete: the files may be partly put back. Until
     * it is finished ([finishRestore]) nothing else may change the recording, and its generation is kept.
     */
    private var restoring: Int? = null

    init {
        require(SESSION_ID.matches(sessionId)) { "Session ids are letters and digits" }
        require(sessions.add(sessionId)) { "Session $sessionId is already open" }
    }

    // ---------------------------------------------------------------- history of this session

    /** This session's generations, oldest first; not the one a replacement under way is making. */
    @Synchronized
    fun generations(): List<RecordingGeneration> {
        // A member whose folder has gone can't be undone: it leaves the history.
        members.removeAll { !genDir(it).isDirectory }
        return members.map { RecordingGeneration(it, genDir(it), readMeta(genDir(it), it)) }
    }

    /** Folders of generations that left the history but couldn't be removed yet (removal is retried). Informational. */
    @Synchronized
    fun housekeepingPending(): Boolean = dropped.isNotEmpty()

    private fun genDir(seq: Int) = File(sessionDir, genName(seq))

    /** The newest generation (what the next recording Undo brings back), or null. */
    @Synchronized
    fun latest(): RecordingGeneration? = generations().lastOrNull()

    /** [dir]'s description, or an unreadable one if it can't be read, is incomplete or names another generation. */
    private fun readMeta(dir: File, seq: Int): GenerationMeta =
        GenerationMeta.read(File(dir, RecordingFiles.META))?.takeIf { it.seq == seq && it.consistentWith(dir) }
            ?: GenerationMeta.unreadable(seq)

    /**
     * Starts replacing the recording [current]: copies it into a new generation first. Throws [HistoryUnavailable]
     * (nothing changed, no generation used) if it can't: then the recording must not replace anything.
     * [newTakeBytes] is the size of the take about to be written, so the copy never leaves too little room for it.
     *
     * The caller then writes the new take, cut and chords and calls [Transaction.commit], or [Transaction.abandon]
     * if it didn't change anything, or [Transaction.rollBack] if it changed something and failed.
     */
    @Synchronized
    fun begin(current: RecordingFiles, newTakeBytes: Long): Transaction {
        check(!ended) { "The session has ended" }
        check(open == null) { "A replacement is already under way" }
        requireInIdea(current)
        if (restoring != null) throw HistoryUnavailable("An Undo hasn't finished: the recording may be partly put back")
        if (pendingFile.exists()) throw HistoryUnavailable("An earlier change hasn't been settled")
        val others = try {
            listing(root).filter { it.isDirectory && it.name.startsWith(SESSION_PREFIX) && it != sessionDir }
        } catch (e: IOException) {
            throw HistoryUnavailable("Couldn't check for unsettled changes", e)
        }
        if (others.any { File(it, PENDING).exists() }) throw HistoryUnavailable("An earlier change hasn't been settled")
        runCatching { retryDropped() }
        // Above every number this session has used, so a folder left by a deferred removal is never reused.
        val seq = maxOf(nextSeq, (members.maxOrNull() ?: 0) + 1, (dropped.maxOrNull() ?: 0) + 1)
        val needed = copyBytes(current) + newTakeBytes.coerceAtLeast(0) + STORAGE_MARGIN
        val free = io.usableSpace(ideaDir)
        if (free < needed) throw NotEnoughStorage(needed, free)

        val gen = File(sessionDir, genName(seq))
        val staging = File(sessionDir, ".${gen.name}.tmp")
        // The staging folder exists before the marker names it, so a marker always points at something on disk.
        try {
            if (!sessionDir.isDirectory && !sessionDir.mkdirs()) throw IOException("Couldn't make the history folder")
            io.deleteTree(staging)
            if (!staging.mkdirs()) throw IOException("Couldn't make ${staging.name}")
            io.writeText(pendingFile, PendingChange(PendingChange.REPLACE, sessionId, seq).encode())
        } catch (e: Exception) {
            io.deleteTree(staging)
            throw HistoryUnavailable("Couldn't start keeping the earlier recording", e)
        }
        try {
            val meta = snapshotInto(current, staging, seq)
            io.writeText(File(staging, RecordingFiles.META), meta.encode())
            if (!io.rename(staging, gen)) throw IOException("Couldn't finish ${gen.name}")
            return Transaction(seq, gen, meta).also { open = it }
        } catch (e: Exception) {
            // Nothing was replaced yet: the marker goes first, so it never names a folder that is gone.
            if (clearPending()) {
                io.deleteTree(staging)
                io.deleteTree(gen)
            }
            throw HistoryUnavailable("Couldn't keep the earlier recording", e)
        }
    }

    /** Copies [current] into [dir] and returns its description (fingerprints of what was copied, checked after copying). */
    private fun snapshotInto(current: RecordingFiles, dir: File, seq: Int): GenerationMeta {
        fun copy(src: File, name: String): FileFingerprint? {
            val before = fingerprint(src) ?: return null
            val dst = File(dir, name)
            io.copyFile(src, dst)
            if (fingerprint(dst) != before) throw IOException("The copy of ${src.name} doesn't match")
            return before
        }
        val take = copy(current.take, RecordingFiles.TAKE)
        val chords = current.chordFiles.mapNotNull { f -> copy(f, f.name)?.let { f.name to it } }.toMap()
        val absent = current.chordFiles.map { it.name }.filter { it !in chords }.toSet()
        return GenerationMeta(seq, take, current.cutFrames, chords, absent, after = null, created = clock())
    }

    private fun copyBytes(current: RecordingFiles) = (listOf(current.take) + current.chordFiles).sumOf { if (it.isFile) it.length() else 0L }

    /** One replacement in progress. Exactly one of [commit], [abandon] or a successful [rollBack] ends it. */
    inner class Transaction internal constructor(val seq: Int, private val dir: File, private val meta: GenerationMeta) {
        private var done = false

        /**
         * The new take is written (and its cut and chords): the generation joins the history and, if there are now
         * more than [MAX_GENERATIONS], the oldest go. Never throws for the bookkeeping: if the marker can't be
         * cleared, the generation is still history, and the next session sees the take matches the one recorded here.
         */
        fun commit(newTake: File): RecordingGeneration = synchronized(this@RecordingHistory) {
            finishCheck()
            val after = runCatching { fingerprint(newTake) }.getOrNull()
            val committed = meta.copy(after = after?.crc ?: GenerationMeta.NO_TAKE_AFTER)
            afterBySeq[seq] = committed.after!!
            runCatching { io.writeText(File(dir, RecordingFiles.META), committed.encode()) }
            clearPending()
            nextSeq = seq + 1 // numbers never go back within a session, even after an Undo
            end()
            // The replacement is committed from here on. The history changes in memory, at once and for good: the new
            // generation joins and anything beyond five leaves. Removing folders is housekeeping: a failure is retried
            // later and never reported as a failed recording.
            members.add(seq)
            while (members.size > MAX_GENERATIONS) {
                val oldest = members.first()
                members.remove(oldest)
                dropped.add(oldest)
            }
            runCatching { retryDropped() }
            RecordingGeneration(seq, dir, committed)
        }

        /** Nothing was replaced (cancelled, no usable audio, or the take write failed before replacing anything): no generation is used. */
        fun abandon() = synchronized(this@RecordingHistory) {
            finishCheck()
            dropped.add(seq) // never offered or counted from here, whatever happens to the folder
            if (clearPending()) removeGeneration(seq, dir)
            end()
        }

        /**
         * The replacement changed something and then failed: puts the take and chord files back from the generation
         * (each checked where it lands) and returns the cut to save. Nothing is released: the generation, the marker
         * and the open replacement stay until [finishRollBack]. A failure throws and can be retried; if the app
         * stops, a later session offers the copy as an [InterruptedChange].
         */
        fun rollBack(target: RecordingFiles): Long = synchronized(this@RecordingHistory) {
            finishCheck()
            requireInIdea(target)
            verify(dir, meta, target)
            putBack(dir, meta, target)
            meta.cutFrames
        }

        /**
         * The rollback is complete: the caller has saved the cut and the engine holds the earlier take again.
         * [target] is the recording now, with the cut that was saved. Only if it is exactly the earlier recording does
         * the replacement end like [abandon]; otherwise this throws and everything is kept.
         */
        fun finishRollBack(target: RecordingFiles) = synchronized(this@RecordingHistory) {
            finishCheck()
            requireInIdea(target)
            requireRestored(meta, target)
            dropped.add(seq)
            if (clearPending()) removeGeneration(seq, dir)
            end()
        }

        private fun finishCheck() {
            check(!done && open === this) { "This replacement is already finished" }
        }

        private fun end() {
            done = true
            open = null
        }
    }

    /** Tries again to remove generations given up earlier. */
    private fun retryDropped() {
        for (seq in dropped.toList()) {
            val d = File(sessionDir, genName(seq))
            if (!d.exists() || removeFolder(d)) dropped.remove(seq)
        }
    }

    // ---------------------------------------------------------------- Undo

    /**
     * Puts [gen] back over [target] (the take, or no take, and the chord files) and returns the cut to save. Every
     * file of the generation is checked first: a damaged one throws [DamagedGeneration] and changes nothing. A
     * failure partway throws and keeps the generation, so Undo can be tried again. The generation stays until
     * [finishRestore], which the caller calls once the cut is saved and the engine holds the take.
     */
    @Synchronized
    fun restore(gen: RecordingGeneration, target: RecordingFiles): Long {
        check(open == null) { "A replacement is under way" }
        requireInIdea(target)
        requireMine(gen)
        restoring?.let { check(it == gen.seq) { "The Undo of generation $it hasn't finished" } }
        verify(gen.dir, gen.meta, target)
        if (restoring == null) {
            io.writeText(pendingFile, PendingChange(PendingChange.RESTORE, sessionId, gen.seq).encode())
            restoring = gen.seq // from here the recording may be partly put back
        }
        putBack(gen.dir, gen.meta, target)
        return gen.meta.cutFrames
    }

    /**
     * The Undo of [gen] is complete: the caller has saved the cut and loaded the take. [target] is the recording as
     * it is now, with the cut that was saved. Only if it is exactly what [gen] holds does the generation go and
     * recording become possible again; otherwise this throws and everything stays as it is ([restore] can be repeated).
     */
    @Synchronized
    fun finishRestore(gen: RecordingGeneration, target: RecordingFiles) {
        requireMine(gen)
        requireInIdea(target)
        check(restoring == gen.seq) { "Generation ${gen.seq} isn't being restored" }
        check(readPending() == PendingChange(PendingChange.RESTORE, sessionId, gen.seq)) { "The Undo under way isn't this one" }
        requireRestored(gen.meta, target)
        if (!clearPending()) throw IOException("Couldn't clear the Undo marker") // nothing given up yet: can be retried
        restoring = null
        members.remove(gen.seq)
        removeGeneration(gen.seq, gen.dir)
    }

    /** The Undo that has started and not finished (see [finishRestore]), or null. */
    @Synchronized
    fun unfinishedRestore(): RecordingGeneration? = restoring?.let { s -> RecordingGeneration(s, genDir(s), readMeta(genDir(s), s)) }

    /**
     * Drops [gen] without restoring it: only a generation that was never put back partly (a damaged one, refused
     * before anything changed, so Undo can go on to the one before). An Undo that has started must be finished.
     */
    @Synchronized
    fun discard(gen: RecordingGeneration) {
        check(open == null || open?.seq != gen.seq) { "That generation belongs to the replacement under way" }
        check(restoring != gen.seq) { "That Undo has started: finish it before anything else" }
        requireMine(gen)
        members.remove(gen.seq)
        removeGeneration(gen.seq, gen.dir)
    }

    /**
     * True if [take] is still the take the recording after [gen] produced: the guard that keeps an Undo from
     * putting back a generation over a take that has changed since (for example a bar edit that wasn't undone).
     */
    @Synchronized
    fun followsFrom(gen: RecordingGeneration, take: File): Boolean {
        if (gen.seq !in members || gen.dir != genDir(gen.seq)) return false // not (or no longer) in the history
        val after = gen.meta.after ?: afterBySeq[gen.seq] ?: return false
        val now = fingerprint(take)
        return if (after == GenerationMeta.NO_TAKE_AFTER) now == null else now?.crc == after
    }

    /** [gen] is one of this session's generations, still held and unchanged since it was listed (not stale or consumed). */
    private fun requireMine(gen: RecordingGeneration) {
        require(gen.dir.parentFile == sessionDir && gen.dir.name == genName(gen.seq)) { "That generation isn't from this session" }
        require(gen.seq in members && gen.dir.isDirectory) { "That generation has been undone, displaced or removed" }
        require(readMeta(gen.dir, gen.seq).sameAs(gen.meta)) { "That generation has changed since it was listed" }
    }

    // ---------------------------------------------------------------- end of a session, and the next one

    /**
     * Settles a change an earlier session left [pending] (the app stopped in the middle of it). Call once when the
     * idea is opened, before [begin], with the recording as it stands. Returns every interrupted change kept for
     * the caller to resolve (new and older ones). Never deletes anything that differs from what is on disk:
     * - a replacement whose copy is identical to the current recording never replaced anything: the copy goes;
     * - a replacement whose new take was recorded as complete: finished, nothing to keep;
     * - an Undo that put everything back: finished;
     * - anything else (the recording is partly changed): the copy is moved to `interrupted/` and kept.
     */
    @Synchronized
    fun reconcile(current: RecordingFiles): List<InterruptedChange> {
        requireInIdea(current)
        for (s in deadSessions()) if (File(s, PENDING).exists()) settle(s, current)
        return interrupted()
    }

    /** Settles the marker left in expired session folder [session]. */
    private fun settle(session: File, current: RecordingFiles) {
        val marker = File(session, PENDING)
        fun clearPending() = clearMarker(marker)
        val read = readMarker(marker)
        if (read == null || read.session != session.name.removePrefix(SESSION_PREFIX)) {
            // Unreadable, or its text names another session: what it was about is unknown. Its own folder is the only
            // session it can belong to, so everything there is kept.
            preserveSession(session, 0)
            return
        }
        if (read.kind == PendingChange.PRESERVE) {
            preserveSession(session, read.seq) // a preservation cut short: carry on until every generation is kept
            return
        }
        val p: PendingChange = read
        val gen = File(session, genName(p.seq))
        val staging = File(session, ".${gen.name}.tmp")
        if (!gen.isDirectory) {
            val alreadyKept = listing(interruptedDir).any { it.name.endsWith("-${p.session}-${gen.name}") }
            when {
                // Still staging when the app stopped (the staging folder exists before the marker): nothing replaced.
                p.kind == PendingChange.REPLACE && staging.isDirectory -> {
                    if (clearPending()) io.deleteTree(staging)
                }
                // A replacement's copy moved aside before the marker could be removed: settled. An Undo's may have
                // been moved by a preservation that didn't finish: the rest of its session is kept too.
                alreadyKept -> if (p.kind == PendingChange.RESTORE) preserveSession(session, 0) else clearPending()
                else -> preserveSession(session, 0) // the marker names nothing that exists: don't trust it
            }
            return
        }
        val meta = readMeta(gen, p.seq)
        if (meta.unreadable) {
            // A complete folder whose description can't be trusted: keep it (and, for an Undo, its whole session).
            if (p.kind == PendingChange.RESTORE) {
                preserveSession(session, p.seq)
            } else {
                moveInterrupted(p.kind, p.session, gen)
                clearPending()
            }
            return
        }
        val now = runCatching { CurrentState.of(current) }.getOrNull()
        val finished = now != null && when (p.kind) {
            PendingChange.REPLACE ->
                if (meta.matches(now)) {
                    // Proven identical: the replacement never happened. The marker goes first, so it never names a
                    // folder that is gone; the copy left in an expired session goes with it later.
                    if (clearPending()) removeFolder(gen)
                    return
                } else {
                    meta.after != null && meta.afterMatches(now.take) // committed; only the marker was left
                }
            else -> meta.matches(now) // the Undo had put everything back
        }
        if (finished) {
            clearPending()
            return
        }
        // An unfinished Undo may have been working from any generation of this session if its number was wrong:
        // keep them all rather than let them expire.
        if (p.kind == PendingChange.RESTORE) {
            preserveSession(session, p.seq)
        } else {
            moveInterrupted(p.kind, p.session, gen)
            clearPending()
        }
    }

    /**
     * Keeps every generation in [session]'s folder: each is moved to `interrupted/` ([restoreSeq] as RESTORE, the rest
     * as [InterruptedChange.Kind.UNKNOWN]). The decision is written into the marker first ("preserve"), so a
     * preservation cut short by a failure or the app stopping is carried on by the next [reconcile], never taken as
     * finished because some copies were already moved. The marker goes only once the folder holds no generation.
     * Throws, keeping the marker, if the folder can't be read or a copy can't be moved.
     */
    private fun preserveSession(session: File, restoreSeq: Int) {
        val sid = session.name.removePrefix(SESSION_PREFIX)
        val marker = File(session, PENDING)
        val decided = PendingChange(PendingChange.PRESERVE, sid, restoreSeq)
        if (readMarker(marker) != decided) io.writeText(marker, decided.encode())
        for (g in listing(session)) {
            val seq = GEN.matchEntire(g.name)?.groupValues?.get(1)?.toInt() ?: continue
            if (g.isDirectory) moveInterrupted(if (seq == restoreSeq) PendingChange.RESTORE else UNKNOWN, sid, g)
        }
        if (listing(session).any { it.isDirectory && GEN.matches(it.name) }) throw IOException("Not every copy could be kept")
        if (!clearMarker(marker)) throw IOException("Couldn't clear the change marker")
    }

    /** Session folders of this idea that no instance in this process has open (throws if the folder can't be read). */
    private fun deadSessions(): List<File> = listing(root).filter { d ->
        d.isDirectory && d.name.startsWith(SESSION_PREFIX) && d.name.removePrefix(SESSION_PREFIX).let { sid ->
            SESSION_ID.matches(sid) && sid != sessionId && !isLive(sid)
        }
    }

    /**
     * Moves [session]'s uncommitted or untrustworthy generations to `interrupted/` (as UNKNOWN). True when everything
     * left in it is ordinary committed history. Throws if its contents can't be read or a copy can't be moved.
     */
    private fun keepUncommitted(session: File): Boolean {
        val sid = session.name.removePrefix(SESSION_PREFIX)
        for (g in listing(session)) {
            val seq = GEN.matchEntire(g.name)?.groupValues?.get(1)?.toInt() ?: continue
            if (!g.isDirectory) continue
            val meta = readMeta(g, seq)
            if (meta.unreadable || meta.after == null) moveInterrupted(UNKNOWN, sid, g)
        }
        return true
    }

    private fun moveInterrupted(kind: String, session: String, gen: File) {
        if (!interruptedDir.isDirectory && !interruptedDir.mkdirs()) throw IOException("Couldn't keep the interrupted change")
        val target = File(interruptedDir, "$kind-$session-${gen.name}")
        if (!io.rename(gen, target)) throw IOException("Couldn't keep the interrupted change")
    }

    /** Emergency copies kept from changes the app stopped in the middle of. Never cleared automatically. */
    @Synchronized
    fun interrupted(): List<InterruptedChange> =
        listing(interruptedDir).filter { it.isDirectory && !it.name.startsWith(".") }.sortedBy { it.name }
            .mapNotNull { d ->
                val kind = when {
                    d.name.startsWith(PendingChange.REPLACE + "-") -> InterruptedChange.Kind.REPLACE
                    d.name.startsWith(PendingChange.RESTORE + "-") -> InterruptedChange.Kind.RESTORE
                    d.name.startsWith("$UNKNOWN-") -> InterruptedChange.Kind.UNKNOWN
                    else -> return@mapNotNull null
                }
                val seq = GEN.find(d.name.substringAfterLast('-'))?.groupValues?.get(1)?.toIntOrNull() ?: 0
                InterruptedChange(kind, d, readMeta(d, seq))
            }

    /** Puts an interrupted change's copy back over [target] (checked first; nothing changes if damaged) and returns its cut. The copy stays until [release]. */
    @Synchronized
    fun restoreInterrupted(change: InterruptedChange, target: RecordingFiles): Long {
        requireOwned(change)
        requireInIdea(target)
        verify(change.dir, change.meta, target)
        putBack(change.dir, change.meta, target)
        return change.meta.cutFrames
    }

    /**
     * [change] was restored ([restoreInterrupted]) and the caller has saved its cut: [target] is the recording now,
     * with that cut. Its copy goes only if [target] is exactly what it holds; otherwise this throws and it stays.
     */
    @Synchronized
    fun finishInterrupted(change: InterruptedChange, target: RecordingFiles) {
        requireOwned(change)
        requireInIdea(target)
        requireRestored(change.meta, target)
        if (!io.deleteTree(change.dir)) throw IOException("Couldn't remove ${change.name}")
    }

    /** The player chose to keep the recording as it is now: [change]'s copy goes without being restored. */
    @Synchronized
    fun release(change: InterruptedChange) {
        requireOwned(change)
        if (!io.deleteTree(change.dir)) throw IOException("Couldn't remove ${change.name}")
    }

    /** [change] is one of this idea's interrupted copies, as [interrupted] lists them now. */
    private fun requireOwned(change: InterruptedChange) {
        require(change.dir.parentFile == interruptedDir && interrupted().any { it.dir == change.dir }) {
            "Not an interrupted change of this idea"
        }
        val seq = GEN.find(change.dir.name.substringAfterLast('-'))?.groupValues?.get(1)?.toIntOrNull() ?: 0
        require(readMeta(change.dir, seq) == change.meta) { "That copy has changed since it was listed" }
    }

    /**
     * Clears the history of earlier sessions of this idea (owner decision Q2: expired history goes automatically).
     * Does nothing unless [arrangementSettled]: the caller confirms every save of the idea has finished and no
     * recovery hold or unsaved take is outstanding. Even then it never removes this session's history, a session
     * open in this process, a session named by an unsettled change, interrupted copies, or anything it doesn't
     * recognise. Returns how many session folders were removed.
     */
    @Synchronized
    fun clearExpired(arrangementSettled: Boolean): Int {
        if (!arrangementSettled) return 0
        val dead = runCatching { deadSessions() }.getOrElse { return 0 } // contents unknown: clear nothing
        var removed = 0
        for (d in dead) {
            if (File(d, PENDING).exists()) continue // unsettled ([reconcile] first): never cleared, whatever it says
            // A generation that was never committed, or whose description can't be trusted, may be the only copy of an
            // earlier performance: it is kept as an interrupted copy, never cleared. If that can't be settled, the
            // whole session folder stays.
            val kept = runCatching { keepUncommitted(d) }.getOrDefault(false)
            if (!kept) continue
            val doomed = File(root, ".${d.name}.del")
            if (io.rename(d, doomed)) {
                io.deleteTree(doomed)
                removed++
            }
        }
        // Removals cut short earlier (only ever renamed by this class).
        runCatching { listing(root) }.getOrDefault(emptyArray())
            .filter { it.name.startsWith(".$SESSION_PREFIX") && it.name.endsWith(".del") }
            .forEach { io.deleteTree(it) }
        return removed
    }

    /**
     * Ends this session (switching to another idea, or closing it on purpose): its history is deleted, unless a
     * change is under way or unsettled, in which case it is left for the next session's [reconcile]. Optional: a
     * session that ends without it is cleared by a later [clearExpired].
     */
    @Synchronized
    fun endSession() {
        if (ended) return
        if (open == null && restoring == null && !pendingFile.exists()) {
            val doomed = File(root, ".${sessionDir.name}.del")
            if (sessionDir.exists() && io.rename(sessionDir, doomed)) io.deleteTree(doomed)
        }
        ended = true
        sessions.remove(sessionId)
    }

    // ---------------------------------------------------------------- shared steps

    private fun isLive(sid: String) = sessions.contains(sid)

    /**
     * The entries of [dir]; none when it doesn't exist. Throws if it exists and can't be read: a folder whose contents
     * are unknown is never taken to be empty, so nothing in it can be judged, moved past or cleared.
     */
    private fun listing(dir: File): Array<File> {
        if (!dir.exists()) return emptyArray()
        return io.list(dir) ?: throw IOException("Couldn't read the contents of ${dir.name}")
    }

    private fun requireInIdea(files: RecordingFiles) {
        for (f in listOf(files.take) + files.chordFiles) {
            require(f.canonicalFile.parentFile == ideaDir) { "${f.name} isn't one of this idea's files" }
        }
    }

    /**
     * Throws [DamagedGeneration] unless [meta] is complete, says for every file of [target] whether it was there, and
     * every file it lists is in [dir] with the same contents. An incomplete description never means "there was none".
     */
    private fun verify(dir: File, meta: GenerationMeta, target: RecordingFiles) {
        if (meta.unreadable) throw DamagedGeneration("The earlier recording's description can't be read")
        for (f in target.chordFiles) {
            if (f.name !in meta.chords && f.name !in meta.absent) throw DamagedGeneration("The earlier recording doesn't account for ${f.name}")
        }
        for ((name, print) in meta.listed()) {
            val f = File(dir, name)
            if (fingerprint(f) != print) throw DamagedGeneration("The earlier copy of $name is missing or damaged")
        }
    }

    /** Throws unless the recording on disk ([target], with the cut saved) is exactly what [meta] holds. */
    private fun requireRestored(meta: GenerationMeta, target: RecordingFiles) {
        if (!meta.matches(CurrentState.of(target))) throw IOException("The earlier recording isn't fully back yet")
    }

    /** Puts the files of [meta] in [dir] back over [target]: each file whole or as it was; one with no copy is removed. */
    private fun putBack(dir: File, meta: GenerationMeta, target: RecordingFiles) {
        fun place(copy: File?, dst: File) {
            if (copy == null) {
                if (dst.exists() && !dst.delete() && dst.exists()) throw IOException("Couldn't remove ${dst.name}")
                return
            }
            val tmp = File(dst.path + ".tmp")
            try {
                io.copyFile(copy, tmp)
                if (fingerprint(tmp) != fingerprint(copy)) throw IOException("The copy of ${dst.name} doesn't match")
                if (!io.rename(tmp, dst)) throw IOException("Couldn't replace ${dst.name}")
            } catch (e: IOException) {
                tmp.delete()
                throw e
            }
        }
        // The chord files first, the take last: an Undo that stops partway leaves the take it started from.
        for (f in target.chordFiles) place(if (f.name in meta.chords) File(dir, f.name) else null, f)
        place(if (meta.take != null) File(dir, RecordingFiles.TAKE) else null, target.take)
        // Every file is checked where it now is: a copy that went wrong never counts as put back.
        for (f in target.chordFiles) if (fingerprint(f) != meta.chords[f.name]) throw IOException("${f.name} wasn't put back")
        if (fingerprint(target.take) != meta.take) throw IOException("The take wasn't put back")
    }

    /**
     * Gives up generation [seq]: from now on it is neither offered nor counted, even if its folder can't be removed
     * yet (then removal is tried again at the next replacement, and the session's folder goes when it expires).
     */
    private fun removeGeneration(seq: Int, dir: File) {
        dropped.add(seq)
        if (removeFolder(dir)) dropped.remove(seq)
        runCatching { retryDropped() } // and any removal deferred earlier
    }

    /** Removes a generation folder so that it is never seen half deleted. True if it is gone from view. */
    private fun removeFolder(dir: File): Boolean {
        if (!dir.exists()) return true
        val doomed = File(dir.parentFile, ".${dir.name}.del")
        io.deleteTree(doomed)
        if (!io.rename(dir, doomed)) return false
        io.deleteTree(doomed)
        return true
    }

    private fun readPending(): PendingChange? = readMarker(pendingFile)

    private fun readMarker(file: File): PendingChange? =
        if (!file.exists()) null else runCatching { PendingChange.decode(file.readText()) }.getOrNull()

    private fun clearMarker(file: File): Boolean = !file.exists() || file.delete() || !file.exists()

    /** Removes the marker. True if it is gone. */
    private fun clearPending(): Boolean = clearMarker(pendingFile)
}

/**
 * Session ids open in one process. Their folders are never expired or settled by another instance, whichever idea
 * store asks: a process that dies takes its set with it, which is what makes its folders expire.
 */
class OpenSessions {
    private val ids = mutableSetOf<String>()

    @Synchronized fun add(id: String): Boolean = ids.add(id)
    @Synchronized fun remove(id: String) { ids.remove(id) }
    @Synchronized fun contains(id: String): Boolean = id in ids

    companion object {
        val Process = OpenSessions()
    }
}

internal data class FileFingerprint(val length: Long, val crc: Long)

/** The recording as it is on disk now, to compare with a generation. */
internal class CurrentState(val take: FileFingerprint?, val chords: Map<String, FileFingerprint>, val cutFrames: Long) {
    companion object {
        fun of(files: RecordingFiles) = CurrentState(
            RecordingHistory.fingerprint(files.take),
            files.chordFiles.mapNotNull { f -> RecordingHistory.fingerprint(f)?.let { f.name to it } }.toMap(),
            files.cutFrames,
        )
    }
}

/** `<kind> <session> <seq>`: the one change under way. */
internal data class PendingChange(val kind: String, val session: String, val seq: Int) {
    fun encode() = "$kind $session $seq\n"

    companion object {
        const val REPLACE = "replace"
        const val RESTORE = "restore"
        /** Keeping a whole session's generations was decided and may not have finished: [seq] is the Undo's, or 0. */
        const val PRESERVE = "preserve"

        fun decode(text: String): PendingChange {
            val p = text.trim().split(" ")
            require(p.size == 3 && (p[0] == REPLACE || p[0] == RESTORE || p[0] == PRESERVE))
            require(p[1].matches(Regex("[A-Za-z0-9]+"))) // a session id that can't be one is an unreadable marker
            val seq = p[2].toInt()
            require(seq in 1..999_999 || (p[0] == PRESERVE && seq == 0))
            return PendingChange(p[0], p[1], seq)
        }
    }
}

/** What a generation holds (meta.txt). Plain text, one fact per line. */
internal data class GenerationMeta(
    val seq: Int,
    /** The take as copied, null if there was none. */
    val take: FileFingerprint?,
    val cutFrames: Long,
    /** Chord files copied, by name. */
    val chords: Map<String, FileFingerprint>,
    /** Chord files that didn't exist then (Undo removes them). A file in neither list is unaccounted for. */
    val absent: Set<String>,
    /** CRC32 of the take the recording wrote (set at commit); [NO_TAKE_AFTER] when there was none. */
    val after: Long?,
    val created: Long,
    val unreadable: Boolean = false,
) {
    fun listed(): List<Pair<String, FileFingerprint>> =
        (take?.let { listOf(RecordingFiles.TAKE to it) } ?: emptyList()) + chords.toList()

    fun filesPresent(dir: File): Boolean = !unreadable && listed().all { (name, p) -> File(dir, name).let { it.isFile && it.length() == p.length } }

    fun matches(now: CurrentState) = !unreadable && take == now.take && chords == now.chords && cutFrames == now.cutFrames

    /**
     * Absence is only established when the folder agrees: a take said to be "none", or a chord file said to be absent,
     * must not be in the copy. A contradiction makes the whole description untrustworthy (never "nothing to restore").
     */
    fun consistentWith(dir: File): Boolean =
        (take != null || !File(dir, RecordingFiles.TAKE).exists()) && absent.none { File(dir, it).exists() }

    /** The same generation, apart from the take recorded after it (added at commit, possibly only in memory). */
    fun sameAs(other: GenerationMeta) = copy(after = null) == other.copy(after = null)

    fun afterMatches(now: FileFingerprint?) = if (after == NO_TAKE_AFTER) now == null else now?.crc == after

    fun encode(): String = buildString {
        append("version 1\n")
        append("seq $seq\n")
        append("cut $cutFrames\n")
        append("created $created\n")
        append(take?.let { "take ${it.length} ${it.crc}\n" } ?: "take none\n")
        for ((name, p) in chords.toSortedMap()) append("file ${p.length} ${p.crc} $name\n")
        for (name in absent.sorted()) append("absent $name\n")
        after?.let { append("after $it\n") }
        append("end\n")
    }

    companion object {
        /** `after` when the recording left no take (only possible if a caller commits with no file). */
        const val NO_TAKE_AFTER = -1L

        fun unreadable(seq: Int) = GenerationMeta(seq, null, -1, emptyMap(), emptySet(), null, 0, unreadable = true)

        /** A file name of the copy itself: no folders, not the take or the description. */
        private fun plainName(name: String) =
            name.isNotEmpty() && '/' !in name && '\\' !in name && name != "." && name != ".." &&
                name != RecordingFiles.TAKE && name != RecordingFiles.META

        fun read(file: File): GenerationMeta? = runCatching { decode(file.readText()) }.getOrNull()

        fun decode(text: String): GenerationMeta {
            var seq: Int? = null
            var cut: Long? = null
            var created = 0L
            var take: FileFingerprint? = null
            var takeSaid = false
            var ended = false
            var after: Long? = null
            val chords = mutableMapOf<String, FileFingerprint>()
            val absent = mutableSetOf<String>()
            var version = false
            for (line in text.lines().filter { it.isNotBlank() }) {
                val p = line.split(" ", limit = 4)
                when (p[0]) {
                    "version" -> { require(p[1] == "1"); version = true }
                    "seq" -> seq = p[1].toInt()
                    "cut" -> cut = p[1].toLong()
                    "created" -> created = p[1].toLong()
                    "take" -> {
                        require(!takeSaid)
                        takeSaid = true
                        take = if (p[1] == "none") null.also { require(p.size == 2) } else FileFingerprint(p[1].toLong(), p[2].toLong())
                    }
                    "file" -> {
                        require(plainName(p[3]) && p[3] !in chords)
                        chords[p[3]] = FileFingerprint(p[1].toLong(), p[2].toLong())
                    }
                    "absent" -> {
                        require(p.size == 2 && plainName(p[1]))
                        absent.add(p[1])
                    }
                    "after" -> after = p[1].toLong()
                    "end" -> ended = true
                    else -> throw IllegalArgumentException("Unknown line")
                }
            }
            // Incomplete (no end, or the take not accounted for) is unreadable, never "no take".
            require(version && takeSaid && ended && absent.none { it in chords })
            return GenerationMeta(seq!!, take, cut!!, chords, absent, after, created)
        }
    }
}
