package com.zentro.duoturbo

import android.app.*
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.*
import android.media.*
import android.os.*
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.DateFormat
import java.util.Date
import kotlin.math.PI
import kotlin.math.sin

// ---------- Calculator disguise ----------
fun stealthOn(c: Context) = Prefs.bool(c, "stealth", false) && Prefs.str(c, "pin").isNotBlank()

private fun calc(e: String): String = runCatching {
    val sums = mutableListOf<Double>(); var term = 0.0; var op = '+'
    Regex("([+\\-×÷]?)([0-9.]+)").findAll(e).forEach { m ->
        op = m.groupValues[1].firstOrNull() ?: '+'
        val n = m.groupValues[2].toDouble()
        when (op) { '×' -> term *= n; '÷' -> term /= n; else -> { sums.add(term); term = if (op == '-') -n else n } }
    }
    val r = sums.sum() + term
    if (!r.isFinite()) "Error" else if (r % 1.0 == 0.0) r.toLong().toString() else r.toString()
}.getOrDefault("Error")

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Calculator(ctx: Context) {
    val haptic = LocalHapticFeedback.current
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, ev -> if (ev == Lifecycle.Event.ON_STOP) stopListening() }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o); stopListening() }
    }
    // Silent on failure: no toast or dialog that would give the disguise away.
    fun voice() {
        val saved = Prefs.str(ctx, "voice")
        if (saved.isBlank()) return
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        listenOnce(ctx) { words ->
            if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && words.any { hash(normalPhrase(it)) == saved }) {
                Lock.unlocked = true; Lock.calcOpen = true; Lock.openDuo++
            }
        }
    }
    var e by remember { mutableStateOf("") }
    fun key(k: String) {
        when (k) {
            "AC" -> e = ""
            "⌫" -> e = e.dropLast(1)
            "=" -> if (e.length == 4 && e.all(Char::isDigit) && hash(e) == Prefs.str(ctx, "pin")) { e = ""; Lock.unlocked = true; Lock.calcOpen = true }
                   else e = calc(e)
            else -> e = (if (e == "Error") "" else e) + k
        }
    }
    // Drawn on top of the app (which stays composed, so file pickers keep working) and swallows all touches.
    Column(Modifier.fillMaxSize().background(Color(0xFF101010)).clickable(enabled = true, onClick = {}).padding(12.dp), verticalArrangement = Arrangement.Bottom) {
        Text(e.ifEmpty { "0" }, color = Color.White, fontSize = 44.sp, maxLines = 2, modifier = Modifier.align(Alignment.End).padding(12.dp))
        listOf("AC ⌫ ÷", "7 8 9 ×", "4 5 6 -", "1 2 3 +", "0 . =").forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.split(" ").forEach { k ->
                    Box(Modifier.weight(1f).height(72.dp).padding(4.dp).background(Color(if (k in "÷×-+=") 0xFFFF9F0A else 0xFF2A2A2A)).combinedClickable(onClick = { key(k) }, onLongClick = if (k == "AC" || k == "=") ({ voice() }) else null),
                        contentAlignment = Alignment.Center) { Text(k, color = Color.White, fontSize = 26.sp) }
                }
            }
        }
    }
}

// ---------- Device status sync (runs inside the always-bound notification listener) ----------
fun freeFireOpen(c: Context): Boolean {
    val now = System.currentTimeMillis()
    val ev = c.getSystemService(UsageStatsManager::class.java).queryEvents(now - 6 * 3600_000L, now)
    val e = UsageEvents.Event(); var open = false
    while (ev.hasNextEvent()) {
        ev.getNextEvent(e)
        if (e.packageName in Prefs.FF_PKGS) { if (e.eventType == 1) open = true else if (e.eventType == 2) open = false }
    }
    return open
}

fun publishStatus(c: Context) {
    val code = Prefs.str(c, "room")
    if (code.isBlank() || Ids.modeOf(code) == 2) return          // never broadcast device status to the Open Lobby
    val be = Backend.get(c)
    if (be.configured(c) != null || be.uid() == null) return
    val slot = Prefs.str(c, "slot", "a")
    if (!Prefs.bool(c, "share", false)) { be.publishDevice(code, slot, null); return }
    val bat = c.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    val ring = listOf("Silent", "Vibrate", "Normal").getOrElse(c.getSystemService(AudioManager::class.java).ringerMode) { "?" }
    be.publishDevice(code, slot, mapOf("bat" to bat, "ring" to ring, "ff" to runCatching { freeFireOpen(c) }.getOrDefault(false)))
}

// ---------- "I'm Free" scheduled alert ----------
private fun freePi(c: Context) = PendingIntent.getBroadcast(c, 20, Intent(c, FreeReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

private fun schedule(c: Context, at: Long) {
    val am = c.getSystemService(AlarmManager::class.java)
    if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, freePi(c))
    else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, freePi(c))
    Prefs.put(c, "free_at", at)
}

class FreeReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Prefs.put(c, "free_at", 0L)
        val code = Prefs.str(c, "room")
        if (code.isBlank() || Ids.modeOf(code) == 2) return          // "I'm free" is never sent to the Open Lobby
        val be = Backend.get(c)
        if (be.configured(c) != null || be.uid() == null) return
        val pending = goAsync(); var done = false
        fun end() { if (!done) { done = true; pending.finish() } }
        be.ring(code, Ids.myZid(c), "free") { end() }
        Handler(Looper.getMainLooper()).postDelayed({ end() }, 8000)
    }
}

fun freeNotification(c: Context) {
    val nm = c.getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel("free", "Duo is free", NotificationManager.IMPORTANCE_HIGH))
    val launch = c.packageManager.getLaunchIntentForPackage(c.packageName) ?: Intent()
val open = PendingIntent.getActivity(c, 21, launch, PendingIntent.FLAG_IMMUTABLE)

    nm.notify(21, Notification.Builder(c, "free").setSmallIcon(android.R.drawable.ic_popup_reminder)
        .setContentTitle("Duo is Free & Ready to Play!").setContentIntent(open).setAutoCancel(true).build())
}

@Composable
fun FreeAndShare(ctx: Context) {
    var at by remember { mutableLongStateOf(Prefs.long(ctx, "free_at", 0L)) }
    var share by remember { mutableStateOf(Prefs.bool(ctx, "share", false)) }
    fun set(t: Long) { schedule(ctx, t); at = t }
    Glass(Cyan) {
        Title("I'M FREE NOW")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            listOf(15, 30, 60).forEach { m -> Neon("$m min", Cyan, false, Modifier.weight(1f)) { set(System.currentTimeMillis() + m * 60_000L) } }
        }
        Spacer(Modifier.height(8.dp))
        Neon("PICK A TIME", Cyan) {
            val now = java.util.Calendar.getInstance()
            TimePickerDialog(ctx, { _, h, m ->
                val t = java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, h); set(java.util.Calendar.MINUTE, m); set(java.util.Calendar.SECOND, 0) }
                if (t.timeInMillis <= System.currentTimeMillis()) t.add(java.util.Calendar.DATE, 1)
                set(t.timeInMillis)
            }, now.get(java.util.Calendar.HOUR_OF_DAY), now.get(java.util.Calendar.MINUTE), false).show()
        }
        if (at > System.currentTimeMillis()) Text("Alert at ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))}  ✕ cancel", color = Cyan,
            modifier = Modifier.padding(top = 8.dp).clickable { ctx.getSystemService(AlarmManager::class.java).cancel(freePi(ctx)); Prefs.put(ctx, "free_at", 0L); at = 0 })
        if (Build.VERSION.SDK_INT >= 31 && !ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms())
            Text("Allow exact alarms for on-time alerts", color = Crimson, fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp).clickable { ctx.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)) })
        ZSwitchRow("Share my battery, ringer and Free Fire status", share) { share = it; Prefs.put(ctx, "share", it); publishStatus(ctx) }
        if (share) Text("Grant Usage Access (for Free Fire status)", color = Cyan, fontSize = 12.sp,
            modifier = Modifier.clickable { ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) })
    }
}

// ---------- Voice filters (applied at playback; the recording itself is unchanged) ----------
val VOICE_FX = listOf("Normal", "Deep", "Robot", "Chipmunk")

/** Call off the main thread. Robot = decode to PCM and ring-modulate at 50 Hz. */
fun fxFile(src: File, fx: Int): File {
    if (fx != 2) return src
    val ex = MediaExtractor(); ex.setDataSource(src.path); ex.selectTrack(0)
    val f = ex.getTrackFormat(0)
    val dec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!)
    dec.configure(f, null, null, 0); dec.start()
    var rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); var ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    val pcm = ByteArrayOutputStream(); val info = MediaCodec.BufferInfo(); var fed = false; var n = 0L
    val deadline = SystemClock.elapsedRealtime() + 10_000
    while (SystemClock.elapsedRealtime() < deadline) {
        if (!fed) {
            val i = dec.dequeueInputBuffer(10_000)
            if (i >= 0) {
                val size = ex.readSampleData(dec.getInputBuffer(i)!!, 0)
                if (size < 0) { dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true }
                else { dec.queueInputBuffer(i, 0, size, ex.sampleTime, 0); ex.advance() }
            }
        }
        val o = dec.dequeueOutputBuffer(info, 10_000)
        if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            rate = dec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = dec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } else if (o >= 0) {
            val b = dec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
            while (b.hasRemaining()) {
                val v = (b.get() * sin(2 * PI * 50 * (n++ / ch) / rate)).toInt()
                pcm.write(v); pcm.write(v shr 8)
            }
            dec.releaseOutputBuffer(o, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
    }
    dec.release(); ex.release()
    val data = pcm.toByteArray()
    val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray()).putInt(36 + data.size).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(ch.toShort())
        .putInt(rate).putInt(rate * ch * 2).putShort((ch * 2).toShort()).putShort(16).put("data".toByteArray()).putInt(data.size)
    return File(src.path.removeSuffix(".m4a") + ".wav").apply { writeBytes(h.array() + data) }
}

fun MediaPlayer.applyFx(fx: Int) {
    if (fx == 1 || fx == 3) playbackParams = PlaybackParams().setPitch(if (fx == 1) 0.75f else 1.5f)
}
