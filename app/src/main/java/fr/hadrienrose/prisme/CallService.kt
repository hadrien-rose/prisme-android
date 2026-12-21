package fr.hadrienrose.prisme

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * La conversation de vive voix vécue comme un appel : tant que la pastille de la page est là, un service au premier plan
 * (micro + son) garde l'app vivante quand on part ailleurs, et la notification d'appel en cours offre « Raccrocher ».
 * La voix elle-même reste dans la page (MainActivity) : le service ne capte rien, il tient la porte ouverte.
 */
class CallService : Service() {
    companion object {
        private const val CHANNEL = "appel"
        private const val ID = 7
        private const val ACTION_HANG_UP = "fr.hadrienrose.prisme.RACCROCHER"
        /** Posé par MainActivity : raccroche dans la page (le ✕ de la pastille). */
        @Volatile var hangUp: (() -> Unit)? = null

        fun start(ctx: Context) {
            try { ctx.startForegroundService(Intent(ctx, CallService::class.java)) } catch (_: Exception) { }
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, CallService::class.java)) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HANG_UP) {
            hangUp?.invoke()
            stopSelf()
            return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.call_channel), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { setSound(null, null); enableVibration(false) })
        val open = PendingIntent.getActivity(this, 1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val end = PendingIntent.getService(this, 2, Intent(this, CallService::class.java).setAction(ACTION_HANG_UP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(getString(R.string.call_title))
            .setContentText(getString(R.string.call_text))
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_CALL)
            .setUsesChronometer(true)
            .setWhen(System.currentTimeMillis())
        if (Build.VERSION.SDK_INT >= 31) {
            val who = Person.Builder().setName("Prisme").setImportant(true).build()
            b.setStyle(Notification.CallStyle.forOngoingCall(who, end))
        } else {
            b.addAction(Notification.Action.Builder(null, getString(R.string.call_end), end).build())
        }
        val n = b.build()
        try {
            if (Build.VERSION.SDK_INT >= 30)
                startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(ID, n)
        } catch (_: Exception) { stopSelf() }
        return START_NOT_STICKY
    }
}
