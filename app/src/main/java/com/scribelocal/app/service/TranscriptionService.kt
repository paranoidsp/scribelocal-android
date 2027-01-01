package com.scribelocal.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.scribelocal.app.MainActivity
import com.scribelocal.app.R
import com.scribelocal.app.ScribeLocalApp
import com.scribelocal.app.asr.LocalTranscriptionEngine
import com.scribelocal.app.asr.TranscriptionYieldedException
import com.scribelocal.app.audio.RecordingPhase
import com.scribelocal.app.audio.RecordingStateHolder
import com.scribelocal.app.data.db.MeetingStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

class TranscriptionService : Service() {

    private data class TranscriptionJobRequest(
        val meetingId: String,
        val overrideModelId: String?,
        val overrideLanguage: String?,
        val overrideExpectedSpeakers: Int? = null
    )

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = ConcurrentLinkedQueue<TranscriptionJobRequest>()
    private val isProcessing = AtomicBoolean(false)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val meetingId = intent?.getStringExtra(EXTRA_MEETING_ID)
        if (meetingId != null) {
            val overrideModel = intent.getStringExtra(EXTRA_MODEL_ID)
            val overrideLang = intent.getStringExtra(EXTRA_LANGUAGE)
            val rawSpeakers = intent.getIntExtra(EXTRA_EXPECTED_SPEAKERS, -1)
            val overrideSpeakers = if (rawSpeakers >= 0) rawSpeakers else null
            queue.add(TranscriptionJobRequest(meetingId, overrideModel, overrideLang, overrideSpeakers))
            promoteToForeground("Preparing local transcription…", 0)
            processNext()
        }
        return START_NOT_STICKY
    }

    private fun promoteToForeground(stage: String, progress: Int) {
        val notification = buildNotification(stage, progress)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun processNext() {
        if (!isProcessing.compareAndSet(false, true)) return

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ScribeLocal::TranscriptionWakeLock")
            .apply { acquire(2 * 60 * 60 * 1000L) }

        serviceScope.launch {
            val app = application as ScribeLocalApp
            val dao = app.database.meetingDao()
            val engine = LocalTranscriptionEngine(applicationContext, app.modelManager)

            try {
                while (true) {
                    val req = queue.poll() ?: break
                    val meeting = dao.getMeeting(req.meetingId) ?: continue
                    val settings = app.settingsRepository.getSettings()

                    // Priority rule: live recording ALWAYS takes priority over background polish.
                    // Wait until live recording finishes, then kick into full speed during gaps.
                    if (RecordingStateHolder.state.value.phase != RecordingPhase.IDLE) {
                        val hasExistingRun = meeting.activeRunId != null
                        updateNotification("Queued • waiting for live recording to finish…", 0)
                        if (!hasExistingRun) {
                            dao.updateProgress(
                                meetingId = req.meetingId,
                                status = MeetingStatus.RECORDED,
                                progressPercent = 0,
                                stage = "Queued (waiting for live recording…)"
                            )
                        }
                        RecordingStateHolder.state.first { it.phase == RecordingPhase.IDLE }
                    }

                    dao.updateProgress(
                        meetingId = req.meetingId,
                        status = MeetingStatus.TRANSCRIBING,
                        progressPercent = 2,
                        stage = "Starting…"
                    )

                    try {
                        val output = engine.transcribeAndDiarize(
                            meetingId = req.meetingId,
                            audioPath = meeting.audioPath,
                            settings = settings,
                            overrideModelId = req.overrideModelId,
                            overrideLanguage = req.overrideLanguage,
                            overrideExpectedSpeakers = req.overrideExpectedSpeakers,
                            shouldYield = { RecordingStateHolder.state.value.phase != RecordingPhase.IDLE }
                        ) { percent, stage ->
                            updateNotification(stage, percent)
                            dao.updateProgress(
                                meetingId = req.meetingId,
                                status = MeetingStatus.TRANSCRIBING,
                                progressPercent = percent,
                                stage = stage
                            )
                        }

                        val snippet = output.segments
                            .take(2)
                            .joinToString(" ") { it.text }
                            .take(180)

                        dao.saveNewTranscriptRun(
                            meetingId = req.meetingId,
                            run = output.run,
                            segments = output.segments,
                            snippet = snippet
                        )
                    } catch (_: TranscriptionYieldedException) {
                        // A new live meeting started! Free RAM immediately and resume after it finishes.
                        val current = dao.getMeeting(req.meetingId)
                        val restoreStatus = if (current?.activeRunId != null) {
                            MeetingStatus.COMPLETED
                        } else {
                            MeetingStatus.RECORDED
                        }
                        dao.updateProgress(
                            meetingId = req.meetingId,
                            status = restoreStatus,
                            progressPercent = 0,
                            stage = "Paused while recording next meeting…"
                        )
                        queue.add(req)
                        updateNotification("Paused • yielding CPU/RAM to live recording…", 0)
                        RecordingStateHolder.state.first { it.phase == RecordingPhase.IDLE }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        dao.updateProgress(
                            meetingId = req.meetingId,
                            status = MeetingStatus.FAILED,
                            progressPercent = 0,
                            stage = "Failed",
                            error = e.message ?: "Transcription failed (${e::class.simpleName})"
                        )
                    }
                }
            } finally {
                isProcessing.set(false)
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    override fun onDestroy() {
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) runCatching { it.release() } }
        wakeLock = null
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Offline Transcription",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows progress while ScribeLocal transcribes and diarizes a meeting on-device."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun updateNotification(stage: String, progress: Int) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(stage, progress))
    }

    private fun buildNotification(stage: String, progress: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ScribeLocal • Transcribing Locally")
            .setContentText(stage)
            .setSmallIcon(R.drawable.ic_mic_notification)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress.coerceIn(0, 100), progress == 0)
            .setContentIntent(openIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "scribelocal_transcription_channel"
        private const val NOTIFICATION_ID = 1002

        private const val EXTRA_MEETING_ID = "meeting_id"
        private const val EXTRA_MODEL_ID = "model_id"
        private const val EXTRA_LANGUAGE = "language"
        private const val EXTRA_EXPECTED_SPEAKERS = "expected_speakers"

        fun start(
            context: Context,
            meetingId: String,
            overrideModelId: String? = null,
            overrideLanguage: String? = null,
            overrideExpectedSpeakers: Int? = null
        ) {
            val intent = Intent(context, TranscriptionService::class.java).apply {
                putExtra(EXTRA_MEETING_ID, meetingId)
                if (overrideModelId != null) putExtra(EXTRA_MODEL_ID, overrideModelId)
                if (overrideLanguage != null) putExtra(EXTRA_LANGUAGE, overrideLanguage)
                if (overrideExpectedSpeakers != null) putExtra(EXTRA_EXPECTED_SPEAKERS, overrideExpectedSpeakers)
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
