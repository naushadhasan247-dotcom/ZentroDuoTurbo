package com.zentro.duoturbo

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.hardware.biometrics.BiometricPrompt
import android.media.*
import android.os.*
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.net.URL
import java.security.MessageDigest

object Lock {
    var unlocked by mutableStateOf(false)
    var calcOpen by mutableStateOf(false)
    var panic by mutableIntStateOf(0)
    var openDuo by mutableIntStateOf(0)
    var picking = false // a picker/camera is open: don't relock or purge vanish messages
}

object Wall {
    var img by mutableStateOf<ImageBitmap?>(null)
    var dim by mutableFloatStateOf(0.4f)
    var blur by mutableFloatStateOf(0f)
    fun load(c: Context) {
        img = BitmapFactory.decodeFile(File(c.filesDir, "wall.jpg").path)?.asImageBitmap()
        dim = Prefs.int(c, "dim", 40) / 100f; blur = Prefs.int(c, "blur", 0).toFloat()
    }
}

internal fun hash(p: String) = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest("zentro$p".toByteArray()), Base64.NO_WRAP)

private fun biometric(c: Context) {
    if (Build.VERSION.SDK_INT < 28) return
    runCatching {
        BiometricPrompt.Builder(c).setTitle("Unlock Duo Hub").setNegativeButton("Use PIN", c.mainExecutor) { _, _ -> }.build()
            .authenticate(CancellationSignal(), c.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) { Lock.unlocked = true }
            })
    }
}

@Composable
fun LockGate(ctx: Context, content: @Composable () -> Unit) {
    if (Prefs.str(ctx, "pin").isBlank() || Lock.unlocked) { content(); return }
    var pin by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { if (!stealthOn(ctx)) biometric(ctx) }
    Glass(Crimson) {
        Title("DUO HUB LOCKED", Crimson)
        Field(pin, "4-digit PIN") {
            pin = it.filter(Char::isDigit).take(4)
            if (pin.length == 4) {
                if (hash(pin) == Prefs.str(ctx, "pin")) Lock.unlocked = true
                else { Toast.makeText(ctx, "Wrong PIN", Toast.LENGTH_SHORT).show(); pin = "" }
            }
        }
        Spacer(Modifier.height(8.dp))
        Neon("USE FINGERPRINT", Cyan) { biometric(ctx) }
    }
}

@Composable
fun DuoSettings(ctx: Context) {
    var open by remember { mutableStateOf(false) }
    var walkie by remember { mutableStateOf(Prefs.bool(ctx, "walkie", false)) }
    var hasPin by remember { mutableStateOf(Prefs.str(ctx, "pin").isNotBlank()) }
    var pin by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { Wall.load(ctx) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u ->
        if (u != null) runCatching { File(ctx.filesDir, "wall.jpg").writeBytes(compress(ctx, u)); Wall.load(ctx) }
    }
    Glass(Cyan) {
        Neon(if (open) "HIDE DUO SETTINGS" else "DUO SETTINGS", Cyan, false) { open = !open }
        ZSwitchRow("Play Incoming Voice Notes Loudly on Alarm Speaker", walkie) { walkie = it; Prefs.put(ctx, "walkie", it) }
        if (open) {
            Spacer(Modifier.height(8.dp))
            HubExtras(ctx)
            Spacer(Modifier.height(8.dp))
            var shake by remember { mutableStateOf(Prefs.bool(ctx, "shake", false)) }
            ZSwitchRow("Shake Phone to Instantly Lock & Switch to Calculator/Turbo", shake) { shake = it; Prefs.put(ctx, "shake", it) }
            var stealth by remember { mutableStateOf(Prefs.bool(ctx, "stealth", false)) }
            ZSwitchRow("Stealth Calculator Lock (type PIN then =)", stealth && hasPin) {
                if (!hasPin) Toast.makeText(ctx, "Save a PIN first", Toast.LENGTH_SHORT).show()
                else { stealth = it; Lock.calcOpen = true; Prefs.put(ctx, "stealth", it) }
            }
            Field(pin, if (hasPin) "New 4-digit PIN" else "Set 4-digit PIN (+ fingerprint)") { pin = it.filter(Char::isDigit).take(4) }
            Spacer(Modifier.height(8.dp))
            Neon("SAVE PIN", Cyan) { if (pin.length == 4) { Lock.unlocked = true; Prefs.put(ctx, "pin", hash(pin)); hasPin = true; pin = "" } }
            if (hasPin) { Spacer(Modifier.height(8.dp)); Neon("REMOVE LOCK", Crimson, false) { Prefs.put(ctx, "pin", ""); hasPin = false } }
            Spacer(Modifier.height(8.dp))
            VoiceSetup(ctx)
            Neon("CHOOSE WALLPAPER", Cyan) { Lock.picking = true; pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            Text("Dim", color = Color.White, fontSize = 12.sp)
            Slider(Wall.dim, { Wall.dim = it; Prefs.put(ctx, "dim", (it * 100).toInt()) }, valueRange = 0f..0.9f)
            if (Build.VERSION.SDK_INT >= 31) {
                Text("Blur", color = Color.White, fontSize = 12.sp)
                Slider(Wall.blur, { Wall.blur = it; Prefs.put(ctx, "blur", it.toInt()) }, valueRange = 0f..25f)
            }
            Neon("REMOVE WALLPAPER", Crimson, false) { File(ctx.filesDir, "wall.jpg").delete(); Wall.load(ctx) }
        }
    }
}

/** Walkie-talkie: plays queued voice notes on the alarm stream, so Silent mode doesn't mute them. */
class WalkieService : Service() {
    private val queue = ArrayDeque<String>()
    private var player: MediaPlayer? = null
    private var busy = false
    private var oldVol = -1
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, sid: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("walkie", "Walkie-talkie", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "walkie").setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("Duo voice note").build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(10, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(10, n)
        i?.getStringExtra("id")?.let { queue.add(it) }
        next()
        return START_NOT_STICKY
    }

    private fun next() {
        if (busy) return
        val id = queue.removeFirstOrNull() ?: return stopSelf()
        busy = true
        fun skip() { busy = false; next() }
        Backend.get(this).fetchMessage(Prefs.str(this, "room"), id) { m ->
            if (m == null || Blocks.has(this, m.zid)) return@fetchMessage skip()
            Thread {
                val file = runCatching {
                    val bytes = if (m.url.isNotBlank()) URL(m.url).readBytes() else Base64.decode(m.data, Base64.NO_WRAP)
                    File(cacheDir, "walkie.m4a").apply { writeBytes(bytes) }.let { fxFile(it, m.fx) to m.fx }
                }.getOrNull()
                Handler(Looper.getMainLooper()).post { if (file == null) skip() else play(file.first, file.second) }
            }.start()
        }
    }

    private fun play(file: File, fx: Int) {
        val am = getSystemService(AudioManager::class.java)
        if (oldVol < 0) oldVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
        runCatching {
            am.setStreamVolume(AudioManager.STREAM_ALARM, (am.getStreamMaxVolume(AudioManager.STREAM_ALARM) * 0.9f).toInt(), 0)
            player = MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                setDataSource(file.path); prepare(); applyFx(fx)
                setOnCompletionListener { it.release(); player = null; busy = false; next() }
                start()
            }
        }.onFailure { busy = false; next() }
    }

    override fun onDestroy() {
        player?.release()
        if (oldVol >= 0) runCatching { getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, oldVol, 0) }
        super.onDestroy()
    }
}
