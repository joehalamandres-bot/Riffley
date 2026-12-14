package com.riffley.app.data

/**
 * Guesses whether the guitar playing out loud crept into a hum and became
 * notes, so the app can offer the phone's extra clean-up (voice-call mode)
 * for the next hum instead of keeping a permanent switch.
 *
 * Two signs, either is enough:
 * - Riffley's own guitar removal only managed a little ([WEAK_REMOVAL_DB]):
 *   the guitar was loud in the mic and much of it is still there.
 * - Lots of tiny note blips. A hummed line is mostly held notes; guitar
 *   bleeding through shows up as short scattered notes between them.
 *
 * A first guess, to tune from real hums.
 */
object Leak {
    const val WEAK_REMOVAL_DB = 6f
    const val BLIP_SECONDS = 0.15
    const val MIN_BLIPS = 4
    const val BLIP_SHARE = 0.3

    fun guitarCreptIn(notes: List<HumNote>, echoCancelled: Boolean, echoReductionDb: Float): Boolean {
        if (notes.isEmpty()) return false
        if (echoCancelled && echoReductionDb < WEAK_REMOVAL_DB) return true
        val blips = notes.count { it.end - it.start < BLIP_SECONDS }
        return blips >= MIN_BLIPS && blips >= BLIP_SHARE * notes.size
    }
}
