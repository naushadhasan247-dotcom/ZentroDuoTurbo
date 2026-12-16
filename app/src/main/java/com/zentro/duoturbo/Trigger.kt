package com.zentro.duoturbo

import android.app.*
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/** One entry point for every trigger (FCM, SMS, Free Fire notification, test). */
object Trigger {
    fun ring(c: Context) {
        try {
            ContextCompat.startForegroundService(c, Intent(c, AlarmService::class.java))
        } catch (e: Exception) {
            fallback(c) // background FGS start blocked -> full-screen intent wakes the alarm screen, which starts the siren itself
        }
    }

    private fun fallback(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("duo_fs", "Duo Alert (wake)", NotificationManager.IMPORTANCE_HIGH).apply {
            setBypassDnd(true); lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        })
        val i = Intent(c, AlarmActivity::class.java).putExtra("ensure", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(c, 1, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(9, Notification.Builder(c, "duo_fs").setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("DYNAMIC DUO INVITING FOR FREE FIRE!").setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(pi, true).setContentIntent(pi).setAutoCancel(true).build())
    }
}
