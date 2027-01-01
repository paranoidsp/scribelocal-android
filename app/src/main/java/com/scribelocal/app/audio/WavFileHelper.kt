package com.scribelocal.app.audio

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

object WavFileHelper {
    const val SAMPLE_RATE = 16000
    const val CHANNELS = 1
    const val BITS_PER_SAMPLE = 16
    const val HEADER_SIZE = 44

    fun buildHeaderBytes(totalAudioBytes: Long): ByteArray {
        val totalDataLen = totalAudioBytes + 36
        val byteRate = SAMPLE_RATE * CHANNELS * (BITS_PER_SAMPLE / 8)
        val blockAlign = CHANNELS * (BITS_PER_SAMPLE / 8)

        val header = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(totalDataLen.toInt())
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(CHANNELS.toShort())
        header.putInt(SAMPLE_RATE)
        header.putInt(byteRate)
        header.putShort(blockAlign.toShort())
        header.putShort(BITS_PER_SAMPLE.toShort())
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(totalAudioBytes.toInt())
        return header.array()
    }

    fun writeHeader(raf: RandomAccessFile, totalAudioBytes: Long) {
        raf.seek(0)
        raf.write(buildHeaderBytes(totalAudioBytes))
    }

    fun writeHeader(channel: FileChannel, totalAudioBytes: Long) {
        val savedPos = channel.position()
        channel.position(0L)
        val buf = ByteBuffer.wrap(buildHeaderBytes(totalAudioBytes))
        while (buf.hasRemaining()) {
            channel.write(buf)
        }
        channel.position(savedPos.coerceAtLeast(HEADER_SIZE.toLong()))
    }

    fun getTotalSamples(file: File): Long {
        val dataBytes = (file.length() - HEADER_SIZE).coerceAtLeast(0L)
        return dataBytes / 2L
    }

    fun getTotalSamples(context: Context, audioPath: String): Long {
        if (!AudioStorageHelper.isContentUri(audioPath)) {
            return getTotalSamples(File(audioPath))
        }
        val uri = Uri.parse(audioPath)
        val totalBytes = context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            pfd.statSize.takeIf { it >= 0L } ?: FileInputStream(pfd.fileDescriptor).channel.size()
        } ?: 0L
        return ((totalBytes - HEADER_SIZE).coerceAtLeast(0L)) / 2L
    }

    fun existsAndNonEmpty(context: Context, audioPath: String): Boolean {
        return getTotalSamples(context, audioPath) > 0L
    }

    fun streamFloatChunks(
        file: File,
        chunkSamples: Int,
        onChunk: (samples: FloatArray, validLength: Int) -> Unit
    ) {
        FileInputStream(file).use { fis ->
            streamFromInputStream(fis, chunkSamples, onChunk)
        }
    }

    fun streamFloatChunks(
        context: Context,
        audioPath: String,
        chunkSamples: Int,
        onChunk: (samples: FloatArray, validLength: Int) -> Unit
    ) {
        if (!AudioStorageHelper.isContentUri(audioPath)) {
            streamFloatChunks(File(audioPath), chunkSamples, onChunk)
            return
        }
        context.contentResolver.openInputStream(Uri.parse(audioPath))?.use { ins ->
            streamFromInputStream(ins, chunkSamples, onChunk)
        } ?: throw IllegalStateException("Unable to open audio URI: $audioPath")
    }

    private fun streamFromInputStream(
        ins: InputStream,
        chunkSamples: Int,
        onChunk: (samples: FloatArray, validLength: Int) -> Unit
    ) {
        var skipped = 0L
        while (skipped < HEADER_SIZE) {
            val n = ins.skip(HEADER_SIZE - skipped)
            if (n <= 0) break
            skipped += n
        }
        val byteBuf = ByteArray(chunkSamples * 2)
        val floatBuf = FloatArray(chunkSamples)
        while (true) {
            val readBytes = readFullyUpTo(ins, byteBuf)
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

    fun readFloatWindow(file: File, startSample: Long, numSamples: Int): FloatArray {
        val total = getTotalSamples(file)
        if (startSample >= total || numSamples <= 0) return FloatArray(0)
        val count = minOf(numSamples.toLong(), total - startSample).toInt()
        val byteBuf = ByteArray(count * 2)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(HEADER_SIZE + startSample * 2L)
            raf.readFully(byteBuf)
        }
        return bytesToFloats(byteBuf, count)
    }

    fun readFloatWindow(context: Context, audioPath: String, startSample: Long, numSamples: Int): FloatArray {
        if (!AudioStorageHelper.isContentUri(audioPath)) {
            return readFloatWindow(File(audioPath), startSample, numSamples)
        }
        val total = getTotalSamples(context, audioPath)
        if (startSample >= total || numSamples <= 0) return FloatArray(0)
        val count = minOf(numSamples.toLong(), total - startSample).toInt()
        val byteBuf = ByteArray(count * 2)
        context.contentResolver.openFileDescriptor(Uri.parse(audioPath), "r")?.use { pfd ->
            FileInputStream(pfd.fileDescriptor).use { fis ->
                val ch = fis.channel
                ch.position(HEADER_SIZE + startSample * 2L)
                val bb = ByteBuffer.wrap(byteBuf)
                while (bb.hasRemaining()) {
                    val r = ch.read(bb)
                    if (r == -1) break
                }
            }
        } ?: return FloatArray(0)
        return bytesToFloats(byteBuf, count)
    }

    private fun bytesToFloats(byteBuf: ByteArray, count: Int): FloatArray {
        val floats = FloatArray(count)
        for (i in 0 until count) {
            val lo = byteBuf[i * 2].toInt() and 0xFF
            val hi = byteBuf[i * 2 + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort()
            floats[i] = sample / 32768.0f
        }
        return floats
    }

    private fun readFullyUpTo(ins: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = ins.read(buffer, total, buffer.size - total)
            if (read == -1) break
            total += read
        }
        return total
    }
}
