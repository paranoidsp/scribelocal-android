package com.scribelocal.app.audio

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AudioStorageHelper {

    fun isContentUri(path: String): Boolean = path.startsWith("content://")

    fun buildRecordingFileName(prefix: String = "ScribeLocal", timestampMs: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(timestampMs))
        val cleanPrefix = prefix.replace(Regex("[^a-zA-Z0-9._ -]"), "_").trim().ifBlank { "ScribeLocal" }
        return "${cleanPrefix}_$stamp.wav"
    }

    /**
     * Creates a new pending WAV file directly in public Recordings/ScribeLocal/ (Android 12+)
     * or Music/ScribeLocal/ (Android 10-11) via MediaStore. No private duplicate is kept.
     * Falls back to app filesDir only on Android 8-9 (API 26-28).
     */
    fun createRecordingTarget(context: Context, displayFileName: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val baseDir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Environment.DIRECTORY_RECORDINGS
            } else {
                Environment.DIRECTORY_MUSIC
            }
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, displayFileName)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "$baseDir/ScribeLocal")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                values
            )
            if (uri != null) return uri.toString()
        }

        val dir = File(context.filesDir, "recordings").apply { mkdirs() }
        return File(dir, displayFileName).absolutePath
    }

    /**
     * Marks a pending MediaStore recording as published so it immediately appears
     * in Android's Files app under Recordings/ScribeLocal/.
     */
    fun finalizePendingRecording(context: Context, audioPath: String, durationMs: Long) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isContentUri(audioPath)) {
            val uri = Uri.parse(audioPath)
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.IS_PENDING, 0)
                if (durationMs > 0L) {
                    put(MediaStore.Audio.Media.DURATION, durationMs)
                }
            }
            runCatching { context.contentResolver.update(uri, values, null, null) }
        }
    }

    fun deleteAudio(context: Context, audioPath: String) {
        if (isContentUri(audioPath)) {
            runCatching { context.contentResolver.delete(Uri.parse(audioPath), null, null) }
        } else {
            runCatching { File(audioPath).delete() }
        }
    }

    fun getShareableAudioUri(context: Context, audioPath: String): Uri? {
        return if (isContentUri(audioPath)) {
            Uri.parse(audioPath)
        } else {
            val file = File(audioPath)
            if (!file.exists()) return null
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }
    }
}
