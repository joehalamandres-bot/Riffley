package com.riffley.app.data

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Copies of WAV files cut to a length, so audio after a cut never ends up in a copy. */
object WavTrim {
    /**
     * Copies [src] to [dst] keeping only the first [frames] frames ([frames] < 0:
     * all of it). Handles any PCM or float WAV with a plain RIFF layout.
     * False (and no [dst]) if [src] can't be read as a WAV.
     */
    fun copy(src: File, dst: File, frames: Long): Boolean {
        val tmp = File(dst.path + ".tmp")
        val ok = runCatching {
            RandomAccessFile(src, "r").use { raf ->
                val head = ByteArray(12)
                raf.readFully(head)
                if (String(head, 0, 4) != "RIFF" || String(head, 8, 4) != "WAVE") return@runCatching false
                var blockAlign = 0
                var fmt: ByteArray? = null
                while (raf.filePointer + 8 <= raf.length()) {
                    val ch = ByteArray(8)
                    raf.readFully(ch)
                    val id = String(ch, 0, 4)
                    val size = ByteBuffer.wrap(ch, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
                    if (id == "fmt ") {
                        fmt = ByteArray(size.toInt()).also { raf.readFully(it) }
                        blockAlign = ByteBuffer.wrap(fmt, 12, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                        if (size % 2 == 1L) raf.skipBytes(1)
                    } else if (id == "data") {
                        val f = fmt ?: return@runCatching false
                        if (blockAlign <= 0) return@runCatching false
                        val available = minOf(size, raf.length() - raf.filePointer) / blockAlign
                        val keep = if (frames < 0) available else minOf(frames, available)
                        val bytes = keep * blockAlign
                        tmp.outputStream().buffered().use { out ->
                            val h = ByteBuffer.allocate(12 + 8 + f.size + 8).order(ByteOrder.LITTLE_ENDIAN)
                            h.put("RIFF".toByteArray()).putInt((4 + 8 + f.size + 8 + bytes).toInt())
                            h.put("WAVE".toByteArray())
                            h.put("fmt ".toByteArray()).putInt(f.size).put(f)
                            h.put("data".toByteArray()).putInt(bytes.toInt())
                            out.write(h.array())
                            val buf = ByteArray(64 * 1024)
                            var left = bytes
                            while (left > 0) {
                                val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                left -= n
                            }
                        }
                        return@runCatching true
                    } else {
                        raf.seek(raf.filePointer + size + (size and 1L))
                    }
                }
                false
            }
        }.getOrDefault(false)
        if (ok) {
            dst.delete()
            if (!tmp.renameTo(dst)) { tmp.delete(); return false }
        } else {
            tmp.delete()
        }
        return ok
    }
}
