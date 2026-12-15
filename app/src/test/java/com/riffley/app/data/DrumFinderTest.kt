package com.riffley.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DrumFinderTest {
    // 120 BPM: a 16th is 0.125 s, a bar 2 s.
    private val bpm = 120
    private fun kick(step: Double) = DrumTap(step * 0.125, DrumPad.Kick)
    private fun snare(step: Double) = DrumTap(step * 0.125, DrumPad.Snare)

    private val library: List<Groove> by lazy {
        GrooveLibrary.parse(File("src/main/assets/drums/grooves.bin").readBytes())
    }

    @Test
    fun tapsSnapToSixteenthsInOneBar() {
        val p = DrumFinder.pattern(listOf(kick(0.2), snare(3.8), kick(8.3), snare(12.1)), bpm)!!
        assertEquals(1, p.bars)
        assertEquals(setOf(0, 8), p.kick)
        assertEquals(setOf(4, 12), p.snare)
    }

    @Test
    fun tapsOverTwoBarsMakeATwoBarPattern() {
        val p = DrumFinder.pattern(listOf(kick(0.0), snare(4.0), kick(16.0), kick(22.0), snare(28.0)), bpm)!!
        assertEquals(2, p.bars)
        assertEquals(setOf(0, 16, 22), p.kick)
        assertEquals(setOf(4, 28), p.snare)
    }

    @Test
    fun aStrayTapInOnePassOfManyIsDropped() {
        val taps = (0 until 3).flatMap { pass ->
            val o = pass * 32.0
            listOf(kick(o), snare(o + 4), kick(o + 16), snare(o + 20))
        } + kick(3.0)
        val p = DrumFinder.pattern(taps, bpm)!!
        assertEquals(setOf(0, 16), p.kick)
    }

    @Test
    fun scoresExactAndNearHits() {
        assertEquals(1.0, DrumFinder.fScore(setOf(0, 8), setOf(0, 8), 16), 1e-9)
        assertEquals(0.75, DrumFinder.fScore(setOf(0, 9), setOf(0, 8), 16), 1e-9)
        assertEquals(0.0, DrumFinder.fScore(setOf(4), setOf(0, 8), 16), 1e-9)
    }

    @Test
    fun libraryLoads() {
        assertTrue(library.size > 2000)
        assertTrue(library.all { g -> g.hits.isNotEmpty() && g.hits.all { it.step in 0 until Groove.STEPS } })
        assertTrue(library.any { it.style == "rock" } && library.any { it.style == "funk" })
    }

    @Test
    fun aBasicRockBeatFindsCloseMatches() {
        val taps = (0 until 2).flatMap { bar ->
            val o = bar * 16.0
            listOf(kick(o), snare(o + 4), kick(o + 8), snare(o + 12))
        }
        val matches = DrumFinder.rank(library, DrumFinder.pattern(taps, bpm)!!, bpm)
        assertEquals(12, matches.size)
        assertTrue("best is ${matches.first().percent}%", matches.first().percent >= 90)
        assertTrue(matches.zipWithNext().all { (a, b) -> a.percent >= b.percent })
        assertEquals(matches.size, matches.map { it.groove.performance }.toSet().size)
    }

    @Test
    fun grooveLoopsToFillTheSongAtItsTempo() {
        val g = Groove(0, "rock", 100, 1, 0, listOf(
            GrooveHit(0, 0f, DrumPiece.Kick, 127), GrooveHit(4, 0.1f, DrumPiece.Snare, 64), GrooveHit(31, 0f, DrumPiece.HihatClosed, 80),
        ))
        val hits = DrumFinder.hits(g, bpm, bars = 3)
        // Loop 1 has all three hits; loop 2 stops at the end of bar 3 (step 48).
        assertEquals(5 * 3, hits.size)
        assertEquals(0f, hits[0], 1e-6f)
        assertEquals(4.1f * 0.125f, hits[3], 1e-5f)
        assertEquals(DrumPiece.Snare.ordinal.toFloat(), hits[4])
        assertEquals(64 / 127f, hits[5], 1e-6f)
        assertEquals(32 * 0.125f, hits[9], 1e-6f)
        assertTrue(hits.filterIndexed { i, _ -> i % 3 == 0 }.all { it < 3 * 2f })
    }

    @Test
    fun kitSamplesDecode() {
        val samples = decodeWav16(File("src/main/assets/drums/kit/snare_2.wav").readBytes())
        assertNotNull(samples)
        assertTrue(samples.size > 10_000)
        assertTrue(samples.all { it in -1f..1f })
        for (piece in DrumPiece.entries) for (layer in 0 until piece.layers) {
            assertTrue(File("src/main/assets/drums/kit/${piece.fileName}_$layer.wav").exists())
        }
    }

    @Test
    fun browsingAStyleNeedsNoTapsAndShowsDifferentPerformances() {
        val styles = DrumFinder.styles(library)
        assertTrue("rock" in styles && "funk" in styles)
        val rock = DrumFinder.browse(library, "rock", songBpm = 100)
        assertTrue(rock.size in 2..12)
        assertTrue(rock.all { it.style == "rock" })
        assertEquals(rock.size, rock.map { it.performance }.toSet().size)
        // Nearest the song's tempo first.
        val distances = rock.map { kotlin.math.abs(kotlin.math.ln(it.bpm / 100.0)) }
        assertEquals(distances.sorted(), distances)
    }

    @Test
    fun theSameGrooveGivesTheSameHitsSoUndoOfRemoveDrumsIsExact() {
        // Remove drums only forgets the groove id; Undo rebuilds the hits from it (and the bass follows the kick again).
        val g = library.first()
        val before = DrumFinder.hits(g, bpm, 8)
        assertTrue(before.isNotEmpty())
        val after = DrumFinder.hits(library[g.let { library.indexOf(it) }], bpm, 8)
        assertTrue(before.contentEquals(after))
    }
}
