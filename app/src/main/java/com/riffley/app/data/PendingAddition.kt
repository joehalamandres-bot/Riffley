package com.riffley.app.data

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Who the saved guitar take was when bars were recorded to add to it: its size and a fingerprint of its audio.
 * New bars are only ever joined to a take with this identity; a take that was changed, replaced or damaged since is
 * never joined to bars recorded for the one before it.
 */
data class OriginalId(val bytes: Long, val sha256: String) {
    companion object {
        /** The identity of [file] as it is on disk now; null if it isn't there or can't be read completely. */
        fun of(file: File): OriginalId? {
            if (!file.isFile) return null
            return try {
                val digest = MessageDigest.getInstance("SHA-256")
                var total = 0L
                file.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                        total += n
                    }
                }
                OriginalId(total, digest.digest().joinToString("") { "%02x".format(it) })
            } catch (e: IOException) {
                null
            }
        }
    }
}

/**
 * New guitar bars that couldn't be joined to the saved take (W1, decision D6). They are kept, with what is needed to
 * put them where they were played, until the musician retries, saves them as a new idea or discards them. The saved
 * take is never changed by any of that, except by a join that completed.
 *
 * Kept on the phone as `track1_addition.wav` (the bars) beside `track1_addition.txt` (this record, written last and
 * atomically): a record without its bars, or bars without a record, are not a pending addition. [durable] false: the
 * bars couldn't be written either (the storage is full), so they exist only in the engine until Riffley closes.
 */
data class PendingAddition(
    /** Song frame the new bars start at. */
    val startFrame: Long,
    /** The end of the saved take as it was shown and played when Record was pressed. */
    val keepUntil: Long,
    /** Bars of the saved take that stay. */
    val keepBars: Int,
    val bpm: Int,
    val beatsPerBar: Int,
    val sampleRate: Int,
    /** Bars the recording was asked to be (0 = until stopped). */
    val recordBars: Int,
    /** Length of the new bars in frames. */
    val addedFrames: Long,
    /** The saved take they were recorded onto; null if it couldn't be read then (they can't be joined to it). */
    val original: OriginalId?,
    val durable: Boolean = true,
) {
    /** What the recording was started with: the cut and the chords that follow a join use these. */
    fun toTakeStart() = TakeStart(bpm, beatsPerBar, sampleRate, recordBars, startFrame, keepUntil, keepBars)

    /** Whole bars the new bars cover (at least 1). */
    val bars: Int get() = TakeGrid.barsCovering(addedFrames, TakeGrid.barFrames(beatsPerBar, bpm, sampleRate))

    fun encode(): String = listOf(
        "version=1", "startFrame=$startFrame", "keepUntil=$keepUntil", "keepBars=$keepBars", "bpm=$bpm",
        "beatsPerBar=$beatsPerBar", "sampleRate=$sampleRate", "recordBars=$recordBars", "addedFrames=$addedFrames",
        "originalBytes=${original?.bytes ?: -1}", "originalSha256=${original?.sha256 ?: ""}",
    ).joinToString("\n") + "\n"

    companion object {
        /** The record in [text], or null if it isn't a complete, sensible one (it is then ignored, never guessed at). */
        fun decode(text: String): PendingAddition? {
            val kv = text.lineSequence().mapNotNull { line ->
                val i = line.indexOf('=')
                if (i <= 0) null else line.substring(0, i) to line.substring(i + 1)
            }.toMap()
            if (kv["version"] != "1") return null
            fun long(key: String) = kv[key]?.toLongOrNull()
            val start = long("startFrame") ?: return null
            val keepUntil = long("keepUntil") ?: return null
            val keepBars = long("keepBars")?.toInt() ?: return null
            val bpm = long("bpm")?.toInt() ?: return null
            val beats = long("beatsPerBar")?.toInt() ?: return null
            val rate = long("sampleRate")?.toInt() ?: return null
            val recordBars = long("recordBars")?.toInt() ?: return null
            val added = long("addedFrames") ?: return null
            val bytes = long("originalBytes") ?: return null
            val sha = kv["originalSha256"] ?: return null
            if (start <= 0 || keepUntil < 0 || keepBars < 0 || bpm <= 0 || beats <= 0 || rate <= 0 || recordBars < 0 || added <= 0) return null
            val original = if (bytes >= 0 && sha.length == 64) OriginalId(bytes, sha) else null
            return PendingAddition(start, keepUntil, keepBars, bpm, beats, rate, recordBars, added, original)
        }
    }
}

/**
 * Bars that were joined to the take and saved, but whose engine reload failed (W1-A): what is left to finish when the
 * idea is next opened. Kept beside the take as `track1_finish.txt` ([Additions.keepFinish]). [pending] says how the
 * recording was made (where the new bars start, the bars that stay), [joined] who the joined take was: a take that is
 * not that one any more is never finished (see [JoinedFinishRule]). The join itself is never repeated.
 */
data class JoinedFinish(val pending: PendingAddition, val joined: OriginalId) {
    fun encode(): String = pending.encode() + "joinedBytes=${joined.bytes}\njoinedSha256=${joined.sha256}\n"

    companion object {
        /** The marker in [text], or null if it isn't a complete one (it is then ignored, never guessed at). */
        fun decode(text: String): JoinedFinish? {
            val pending = PendingAddition.decode(text) ?: return null
            val kv = text.lineSequence().mapNotNull { line ->
                val i = line.indexOf('=')
                if (i <= 0) null else line.substring(0, i) to line.substring(i + 1)
            }.toMap()
            val bytes = kv["joinedBytes"]?.toLongOrNull() ?: return null
            val sha = kv["joinedSha256"] ?: return null
            if (bytes < 0 || sha.length != 64) return null
            return JoinedFinish(pending, OriginalId(bytes, sha))
        }
    }
}

/** What to do about a [JoinedFinish] found when an idea is opened. */
sealed interface JoinedFinishAction {
    /** The joined take is there and loaded: finish its cut, chords and bass. [pushUndo]: the backup still is the take before. */
    data class Finish(val pushUndo: Boolean) : JoinedFinishAction
    /** The joined take is there but can't be loaded or read now: nothing is changed, the marker stays for the next opening. */
    data object Wait : JoinedFinishAction
    /** The take on disk is not the joined one any more: the marker means nothing, it goes. */
    data object Drop : JoinedFinishAction
}

object JoinedFinishRule {
    /**
     * [takeNow] the take on disk as it is, [engineFrames] what the engine holds of it after loading, [backupNow] the
     * backup of the take before. A take that was changed since is never finished (its chords and cut are its own).
     */
    fun onReopen(marker: JoinedFinish, takeNow: OriginalId?, engineFrames: Long, backupNow: OriginalId?): JoinedFinishAction {
        if (takeNow == null) return JoinedFinishAction.Wait
        if (takeNow != marker.joined) return JoinedFinishAction.Drop
        if (engineFrames <= marker.pending.startFrame) return JoinedFinishAction.Wait
        val before = marker.pending.original
        return JoinedFinishAction.Finish(pushUndo = before != null && backupNow == before)
    }
}

/** Where a take's pending addition lives, and how it is kept and cleared. Save queue. */
object Additions {
    /** The saved bars of the take at [take] (`track1.wav` -> `track1_addition.wav`). */
    fun audioFor(take: File) = File(take.parentFile, take.nameWithoutExtension + "_addition.wav")

    /** The record that makes [audioFor] a pending addition. */
    fun recordFor(take: File) = File(take.parentFile, take.nameWithoutExtension + "_addition.txt")

    /**
     * The pending addition of the take at [take]: its record and its bars must both be there and agree. Anything
     * less is not a pending addition (a half-written one is ignored, never half-used). Bars left without a record
     * (a discard whose last file couldn't be removed) are cleaned away on the way, best effort.
     */
    fun load(take: File): PendingAddition? {
        val record = recordFor(take)
        val audio = audioFor(take)
        if (!record.isFile) {
            if (audio.isFile) audio.delete()
            return null
        }
        if (!audio.isFile || audio.length() <= 44L) return null
        val text = try { record.readText(Charsets.UTF_8) } catch (e: IOException) { return null }
        return PendingAddition.decode(text)
    }

    /**
     * Writes the record of the addition whose bars are saved at [audioFor]. True only if it reached storage: the bars
     * only count as kept once their record is there. [writeText]: the atomic write (tests inject failures).
     */
    fun keep(
        take: File, pending: PendingAddition,
        writeText: (File, String) -> Unit = { f, t -> SafeFiles.writeTextAtomically(f, t) },
    ): Boolean = try {
        writeText(recordFor(take), pending.encode())
        true
    } catch (e: IOException) {
        false
    }

    /**
     * Forgets the pending addition: the record first, because it is what makes the bars findable after reopening;
     * then the bars. A record that can't be removed means nothing was forgotten; bars that can't be removed after it
     * was are only a leftover file (see [ClearResult]).
     */
    fun clear(take: File): ClearResult {
        val record = recordFor(take)
        val audio = audioFor(take)
        if (record.exists() && !record.delete() && record.exists()) return ClearResult.RecordKept
        if (audio.exists() && !audio.delete() && audio.exists()) return ClearResult.LeftoverAudio
        return ClearResult.Cleared
    }

    /** The marker of a join whose finishing is outstanding ([JoinedFinish]). */
    fun finishFor(take: File) = File(take.parentFile, take.nameWithoutExtension + "_finish.txt")

    /** The outstanding finishing of the take at [take], if a complete marker is there. */
    fun loadFinish(take: File): JoinedFinish? {
        val f = finishFor(take)
        if (!f.isFile) return null
        val text = try { f.readText(Charsets.UTF_8) } catch (e: IOException) { return null }
        return JoinedFinish.decode(text)
    }

    /** Writes the marker; true only if it reached storage. */
    fun keepFinish(
        take: File, finish: JoinedFinish,
        writeText: (File, String) -> Unit = { f, t -> SafeFiles.writeTextAtomically(f, t) },
    ): Boolean = try {
        writeText(finishFor(take), finish.encode())
        true
    } catch (e: IOException) {
        false
    }

    /** Removes the marker; false if it is still there. */
    fun clearFinish(take: File): Boolean {
        val f = finishFor(take)
        return !f.exists() || f.delete() || !f.exists()
    }

    /**
     * The take to put under [pending]'s bars when they are saved as an idea of their own: the saved take at [take] if
     * it is still the one they were recorded onto, otherwise none (the bars alone, where they were played).
     */
    fun joinSource(pending: PendingAddition, take: File): File? = if (check(pending, take) == OriginalCheck.Same) take else null

    /** Whether the saved take at [take] is still the one [pending] was recorded onto. */
    fun check(pending: PendingAddition, take: File): OriginalCheck {
        val expected = pending.original ?: return OriginalCheck.Unknown
        val now = OriginalId.of(take) ?: return OriginalCheck.Changed
        return if (now == expected) OriginalCheck.Same else OriginalCheck.Changed
    }
}

enum class OriginalCheck {
    /** The take on disk is the one the bars were recorded onto. */
    Same,
    /** It was changed, replaced or can't be read: the bars are never joined to it. */
    Changed,
    /** What it was when they were recorded was never known (it couldn't be read then). */
    Unknown,
}

/** How much of a pending addition [Additions.clear] removed. */
enum class ClearResult {
    /** The record and the bars are gone. */
    Cleared,
    /** The record is gone, so the bars can't be found or used any more; their file is only a leftover. */
    LeftoverAudio,
    /** The record is still there: the addition is still pending and still offered. */
    RecordKept;

    /** The bars are no longer offered: forgotten as far as the musician is concerned. */
    val forgotten: Boolean get() = this != RecordKept
}

/** What a file-to-file join answered (the native `JoinResult`), told apart because it decides what can be tried next. */
enum class JoinResult {
    Ok,
    /** The take before can't be read completely: it will fail again every time. */
    OldUnusable,
    /** The saved bars can't be read completely. */
    AddedUnusable,
    /** The bars start far short of the take (a grid that no longer matches it). */
    Refused,
    /** The joined take couldn't be written (storage full, say): it may work later. */
    WriteFailed;

    companion object {
        fun fromNative(code: Int): JoinResult = entries.getOrElse(code) { WriteFailed }
    }
}

/** Saving kept bars as an idea of their own. */
object AdditionApart {
    /** [take] the join was tried with (null: bars alone), [result] how the join went. */
    data class Outcome(val withTake: Boolean, val result: JoinResult)

    /**
     * Joins the kept bars into the new idea's take: onto the saved take at [joinTo] if it is still the one they were
     * recorded onto, and if that take can't be used for it (can't be read completely, or no longer matches the bars'
     * position) on their own, where they were played. [join] gets the take's path ("" = none). An output that
     * couldn't be written is not retried without the take: that wasn't the take's fault, and nothing is lost by
     * trying the whole again later.
     */
    fun save(joinTo: File?, join: (oldPath: String) -> JoinResult): Outcome {
        if (joinTo == null) return Outcome(false, join(""))
        val first = join(joinTo.absolutePath)
        if (first == JoinResult.OldUnusable || first == JoinResult.Refused) return Outcome(false, join(""))
        return Outcome(true, first)
    }
}
