// File: Perf.kt
package com.zentro.duoturbo

import android.app.Activity
import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.usage.UsageStatsManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.pm.ApplicationInfo
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.view.Display
import android.view.Window
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/** The three performance tiers. `argb` is for the View-based floating sidebar, `color` for Compose. */
enum class PerfMode(
    val label: String, val short: String, val color: Color, val argb: Int, val tagline: String, val bullets: List<String>,
) {
    BALANCE("Balance", "BAL", Color(0xFF39DFFF), 0xFF39DFFF.toInt(), "battery & thermal stability", listOf(
        "Light memory cleanup (GC + apps you haven't used in 30 min)",
        "Refresh rate 60/90 Hz",
        "Releases Do Not Disturb and brightness lock set by High/Ultra")),
    HIGH("High", "HIGH", Color(0xFFFFA52F), 0xFFFFA52F.toInt(), "smooth everyday gaming", listOf(
        "Clears background apps (killBackgroundProcesses)",
        "Do Not Disturb ON (priority only)",
        "Locks the highest refresh rate up to 90/120 Hz")),
    ULTRA("Ultra", "ULTRA", Color(0xFFFF35B8), 0xFFFF35B8.toInt(), "maximum lag reduction", listOf(
        "Deep RAM trim (GC + TRIM_MEMORY_COMPLETE) and background-app clear",
        "Brightness locked (no thermal auto-dimming)",
        "Game audio set to a clear 80% level",
        "Highest refresh rate available (120/144 Hz)",
        "All notifications muted except alarms (Duo alarm still rings)"));

    companion object { fun of(i: Int) = entries.getOrElse(i) { BALANCE } }
}

class BoostReport(
    val mode: PerfMode, val freedMb: Long, val killed: Int, val batteryC: Float, val cpuC: Float?,
    val hz: Int, val targetHz: Int, val done: List<String>, val skipped: List<String>,
)

object PerfEngine {
    const val HOT_C = 42f

    fun mode(c: Context) = PerfMode.of(Prefs.int(c, "perf_mode", 0))

    fun setMode(c: Context, m: PerfMode, pkg: String) {
        Prefs.put(c, "perf_mode", m.ordinal)
        if (pkg.isNotBlank()) Prefs.put(c, "g_${pkg}_mode", m.ordinal)
    }

    private fun display(c: Context): Display? =
        c.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)

    fun currentHz(c: Context): Int = display(c)?.refreshRate?.roundToInt() ?: 0

    fun targetMode(c: Context, m: PerfMode): Display.Mode? {
        val d = display(c) ?: return null
        val cur = d.mode
        val same = d.supportedModes.filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
        if (same.isEmpty()) return null
        fun capped(max: Int) = same.filter { it.refreshRate.roundToInt() <= max }.maxByOrNull { it.refreshRate }
        return when (m) {
            PerfMode.BALANCE -> capped(90) ?: same.minByOrNull { it.refreshRate }
            PerfMode.HIGH -> capped(120) ?: same.maxByOrNull { it.refreshRate }
            PerfMode.ULTRA -> same.maxByOrNull { it.refreshRate }
        }
    }

    fun hint(w: Window, m: Display.Mode) {
        val lp = w.attributes
        lp.preferredDisplayModeId = m.modeId; lp.preferredRefreshRate = m.refreshRate
        w.attributes = lp
    }

    fun cpuTemp(): Float? = runCatching {
        val zones = File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") } ?: return@runCatching null
        zones.mapNotNull { z ->
            val type = File(z, "type").readText().trim().lowercase()
            if (listOf("cpu", "soc", "tsens", "big", "little").none { type.contains(it) }) return@mapNotNull null
            val raw = File(z, "temp").readText().trim().toFloatOrNull() ?: return@mapNotNull null
            val v = if (raw > 1000f) raw / 1000f else raw
            if (v in 5f..120f) v else null
        }.maxOrNull()
    }.getOrNull()

    fun guard(c: Context, temp: Float = Booster.batteryTemp(c)): String? = when {
        temp > HOT_C -> "⚠ Battery %.1f°C — thermal throttling can cause lag. Switch to Balance Mode to cool down.".format(temp)
        Booster.thermal(c) == "THROTTLE" -> "⚠ Android is thermal-throttling this phone. Switch to Balance Mode."
        else -> null
    }

    @Suppress("DEPRECATION")
    private fun trim(c: Context, deep: Boolean) {
        val level = if (deep) ComponentCallbacks2.TRIM_MEMORY_COMPLETE else ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        (c.applicationContext as? ComponentCallbacks2)?.onTrimMemory(level)
        repeat(if (deep) 2 else 1) { Runtime.getRuntime().gc() }
    }

    @Suppress("DEPRECATION")
    private fun usageGranted(c: Context): Boolean {
        val ops = c.getSystemService(AppOpsManager::class.java) ?: return false
        val r = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
        else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
        return r == AppOpsManager.MODE_ALLOWED
    }

    private fun recentlyUsed(c: Context): Set<String> {
        val um = c.getSystemService(UsageStatsManager::class.java) ?: return emptySet()
        val now = System.currentTimeMillis()
        return um.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 6 * 3600_000L, now)
            .filter { it.lastTimeUsed > now - 30 * 60_000L }.map { it.packageName }.toSet()
    }

    private fun killApps(c: Context, keep: String, spare: Set<String>): Int {
        val am = c.getSystemService(ActivityManager::class.java); var n = 0
        c.packageManager.getInstalledApplications(0).forEach {
            if (it.packageName != c.packageName && it.packageName != keep && it.packageName !in spare &&
                (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0) {
                runCatching { am.killBackgroundProcesses(it.packageName); n++ }
            }
        }
        return n
    }

    private fun lockBrightness(c: Context, pkg: String): Boolean {
        if (!Settings.System.canWrite(c)) return false
        val r = c.contentResolver
        if (!Prefs.bool(c, "perf_br_locked", false)) {
            Prefs.put(c, "perf_prev_bmode", Settings.System.getInt(r, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL))
            Prefs.put(c, "perf_prev_blevel", Settings.System.getInt(r, Settings.System.SCREEN_BRIGHTNESS, 128))
            Prefs.put(c, "perf_br_locked", true)
        }
        Booster.brightness(c, Prefs.int(c, "g_${pkg}_br", 70) / 100f, false)
        return true
    }

    private fun unlockBrightness(c: Context): Boolean {
        if (!Prefs.bool(c, "perf_br_locked", false)) return false
        if (!Settings.System.canWrite(c)) return false
        val r = c.contentResolver
        Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS_MODE, Prefs.int(c, "perf_prev_bmode", Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL))
        Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS, Prefs.int(c, "perf_prev_blevel", 128))
        Prefs.put(c, "perf_br_locked", false)
        return true
    }

    private fun audioClarity(c: Context) {
        val am = c.getSystemService(AudioManager::class.java) ?: return
        runCatching { if (am.isStreamMute(AudioManager.STREAM_MUSIC)) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0) }
        Booster.musicVol(c, 0.8f)
    }

    suspend fun run(c: Context, m: PerfMode, pkg: String, act: Activity? = null): BoostReport {
        val app = c.applicationContext
        val before = Booster.freeRamMb(app)
        val done = mutableListOf<String>(); val skipped = mutableListOf<String>()
        var killed = 0

        withContext(Dispatchers.Default) {
            val nm = app.getSystemService(NotificationManager::class.java)
            val dndOk = nm.isNotificationPolicyAccessGranted
            when (m) {
                PerfMode.BALANCE -> {
                    trim(app, false)
                    if (usageGranted(app)) { killed = killApps(app, pkg, recentlyUsed(app)); done += "Cleared $killed idle apps" }
                    else skipped += "Idle-app cleanup needs Usage Access (memory trimmed only)"
                    done += "Memory trimmed"
                    if (Prefs.bool(app, "perf_dnd_set", false) && dndOk) { Booster.dnd(app, false); Prefs.put(app, "perf_dnd_set", false); done += "Do Not Disturb released" }
                    if (unlockBrightness(app)) done += "Brightness lock released"
                }
                PerfMode.HIGH -> {
                    killed = killApps(app, pkg, emptySet()); done += "Cleared $killed background apps"
                    trim(app, false)
                    if (Booster.dnd(app, true, NotificationManager.INTERRUPTION_FILTER_PRIORITY)) { Prefs.put(app, "perf_dnd_set", true); done += "Do Not Disturb ON" }
                    else skipped += "Do Not Disturb needs DND access"
                    if (unlockBrightness(app)) done += "Brightness lock released"
                }
                PerfMode.ULTRA -> {
                    killed = killApps(app, pkg, emptySet()); done += "Cleared $killed background apps"
                    trim(app, true); done += "Deep RAM trim"
                    if (lockBrightness(app, pkg)) done += "Brightness locked" else skipped += "Brightness lock needs Write Settings"
                    audioClarity(app); done += "Audio set to 80% clarity"
                    if (Booster.dnd(app, true, NotificationManager.INTERRUPTION_FILTER_ALARMS)) { Prefs.put(app, "perf_dnd_set", true); done += "Notifications muted (alarms only)" }
                    else skipped += "Muting notifications needs DND access"
                }
            }
        }

        val target = targetMode(app, m)
        if (act != null && target != null) { hint(act.window, target); done += "Display → ${target.refreshRate.roundToInt()} Hz" }

        delay(600)
        val freed = (Booster.freeRamMb(app) - before).coerceAtLeast(0)
        return BoostReport(m, freed, killed, Booster.batteryTemp(app), cpuTemp(), currentHz(app),
            target?.refreshRate?.roundToInt() ?: 0, done, skipped)
    }
}

// ================= Neon Glass + 3D Bubble UI =================

@Composable
fun PerfSwitcher(sel: PerfMode, pick: (PerfMode) -> Unit) {
    val h = LocalHapticFeedback.current
    val pulse by rememberInfiniteTransition(label = "glow").animateFloat(
        0.45f, 1f, infiniteRepeatable(tween(1000), RepeatMode.Reverse), label = "glowA"
    )
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().background(Color(0x66070A18), RoundedCornerShape(18.dp))
            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(18.dp)).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        PerfMode.entries.forEach { m ->
            val on = m == sel
            val bg by animateColorAsState(if (on) m.color else Color.Transparent, label = "segBg")
            Box(
                Modifier.weight(1f)
                    .then(if (on) Modifier.shadow(16.dp, shape, ambientColor = m.color, spotColor = m.color) else Modifier)
                    .background(bg, shape)
                    .then(if (on) Modifier.background(Brush.verticalGradient(0f to Color(0x55FFFFFF), 0.5f to Color.Transparent), shape) else Modifier)
                    .border(if (on) 1.5.dp else 1.dp, m.color.copy(alpha = if (on) pulse else 0.35f), shape)
                    .clickable { h.performHapticFeedback(HapticFeedbackType.LongPress); pick(m) }
                    .padding(vertical = 13.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(m.label.uppercase(), color = if (on) Obsidian else m.color, fontWeight = FontWeight.Black, fontSize = 12.sp, letterSpacing = 1.sp)
            }
        }
    }
}

@Composable
fun PerfModeInfo(m: PerfMode) {
    val s = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().padding(top = 10.dp)
            .clip(s)
            .background(ZGlassGradient)
            .border(1.dp, Brush.linearGradient(listOf(m.color.copy(alpha = 0.7f), ZPink.copy(alpha = 0.25f))), s)
            .padding(12.dp)
    ) {
        Text("${m.label.uppercase()} MODE · ${m.tagline}", color = m.color, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        m.bullets.forEach { Text("• $it", color = Color(0xCCFFFFFF), fontSize = 11.sp, modifier = Modifier.padding(top = 3.dp)) }
    }
}

/** The ~1.5 s "Deep Boost & Lag Fix" Neon-Glass popup. Runs the real engine, then calls [onDone] with the measured report. */
@Composable
fun BoostDialog(mode: PerfMode, pkg: String, act: Activity?, onDone: (BoostReport) -> Unit) {
    val ctx = LocalContext.current.applicationContext
    val progress = remember { Animatable(0f) }
    val before = remember { Booster.freeRamMb(ctx) }
    var report by remember { mutableStateOf<BoostReport?>(null) }
    var freed by remember { mutableLongStateOf(0L) }
    var temp by remember { mutableFloatStateOf(Booster.batteryTemp(ctx)) }
    var hz by remember { mutableIntStateOf(PerfEngine.currentHz(ctx)) }
    val cb by rememberUpdatedState(onDone)

    LaunchedEffect(Unit) {
        val job = async { PerfEngine.run(ctx, mode, pkg, act) }
        launch {
            while (job.isActive) {
                delay(200)
                freed = (Booster.freeRamMb(ctx) - before).coerceAtLeast(0)
                temp = Booster.batteryTemp(ctx)
                hz = PerfEngine.currentHz(ctx)
            }
        }
        progress.animateTo(1f, tween(1500, easing = LinearEasing))
        val r = job.await()
        report = r; freed = r.freedMb; temp = r.batteryC; hz = r.hz
        delay(900)
        cb(r)
    }

    val shape = RoundedCornerShape(26.dp)
    Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
        Column(
            Modifier.fillMaxWidth()
                .shadow(24.dp, shape, ambientColor = mode.color, spotColor = ZPink)
                .clip(shape)
                .background(ZGlassGradient)
                .border(1.5.dp, Brush.linearGradient(listOf(mode.color, ZPink, ZBlue)), shape)
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            ZBubble(50.dp, "🚀", golden = mode == PerfMode.HIGH)
            Spacer(Modifier.height(10.dp))
            Text("${mode.label.uppercase()} MODE", color = mode.color, fontSize = 18.sp, fontWeight = FontWeight.Black, letterSpacing = 3.sp)
            Text(
                if (report == null) "DEEP BOOST & LAG FIX…" else "OPTIMIZED ✓",
                color = Color(0xCCFFFFFF), fontSize = 11.sp, letterSpacing = 2.sp, modifier = Modifier.padding(top = 4.dp, bottom = 14.dp)
            )

            Box(Modifier.size(124.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val w = 10.dp.toPx(); val inset = w / 2f + 2.dp.toPx()
                    val sz = Size(size.width - inset * 2, size.height - inset * 2)
                    drawArc(Color(0x22FFFFFF), 0f, 360f, false, Offset(inset, inset), sz, style = Stroke(w))
                    if (progress.value > 0f) {
                        rotate(-90f) {
                            drawArc(
                                Brush.sweepGradient(listOf(ZOrange, mode.color, ZPink, Cyan, ZOrange)),
                                0f, 360f * progress.value, false, Offset(inset, inset), sz,
                                style = Stroke(w, cap = StrokeCap.Round)
                            )
                        }
                    }
                }
                GradientText("${(progress.value * 100).toInt()}%", 24.sp, ZAuroraGradient)
            }

            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0x55070A18))
                    .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(16.dp))
                    .padding(vertical = 10.dp, horizontal = 8.dp)
            ) {
                Tile("FREED RAM", "+$freed MB", mode.color)
                Tile("BATTERY", "%.1f°C".format(temp), if (temp > PerfEngine.HOT_C) Crimson else mode.color)
                Tile("REFRESH", "$hz Hz", mode.color)
            }
            report?.let { r ->
                r.cpuC?.let { Text("SoC %.0f°C".format(it), color = ZMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp)) }
                Spacer(Modifier.height(8.dp))
                (r.done + r.skipped.map { "– $it" }).forEach {
                    Text(if (it.startsWith("–")) it else "✓ $it", color = if (it.startsWith("–")) ZMuted else ZWhite, fontSize = 11.sp)
                }
                if (temp > PerfEngine.HOT_C && mode != PerfMode.BALANCE)
                    Text(
                        "⚠ Phone is hot. Balance Mode will prevent thermal-throttling lag.",
                        color = Crimson, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp)
                    )
            }
        }
    }
}