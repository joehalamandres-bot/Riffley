package com.riffley.app.data

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareFilesTest {
    private fun tmp(): File = Files.createTempDirectory("share").toFile()

    @Test
    fun aSecondExportNeverReplacesAPendingOne() {
        val root = tmp()
        val t = 1_000_000_000L
        val a = File(ShareFiles.newExportDir(root, t), "Song.m4a").apply { writeText("A") }
        // Same name, same millisecond: its own folder, A untouched.
        val b = File(ShareFiles.newExportDir(root, t), "Song.m4a").apply { writeText("B") }
        assertNotEquals(a.parentFile, b.parentFile)
        assertEquals("A", a.readText())
        assertEquals("B", b.readText())
    }

    @Test
    fun oldExportsAreClearedButRecentOnesStay() {
        val root = tmp()
        val t0 = 1_000_000_000L
        val old = (0 until 5).map { ShareFiles.newExportDir(root, t0 + it) }
        val later = t0 + ShareFiles.KEEP_MS + 10
        val fresh = ShareFiles.newExportDir(root, later)
        // Only the newest few of the old ones survive, the fresh one always does.
        assertTrue(fresh.exists())
        assertEquals(ShareFiles.KEEP_NEWEST - 1, old.count { it.exists() })
        assertTrue(old.last().exists())
        assertFalse(old.first().exists())
        // Everything young is kept, however many.
        val root2 = tmp()
        val many = (0 until 6).map { ShareFiles.newExportDir(root2, t0 + it) }
        assertTrue(many.all { it.exists() })
    }

    @Test
    fun fileNamesAreSafe() {
        assertEquals("My song 2", ShareFiles.fileName("My song: 2?"))
        assertEquals("Riffley idea", ShareFiles.fileName("/../"))
    }
}
