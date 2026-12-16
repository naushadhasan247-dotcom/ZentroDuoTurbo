package com.zentro.duoturbo

import android.app.Notification
import android.content.ComponentName
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Trigger 1: watches Free Fire India / MAX / Normal (+ any extra apps you add) and rings the Duo alarm. */
class FreeFireListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!Prefs.bool(this, "ffl", true) || sbn.isOngoing) return
        val pkg = sbn.packageName
        val isFF = pkg in Prefs.FF_PKGS
        if (!isFF && pkg !in Prefs.str(this, "watch_pkgs").split(",").filter { it.isNotBlank() }) return

        val e = sbn.notification.extras
        val text = listOfNotNull(e.getCharSequence(Notification.EXTRA_TITLE), e.getCharSequence(Notification.EXTRA_TEXT),
            e.getCharSequence(Notification.EXTRA_BIG_TEXT)).joinToString(" — ").trim()
        if (text.isEmpty()) return

        // learning log: last 6 notifications from watched apps, so you can tune keywords
        val stamp = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        val log = (listOf("$stamp  ${pkg.substringAfterLast('.')}: $text") +
            Prefs.str(this, "ff_log").split("\u001e").filter { it.isNotBlank() }).take(6)
        Prefs.put(this, "ff_log", log.joinToString("\u001e"))

        val kws = Prefs.str(this, "ff_kw", Prefs.FF_KW).split(",").map { it.trim() }.filter { it.isNotEmpty() }
        // "ANY notification" applies to Free Fire apps only; extra apps always need a keyword match
        val hit = (isFF && Prefs.bool(this, "ff_any", false)) || kws.any { text.contains(it, ignoreCase = true) }
        if (!hit) return

        val now = System.currentTimeMillis()
        if (now - Prefs.long(this, "ff_last", 0L) < 60_000) return // one alarm per minute max
        Prefs.put(this, "ff_last", now)
        Trigger.ring(this)
    }

    private val h = android.os.Handler(android.os.Looper.getMainLooper())
    private val beat = object : Runnable {
        override fun run() {
            if (Prefs.bool(this@FreeFireListener, "share", false)) runCatching { publishStatus(this@FreeFireListener) }
            h.postDelayed(this, 60_000)
        }
    }
    override fun onListenerConnected() { h.removeCallbacks(beat); h.post(beat) }

    override fun onListenerDisconnected() {
        h.removeCallbacks(beat)
        if (Build.VERSION.SDK_INT >= 24) requestRebind(ComponentName(this, FreeFireListener::class.java))
    }
}
