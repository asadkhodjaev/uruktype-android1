package uz.stenogramma

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

object Notify {
    fun build(c: Context, text: String, stop: Intent): Notification {
        val manager = c.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("work", "Запись и расшифровка", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stopAction = PendingIntent.getService(c, 1, stop, PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(c, "work")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Стенограмма")
            .setContentText(text)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Остановить", stopAction).build())
            .setOngoing(true)
            .build()
    }
}
