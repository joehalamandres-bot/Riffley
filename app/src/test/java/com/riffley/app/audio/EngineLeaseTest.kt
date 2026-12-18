package com.riffley.app.audio

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RS04: the native engine is freed only once no call is inside it. Hum analysis,
 * chord detection and export run for seconds on background threads; closing the
 * app must wait for them, not free the engine underneath them.
 */
class EngineLeaseTest {
    @Test
    fun releaseWaitsForACallStillInsideTheEngine() {
        val destroyed = AtomicInteger(0)
        val lease = EngineLease(42L) { destroyed.incrementAndGet() }
        val inside = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val sawDestroyedInside = AtomicBoolean(false)
        val analysis = thread {
            lease.use(Unit) { h ->
                assertEquals(42L, h)
                inside.countDown()
                finish.await(5, TimeUnit.SECONDS) // a long analysis
                if (destroyed.get() != 0) sawDestroyedInside.set(true)
            }
        }
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        val closing = thread { lease.release() } // the app closes meanwhile
        Thread.sleep(100)
        assertEquals(0, destroyed.get()) // still waiting for the analysis
        assertTrue(closing.isAlive)
        finish.countDown()
        analysis.join(5000)
        closing.join(5000)
        assertFalse(sawDestroyedInside.get())
        assertEquals(1, destroyed.get())
        assertTrue(lease.released)
    }

    @Test
    fun callsAfterReleaseNeverReachTheEngine() {
        val destroyed = AtomicInteger(0)
        val lease = EngineLease(7L) { destroyed.incrementAndGet() }
        assertEquals(7L, lease.use(0L) { it })
        lease.release()
        var reached = false
        assertEquals(-1, lease.use(-1) { reached = true; 1 })
        assertEquals(null, lease.use<FloatArray?>(null) { reached = true; FloatArray(1) })
        assertFalse(reached)
        lease.release() // a second release does nothing
        assertEquals(1, destroyed.get())
    }

    /** Many callers and a release at a random moment: the engine is never freed under a call. */
    @Test
    fun repeatedRacesNeverFreeTheEngineUnderACall() {
        repeat(300) { round ->
            val inside = AtomicInteger(0)
            val destroyedWhileInside = AtomicBoolean(false)
            val destroyed = AtomicInteger(0)
            val lease = EngineLease(1L) {
                if (inside.get() != 0) destroyedWhileInside.set(true)
                destroyed.incrementAndGet()
            }
            val stop = AtomicBoolean(false)
            val callers = List(4) {
                thread {
                    while (!stop.get()) {
                        lease.use(Unit) {
                            inside.incrementAndGet()
                            if (destroyed.get() != 0) destroyedWhileInside.set(true)
                            Thread.yield()
                            inside.decrementAndGet()
                        }
                    }
                }
            }
            Thread.sleep((round % 3).toLong())
            lease.release()
            stop.set(true)
            callers.forEach { it.join(5000) }
            assertFalse("round $round", destroyedWhileInside.get())
            assertEquals(1, destroyed.get())
        }
    }
}
