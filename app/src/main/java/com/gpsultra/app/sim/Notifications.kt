package com.gpsultra.app.sim

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.gpsultra.app.R
import com.gpsultra.app.ui.MainActivity

object Notifications {
    const val CHANNEL = "simulation"

    fun createChannel(ctx: Context) {
        val ch = NotificationChannel(CHANNEL, "Simulación de ubicación", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Muestra que la ubicación simulada está activa"
            setShowBadge(false)
        }
        ctx.getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
    }

    private fun serviceIntent(ctx: Context, action: String, code: Int): PendingIntent =
        PendingIntent.getService(
            ctx, code,
            Intent(ctx, SimulationService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    fun build(ctx: Context, title: String, text: String, paused: Boolean, canPause: Boolean): Notification {
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (canPause) {
            if (paused) {
                b.addAction(R.drawable.ic_play, "Reanudar", serviceIntent(ctx, SimulationService.ACTION_RESUME, 2))
            } else {
                b.addAction(R.drawable.ic_pause, "Pausar", serviceIntent(ctx, SimulationService.ACTION_PAUSE, 1))
            }
        }
        b.addAction(R.drawable.ic_stop, "Detener", serviceIntent(ctx, SimulationService.ACTION_STOP, 3))
        return b.build()
    }
}
