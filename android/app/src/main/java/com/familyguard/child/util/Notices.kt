package com.familyguard.child.util

import android.app.*
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import com.familyguard.child.ui.MainActivity

object Notices {
    const val SERVICE = 21
    const val VPN = 22

    fun build(c: Context, text: String, ongoing: Boolean = true): Notification {
        val id = if (ongoing) "supervision" else "parent_messages"
        val manager = c.getSystemService(NotificationManager::class.java)!!
        manager.createNotificationChannel(
            NotificationChannel(
                id,
                if (ongoing) "Family supervision" else "Parent messages",
                if (ongoing) NotificationManager.IMPORTANCE_LOW
                else NotificationManager.IMPORTANCE_HIGH,
            )
        )
        val pi =
            PendingIntent.getActivity(
                c,
                0,
                Intent(c, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        return Notification.Builder(c, id)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("FamilyGuard")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(ongoing)
            .setContentIntent(pi)
            .build()
    }

    fun allowed(c: Context): Boolean {
        val nm = c.getSystemService(NotificationManager::class.java)!!
        return NotificationManagerCompat.from(c).areNotificationsEnabled() &&
            nm.getNotificationChannel("supervision")?.importance !=
                NotificationManager.IMPORTANCE_NONE
    }
}
