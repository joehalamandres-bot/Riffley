package com.riffley.app.data

/** What kind of material a track holds. */
enum class TrackKind {
    /** Recorded through the mic and kept as audio. */
    Audio,
    /** Hummed, beatboxed or prompted, turned into notes played by an instrument (later steps). */
    Instrument,
}

data class TrackSlot(val index: Int, val name: String, val kind: TrackKind, val available: Boolean)

/**
 * The six tracks of a Riffley song (see the spec). The native engine already
 * mixes and records any of them by index; step 1 only turns on track 1.
 */
val SONG_TRACKS = listOf(
    TrackSlot(0, "Guitar", TrackKind.Audio, available = true),
    TrackSlot(1, "Vocals", TrackKind.Audio, available = false),
    TrackSlot(2, "Instrument 1", TrackKind.Instrument, available = false),
    TrackSlot(3, "Instrument 2", TrackKind.Instrument, available = false),
    TrackSlot(4, "Instrument 3", TrackKind.Instrument, available = false),
    TrackSlot(5, "Instrument 4", TrackKind.Instrument, available = false),
)
