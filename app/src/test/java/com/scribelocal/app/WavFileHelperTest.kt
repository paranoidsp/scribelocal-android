package com.scribelocal.app

import com.scribelocal.app.audio.WavFileHelper
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavFileHelperTest {

    @Test
    fun writeAndReadFloatWindowRoundTrip() {
        val temp = File.createTempFile("test_audio", ".wav")
        try {
            val sampleCount = 1600 // 0.1s at 16kHz
            val pcm = ByteBuffer.allocate(sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until sampleCount) {
                val value = if (i % 2 == 0) 16384.toShort() else (-16384).toShort()
                pcm.putShort(value)
            }

            RandomAccessFile(temp, "rw").use { raf ->
                WavFileHelper.writeHeader(raf, pcm.array().size.toLong())
                raf.seek(WavFileHelper.HEADER_SIZE.toLong())
                raf.write(pcm.array())
            }

            assertEquals(sampleCount.toLong(), WavFileHelper.getTotalSamples(temp))

            val window = WavFileHelper.readFloatWindow(temp, 100L, 4)
            assertEquals(4, window.size)
            assertEquals(0.5f, window[0], 0.001f)
            assertEquals(-0.5f, window[1], 0.001f)

            var streamedCount = 0
            WavFileHelper.streamFloatChunks(temp, 512) { _, validLen ->
                streamedCount += validLen
            }
            assertEquals(sampleCount, streamedCount)
        } finally {
            temp.delete()
        }
    }
}
