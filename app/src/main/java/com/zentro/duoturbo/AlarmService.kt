package com.zentro.duoturbo

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator

class AlarmService : Service() {
    private var player: MediaPlayer? = null
    private var oldVol = -1

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        if (i?.action == "STOP") { stopSelf(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("duo", "Duo Alert", NotificationManager.IMPORTANCE_HIGH).apply {
            setBypassDnd(true); lockscreenVisibility = Notification.VISIBILITY_PUBLIC; setSound(null, null)
        })
        val act = Intent(this, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(this, 0, act, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, "duo")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("DYNAMIC DUO INVITING FOR FREE FIRE!")
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(pi, true).setContentIntent(pi).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(7, n)

        if (player == null) {
            val am = getSystemService(AudioManager::class.java)
            // "Total silence" DND mutes alarms too: relax it to alarms-only
            if (nm.isNotificationPolicyAccessGranted && nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE)
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS)
            oldVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
            player = makePlayer()
            runCatching {
                val v = getSystemService(Vibrator::class.java)
                v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 300), 0))
            }
        }
        runCatching { startActivity(act) } // works directly when overlay permission is granted; otherwise the full-screen intent fires
        return START_NOT_STICKY
    }

    private fun makePlayer(): MediaPlayer? {
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        fun tryPlay(src: MediaPlayer.() -> Unit): MediaPlayer? = runCatching {
            val m = MediaPlayer()
            try { m.setAudioAttributes(attrs); m.src(); m.isLooping = true; m.prepare(); m.start(); m }
            catch (e: Exception) { m.release(); throw e }
        }.getOrNull()
        val custom = Prefs.str(this, "siren_uri")
        if (custom.isNotBlank()) tryPlay { setDataSource(this@AlarmService, Uri.parse(custom)) }?.let { return it }
        val raw = resources.getIdentifier("siren", "raw", packageName)
        if (raw != 0) tryPlay { resources.openRawResourceFd(raw).use { setDataSource(it.fileDescriptor, it.startOffset, it.length) } }?.let { return it }
        return tryPlay { setDataSource(this@AlarmService, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)) }
    }

    override fun onDestroy() {
        runCatching { player?.stop(); player?.release() }
        player = null
        runCatching { getSystemService(Vibrator::class.java).cancel() }
        if (oldVol >= 0) runCatching { getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, oldVol, 0) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
