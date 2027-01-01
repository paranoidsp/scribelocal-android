package com.scribelocal.app.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class ImportedAudioResult(
    val title: String,
    val wavFile: File,
    val durationMs: Long
)

object AudioImportHelper {

    /**
     * Decodes any Android-supported audio URI (WAV, M4A, MP3, OGG, AAC, FLAC) into a
     * 16 kHz, 16-bit, mono PCM WAV file ready for sherpa-onnx ASR and speaker diarization.
     */
    fun importTo16kMonoWav(
        context: Context,
        uri: Uri,
        destWavFile: File
    ): ImportedAudioResult {
        val displayName = resolveDisplayName(context, uri)
            ?.substringBeforeLast('.')
            ?.ifBlank { null }
            ?: "Imported Audio"

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || inputFormat == null) {
                throw IllegalArgumentException("No audio track found in selected file.")
            }

            extractor.selectTrack(audioTrackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            var srcSampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var srcChannels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            val codec = MediaCodec.createDecoderByType(mime)
            var totalOutBytes = 0L

            try {
                codec.configure(inputFormat, null, null, 0)
                codec.start()

                RandomAccessFile(destWavFile, "rw").use { raf ->
                    raf.setLength(0L)
                    WavFileHelper.writeHeader(raf, 0L)
                    raf.seek(WavFileHelper.HEADER_SIZE.toLong())

                    val bufferInfo = MediaCodec.BufferInfo()
                    var inputDone = false
                    var outputDone = false
                    // Linear resampler state across buffers
                    var resamplePos = 0.0

                    while (!outputDone) {
                        if (!inputDone) {
                            val inIdx = codec.dequeueInputBuffer(10_000)
                            if (inIdx >= 0) {
                                val inBuf = codec.getInputBuffer(inIdx)!!
                                val sampleSize = extractor.readSampleData(inBuf, 0)
                                if (sampleSize < 0) {
                                    codec.queueInputBuffer(
                                        inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                    )
                                    inputDone = true
                                } else {
                                    codec.queueInputBuffer(
                                        inIdx, 0, sampleSize, extractor.sampleTime, 0
                                    )
                                    extractor.advance()
                                }
                            }
                        }

                        val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                        when {
                            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                val outFmt = codec.outputFormat
                                if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                    srcSampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                }
                                if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                    srcChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                }
                            }
                            outIdx >= 0 -> {
                                val outBuf = codec.getOutputBuffer(outIdx)
                                if (outBuf != null && bufferInfo.size > 0) {
                                    outBuf.position(bufferInfo.offset)
                                    outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                    val mono = decodePcm16ToMonoShorts(outBuf, srcChannels)
                                    val (resampled, nextPos) = resampleLinear(
                                        mono,
                                        srcSampleRate,
                                        WavFileHelper.SAMPLE_RATE,
                                        resamplePos
                                    )
                                    resamplePos = nextPos
                                    if (resampled.isNotEmpty()) {
                                        val bytes = shortsToLittleEndianBytes(resampled)
                                        raf.write(bytes)
                                        totalOutBytes += bytes.size
                                    }
                                }
                                codec.releaseOutputBuffer(outIdx, false)
                                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                    outputDone = true
                                }
                            }
                        }
                    }

                    WavFileHelper.writeHeader(raf, totalOutBytes)
                }
            } finally {
                runCatching { codec.stop() }
                runCatching { codec.release() }
            }

            val durationMs = (totalOutBytes * 1000L) / (WavFileHelper.SAMPLE_RATE * 2L)
            return ImportedAudioResult(
                title = displayName,
                wavFile = destWavFile,
                durationMs = durationMs
            )
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun decodePcm16ToMonoShorts(buf: ByteBuffer, channels: Int): ShortArray {
        val dup = buf.slice().order(ByteOrder.LITTLE_ENDIAN)
        val totalShorts = dup.remaining() / 2
        if (channels <= 1) {
            val out = ShortArray(totalShorts)
            for (i in 0 until totalShorts) out[i] = dup.short
            return out
        }
        val frames = totalShorts / channels
        val out = ShortArray(frames)
        for (f in 0 until frames) {
            var sum = 0
            for (c in 0 until channels) {
                sum += dup.short.toInt()
            }
            out[f] = (sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    private fun resampleLinear(
        input: ShortArray,
        srcRate: Int,
        dstRate: Int,
        initialPos: Double
    ): Pair<ShortArray, Double> {
        if (input.isEmpty()) return ShortArray(0) to 0.0
        if (srcRate == dstRate) return input to 0.0

        val step = srcRate.toDouble() / dstRate.toDouble()
        var pos = initialPos
        val estCount = (((input.size - pos) / step).toInt() + 2).coerceAtLeast(0)
        val out = ShortArray(estCount)
        var outIdx = 0
        while (pos < input.size - 1 && outIdx < out.size) {
            val i0 = pos.toInt()
            val frac = pos - i0
            val s0 = input[i0].toDouble()
            val s1 = input[i0 + 1].toDouble()
            val sample = (s0 + (s1 - s0) * frac).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[outIdx++] = sample.toShort()
            pos += step
        }
        val nextPos = (pos - (input.size - 1)).coerceAtLeast(0.0)
        return out.copyOf(outIdx) to nextPos
    }

    private fun shortsToLittleEndianBytes(samples: ShortArray): ByteArray {
        val bytes = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val v = samples[i].toInt()
            bytes[i * 2] = (v and 0xFF).toByte()
            bytes[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        return bytes
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }
}
