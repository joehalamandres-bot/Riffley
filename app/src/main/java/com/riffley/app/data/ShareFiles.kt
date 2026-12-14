package com.riffley.app.data

import java.io.File

/**
 * Where exported ideas wait for the app they were shared with.
 *
 * Each export gets its own folder, so a second export (even of an idea with
 * the same name) never replaces a file another app has not finished reading.
 * Old exports are cleared out once they are both old and not among the most
 * recent few.
 */
object ShareFiles {
    /** Exports younger than this are never removed (a slow upload may still be reading). */
    const val KEEP_MS = 60L * 60L * 1000L
    /** The newest exports are kept whatever their age. */
    const val KEEP_NEWEST = 3

    /** A file name for an idea's title: letters, digits, spaces, _ and -; never empty. */
    fun fileName(title: String): String =
        title.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(60).ifEmpty { "Riffley idea" }

    /**
     * A new, empty folder under [root] for one export, after clearing out old
     * ones. Folder names sort by creation time.
     */
    fun newExportDir(root: File, nowMs: Long): File {
        prune(root, nowMs)
        var stamp = nowMs
        var dir: File
        do {
            dir = File(root, stamp.toString().padStart(15, '0'))
            stamp++
        } while (dir.exists())
        dir.mkdirs()
        return dir
    }

    /** Removes export folders that are older than [KEEP_MS] and not among the [KEEP_NEWEST]; loose files from older versions too. */
    fun prune(root: File, nowMs: Long) {
        val entries = root.listFiles() ?: return
        // Files directly in root come from the build that shared one file at a time.
        entries.filter { it.isFile && nowMs - it.lastModified() > KEEP_MS }.forEach { it.delete() }
        val dirs = entries.filter { it.isDirectory }.sortedByDescending { it.name }
        dirs.drop(KEEP_NEWEST).filter { nowMs - created(it) > KEEP_MS }.forEach { it.deleteRecursively() }
    }

    private fun created(dir: File): Long = dir.name.toLongOrNull() ?: dir.lastModified()
}
