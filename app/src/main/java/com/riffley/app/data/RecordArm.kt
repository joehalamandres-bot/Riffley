package com.riffley.app.data

/** DAW-style record arm: which track Record records onto, and when the mic is open. */
object RecordArm {
    /** Tapping a track's arm dot arms it; tapping the armed track's dot again disarms it. */
    fun tap(armed: Lane?, tapped: Lane): Lane? = if (armed == tapped) null else tapped

    /**
     * The mic is only open while something needs it: an armed track (so Record
     * can start at once and its meter is live) or the tuner. Nothing armed and
     * the tuner shut means the mic is closed.
     */
    fun micNeeded(permission: Boolean, armed: Lane?, tunerOpen: Boolean): Boolean =
        permission && (armed != null || tunerOpen)
}
