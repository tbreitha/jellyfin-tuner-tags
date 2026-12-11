package org.jellyfin.mobile.tt.auto

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.jellyfin.mobile.R
import timber.log.Timber

/**
 * Tuner-Tags: Medien-Vordergrunddienst, solange YouTube oder Prime Video (Webseite) im Auto läuft.
 * Android 16+ lehnt Audiofokus-Anfragen von Apps ohne sichtbares Fenster oder Vordergrunddienst ab
 * („AudioHardening … ignored“). Der eigene Player spielt dann trotzdem; Chromium in der WebView hält das Video
 * aber sofort wieder an. Mit laufendem Dienst bekommt die Seite den Fokus und spielt durch.
 */
class TtWebAudioService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(NotificationChannel(CHANNEL, "Watchify im Auto", NotificationManager.IMPORTANCE_LOW))
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Watchify"
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText("Läuft in Android Auto")
            .setOngoing(true)
            .setSilent(true)
            .build()
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        }.onFailure {
            Timber.w(it, "Vordergrunddienst für die Webseite nicht möglich")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "tt_web_audio"
        private const val NOTIFICATION_ID = 7310
        private const val EXTRA_TITLE = "title"

        fun start(context: Context, title: String) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, TtWebAudioService::class.java).putExtra(EXTRA_TITLE, title))
            }.onFailure { Timber.w(it, "Vordergrunddienst nicht gestartet") }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, TtWebAudioService::class.java)) }
        }
    }
}
