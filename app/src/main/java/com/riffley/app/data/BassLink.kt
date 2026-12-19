package com.riffley.app.data

import kotlin.random.Random

/**
 * What the chord chart remembers about the bass it wrote: which instrument
 * track holds it, by slot AND by that track's own id, the style, when the
 * chart was detected and the notes last written.
 *
 * Slots are reused: undo the bass track, add a piano, and the piano gets the
 * same slot. So a slot number alone must never be trusted to find the bass;
 * the track's [HumSettings.partId] must match [bassPartId] too.
 */
data class ChordMeta(
    val bassPart: Int = -1,
    val style: BassStyle = BassStyle.RootFifth,
    val detectedAt: Long = 0L,
    val written: List<PlayedNote> = emptyList(),
    /** [HumSettings.partId] of the bass track; 0 = none (or saved before ids existed). */
    val bassPartId: Long = 0L,
    /**
     * Only ever on disk, while an Undo is putting the bass track's notes back (see [BassContinuation.persist]): the
     * notes the track played before, which still count as the written bass until the track's notes are saved. Read
     * back, [BassLink.settle] turns it into an ordinary memory. Saved as lines with a leading "u", which versions
     * before it skip.
     */
    val pendingWritten: List<PlayedNote> = emptyList(),
) {
    /** Without a bass track. */
    fun unlinked() = copy(bassPart = -1, bassPartId = 0L, written = emptyList(), pendingWritten = emptyList())

    companion object {
        fun encode(m: ChordMeta): String =
            "${m.bassPart} ${m.style.name} ${m.detectedAt} ${m.bassPartId}\n" +
                (m.written.map { "${it.start} ${it.end} ${it.midi}" } + m.pendingWritten.map { "u ${it.start} ${it.end} ${it.midi}" })
                    .joinToString("\n")

        private fun note(p: List<String>): PlayedNote? {
            val start = p[0].toDoubleOrNull() ?: return null
            val end = p[1].toDoubleOrNull() ?: return null
            val midi = p[2].toIntOrNull() ?: return null
            return PlayedNote(start, end, midi)
        }

        fun decode(text: String): ChordMeta {
            val lines = text.lines()
            val head = lines.firstOrNull()?.split(" ") ?: return ChordMeta()
            val notes = lines.drop(1).mapNotNull { l -> l.split(" ").takeIf { it.size == 3 }?.let(::note) }
            val pending = lines.drop(1).mapNotNull { l -> l.split(" ").takeIf { it.size == 4 && it[0] == "u" }?.let { note(it.drop(1)) } }
            return ChordMeta(
                bassPart = head.getOrNull(0)?.toIntOrNull() ?: -1,
                style = BassStyle.entries.firstOrNull { it.name == head.getOrNull(1) } ?: BassStyle.RootFifth,
                detectedAt = head.getOrNull(2)?.toLongOrNull() ?: 0L,
                written = notes,
                bassPartId = head.getOrNull(3)?.toLongOrNull() ?: 0L,
                pendingWritten = pending,
            )
        }
    }
}

/** One instrument track as the bass link sees it. */
data class PartIdentity(val index: Int, val partId: Long, val notes: List<PlayedNote>)

object BassLink {
    /** A fresh, non-zero track id. */
    fun newPartId(random: Random = Random.Default): Long {
        var id = 0L
        while (id == 0L) id = random.nextLong()
        return id
    }

    /** The slot of the track holding the written bass, or -1 when it is gone (or the slot now holds another track). */
    fun bassTrack(meta: ChordMeta, parts: List<PartIdentity>): Int {
        if (meta.bassPart < 0 || meta.bassPartId == 0L) return -1
        val p = parts.firstOrNull { it.index == meta.bassPart } ?: return -1
        return if (p.partId == meta.bassPartId) p.index else -1
    }

    /** The bass track still plays exactly what was written, so chord fixes rewrite it by themselves. */
    fun follows(meta: ChordMeta, parts: List<PartIdentity>): Boolean {
        val i = bassTrack(meta, parts)
        if (i < 0 || meta.written.isEmpty()) return false
        return parts.first { it.index == i }.notes == meta.written
    }

    /**
     * A memory read back while an Undo was putting the bass back ([ChordMeta.pendingWritten] set: the app closed, or a
     * write failed, between its steps): whichever of the two the bass track plays is the written bass, so the link
     * holds either way. Notes are never written here; only the memory is made ordinary again.
     */
    fun settle(meta: ChordMeta, parts: List<PartIdentity>): ChordMeta {
        if (meta.pendingWritten.isEmpty()) return meta
        val i = bassTrack(meta, parts)
        val plays = parts.firstOrNull { it.index == i }?.notes
        val written = if (i >= 0 && plays == meta.pendingWritten && plays != meta.written) meta.pendingWritten else meta.written
        return meta.copy(written = written, pendingWritten = emptyList())
    }

    /**
     * Saved before tracks had ids: keep the link only if that slot still
     * plays exactly the bass that was written (then it is surely the bass),
     * and adopt the track's id. Otherwise forget the link: Write bass then
     * makes a new track instead of writing over whatever is in the slot.
     */
    fun migrate(meta: ChordMeta, parts: List<PartIdentity>): ChordMeta {
        if (meta.bassPart < 0 || meta.bassPartId != 0L) return meta
        val p = parts.firstOrNull { it.index == meta.bassPart }
        return if (p != null && p.partId != 0L && meta.written.isNotEmpty() && p.notes == meta.written) {
            meta.copy(bassPartId = p.partId)
        } else {
            meta.unlinked()
        }
    }
}

/** What a new bass style does (see the VM's setBassStyle). */
enum class BassStyleChange {
    /** The same style, or the style can't change now: nothing is changed or saved. */
    Unchanged,
    /** Only the chart's memory of the style changes (no bass follows the chords). */
    StyleOnly,
    /** The style changes and the bass that follows the chords is written again in it. */
    StyleAndBass;

    companion object {
        /**
         * Decided BEFORE anything is changed. [follows]: a written bass still follows the chords, so the style
         * change rewrites its notes; [bassWriteRefused]: that write may not happen now (its track's new hum is
         * on its way, a recovery is pending, the transport isn't idle...). Then the style doesn't change either:
         * a style saved without its bass would leave the chart's memory and the bass track disagreeing.
         */
        fun decide(current: BassStyle, next: BassStyle, follows: Boolean, styleRefused: Boolean, bassWriteRefused: () -> Boolean): BassStyleChange = when {
            next == current || styleRefused -> Unchanged
            !follows -> StyleOnly
            bassWriteRefused() -> Unchanged
            else -> StyleAndBass
        }
    }
}
