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
    /** There was no take before that recording (Undo then removes the take). */
    val hadTake: Boolean get() = meta.take != null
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
    }

    val hadTake: Boolean get() = meta.take != null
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
 *   pending                 "replace|restore <sid> <seq>": the one change under way (atomic text)
 *   interrupted/            emergency copies of changes the app stopped in the middle of (never cleared automatically)
 *     replace-<sid>-g000003/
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
    private val pendingFile = File(root, PENDING)
    private val interruptedDir = File(root, INTERRUPTED)
    private var nextSeq = 1
    /** What each commit recorded, kept in memory too: a meta file that couldn't be updated doesn't lose its Undo. */
    private val afterBySeq = mutableMapOf<Int, Long>()
    private var open: Transaction? = null
    private var ended = false

    init {
        require(SESSION_ID.matches(sessionId)) { "Session ids are letters and digits" }
        require(sessions.add(sessionId)) { "Session $sessionId is already open" }
    }

    // ---------------------------------------------------------------- history of this session

    /** This session's generations, oldest first; not the one a replacement under way is making. */
    @Synchronized
    fun generations(): List<RecordingGeneration> = listGenerations().filter { it.seq != open?.seq }

    /** The newest generation (what the next recording Undo brings back), or null. */
    @Synchronized
    fun latest(): RecordingGeneration? = generations().lastOrNull()

    private fun listGenerations(): List<RecordingGeneration> =
        (sessionDir.listFiles() ?: emptyArray())
            .mapNotNull { d -> GEN.matchEntire(d.name)?.let { d to it.groupValues[1].toInt() } }
            .filter { it.first.isDirectory }
            .sortedBy { it.second }
            .map { (d, seq) -> RecordingGeneration(seq, d, GenerationMeta.read(File(d, RecordingFiles.META)) ?: GenerationMeta.unreadable(seq)) }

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
        if (pendingFile.exists()) throw HistoryUnavailable("An earlier change hasn't been settled")
        val seq = maxOf(nextSeq, (listGenerations().lastOrNull()?.seq ?: 0) + 1)
        val needed = copyBytes(current) + newTakeBytes.coerceAtLeast(0) + STORAGE_MARGIN
        val free = io.usableSpace(ideaDir)
        if (free < needed) throw NotEnoughStorage(needed, free)

        val gen = File(sessionDir, genName(seq))
        val staging = File(sessionDir, ".${gen.name}.tmp")
        try {
            if (!sessionDir.isDirectory && !sessionDir.mkdirs()) throw IOException("Couldn't make the history folder")
            io.writeText(pendingFile, PendingChange(PendingChange.REPLACE, sessionId, seq).encode())
        } catch (e: Exception) {
            throw HistoryUnavailable("Couldn't start keeping the earlier recording", e)
        }
        try {
            io.deleteTree(staging)
            if (!staging.mkdirs()) throw IOException("Couldn't make ${staging.name}")
            val meta = snapshotInto(current, staging, seq)
            io.writeText(File(staging, RecordingFiles.META), meta.encode())
            if (!io.rename(staging, gen)) throw IOException("Couldn't finish ${gen.name}")
            return Transaction(seq, gen, meta).also { open = it }
        } catch (e: Exception) {
            io.deleteTree(staging)
            io.deleteTree(gen)
            clearPending()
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
        return GenerationMeta(seq, take, current.cutFrames, chords, after = null, created = clock())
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
            evictBeyondCapacity()
            RecordingGeneration(seq, dir, committed)
        }

        /** Nothing was replaced (cancelled, no usable audio, or the take write failed before replacing anything): no generation is used. */
        fun abandon() = synchronized(this@RecordingHistory) {
            finishCheck()
            removeGeneration(dir)
            clearPending()
            end()
        }

        /**
         * The replacement changed something and then failed: puts the take and chord files back from the generation
         * and returns the cut to save, then ends like [abandon]. If putting back fails it throws, and the generation
         * and the marker stay: the copy is kept (and a later session offers it as an [InterruptedChange]).
         */
        fun rollBack(target: RecordingFiles): Long = synchronized(this@RecordingHistory) {
            finishCheck()
            requireInIdea(target)
            putBack(dir, meta, target)
            removeGeneration(dir)
            clearPending()
            end()
            meta.cutFrames
        }

        private fun finishCheck() {
            check(!done && open === this) { "This replacement is already finished" }
        }

        private fun end() {
            done = true
            open = null
        }
    }

    /** Removes this session's oldest generations while there are more than [MAX_GENERATIONS]. Only after a commit. */
    private fun evictBeyondCapacity() {
        val all = listGenerations()
        for (g in all.take((all.size - MAX_GENERATIONS).coerceAtLeast(0))) removeGeneration(g.dir)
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
        verify(gen.dir, gen.meta)
        io.writeText(pendingFile, PendingChange(PendingChange.RESTORE, sessionId, gen.seq).encode())
        putBack(gen.dir, gen.meta, target)
        return gen.meta.cutFrames
    }

    /** The Undo of [gen] is complete (files, cut, engine): the generation goes. */
    @Synchronized
    fun finishRestore(gen: RecordingGeneration) {
        requireMine(gen)
        removeGeneration(gen.dir)
        clearPending()
    }

    /** Drops [gen] without restoring it (for example a damaged one, so Undo can go on to the one before). */
    @Synchronized
    fun discard(gen: RecordingGeneration) {
        check(open == null || open?.seq != gen.seq) { "That generation belongs to the replacement under way" }
        requireMine(gen)
        removeGeneration(gen.dir)
        if (readPending()?.let { it.session == sessionId && it.seq == gen.seq } == true) clearPending()
    }

    /**
     * True if [take] is still the take the recording after [gen] produced: the guard that keeps an Undo from
     * putting back a generation over a take that has changed since (for example a bar edit that wasn't undone).
     */
    @Synchronized
    fun followsFrom(gen: RecordingGeneration, take: File): Boolean {
        val after = gen.meta.after ?: afterBySeq[gen.seq] ?: return false
        val now = fingerprint(take)
        return if (after == GenerationMeta.NO_TAKE_AFTER) now == null else now?.crc == after
    }

    private fun requireMine(gen: RecordingGeneration) {
        require(gen.dir.parentFile == sessionDir) { "That generation isn't from this session" }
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
        val p = readPending()
        if (p != null && p.session != sessionId && !isLive(p.session)) settle(p, current)
        return interrupted()
    }

    private fun settle(p: PendingChange, current: RecordingFiles) {
        val session = File(root, SESSION_PREFIX + p.session)
        val gen = File(session, genName(p.seq))
        val meta = if (gen.isDirectory) GenerationMeta.read(File(gen, RecordingFiles.META)) else null
        if (meta == null || meta.seq != p.seq) {
            // Never completed (it was still staging), or already moved aside: nothing to keep here.
            if (gen.isDirectory) moveInterrupted(p, gen) // a complete folder without readable meta: keep it, don't judge
            clearPending()
            return
        }
        val now = runCatching { CurrentState.of(current) }.getOrNull()
        val finished = now != null && when (p.kind) {
            PendingChange.REPLACE ->
                if (meta.matches(now)) {
                    removeGeneration(gen) // proven identical: the replacement never happened
                    true
                } else {
                    meta.after != null && meta.afterMatches(now.take) // committed; only the marker was left
                }
            else -> meta.matches(now) // the Undo had put everything back
        }
        if (!finished) moveInterrupted(p, gen)
        clearPending()
    }

    private fun moveInterrupted(p: PendingChange, gen: File) {
        if (!interruptedDir.isDirectory && !interruptedDir.mkdirs()) throw IOException("Couldn't keep the interrupted change")
        val target = File(interruptedDir, "${p.kind}-${p.session}-${gen.name}")
        if (!io.rename(gen, target)) throw IOException("Couldn't keep the interrupted change")
    }

    /** Emergency copies kept from changes the app stopped in the middle of. Never cleared automatically. */
    @Synchronized
    fun interrupted(): List<InterruptedChange> =
        (interruptedDir.listFiles() ?: emptyArray()).filter { it.isDirectory && !it.name.startsWith(".") }.sortedBy { it.name }
            .mapNotNull { d ->
                val kind = when {
                    d.name.startsWith(PendingChange.REPLACE + "-") -> InterruptedChange.Kind.REPLACE
                    d.name.startsWith(PendingChange.RESTORE + "-") -> InterruptedChange.Kind.RESTORE
                    else -> return@mapNotNull null
                }
                val meta = GenerationMeta.read(File(d, RecordingFiles.META)) ?: GenerationMeta.unreadable(0)
                InterruptedChange(kind, d, meta)
            }

    /** Puts an interrupted change's copy back over [target] (checked first; nothing changes if damaged) and returns its cut. The copy stays until [release]. */
    @Synchronized
    fun restoreInterrupted(change: InterruptedChange, target: RecordingFiles): Long {
        requireInIdea(target)
        verify(change.dir, change.meta)
        putBack(change.dir, change.meta, target)
        return change.meta.cutFrames
    }

    /** The caller has resolved [change] (kept the current recording, or restored and saved it): its copy goes. */
    @Synchronized
    fun release(change: InterruptedChange) {
        require(change.dir.parentFile == interruptedDir) { "Not an interrupted change of this idea" }
        if (!io.deleteTree(change.dir)) throw IOException("Couldn't remove ${change.name}")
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
        val pending = readPending()
        if (pendingFile.exists() && pending == null) return 0 // unreadable marker: can't tell what it protects
        var removed = 0
        for (d in root.listFiles() ?: emptyArray()) {
            if (!d.isDirectory || !d.name.startsWith(SESSION_PREFIX)) continue
            val sid = d.name.removePrefix(SESSION_PREFIX)
            if (!SESSION_ID.matches(sid) || sid == sessionId || isLive(sid) || sid == pending?.session) continue
            val doomed = File(root, ".${d.name}.del")
            if (io.rename(d, doomed)) {
                io.deleteTree(doomed)
                removed++
            }
        }
        // Removals cut short earlier (only ever renamed by this class).
        (root.listFiles() ?: emptyArray()).filter { it.name.startsWith(".$SESSION_PREFIX") && it.name.endsWith(".del") }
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
        if (open == null && readPending()?.session != sessionId) {
            val doomed = File(root, ".${sessionDir.name}.del")
            if (sessionDir.exists() && io.rename(sessionDir, doomed)) io.deleteTree(doomed)
        }
        ended = true
        sessions.remove(sessionId)
    }

    // ---------------------------------------------------------------- shared steps

    private fun isLive(sid: String) = sessions.contains(sid)

    private fun requireInIdea(files: RecordingFiles) {
        for (f in listOf(files.take) + files.chordFiles) {
            require(f.canonicalFile.parentFile == ideaDir) { "${f.name} isn't one of this idea's files" }
        }
    }

    /** Throws [DamagedGeneration] unless every file [meta] lists is in [dir] with the same contents. */
    private fun verify(dir: File, meta: GenerationMeta) {
        if (meta.unreadable) throw DamagedGeneration("The earlier recording's description can't be read")
        for ((name, print) in meta.listed()) {
            val f = File(dir, name)
            if (fingerprint(f) != print) throw DamagedGeneration("The earlier copy of $name is missing or damaged")
        }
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
                if (!io.rename(tmp, dst)) throw IOException("Couldn't replace ${dst.name}")
            } catch (e: IOException) {
                tmp.delete()
                throw e
            }
        }
        // The chord files first, the take last: an Undo that stops partway leaves the take it started from.
        for (f in target.chordFiles) place(if (f.name in meta.chords) File(dir, f.name) else null, f)
        place(if (meta.take != null) File(dir, RecordingFiles.TAKE) else null, target.take)
    }

    /** Removes a generation folder so that it is never seen half deleted. */
    private fun removeGeneration(dir: File) {
        if (!dir.exists()) return
        val doomed = File(dir.parentFile, ".${dir.name}.del")
        io.deleteTree(doomed)
        if (io.rename(dir, doomed)) io.deleteTree(doomed)
    }

    private fun readPending(): PendingChange? =
        if (!pendingFile.exists()) null else runCatching { PendingChange.decode(pendingFile.readText()) }.getOrNull()

    private fun clearPending() {
        if (pendingFile.exists()) pendingFile.delete()
    }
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

        fun decode(text: String): PendingChange {
            val p = text.trim().split(" ")
            require(p.size == 3 && (p[0] == REPLACE || p[0] == RESTORE))
            return PendingChange(p[0], p[1], p[2].toInt())
        }
    }
}

/** What a generation holds (meta.txt). Plain text, one fact per line. */
internal data class GenerationMeta(
    val seq: Int,
    /** The take as copied, null if there was none. */
    val take: FileFingerprint?,
    val cutFrames: Long,
    /** Chord files copied, by name. One that didn't exist then isn't listed. */
    val chords: Map<String, FileFingerprint>,
    /** CRC32 of the take the recording wrote (set at commit); [NO_TAKE_AFTER] when there was none. */
    val after: Long?,
    val created: Long,
    val unreadable: Boolean = false,
) {
    fun listed(): List<Pair<String, FileFingerprint>> =
        (take?.let { listOf(RecordingFiles.TAKE to it) } ?: emptyList()) + chords.toList()

    fun filesPresent(dir: File): Boolean = !unreadable && listed().all { (name, p) -> File(dir, name).let { it.isFile && it.length() == p.length } }

    fun matches(now: CurrentState) = !unreadable && take == now.take && chords == now.chords && cutFrames == now.cutFrames

    fun afterMatches(now: FileFingerprint?) = if (after == NO_TAKE_AFTER) now == null else now?.crc == after

    fun encode(): String = buildString {
        append("version 1\n")
        append("seq $seq\n")
        append("cut $cutFrames\n")
        append("created $created\n")
        take?.let { append("take ${it.length} ${it.crc}\n") }
        for ((name, p) in chords.toSortedMap()) append("file ${p.length} ${p.crc} $name\n")
        after?.let { append("after $it\n") }
    }

    companion object {
        /** `after` when the recording left no take (only possible if a caller commits with no file). */
        const val NO_TAKE_AFTER = -1L

        fun unreadable(seq: Int) = GenerationMeta(seq, null, -1, emptyMap(), null, 0, unreadable = true)

        fun read(file: File): GenerationMeta? = runCatching { decode(file.readText()) }.getOrNull()

        fun decode(text: String): GenerationMeta {
            var seq: Int? = null
            var cut: Long? = null
            var created = 0L
            var take: FileFingerprint? = null
            var after: Long? = null
            val chords = mutableMapOf<String, FileFingerprint>()
            var version = false
            for (line in text.lines().filter { it.isNotBlank() }) {
                val p = line.split(" ", limit = 4)
                when (p[0]) {
                    "version" -> { require(p[1] == "1"); version = true }
                    "seq" -> seq = p[1].toInt()
                    "cut" -> cut = p[1].toLong()
                    "created" -> created = p[1].toLong()
                    "take" -> take = FileFingerprint(p[1].toLong(), p[2].toLong())
                    "file" -> chords[p[3]] = FileFingerprint(p[1].toLong(), p[2].toLong())
                    "after" -> after = p[1].toLong()
                }
            }
            require(version)
            return GenerationMeta(seq!!, take, cut!!, chords, after, created)
        }
    }
}
