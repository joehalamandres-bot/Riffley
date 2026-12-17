package com.riffley.app.audio

import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Keeps the native engine alive for as long as any call into it is running.
 *
 * Hum analysis, chord detection and export run in native code for seconds on
 * background threads, and cancelling their coroutines doesn't stop that code.
 * Every call goes through [use], which holds a shared lock for its whole length;
 * [release] takes the exclusive lock, so it waits for calls already inside the
 * engine to finish before [destroy] frees it, exactly once. A call made after
 * that never reaches the engine: it gets the value it passes for that case.
 *
 * [release] can wait seconds: never call it on the main thread.
 */
class EngineLease(handle: Long, private val destroy: (Long) -> Unit) {
    private val lock = ReentrantReadWriteLock()

    /** Guarded by [lock]: 0 once released. */
    private var handle: Long = handle

    /** [block] with the live handle, or [whenReleased] once the engine is gone. */
    fun <T> use(whenReleased: T, block: (Long) -> T): T = lock.read {
        val h = handle
        if (h == 0L) whenReleased else block(h)
    }

    /** Frees the engine once no call is inside it. Later calls (and releases) do nothing. */
    fun release() = lock.write {
        val h = handle
        if (h != 0L) {
            handle = 0L
            destroy(h)
        }
    }

    val released: Boolean get() = lock.read { handle == 0L }
}
