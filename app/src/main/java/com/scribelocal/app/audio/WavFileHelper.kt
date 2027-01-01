package com.scribelocal.app.audio

import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object WavFileHelper {
    const val SAMPLE_RATE = 16000
    const val CHANNELS = 1
    const val BITS_PER_SAMPLE = 16
    const val HEADER_SIZE = 44

    fun writeHeader(raf: RandomAccessFile, totalAudioBytes: Long) {
        val totalDataLen = totalAudioBytes + 36
        val byteRate = SAMPLE_RATE * CHANNELS * (BITS_PER_SAMPLE / 8)
        val blockAlign = CHANNELS * (BITS_PER_SAMPLE / 8)

        val header = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(totalDataLen.toInt())
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16) // Subchunk1Size for PCM
        header.putShort(1) // AudioFormat = 1 (PCM)
        header.putShort(CHANNELS.toShort())
        header.putInt(SAMPLE_RATE)
        header.putInt(byteRate)
        header.putShort(blockAlign.toShort())
        header.putShort(BITS_PER_SAMPLE.toShort())
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(totalAudioBytes.toInt())

        raf.seek(0)
        raf.write(header.array())
    }

    fun getTotalSamples(file: File): Long {
        val dataBytes = (file.length() - HEADER_SIZE).coerceAtLeast(0L)
        return dataBytes / 2L
    }

    /**
     * Streams a 16-bit PCM mono WAV file in fixed-size float chunks (normalized to [-1, 1])
     * so multi-hour recordings can be processed without allocating the entire waveform in RAM.
     */
    fun streamFloatChunks(
        file: File,
        chunkSamples: Int,
        onChunk: (samples: FloatArray, validLength: Int) -> Unit
    ) {
        FileInputStream(file).use { fis ->
            var skipped = 0L
            while (skipped < HEADER_SIZE) {
                val n = fis.skip(HEADER_SIZE - skipped)
                if (n <= 0) break
                skipped += n
            }
            val byteBuf = ByteArray(chunkSamples * 2)
            val floatBuf = FloatArray(chunkSamples)
            while (true) {
                val readBytes = readFullyUpTo(fis, byteBuf)
                if (readBytes <= 0) break
                val samplesCount = readBytes / 2
                for (i in 0 until samplesCount) {
                    val lo = byteBuf[i * 2].toInt() and 0xFF
                    val hi = byteBuf[i * 2 + 1].toInt()
                    val sample = ((hi shl 8) or lo).toShort()
                    floatBuf[i] = sample / 32768.0f
                }
                onChunk(floatBuf, samplesCount)
            }
        }
    }

    /**
     * Reads a specific sample window [startSample, startSample + numSamples) as normalized floats.
     */
    fun readFloatWindow(file: File, startSample: Long, numSamples: Int): FloatArray {
        val total = getTotalSamples(file)
        if (startSample >= total || numSamples <= 0) return FloatArray(0)
        val count = minOf(numSamples.toLong(), total - startSample).toInt()
        val byteBuf = ByteArray(count * 2)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(HEADER_SIZE + startSample * 2L)
            raf.readFully(byteBuf)
        }
        val floats = FloatArray(count)
        for (i in 0 until count) {
            val lo = byteBuf[i * 2].toInt() and 0xFF
            val hi = byteBuf[i * 2 + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort()
            floats[i] = sample / 32768.0f
        }
        return floats
    }

    private fun readFullyUpTo(fis: FileInputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = fis.read(buffer, total, buffer.size - total)
            if (read == -1) break
            total += read
        }
        return total
    }
}
