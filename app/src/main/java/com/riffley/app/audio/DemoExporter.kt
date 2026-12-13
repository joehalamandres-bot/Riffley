package com.riffley.app.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Writes a mixed-down idea to a file that phones, messengers and computers all
 * play: AAC in an .m4a (small enough to send in a chat), or a 16-bit WAV when
 * the phone has no AAC encoder.
 */
object DemoExporter {
    const val M4A_MIME = "audio/mp4"
    const val WAV_MIME = "audio/wav"
    private const val BIT_RATE = 192_000
    private const val TIMEOUT_US = 10_000L

    /** Interleaved 16-bit [pcm] with [channels] channels to AAC in [out]. False (and no file) if it fails. */
    fun writeM4a(pcm: ShortArray, sampleRate: Int, channels: Int, out: File): Boolean {
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxing = false
        val ok = try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
            muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val info = MediaCodec.BufferInfo()
            var track = -1
            var pos = 0
            var inputDone = false
            var outputDone = false
            var idleLoops = 0
            while (!outputDone) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index)!!
                        buffer.clear()
                        val frames = minOf(buffer.remaining() / (2 * channels), (pcm.size - pos) / channels)
                        val timeUs = (pos / channels).toLong() * 1_000_000L / sampleRate
                        if (frames <= 0) {
                            codec.queueInputBuffer(index, 0, 0, timeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            buffer.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm, pos, frames * channels)
                            codec.queueInputBuffer(index, 0, frames * 2 * channels, timeUs, 0)
                            pos += frames * channels
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxing = true
                    }
                    index >= 0 -> {
                        idleLoops = 0
                        val data: ByteBuffer = codec.getOutputBuffer(index)!!
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (!config && info.size > 0 && muxing) {
                            data.position(info.offset)
                            data.limit(info.offset + info.size)
                            muxer.writeSampleData(track, data, info)
                        }
                        codec.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                    // An encoder that stops answering after the end: give up rather than hang.
                    inputDone && ++idleLoops > 500 -> error("AAC encoder stalled")
                }
            }
            muxing && out.length() > 0
        } catch (e: Exception) {
            false
        } finally {
            runCatching { if (muxing) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
        }
        if (!ok) out.delete()
        return ok
    }

    /** Interleaved 16-bit [pcm] to a plain PCM WAV file. */
    fun writeWav(pcm: ShortArray, sampleRate: Int, channels: Int, out: File): Boolean = try {
        val dataBytes = pcm.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + dataBytes); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(channels.toShort())
            putInt(sampleRate); putInt(sampleRate * channels * 2); putShort((channels * 2).toShort()); putShort(16)
            put("data".toByteArray()); putInt(dataBytes)
        }
        FileOutputStream(out).use { stream ->
            stream.write(header.array())
            val chunk = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
            var pos = 0
            while (pos < pcm.size) {
                chunk.clear()
                val n = minOf(chunk.capacity() / 2, pcm.size - pos)
                chunk.asShortBuffer().put(pcm, pos, n)
                stream.write(chunk.array(), 0, n * 2)
                pos += n
            }
        }
        true
    } catch (e: Exception) {
        out.delete()
        false
    }
}
