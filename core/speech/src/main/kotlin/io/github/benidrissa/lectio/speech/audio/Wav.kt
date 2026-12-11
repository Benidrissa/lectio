package io.github.benidrissa.lectio.speech.audio

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/** What the header of a WAV file says. [dataOffset] and [dataLength] locate the samples in the file. */
internal data class WavInfo(
    val formatTag: Int,
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int,
    val dataOffset: Long,
    val dataLength: Long,
) {
    val frameBytes: Int get() = channels * (bitsPerSample / 8)

    val durationMs: Long
        get() = if (sampleRate <= 0 || frameBytes <= 0) 0L else dataLength * 1000L / (sampleRate.toLong() * frameBytes)
}

/** Samples read from a WAV file, first channel only. */
internal class WavSamples(val samples: FloatArray, val sampleRate: Int)

/** Reads and writes the little WAV files that the voices produce and the player plays. Plain Java I/O, no Android. */
internal object Wav {
    private const val HEADER_BYTES = 44
    private const val FORMAT_PCM = 1
    private const val FORMAT_EXTENSIBLE = 0xFFFE

    fun parse(file: File): WavInfo? =
        try {
            RandomAccessFile(file, "r").use { parse(it, it.length()) }
        } catch (_: IOException) {
            null
        }

    fun durationMs(file: File): Long? = parse(file)?.durationMs

    private const val FORMAT_FLOAT = 3

    /** Above this, a file is not a voice clip: it is refused rather than read into memory. */
    private const val MAX_SAMPLE_BYTES = 32L * 1024 * 1024

    /**
     * The samples of a WAV file as floats in [-1, 1], with its rate: 16-bit PCM or 32-bit float (the clips of the Pocket voices are
     * float), first channel only. Null for any other format, a damaged file, or one larger than [MAX_SAMPLE_BYTES].
     */
    fun readSamples(file: File): WavSamples? {
        val info = parse(file) ?: return null
        val pcm16 = info.bitsPerSample == 16 && (info.formatTag == FORMAT_PCM || info.formatTag == FORMAT_EXTENSIBLE)
        val float32 = info.bitsPerSample == 32 && (info.formatTag == FORMAT_FLOAT || info.formatTag == FORMAT_EXTENSIBLE)
        if (!pcm16 && !float32) return null
        if (info.channels <= 0 || info.sampleRate <= 0 || info.dataLength > MAX_SAMPLE_BYTES) return null
        val frames = (info.dataLength / info.frameBytes).toInt()
        if (frames <= 0) return null
        val bytes = ByteArray(frames * info.frameBytes)
        try {
            RandomAccessFile(file, "r").use {
                it.seek(info.dataOffset)
                it.readFully(bytes)
            }
        } catch (_: IOException) {
            return null
        }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val samples =
            FloatArray(frames) { i ->
                val at = i * info.frameBytes
                if (pcm16) buffer.getShort(at) / 32768f else buffer.getFloat(at).coerceIn(-1f, 1f)
            }
        return WavSamples(samples, info.sampleRate)
    }

    private fun u16(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    private fun u32(b: ByteArray, at: Int): Long = u16(b, at).toLong() or (u16(b, at + 2).toLong() shl 16)

    private fun parse(raf: RandomAccessFile, length: Long): WavInfo? {
        if (length < 12) return null
        val head = ByteArray(12)
        raf.readFully(head)
        if (String(head, 0, 4, StandardCharsets.US_ASCII) != "RIFF" || String(head, 8, 4, StandardCharsets.US_ASCII) != "WAVE") return null
        var pos = 12L
        var fmt: ByteArray? = null
        val chunk = ByteArray(8)
        while (pos + 8 <= length) {
            raf.seek(pos)
            raf.readFully(chunk)
            val id = String(chunk, 0, 4, StandardCharsets.US_ASCII)
            val size = u32(chunk, 4)
            val body = pos + 8
            if (id == "fmt ") {
                if (size < 16 || body + 16 > length) return null
                val b = ByteArray(16)
                raf.seek(body)
                raf.readFully(b)
                fmt = b
            } else if (id == "data") {
                val f = fmt ?: return null
                // A header that was never patched (streamed output) says 0 or 0xFFFFFFFF: the data then runs to the end of the file.
                val unpatched = size == 0xFFFFFFFFL || (size == 0L && length > body) || body + size > length
                val dataLength = if (unpatched) length - body else size
                return WavInfo(u16(f, 0), u32(f, 4).toInt(), u16(f, 2), u16(f, 14), body, dataLength)
            }
            pos = body + size + (size and 1L)
        }
        return null
    }

    private fun header(dataBytes: Long, sampleRate: Int, channels: Int): ByteArray {
        val b = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray(StandardCharsets.US_ASCII)).putInt((36 + dataBytes).toInt())
        b.put("WAVE".toByteArray(StandardCharsets.US_ASCII)).put("fmt ".toByteArray(StandardCharsets.US_ASCII))
        b.putInt(16).putShort(FORMAT_PCM.toShort()).putShort(channels.toShort()).putInt(sampleRate)
        b.putInt(sampleRate * channels * 2).putShort((channels * 2).toShort()).putShort(16)
        b.put("data".toByteArray(StandardCharsets.US_ASCII)).putInt(dataBytes.toInt())
        return b.array()
    }

    /** Writes 16-bit mono PCM from floats in -1..1, then [trailingSilenceMs] of silence. */
    fun writePcm16(file: File, samples: FloatArray, sampleRate: Int, trailingSilenceMs: Int = 0) {
        val pcm = ShortArray(samples.size)
        for (i in samples.indices) {
            val c = samples[i].coerceIn(-1f, 1f)
            pcm[i] = Math.round(c * 32767f).toShort()
        }
        writePcm16(file, pcm, sampleRate, trailingSilenceMs)
    }

    fun writePcm16(file: File, pcm: ShortArray, sampleRate: Int, trailingSilenceMs: Int = 0) {
        val silence = silenceFrames(sampleRate, trailingSilenceMs)
        val total = pcm.size + silence
        val data = ByteBuffer.allocate(total * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in pcm) data.putShort(s)
        file.parentFile?.mkdirs()
        FileOutputStream(file).use {
            it.write(header(total * 2L, sampleRate, 1))
            it.write(data.array(), 0, pcm.size * 2)
            writeZeros(it, silence * 2L)
        }
    }

    private fun silenceFrames(sampleRate: Int, ms: Int): Int = if (ms <= 0) 0 else (sampleRate.toLong() * ms / 1000L).toInt()

    private fun writeZeros(out: java.io.OutputStream, count: Long) {
        val zeros = ByteArray(8192)
        var left = count
        while (left > 0) {
            val n = minOf(left, zeros.size.toLong()).toInt()
            out.write(zeros, 0, n)
            left -= n
        }
    }

    /**
     * Adds [ms] of silence at the end of a 16-bit WAV file and fixes its header. Returns false (file untouched) when the file is
     * not one this can extend safely: another sample format, or chunks after the samples.
     */
    fun appendSilence(file: File, ms: Int): Boolean {
        if (ms <= 0) return true
        val info = parse(file) ?: return false
        val length = file.length()
        if (info.bitsPerSample != 16 || info.dataOffset + info.dataLength != length) return false
        if (info.formatTag != FORMAT_PCM && info.formatTag != FORMAT_EXTENSIBLE) return false
        val extra = silenceFrames(info.sampleRate, ms).toLong() * info.frameBytes
        return try {
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(length)
                val zeros = ByteArray(8192)
                var left = extra
                while (left > 0) {
                    val n = minOf(left, zeros.size.toLong()).toInt()
                    raf.write(zeros, 0, n)
                    left -= n
                }
                val b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                raf.seek(4)
                raf.write(b.putInt((length + extra - 8).toInt()).array())
                b.clear()
                raf.seek(info.dataOffset - 4)
                raf.write(b.putInt((info.dataLength + extra).toInt()).array())
            }
            true
        } catch (_: IOException) {
            false
        }
    }

    /** Joins WAV files of one format into [target]. Returns false when they differ in format or one cannot be read. */
    fun concatenate(parts: List<File>, target: File): Boolean {
        if (parts.isEmpty()) return false
        val infos = parts.map { parse(it) ?: return false }
        val first = infos.first()
        if (infos.any { it.sampleRate != first.sampleRate || it.channels != first.channels || it.bitsPerSample != first.bitsPerSample }) return false
        if (first.bitsPerSample != 16) return false
        val total = infos.sumOf { it.dataLength }
        return try {
            target.parentFile?.mkdirs()
            FileOutputStream(target).use { out ->
                out.write(header(total, first.sampleRate, first.channels))
                val buffer = ByteArray(16 * 1024)
                for ((file, info) in parts.zip(infos)) {
                    FileInputStream(file).use { input ->
                        input.skipFully(info.dataOffset)
                        var left = info.dataLength
                        while (left > 0) {
                            val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            left -= n
                        }
                    }
                }
            }
            true
        } catch (_: IOException) {
            false
        }
    }

    private fun FileInputStream.skipFully(count: Long) {
        var left = count
        while (left > 0) {
            val skipped = skip(left)
            if (skipped <= 0) throw IOException("cannot skip")
            left -= skipped
        }
    }
}
