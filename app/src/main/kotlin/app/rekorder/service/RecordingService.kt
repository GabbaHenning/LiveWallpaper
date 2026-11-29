package app.rekorder.service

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
import androidx.core.app.NotificationCompat
import app.rekorder.AppLog
import app.rekorder.MainActivity
import app.rekorder.RecStatus
import app.rekorder.RecordingState
import app.rekorder.Recordings
import app.rekorder.SettingsStore
import app.rekorder.audio.AudioCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Vordergrunddienst für die Aufnahme. Läuft weiter, wenn die App in den Hintergrund geht.
 * Steuert außerdem die Taschenlampe, falls das Blinken aktiviert ist.
 */
class RecordingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var capture: AudioCapture? = null
    private var currentFile: File? = null
    private var torchJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        SettingsStore.init(this)
        when (intent?.action) {
            ACTION_START -> if (capture == null) startRecording() else startForegroundCompat(buildNotification())
            ACTION_PAUSE_RESUME -> togglePause()
            ACTION_STOP -> stopRecording()
        }
        return START_NOT_STICKY
    }

    private fun startRecording() {
        val file = Recordings.newFile(this)
        AppLog.log("REC", "Aufnahme starten: ${file.name}")
        try {
            startForegroundCompat(buildNotification())
            val c = AudioCapture(
                file = file,
                sampleRate = SettingsStore.settings.value.sampleRate,
                onLevel = { RecordingState.updateLevel(it) },
                onElapsed = { RecordingState.updateElapsed(it) },
            )
            c.start()
            capture = c
            currentFile = file
            RecordingState.begin()
            AppLog.log("REC", "Aufnahme läuft")
            startTorchLoop()
        } catch (e: Exception) {
            AppLog.error("REC", "Aufnahme konnte nicht starten", e)
            file.delete()
            capture = null
            currentFile = null
            RecordingState.finish(null)
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun togglePause() {
        val c = capture ?: return
        c.paused = !c.paused
        RecordingState.setPaused(c.paused)
        updateNotification()
    }

    private fun stopRecording() {
        val c = capture
        val file = currentFile
        capture = null
        currentFile = null
        AppLog.log("REC", "Stopp angefordert")
        torchJob?.cancel()
        torchJob = null
        if (c == null) {
            stopForegroundCompat()
            stopSelf()
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                c.stop()
                AppLog.log("REC", "Aufnahme-Thread beendet")
            } catch (e: Exception) {
                AppLog.error("REC", "Fehler beim Beenden der Aufnahme", e)
            }
            Torch.set(this@RecordingService, false)
            RecordingState.finish(file)
            AppLog.log("REC", "Aufnahme gespeichert: ${file?.name}")
            withContext(Dispatchers.Main) {
                stopForegroundCompat()
                stopSelf()
            }
        }
    }

    private fun startTorchLoop() {
        val s = SettingsStore.settings.value
        if (!s.torchBlink) return
        val intervalMs = (s.torchIntervalSec * 1000).toLong().coerceAtLeast(FLASH_MS + 200)
        AppLog.log("TORCH", "Blinken gestartet, Abstand ${intervalMs} ms")
        torchJob = scope.launch {
            try {
                while (isActive) {
                    if (RecordingState.status.value == RecStatus.RECORDING) {
                        Torch.set(this@RecordingService, true)
                        delay(FLASH_MS)
                        Torch.set(this@RecordingService, false)
                        delay(intervalMs - FLASH_MS)
                    } else {
                        delay(250)
                    }
                }
            } finally {
                Torch.set(this@RecordingService, false)
                AppLog.log("TORCH", "Blinken beendet")
            }
        }
    }

    private fun startForegroundCompat(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun stopForegroundCompat() {
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        ensureChannel()
        val status = RecordingState.status.value
        val paused = status == RecStatus.PAUSED

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val pauseIntent = PendingIntent.getService(
            this, 1, intent(this, ACTION_PAUSE_RESUME),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this, 2, intent(this, ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val b = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Rekorder")
            .setContentText(if (paused) "Pausiert" else "Aufnahme läuft")
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, if (paused) "Weiter" else "Pause", pauseIntent)
            .addAction(0, "Stopp", stopIntent)
        if (!paused) {
            b.setUsesChronometer(true)
                .setShowWhen(true)
                .setWhen(System.currentTimeMillis() - RecordingState.elapsedMs.value)
        }
        return b.build()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Aufnahme", NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    override fun onDestroy() {
        val c = capture
        val file = currentFile
        capture = null
        Thread {
            c?.stop()
            RecordingState.finish(file)
        }.start()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "app.rekorder.START"
        const val ACTION_PAUSE_RESUME = "app.rekorder.PAUSE_RESUME"
        const val ACTION_STOP = "app.rekorder.STOP"
        private const val CHANNEL_ID = "recording"
        private const val NOTIF_ID = 1
        private const val FLASH_MS = 150L

        fun intent(context: Context, action: String): Intent =
            Intent(context, RecordingService::class.java).setAction(action)
    }
}
