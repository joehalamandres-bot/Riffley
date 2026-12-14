package com.riffley.app.data

import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs against a stand-in Context (temp folder, in-memory preferences). */
class LearningStoreTest {
    private val C = Chord(0, ChordQuality.Major)
    private val root = Files.createTempDirectory("learn").toFile()
    private val context = Context(root)
    private val store = ChordLearningStore(context)

    /** Mono float WAV, like the engine's takes: frame i holds i. */
    private fun take(frames: Int): File {
        val f = File(root, "take.wav")
        val b = ByteBuffer.allocate(44 + frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + frames * 4).put("WAVEfmt ".toByteArray()).putInt(16)
        b.putShort(3).putShort(1).putInt(48000).putInt(48000 * 4).putShort(4).putShort(32)
        b.put("data".toByteArray()).putInt(frames * 4)
        for (i in 0 until frames) b.putFloat(i.toFloat())
        f.writeBytes(b.array())
        return f
    }

    private fun framesIn(wav: File): List<Float> {
        val b = ByteBuffer.wrap(wav.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(wav.readBytes(), 0, 4))
        val n = b.getInt(40) / 4
        return List(n) { b.getFloat(44 + it * 4) }
    }

    private val chart = ChordChart.fromDetected(DetectedChords(List(4) { C }, 0, false), 4)
    private val labels = LabelledTake("Standard0", listOf(C to FloatArray(12)))

    @Test
    fun noTestCopyUnlessSwitchedOn() {
        store.exportTestTake("idea", 1L, take(1000), 600, chart, chart, 90, SongSettings())
        assertEquals(0, store.testTakeCount())
    }

    @Test
    fun aTestCopyStopsAtTheCut() {
        // Review: audio after the cut must not be kept in a copy.
        store.collectTestTakes = true
        store.exportTestTake("idea", 1L, take(1000), 600, chart, chart, 90, SongSettings())
        assertEquals(1, store.testTakeCount())
        val copy = File(context.getExternalFilesDir("chord-takes"), "idea-1/take.wav")
        val frames = framesIn(copy)
        assertEquals(600, frames.size)
        assertEquals(599f, frames.last())
        // No cut: the whole take.
        store.exportTestTake("idea", 2L, take(1000), -1, chart, chart, 90, SongSettings())
        assertEquals(1000, framesIn(File(context.getExternalFilesDir("chord-takes"), "idea-2/take.wav")).size)
    }

    @Test
    fun forgetAndDeleteCopiesAreSeparateAndDeletingAnIdeaTakesItsCopies() {
        store.collectTestTakes = true
        store.save(store.key("a", 1L), labels)
        store.save(store.key("b", 1L), labels)
        store.exportTestTake("a", 1L, take(100), -1, chart, chart, 90, SongSettings())
        store.exportTestTake("b", 1L, take(100), -1, chart, chart, 90, SongSettings())
        store.reset()
        assertEquals(0, store.beatCount())
        assertEquals(2, store.testTakeCount())  // Forget leaves the copies
        store.forgetIdea("a")
        assertEquals(1, store.testTakeCount())
        store.deleteTestTakes()
        assertEquals(0, store.testTakeCount())
    }

    @Test
    fun anUndoneFixDropsItsLabels() {
        val key = store.key("a", 1L)
        store.save(key, labels)
        assertEquals(1, store.beatCount())
        store.save(key, LabelledTake("Standard0", emptyList()))
        assertEquals(0, store.beatCount())
        assertFalse(File(context.filesDir, "chord-learning/$key.txt").exists())
    }

    @Test
    fun aBrokenWavIsNotCopied() {
        val junk = File(root, "junk.wav").apply { writeText("not a wav") }
        val out = File(root, "out.wav")
        assertFalse(WavTrim.copy(junk, out, 10))
        assertFalse(out.exists())
        assertTrue(WavTrim.copy(take(10), out, 99))  // longer than the take: all of it
        assertEquals(10, framesIn(out).size)
    }
}
