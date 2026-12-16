package com.zentro.duoturbo

import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.abs
import kotlin.math.roundToInt

object Booster {
    fun batteryTemp(c: Context): Float =
        (c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f

    fun freeRamMb(c: Context): Long {
        val mi = ActivityManager.MemoryInfo()
        c.getSystemService(ActivityManager::class.java).getMemoryInfo(mi)
        return mi.availMem / 1048576
    }

    suspend fun ping(): Int = withContext(Dispatchers.IO) {
        try {
            val s = Socket(); val t = System.nanoTime()
            s.connect(InetSocketAddress("8.8.8.8", 53), 1500); s.close()
            ((System.nanoTime() - t) / 1_000_000).toInt()
        } catch (e: Exception) { -1 }
    }

    @Suppress("DEPRECATION")
    fun rates(a: Activity): List<Int> =
        a.windowManager.defaultDisplay.supportedModes.map { it.refreshRate.roundToInt() }.distinct().sorted()

    /** Hints the display mode for this app's window. Android doesn't let one app force another app's frame rate. */
    @Suppress("DEPRECATION")
    fun applyRate(a: Activity, hz: Int) {
        val d = a.windowManager.defaultDisplay; val cur = d.mode
        val m = d.supportedModes.filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
            .minByOrNull { abs(it.refreshRate - hz) } ?: return
        val lp = a.window.attributes
        lp.preferredDisplayModeId = m.modeId; lp.preferredRefreshRate = m.refreshRate
        a.window.attributes = lp
    }

    fun dnd(c: Context, on: Boolean, filter: Int = NotificationManager.INTERRUPTION_FILTER_PRIORITY): Boolean {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted) return false
        nm.setInterruptionFilter(if (on) filter else NotificationManager.INTERRUPTION_FILTER_ALL)
        return true
    }

    /** Android's own thermal state: COOL / WARM / HOT / THROTTLE (API 29+). */
    fun thermal(c: Context): String {
        if (Build.VERSION.SDK_INT < 29) return "N/A"
        return when (c.getSystemService(PowerManager::class.java).currentThermalStatus) {
            0 -> "COOL"; 1 -> "WARM"; 2 -> "HOT"; else -> "THROTTLE"
        }
    }

    fun brightness(c: Context, v: Float, auto: Boolean) {
        if (!Settings.System.canWrite(c)) return
        val r = c.contentResolver
        Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS_MODE,
            if (auto) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        if (!auto) Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS, (v * 255).toInt().coerceIn(1, 255))
    }

    fun musicVol(c: Context, v: Float) {
        val am = c.getSystemService(AudioManager::class.java)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, (am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * v).roundToInt(), 0)
    }

    /** Kills other apps' cached background processes (Android may restart some; system apps are skipped). */
    fun ramBoost(c: Context, keep: String): Int {
        val am = c.getSystemService(ActivityManager::class.java); var n = 0
        c.packageManager.getInstalledApplications(0).forEach {
            if (it.packageName != c.packageName && it.packageName != keep &&
                (it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0) {
                runCatching { am.killBackgroundProcesses(it.packageName); n++ }
            }
        }
        return n
    }

    /** 0 = Balanced, 1 = Pro Gamer, 2 = Ultra Overdrive */
    fun applyMode(c: Context, mode: Int, keep: String) {
        when (mode) {
            0 -> dnd(c, false)
            1 -> { ramBoost(c, keep); dnd(c, true, NotificationManager.INTERRUPTION_FILTER_PRIORITY) }
            // Ultra: alarms-only DND (calls/messages silenced, the Duo alarm still rings)
            else -> { ramBoost(c, keep); dnd(c, true, NotificationManager.INTERRUPTION_FILTER_ALARMS) }
        }
    }
}
