package com.riffley.app.data

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R02: background work (the drum kit, the drum hits, notes whose sound just loaded) never ends a recording.
 * The engine refuses it while a recording is accepted; the gate says when to try again: only once the
 * recording is over, never in a loop, each item once, with what is current then.
 */
class BackgroundGateTest {
    /** A fake engine: refuses while a recording is accepted, as EngineCore::recordingAccepted does. */
    private class Engine {
        var accepted = false
        var attempts = 0
        val installed = mutableListOf<String>()
        fun install(what: String): Boolean {
            attempts++
            if (accepted) return false
            installed += what
            return true
        }
    }

    private suspend fun settle() = repeat(10) { yield() }

    /** What the app's poll sees, and the app's own recording (-1 = none). */
    private fun BackgroundGate.poll(idle: Boolean, armed: Int, recording: Int) = observe(idle, armed, recording)

    @Test
    fun workRunsAtOnceWhenNothingIsRecording() = runBlocking {
        val gate = BackgroundGate()
        val engine = Engine()
        gate.runWhenAllowed { engine.install("kit") }
        assertEquals(listOf("kit"), engine.installed)
        assertEquals(1, engine.attempts) // no delay to drum availability
    }

    @Test
    fun onlyAnIdleEngineWithNothingArmedAndNoRecordingOnItsWayLetsWorkRun() {
        assertTrue(BackgroundGate.mayRun(engineIdle = true, engineArmedTrack = -1, recordingTrack = -1))
        // Accepted but the poll still shows Idle (the command not yet taken, or taken and the state not yet set).
        assertFalse(BackgroundGate.mayRun(engineIdle = true, engineArmedTrack = -1, recordingTrack = 0))
        assertFalse(BackgroundGate.mayRun(engineIdle = true, engineArmedTrack = 0, recordingTrack = -1))
        // Count-in or recording.
        assertFalse(BackgroundGate.mayRun(engineIdle = false, engineArmedTrack = 0, recordingTrack = 0))
        // Over in the engine, not yet settled by the app (the take is still being committed).
        assertFalse(BackgroundGate.mayRun(engineIdle = true, engineArmedTrack = -1, recordingTrack = 3))
    }

    /** Record pressed; the poll shows Idle, then the count-in, the recording, its end, and the take settled. */
    @Test
    fun refusedWorkWaitsForTheRecordingToBeOverThenRunsOnce() = runBlocking {
        val gate = BackgroundGate()
        val engine = Engine()
        gate.recordingRequested()
        engine.accepted = true // startRecording armed the track
        val job = launch(start = CoroutineStart.UNDISPATCHED) { gate.runWhenAllowed { engine.install("hits") } }
        assertEquals(1, engine.attempts)
        // Every poll during the recording: no retry, however many polls.
        repeat(50) {
            gate.poll(idle = true, armed = -1, recording = 0) // accepted, still shown Idle
            settle()
            gate.poll(idle = false, armed = 0, recording = 0) // counting in, recording
            settle()
        }
        engine.accepted = false // the run is over in the engine (Stop, N bars, or the streams closing)
        gate.poll(idle = true, armed = -1, recording = 0) // the app hasn't settled the take yet
        settle()
        assertEquals(1, engine.attempts)
        assertTrue(engine.installed.isEmpty())
        gate.poll(idle = true, armed = -1, recording = -1) // settled
        settle()
        assertTrue(job.isCompleted)
        assertEquals(2, engine.attempts)
        assertEquals(listOf("hits"), engine.installed)
    }

    /** A refusal can only come from a recording the gate already knows about: never a busy retry. */
    @Test
    fun aRefusalWithTheGateStillOpenWaitsForTheNextOpening() = runBlocking {
        val gate = BackgroundGate()
        val engine = Engine()
        engine.accepted = true // e.g. the poll hasn't run since Record (the app closes the gate first, see the VM)
        val job = launch(start = CoroutineStart.UNDISPATCHED) { gate.runWhenAllowed { engine.install("notes") } }
        settle()
        assertEquals(1, engine.attempts)
        gate.poll(idle = true, armed = 0, recording = 0)
        settle()
        assertEquals(1, engine.attempts)
        engine.accepted = false
        gate.poll(idle = true, armed = -1, recording = -1)
        settle()
        assertTrue(job.isCompleted)
        assertEquals(2, engine.attempts)
    }

    /** Recordings one after another: one try per recording that got in the way, and it still goes in. */
    @Test
    fun repeatedRecordingsNeverStarveOrDuplicateTheWork() = runBlocking {
        val gate = BackgroundGate()
        val engine = Engine()
        gate.recordingRequested()
        engine.accepted = true
        val job = launch(start = CoroutineStart.UNDISPATCHED) { gate.runWhenAllowed { engine.install("kit") } }
        repeat(3) {
            // The recording ends, and the next one is accepted before the poll sees the gap.
            engine.accepted = false
            gate.recordingRequested()
            engine.accepted = true
            gate.poll(idle = false, armed = 0, recording = 0)
            settle()
        }
        assertEquals(1, engine.attempts)
        engine.accepted = false
        gate.poll(idle = true, armed = -1, recording = -1)
        settle()
        assertTrue(job.isCompleted)
        assertEquals(listOf("kit"), engine.installed)
        assertEquals(2, engine.attempts)
    }

    /** The drum kit, layer by layer, with a recording starting part way: every layer once, in order. */
    @Test
    fun eachLayerIsInstalledExactlyOnceInOrder() = runBlocking {
        val gate = BackgroundGate()
        val engine = Engine()
        val layers = (0 until 12).map { "layer $it" }
        var pressed = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            gate.runEachWhenAllowed(layers) { l ->
                // Record is pressed while layer 5 is being decoded.
                if (l == "layer 5" && !pressed) {
                    pressed = true
                    gate.recordingRequested()
                    engine.accepted = true
                }
                engine.install(l)
            }
        }
        settle()
        assertEquals(layers.take(5), engine.installed)
        engine.accepted = false
        gate.poll(idle = true, armed = -1, recording = -1)
        settle()
        assertTrue(job.isCompleted)
        assertEquals(layers, engine.installed)
        assertEquals(layers.size + 1, engine.attempts)
    }

    /** Work held back is worked out again when it runs: another idea opened meanwhile gets its own drums. */
    @Test
    fun deferredWorkUsesWhatIsCurrentWhenItRuns() = runBlocking {
        val gate = BackgroundGate()
        val engine = Engine()
        var idea = "idea A"
        gate.recordingRequested()
        engine.accepted = true
        val job = launch(start = CoroutineStart.UNDISPATCHED) { gate.runWhenAllowed { engine.install("hits for $idea") } }
        engine.accepted = false
        idea = "idea B" // switched once the recording was over, before the work ran
        gate.poll(idle = true, armed = -1, recording = -1)
        settle()
        assertTrue(job.isCompleted)
        assertEquals(listOf("hits for idea B"), engine.installed)
    }

    /** The app closing while work waits: it stops waiting, nothing more is tried. */
    @Test
    fun waitingWorkCanBeCancelled() = runBlocking {
        val gate = BackgroundGate()
        val engine = Engine()
        gate.recordingRequested()
        engine.accepted = true
        val job = launch(start = CoroutineStart.UNDISPATCHED) { gate.runWhenAllowed { engine.install("kit") } }
        job.cancel()
        settle()
        engine.accepted = false
        gate.poll(idle = true, armed = -1, recording = -1)
        settle()
        assertTrue(job.isCancelled)
        assertEquals(1, engine.attempts)
        assertTrue(engine.installed.isEmpty())
    }

    /** Work that fails (an asset that can't be read) fails once, for the caller to report: no retries. */
    @Test
    fun failingWorkIsNotRetried() = runBlocking {
        val gate = BackgroundGate()
        var attempts = 0
        val failure = runCatching { gate.runWhenAllowed { attempts++; error("unreadable") } }
        assertTrue(failure.isFailure)
        assertEquals(1, attempts)
        // And the gate is no obstacle afterwards: Record was never blocked by it.
        assertTrue(gate.open)
    }

    /** A Record the engine turned down (the mic not ready): the next poll opens the gate again. */
    @Test
    fun aRefusedRecordReopensTheGate() {
        val gate = BackgroundGate()
        gate.recordingRequested()
        assertFalse(gate.open)
        gate.poll(idle = true, armed = -1, recording = -1)
        assertTrue(gate.open)
    }
}
