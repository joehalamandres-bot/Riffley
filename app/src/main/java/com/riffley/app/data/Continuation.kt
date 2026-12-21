package com.riffley.app.data

import java.io.File
import java.io.IOException

/**
 * What a guitar recording was started with, kept unchanged until it has been saved and shown. The transport can
 * be idle long before that (the save runs on its own queue), so nothing that finishes the recording may read the
 * tempo, meter or bars-to-record as they are by then: they are these.
 */
data class TakeStart(
    val bpm: Int,
    val beatsPerBar: Int,
    val sampleRate: Int,
    /** Bars asked for (0 = until stopped). Counted from where the recording starts. */
    val recordBars: Int,
    /** Song frame the recording starts at (0 = a new take). */
    val startFrame: Long,
    /** The end of the old take as shown and played, when continuing (0 = a new take). */
    val keepUntil: Long,
    /** Bars of the old take that stay, when continuing (0 = a new take). */
    val keepBars: Int,
) {
    val barFrames: Double get() = TakeGrid.barFrames(beatsPerBar, bpm, sampleRate)

    /** The frame the engine stops an N-bar recording at, counted from its start (-1 = until stopped). */
    val stopFrame: Long get() = if (recordBars > 0) TakeGrid.barLine(recordBars, barFrames) else -1L

    /** The cut for the take just recorded, from this recording's own grid and settings. */
    fun cutFor(peaks: FloatArray, framesPerPeak: Long, fullFrames: Long): Long? =
        TakeGrid.cutForNewTake(peaks, framesPerPeak, barFrames, fullFrames, recordBars, keepBars)

    /** The same recording seen as a new take (what a retried save of a take that was never saved finishes with). */
    fun asNewTake(): TakeStart = copy(startFrame = 0L, keepUntil = 0L, keepBars = 0)
}

/** When the tempo and meter may not change: they set where bar lines fall, which a recording being finished relies on. */
object GridLock {
    /**
     * [transportBusy]: anything but idle (or only the click) is running. [guitarFinishing]: a guitar recording was
     * accepted and its save and follow-up (cut, chords) haven't finished.
     */
    fun locked(transportBusy: Boolean, guitarFinishing: Boolean): Boolean = transportBusy || guitarFinishing
}

/** How a chord chart's grid compares with the song's. Chart beats are counted, not timed, so a grid change moves them. */
enum class ChartGridFit {
    Matches,
    /** Laid out in another time signature: a bar of the chart is not a bar of the take. */
    MeterDiffers,
    /** Laid out at another tempo: beat N of the chart is no longer beat N of the take. */
    TempoDiffers,
    /** Saved before charts kept their tempo: whether it still lines up with the take can't be known. */
    TempoUnknown,
}

object ChartGrid {
    fun fit(chart: ChordChart, bpm: Int, beatsPerBar: Int): ChartGridFit = when {
        chart.beatsPerBar != beatsPerBar -> ChartGridFit.MeterDiffers
        chart.bpm <= 0 -> ChartGridFit.TempoUnknown
        chart.bpm != bpm -> ChartGridFit.TempoDiffers
        else -> ChartGridFit.Matches
    }

    /** The time signature as the screen names it. */
    fun meterName(beatsPerBar: Int): String = when (beatsPerBar) {
        6 -> "6/8"
        7 -> "7/8"
        else -> "$beatsPerBar/4"
    }

    /**
     * Why a chart fixed by hand can't be [what] ("add bars", "repeat or delete bars") on the song's grid now, or
     * null when its grid is the song's. Tempo and time signature are named apart; neither is ever changed for it.
     */
    fun conflict(chart: ChordChart, bpm: Int, beatsPerBar: Int, what: String): String? = when (fit(chart, bpm, beatsPerBar)) {
        ChartGridFit.Matches -> null
        ChartGridFit.MeterDiffers ->
            "Your chord changes were made in ${meterName(chart.beatsPerBar)} and the song is now in ${meterName(beatsPerBar)}, " +
                "so Riffley can't $what without moving them. Change the time signature back to ${meterName(chart.beatsPerBar)} " +
                "to $what, or tap Listen again to hear the chords afresh."
        ChartGridFit.TempoDiffers ->
            "Your chord changes were made at ${chart.bpm} BPM and the song is now at $bpm BPM, so Riffley can't $what " +
                "without moving them. Change the tempo back to ${chart.bpm} BPM to $what, or tap Listen again to hear the chords afresh."
        ChartGridFit.TempoUnknown ->
            "Your chord changes were saved by an earlier version, which didn't keep the tempo they were made at, so " +
                "Riffley can't be sure they still line up with the take and won't $what. Tap Listen again to hear the chords afresh."
    }
}

object ChordContinuation {
    private const val ADD = "add bars"

    /**
     * Null if bars can be added to a take of [keptBars] bars (under the tempo [bpm] and [beatsPerBar]) while every
     * chord fixed by hand stays where it is; otherwise what to show, before recording starts. A chart that wasn't
     * fixed by hand is simply listened for again, so it never blocks.
     *
     * The fixed chart must be on the song's grid (see [ChartGrid]); a chart that doesn't know its tempo is never
     * trusted, however many bars it has. Its bars after [keptBars] (a tail hidden by the cut, which the new bars
     * record over) may only be replaced if none of them was changed by hand, judged against what the detector
     * found ([detected]); when that can't be told, it is refused too.
     */
    fun refusal(chart: ChordChart?, detected: ChordChart?, bpm: Int, beatsPerBar: Int, keptBars: Int): String? {
        if (chart == null || !chart.edited) return null
        ChartGrid.conflict(chart, bpm, beatsPerBar, ADD)?.let { return it }
        val keep = keptBars * beatsPerBar
        if (chart.totalBeats <= keep) return null
        val first = keptBars + 1
        val last = chart.barCount
        val bars = if (first == last) "bar $first" else "bars $first–$last"
        val known = detected != null && detected.beatsPerBar == chart.beatsPerBar && detected.bpm == chart.bpm &&
            detected.totalBeats >= chart.totalBeats
        if (!known) {
            return "Riffley can't tell which chords in $bars, after the cut, you changed by hand, and new bars would record " +
                "over that part. To add bars, move the cut back to the end and delete $bars first, or tap Listen again."
        }
        val mine = chart.chordPerBeat()
        val heard = detected!!.chordPerBeat()
        val changed = (keep until chart.totalBeats).filter { mine[it] != heard[it] }.map { it / beatsPerBar + 1 }.distinct()
        if (changed.isEmpty()) return null
        val changedBars = if (changed.size == 1) "bar ${changed[0]}" else "bars ${changed.first()}–${changed.last()}"
        return "You changed chords in $changedBars, after the cut, and new bars would record over that part. " +
            "To keep them, move the cut back. To record over them, move the cut back to the end and delete $bars first, then add bars."
    }
}

/** What Repeat or Delete bars does with the chord chart, decided before anything is edited. */
sealed class ChartArrangement {
    /** The chart is edited with the take, bar for bar. */
    object Edit : ChartArrangement()
    /** The detector's own chart, laid out on another grid: left as it is and listened for again once the take is edited. */
    object Relisten : ChartArrangement()
    /** A chart fixed by hand on another (or an unknown) grid: nothing is edited; [message] says why. */
    data class Refuse(val message: String) : ChartArrangement()

    companion object {
        /** [chart] against the grid the take's bars are edited on ([bpm], [beatsPerBar]). */
        fun of(chart: ChordChart?, bpm: Int, beatsPerBar: Int): ChartArrangement {
            if (chart == null) return Edit
            if (chart.edited) return ChartGrid.conflict(chart, bpm, beatsPerBar, "repeat or delete bars")?.let(::Refuse) ?: Edit
            // The detector's chart follows the grid: an older one without a tempo was listened for again whenever the
            // grid changed, so only its time signature is checked.
            return if (chart.beatsPerBar == beatsPerBar && (chart.bpm == bpm || chart.bpm <= 0)) Edit else Relisten
        }
    }
}

/** The bass that followed the chords when a continuation started, as Undo must put it back. */
data class FollowingBass(val partId: Long, val notes: List<PlayedNote>)

/** What Undo of added bars does with the bass that followed the chords, decided before anything is put back. */
sealed class BassUndo {
    /** The bass track is left as it is (there is none, it isn't the one the chords wrote, or the player changed it). */
    object Leave : BassUndo()

    /** Instrument track [part] gets [notes] back, saved as part of the Undo; it plays [replaced] until then. */
    data class Restore(val part: Int, val notes: List<PlayedNote>, val replaced: List<PlayedNote>) : BassUndo()

    /** The bass track's new recording isn't finished (saving, being analysed, or not saved): the Undo waits, nothing is changed. */
    object Wait : BassUndo()
}

object BassContinuation {
    const val WAIT_MESSAGE = "The bass track's new recording isn't finished yet, so Undo can't put its notes back. " +
        "Try Undo again once it is saved and its notes are found."

    /** What to remember before bars are added: the bass track and its notes, if it still plays what the chords wrote. */
    fun before(meta: ChordMeta, parts: List<PartIdentity>): FollowingBass? {
        if (!BassLink.follows(meta, parts)) return null
        val i = BassLink.bassTrack(meta, parts)
        val p = parts.first { it.index == i }
        return FollowingBass(p.partId, p.notes)
    }

    /**
     * The notes Undo puts back on the bass track, or null to leave it alone. Only the bass the continuation itself
     * wrote may be rolled back: the track must still be the same one ([FollowingBass.partId]) and still play
     * exactly what the continuation wrote ([writtenAfter], the chart's memory of it at the time of the Undo). A
     * bass the player has played or edited since is theirs and stays as it is.
     */
    fun toRestore(saved: FollowingBass?, writtenAfter: List<PlayedNote>, current: PartIdentity?): List<PlayedNote>? {
        if (saved == null || current == null || current.partId != saved.partId) return null
        if (writtenAfter.isEmpty() || current.notes != writtenAfter) return null
        return saved.notes
    }

    /**
     * Decided when Undo is pressed, before anything is put back. [busy]: the track's notes are about to be replaced
     * by a new recording (saving, being analysed, or held unsaved): what it plays can't be judged yet, so the whole
     * Undo waits rather than putting the take and chart back without the bass.
     */
    fun undoPlan(saved: FollowingBass?, writtenAfter: List<PlayedNote>, parts: List<PartIdentity>, busy: (Int) -> Boolean): BassUndo {
        if (saved == null) return BassUndo.Leave
        val current = parts.firstOrNull { it.partId == saved.partId } ?: return BassUndo.Leave
        if (busy(current.index)) return BassUndo.Wait
        val notes = toRestore(saved, writtenAfter, current) ?: return BassUndo.Leave
        return BassUndo.Restore(current.index, notes, current.notes)
    }
}

/**
 * Undo of bars added to a take, made recoverable the way a failed arrangement edit is ([RecoveryHold]): before
 * anything of the arrangement is touched, everything the Undo brings back is put where a recovery reads it and
 * held there. The guitar take is already in its backup file; the chord files are written to the chords backup
 * folder; a bass track that gets its notes back is copied to its backup folder with those notes. Only then does
 * the Undo restore from those backups. If it stops anywhere after that (a failed write, the app closing), the
 * holds remain: on reopening, Undo offers to finish the recovery from the same backups, so the guitar, the chart
 * and the bass always end up as the one arrangement before the bars were added, never a mix, and each retry
 * reads the same saved target rather than whatever the screen shows.
 */
object ContinuationUndo {
    /** The [RecoveryHold] keys the Undo holds: the guitar, the chords and the bass track when its notes go back. */
    fun keys(plan: BassUndo): List<Int> =
        listOf(RecoveryHold.GUITAR, RecoveryHold.CHORDS) + listOfNotNull((plan as? BassUndo.Restore)?.part)

    /**
     * Save queue, before the restore. [guitarBackup]: the take before the bars were added (it must be there: an Undo
     * of added bars never leaves no take). [writeChords] writes the chord files the Undo brings back into the store it
     * is given. [partFiles]: an instrument track's files (its notes file among them, named [notesFileName]).
     * [staging]: a scratch folder. [writeNotes] writes a notes file (the app's own format). Throws, holding nothing,
     * if any of it can't be done; the arrangement is untouched then.
     */
    fun prepare(
        recovery: RecoveryHold,
        guitarBackup: File,
        writeChords: (ChordStore) -> Unit,
        plan: BassUndo,
        partFiles: (Int) -> List<File>,
        notesFileName: (Int) -> String,
        staging: File,
        writeNotes: (File, List<PlayedNote>) -> Unit = { f, n -> HumTextFiles(File(f.parentFile, f.name + ".analysis"), f).saveNotes(n) },
        /** Called just before the bass track's backup folder is replaced (Undo steps reading the old one then go). */
        bassBackupReplaced: () -> Unit = {},
    ) {
        if (!guitarBackup.exists()) throw IOException("The take before the new bars is missing")
        val keys = keys(plan)
        for (k in keys) recovery.requireFree(k)
        staging.deleteRecursively()
        try {
            val chords = File(staging, "chords")
            if (!chords.mkdirs()) throw IOException("Couldn't make ${chords.name}")
            val store = ChordStore(chords)
            writeChords(store)
            SafeFiles.copyIntoDir(store.files(), recovery.chordsBackupDir())
            if (plan is BassUndo.Restore) {
                val bass = File(staging, "bass")
                if (!bass.mkdirs()) throw IOException("Couldn't make ${bass.name}")
                val files = partFiles(plan.part)
                for (f in files) if (f.exists()) f.copyTo(File(bass, f.name))
                writeNotes(File(bass, notesFileName(plan.part)), plan.notes)
                bassBackupReplaced()
                SafeFiles.copyIntoDir(files.map { File(bass, it.name) }, recovery.backupDir(plan.part))
            }
        } finally {
            staging.deleteRecursively()
        }
        // From here a recovery puts all of it back, whenever the app closes.
        recovery.begin(keys)
    }

    /**
     * The Undo steps left once an Undo of added bars has answered (done, failed or left to recover). Only steps that
     * read the bass track's backup folder relied on what it held, and only if [bassBackupReplaced] (it may have failed
     * before that): a hum restore, an arrangement restore. The track's note steps (a hand edit, a bass rewrite) carry
     * their own notes and belong to the same performance, which the Undo only puts back: they stay.
     */
    fun <T : UndoRef> stepsAfter(steps: Collection<T>, plan: BassUndo, bassBackupReplaced: Boolean): List<T> {
        val part = (plan as? BassUndo.Restore)?.part ?: return steps.toList()
        if (!bassBackupReplaced) return steps.toList()
        return UndoHistory.withoutBackedUpBy(steps, take = false, parts = setOf(part), notesStay = setOf(part))
    }

    /** The chart's memory of the bass the Undo brings back: what the bass track then plays, when its notes go back. */
    fun metaAfter(plan: BassUndo, meta: ChordMeta): ChordMeta = if (plan is BassUndo.Restore) meta.copy(written = plan.notes) else meta
}
