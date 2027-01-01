package com.scribelocal.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.scribelocal.app.MainActivity
import com.scribelocal.app.R
import com.scribelocal.app.ScribeLocalApp
import com.scribelocal.app.audio.RecordingPhase
import com.scribelocal.app.audio.RecordingStateHolder
import com.scribelocal.app.audio.RecordingUiState
import com.scribelocal.app.audio.WavFileHelper
import com.scribelocal.app.data.db.MeetingEntity
import com.scribelocal.app.data.db.MeetingStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class RecordingService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var recordingJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val isPaused = AtomicBoolean(false)
    private val isStopping = AtomicBoolean(false)

    private var currentMeetingId: String? = null
    private var currentAudioFile: File? = null
    private var createdAtMs: Long = 0L
    private var recordedBytes: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording()
            ACTION_PAUSE -> {
                isPaused.set(true)
                updateNotification("Recording paused")
                RecordingStateHolder.update(
                    RecordingStateHolder.state.value.copy(
                        phase = RecordingPhase.PAUSED,
                        amplitude = 0f
                    )
                )
            }
            ACTION_RESUME -> {
                isPaused.set(false)
                updateNotification("Recording meeting…")
                RecordingStateHolder.update(
                    RecordingStateHolder.state.value.copy(phase = RecordingPhase.RECORDING)
                )
            }
            ACTION_STOP -> stopRecordingAndSave()
        }
        return START_NOT_STICKY
    }

    private fun startRecording() {
        if (recordingJob?.isActive == true) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            stopSelf()
            return
        }

        val notification = buildNotification("Recording meeting • 00:00", paused = false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ScribeLocal::RecordingWakeLock")
            .apply { acquire(6 * 60 * 60 * 1000L) } // Up to 6-hour safety timeout

        val meetingId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val recordingsDir = File(filesDir, "recordings").apply { mkdirs() }
        val audioFile = File(recordingsDir, "$meetingId.wav")

        currentMeetingId = meetingId
        currentAudioFile = audioFile
        createdAtMs = now
        recordedBytes = 0L
        isPaused.set(false)
        isStopping.set(false)

        val defaultTitle = "Meeting " + SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(now))
        val app = application as ScribeLocalApp

        serviceScope.launch {
            app.database.meetingDao().upsertMeeting(
                MeetingEntity(
                    id = meetingId,
                    title = defaultTitle,
                    createdAtMs = now,
                    durationMs = 0L,
                    audioPath = audioFile.absolutePath,
                    status = MeetingStatus.RECORDING
                )
            )
        }

        RecordingStateHolder.update(
            RecordingUiState(
                phase = RecordingPhase.RECORDING,
                meetingId = meetingId,
                elapsedMs = 0L,
                amplitude = 0f
            )
        )

        recordingJob = serviceScope.launch {
            val minBuf = AudioRecord.getMinBufferSize(
                WavFileHelper.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val audioRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                WavFileHelper.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )

            RandomAccessFile(audioFile, "rw").use { raf ->
                WavFileHelper.writeHeader(raf, 0L)
                raf.seek(WavFileHelper.HEADER_SIZE.toLong())

                val buffer = ByteArray(minBuf)
                audioRecord.startRecording()

                var lastUiUpdate = 0L
                var lastHeaderSync = 0L
                var lastNotifUpdate = 0L

                try {
                    while (isActive && !isStopping.get()) {
                        if (isPaused.get()) {
                            delay(100)
                            continue
                        }
                        val read = audioRecord.read(buffer, 0, buffer.size)
                        if (read > 0) {
                            raf.write(buffer, 0, read)
                            recordedBytes += read

                            val elapsedMs = (recordedBytes * 1000L) / (WavFileHelper.SAMPLE_RATE * 2L)
                            val nowMs = System.currentTimeMillis()

                            if (nowMs - lastUiUpdate >= 80) {
                                lastUiUpdate = nowMs
                                val amp = computeRmsAmplitude(buffer, read)
                                RecordingStateHolder.update(
                                    RecordingUiState(
                                        phase = RecordingPhase.RECORDING,
                                        meetingId = meetingId,
                                        elapsedMs = elapsedMs,
                                        amplitude = amp
                                    )
                                )
                            }

                            if (nowMs - lastNotifUpdate >= 1000) {
                                lastNotifUpdate = nowMs
                                updateNotification("Recording meeting • ${formatDuration(elapsedMs)}")
                            }

                            // Periodically flush WAV header every 10s so crashes never lose audio
                            if (nowMs - lastHeaderSync >= 10_000) {
                                lastHeaderSync = nowMs
                                val pos = raf.filePointer
                                WavFileHelper.writeHeader(raf, recordedBytes)
                                raf.seek(pos)
                            }
                        }
                    }
                } finally {
                    runCatching { audioRecord.stop() }
                    runCatching { audioRecord.release() }
                    WavFileHelper.writeHeader(raf, recordedBytes)
                }
            }
        }
    }

    private fun stopRecordingAndSave() {
        if (isStopping.getAndSet(true)) return
        val meetingId = currentMeetingId
        val app = application as ScribeLocalApp

        serviceScope.launch {
            recordingJob?.join()
            val durationMs = (recordedBytes * 1000L) / (WavFileHelper.SAMPLE_RATE * 2L)

            if (meetingId != null) {
                val existing = app.database.meetingDao().getMeeting(meetingId)
                if (existing != null) {
                    app.database.meetingDao().upsertMeeting(
                        existing.copy(
                            durationMs = durationMs,
                            status = MeetingStatus.RECORDED
                        )
                    )
                }

                val settings = app.settingsRepository.getSettings()
                val activeModelReady = app.modelManager.isInstalled(settings.activeAsrModelId)
                if (settings.autoTranscribeAfterRecording && activeModelReady && durationMs >= 1000L) {
                    TranscriptionService.start(applicationContext, meetingId)
                }
            }

            RecordingStateHolder.reset()
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) runCatching { it.release() }
        }
        wakeLock = null
    }

    private fun computeRmsAmplitude(pcmBytes: ByteArray, length: Int): Float {
        if (length < 2) return 0f
        var sumSq = 0.0
        val samples = length / 2
        for (i in 0 until samples) {
            val lo = pcmBytes[i * 2].toInt() and 0xFF
            val hi = pcmBytes[i * 2 + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
            sumSq += sample * sample
        }
        val rms = sqrt(sumSq / samples)
        return (rms * 4.0).toFloat().coerceIn(0f, 1f)
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Meeting Recording",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows an ongoing banner while ScribeLocal is recording a meeting."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun updateNotification(contentText: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(contentText, isPaused.get()))
    }

    private fun buildNotification(contentText: String, paused: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleAction = if (paused) {
            val resumePi = PendingIntent.getService(
                this,
                1,
                Intent(this, RecordingService::class.java).apply { action = ACTION_RESUME },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            NotificationCompat.Action(0, "Resume", resumePi)
        } else {
            val pausePi = PendingIntent.getService(
                this,
                1,
                Intent(this, RecordingService::class.java).apply { action = ACTION_PAUSE },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            NotificationCompat.Action(0, "Pause", pausePi)
        }

        val stopPi = PendingIntent.getService(
            this,
            2,
            Intent(this, RecordingService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ScribeLocal • In-Person Meeting")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_mic_notification)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openIntent)
            .addAction(toggleAction)
            .addAction(0, "Stop", stopPi)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "scribelocal_recording_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.scribelocal.app.action.START_RECORDING"
        const val ACTION_PAUSE = "com.scribelocal.app.action.PAUSE_RECORDING"
        const val ACTION_RESUME = "com.scribelocal.app.action.RESUME_RECORDING"
        const val ACTION_STOP = "com.scribelocal.app.action.STOP_RECORDING"

        fun start(context: Context) {
            val intent = Intent(context, RecordingService::class.java).apply { action = ACTION_START }
            ContextCompat.startForegroundService(context, intent)
        }

        fun pause(context: Context) {
            context.startService(Intent(context, RecordingService::class.java).apply { action = ACTION_PAUSE })
        }

        fun resume(context: Context) {
            context.startService(Intent(context, RecordingService::class.java).apply { action = ACTION_RESUME })
        }

        fun stop(context: Context) {
            context.startService(Intent(context, RecordingService::class.java).apply { action = ACTION_STOP })
        }

        fun formatDuration(ms: Long): String {
            val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
            val hours = totalSeconds / 3600
            val minutes = (totalSeconds % 3600) / 60
            val seconds = totalSeconds % 60
            return if (hours > 0) {
                String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format(Locale.US, "%02d:%02d", minutes, seconds)
            }
        }
    }
}
