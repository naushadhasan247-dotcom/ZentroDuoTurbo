package com.zentro.duoturbo

import android.Manifest
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.telephony.SmsManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onStop() { super.onStop(); if (!Lock.picking) { Lock.unlocked = false; Lock.calcOpen = false }; publishStatus(this) }
    override fun onResume() { super.onResume(); Lock.picking = false; shaker.start() }
    private val shaker by lazy { Shake(this) }
    override fun onPause() { shaker.stop(); super.onPause() }
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        Hindi.preload()   // downloads the offline English-Hindi model in the background on first launch
        window.statusBarColor = 0xFF0B0D17.toInt(); window.navigationBarColor = 0xFF0B0D17.toInt()
        if (stealthOn(this)) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        Updater.start(this)   // silent update check (throttled to every 6 h, can be switched off in Settings)
        setContent { Box {
            App(this@MainActivity)
            val hidden = stealthOn(this@MainActivity) && !Lock.calcOpen
            if (hidden) Calculator(this@MainActivity) else UpdateHost()   // never pop an app-branded dialog over the stealth calculator
        } }
    }
}

@Composable
fun App(act: ComponentActivity) {
    val ctx: Context = act
    var tick by remember { mutableIntStateOf(0) }
    var tab by remember { mutableIntStateOf(0) }
    LaunchedEffect(Lock.panic) { if (Lock.panic > 0) tab = 0 }
    LaunchedEffect(Lock.openDuo) { if (Lock.openDuo > 0) tab = 1 }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    val nav = listOf("HOME", "DUO HUB", "GAMES", "SETTINGS")

    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF11152B), Obsidian, Color(0xFF080A12))))) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, top = 22.dp, end = 16.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(15.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text("ZENTRO", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Black, letterSpacing = 4.sp)
                        Text("DUO TURBO  /  PERFORMANCE STUDIO", color = Cyan, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                    }
                    Box(Modifier.size(44.dp).clip(CircleShape).background(Color(0x2238E8FF)).border(1.dp, Cyan.copy(alpha = .55f), CircleShape), contentAlignment = Alignment.Center) {
                        Text("NX", color = Cyan, fontWeight = FontWeight.Black, fontSize = 17.sp)
                    }
                }
            }
            when (tab) {
                1 -> item { DuoHub(ctx) }
                2 -> {
                    item { DashboardHeading("GAME ZONE", "Your installed-game control room") }
                    item { GameZone(act, tick) }
                    item { Telemetry(ctx) { tick++ } }
                    item { Readiness(ctx, tick, launcher) }
                }
                3 -> {
                    item { DashboardHeading("CONTROL CENTER", "Permissions, privacy and app settings") }
                    item { AppSettings(ctx) }
                    item { Readiness(ctx, tick, launcher) }
                }
                else -> {
                    item {
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
                            .background(Brush.linearGradient(listOf(Color(0xFF272052), Color(0xFF111B35), Color(0xFF102B37))))
                            .border(1.dp, Color(0x665FDCFF), RoundedCornerShape(28.dp)).padding(18.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("COMMAND CENTER", color = Color(0xFFB9F7FF), fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
                                Text("● SYSTEM READY", color = Cyan, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            }
                            Spacer(Modifier.height(13.dp))
                            Text("LEVEL UP\nYOUR GAME.", color = Color.White, fontSize = 31.sp, lineHeight = 34.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp)
                            Text("Smart tools. Real device data. One control hub.", color = Color(0xFFB7C5D9), fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                            Spacer(Modifier.height(16.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                DashboardMetric("MODE", "TURBO", Cyan, Modifier.weight(1f))
                                DashboardMetric("DEVICE", "ANDROID", Color(0xFFB69CFF), Modifier.weight(1f))
                                DashboardMetric("STATUS", "ACTIVE", Color(0xFF6AF0B4), Modifier.weight(1f))
                            }
                            Spacer(Modifier.height(16.dp))
                            Neon("OPEN GAME CONTROL", Cyan) { tab = 2 }
                        }
                    }
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            DashboardAction("⚡", "GAME TURBO", "Profiles & launch", Modifier.weight(1f)) { tab = 2 }
                            DashboardAction("◈", "DUO HUB", "Connect & chat", Modifier.weight(1f)) { tab = 1 }
                        }
                    }
                    item { DashboardHeading("LIVE DEVICE OVERVIEW", "Values are shown only when Android exposes them") }
                    item { Telemetry(ctx) { tick++ } }
                    item { DashboardHeading("SMART AUTOMATION", "Configure real triggers and permissions") }
                    item { Readiness(ctx, tick, launcher) }
                    item { AutomationEngine(ctx, launcher, tick) { tick++ } }
                    item { GameZone(act, tick) }
                }
            }
        }
        Row(Modifier.fillMaxWidth().background(Color(0xFF101426)).border(1.dp, Color(0x2238DFFF), RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).padding(horizontal = 7.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            nav.forEachIndexed { i, label ->
                val selected = tab == i
                Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(if (selected) Color(0x2238DFFF) else Color.Transparent)
                    .clickable { tab = i; Lock.unlocked = false }.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(listOf("⌂", "◎", "🎮", "⚙")[i], color = if (selected) Cyan else Color(0xFF8993AA), fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text(label, color = if (selected) Cyan else Color(0xFF8993AA), fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = .6.sp)
                }
            }
        }
    }
}

@Composable
private fun DashboardHeading(title: String, subtitle: String) {
    Column {
        Text(title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Black, letterSpacing = 1.5.sp)
        Text(subtitle, color = Color(0xFF8996AE), fontSize = 11.sp, modifier = Modifier.padding(top = 3.dp))
    }
}

@Composable
private fun DashboardMetric(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(13.dp)).background(Color(0x1FFFFFFF)).border(1.dp, color.copy(alpha = .28f), RoundedCornerShape(13.dp)).padding(10.dp)) {
        Text(label, color = Color(0xFF9DAAC0), fontSize = 8.sp, fontWeight = FontWeight.Bold)
        Text(value, color = color, fontSize = 11.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun DashboardAction(symbol: String, title: String, detail: String, modifier: Modifier = Modifier, click: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(18.dp)).background(Color(0xFF171D31)).border(1.dp, Color(0x3345DFFF), RoundedCornerShape(18.dp))
        .clickable { click() }.padding(14.dp)) {
        Text(symbol, color = Cyan, fontSize = 22.sp, fontWeight = FontWeight.Black)
        Text(title, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(top = 8.dp))
        Text(detail, color = Color(0xFF98A6BC), fontSize = 9.sp, modifier = Modifier.padding(top = 3.dp))
    }
}

private class Req(val n: String, val ok: Boolean, val g: () -> Unit)

@Composable
fun Readiness(ctx: Context, tick: Int, launcher: ManagedActivityResultLauncher<Array<String>, Map<String, Boolean>>) {
    fun p(x: String) = ContextCompat.checkSelfPermission(ctx, x) == PackageManager.PERMISSION_GRANTED
    fun go(a: String, pkg: Boolean = true) = ctx.startActivity(Intent(a).apply {
        if (pkg) data = Uri.parse("package:${ctx.packageName}"); addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    val offline = Prefs.bool(ctx, "offline", false)
    val sms = arrayOf(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
    val rows = buildList {
        if (Build.VERSION.SDK_INT >= 33) add(Req("POST_NOTIFICATIONS", p(Manifest.permission.POST_NOTIFICATIONS),
            { launcher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) }))
        add(Req("SYSTEM_ALERT_WINDOW (overlay)", Settings.canDrawOverlays(ctx), { go(Settings.ACTION_MANAGE_OVERLAY_PERMISSION) }))
        add(Req("DND ACCESS (notification policy)", ctx.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted,
            { go(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS, false) }))
        add(Req("WRITE_SETTINGS (brightness)", Settings.System.canWrite(ctx), { go(Settings.ACTION_MANAGE_WRITE_SETTINGS) }))
        add(Req("IGNORE BATTERY OPTIMIZATION", ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName),
            { go(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) }))
        add(Req("NOTIFICATION ACCESS (Free Fire alarm)", NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName),
            { go(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, false) }))
        if (Build.VERSION.SDK_INT >= 34) add(Req("FULL SCREEN ALARM (lock screen)", ctx.getSystemService(NotificationManager::class.java).canUseFullScreenIntent(),
            { go(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT) }))
        if (offline) sms.forEach { x -> add(Req(x.substringAfterLast('.'), p(x), { launcher.launch(sms) })) }
    }
    val okN = rows.count { it.ok }
    Glass(if (okN == rows.size) Cyan else Crimson) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Title("SYSTEM READINESS"); Text("$okN/${rows.size}", color = if (okN == rows.size) Cyan else Crimson, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.height(8.dp))
        rows.forEach { r ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(if (r.ok) Cyan else Crimson))
                Spacer(Modifier.width(10.dp))
                Text(r.n, color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                if (!r.ok) Text("GRANT", color = Crimson, fontWeight = FontWeight.Black, fontSize = 12.sp,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).border(1.dp, Crimson, RoundedCornerShape(8.dp))
                        .combinedClickableSafe(r.g).padding(horizontal = 10.dp, vertical = 5.dp))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableSafe(f: () -> Unit) = this.combinedClickable(onClick = f)

@Suppress("DEPRECATION")
fun sendRing(ctx: Context) {
    val n = Prefs.str(ctx, "partner").trim()
    val code = Prefs.str(ctx, "code", Prefs.CODE_DEFAULT).ifBlank { Prefs.CODE_DEFAULT }
    if (n.length < 5) { Toast.makeText(ctx, "Save partner's number first", Toast.LENGTH_SHORT).show(); return }
    if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
        Toast.makeText(ctx, "Grant SEND_SMS first", Toast.LENGTH_SHORT).show(); return
    }
    runCatching {
        val sm = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
        sm.sendTextMessage(n, null, code, null, null)
        Toast.makeText(ctx, "Duo ring sent via SMS ⚡", Toast.LENGTH_SHORT).show()
    }.onFailure { Toast.makeText(ctx, "SMS failed: ${it.message}", Toast.LENGTH_LONG).show() }
}

@Composable
fun RuleSwitch(label: String, v: Boolean, on: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(v, on, colors = SwitchDefaults.colors(checkedTrackColor = Cyan, checkedThumbColor = Obsidian))
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutomationEngine(ctx: Context, launcher: ManagedActivityResultLauncher<Array<String>, Map<String, Boolean>>, tick: Int, changed: () -> Unit) {
    var ffl by remember { mutableStateOf(Prefs.bool(ctx, "ffl", true)) }
    var ffAny by remember { mutableStateOf(Prefs.bool(ctx, "ff_any", false)) }
    var kw by remember { mutableStateOf(Prefs.str(ctx, "ff_kw", Prefs.FF_KW)) }
    var sms by remember { mutableStateOf(Prefs.bool(ctx, "offline", false)) }
    var num by remember { mutableStateOf(Prefs.str(ctx, "partner")) }
    var code by remember { mutableStateOf(Prefs.str(ctx, "code", Prefs.CODE_DEFAULT)) }
    var any by remember { mutableStateOf(Prefs.bool(ctx, "any", false)) }
    var sirenName by remember { mutableStateOf(Prefs.str(ctx, "siren_name", "Built-in siren")) }
    var logTick by remember { mutableIntStateOf(0) }
    var watch by remember { mutableStateOf(Prefs.str(ctx, "watch_pkgs").split(",").filter { it.isNotBlank() }) }
    var picker by remember { mutableStateOf(false) }
    val access = remember(tick) { NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName) }
    val ffLog = remember(tick, logTick) { Prefs.str(ctx, "ff_log").split("\u001e").filter { it.isNotBlank() } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val name = runCatching {
                ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null }
            }.getOrNull() ?: "Custom siren"
            Prefs.put(ctx, "siren_uri", uri.toString()); Prefs.put(ctx, "siren_name", name); sirenName = name
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Glass(Crimson) {
            Title("ALARM ENGINE · ACTIONS", Crimson)
            Text("On any trigger: alarm volume → 100%, siren loops, vibration, screen wakes with full-screen alert.",
                color = Color(0xCCFFFFFF), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp, bottom = 10.dp))
            Neon("TEST ALARM NOW", Crimson) { Trigger.ring(ctx) }
            Spacer(Modifier.height(12.dp))
            Text("SIREN: $sirenName", color = Color.White, fontSize = 13.sp, maxLines = 1)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Neon("PICK MP3", Cyan, false, Modifier.weight(1f)) { pick.launch(arrayOf("audio/*")) }
                Neon("USE DEFAULT", Cyan, false, Modifier.weight(1f)) {
                    Prefs.put(ctx, "siren_uri", ""); Prefs.put(ctx, "siren_name", "Built-in siren"); sirenName = "Built-in siren" }
            }
        }

        Glass(Cyan) {
            Title("TRIGGER 1 · FREE FIRE NOTIFICATION")
            Text("Rings when Free Fire India, MAX or Normal (or any app you add) posts a matching notification. Needs internet ON; Free Fire can be closed.",
                color = Color(0xCCFFFFFF), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            RuleSwitch("Rule enabled", ffl) { ffl = it; Prefs.put(ctx, "ffl", it) }
            if (ffl) {
                if (!access) Neon("GRANT NOTIFICATION ACCESS", Crimson) {
                    ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                else Text("● Listening for Free Fire notifications", color = Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Field(kw, "Keywords (comma separated)") { kw = it; Prefs.put(ctx, "ff_kw", it) }
                RuleSwitch("Trigger on ANY Free Fire notification", ffAny) { ffAny = it; Prefs.put(ctx, "ff_any", it) }
                val pm = ctx.packageManager
                val inst = Prefs.FF_PKGS.mapNotNull { p ->
                    if (pm.getLaunchIntentForPackage(p) == null) null
                    else when (p) { "com.dts.freefireind" -> "India"; "com.dts.freefiremax" -> "MAX"; else -> "Normal" } }
                Text("Installed: ${if (inst.isEmpty()) "no Free Fire found" else inst.joinToString(" · ")}  (all 3 versions are always watched)",
                    color = Color(0x99FFFFFF), fontSize = 11.sp, modifier = Modifier.padding(vertical = 4.dp))
                Spacer(Modifier.height(6.dp))
                Text("EXTRA WATCHED APPS (keyword match required) · tap ✕ to remove", color = Color(0xCCFFFFFF), fontSize = 11.sp)
                watch.forEach { p ->
                    val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() }.getOrDefault(p)
                    Text("✕  $label", color = Crimson, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.combinedClickableSafe { watch = watch - p; Prefs.put(ctx, "watch_pkgs", watch.joinToString(",")) }.padding(vertical = 6.dp))
                }
                Spacer(Modifier.height(4.dp))
                Neon("+ ADD APP TO WATCH", Cyan, false) { picker = true }
                if (picker) ModalBottomSheet(onDismissRequest = { picker = false }, containerColor = Color(0xFF12152A)) {
                    AppPicker(ctx) { p ->
                        if (p !in watch) { watch = watch + p; Prefs.put(ctx, "watch_pkgs", watch.joinToString(",")) }
                        picker = false
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("LAST FREE FIRE NOTIFICATIONS SEEN", color = Color(0xCCFFFFFF), fontSize = 11.sp)
                    Text("REFRESH", color = Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.combinedClickableSafe { logTick++ })
                }
                if (ffLog.isEmpty()) Text("Nothing captured yet. After one real invite, refresh and tune the keywords to match its text.",
                    color = Color(0x88FFFFFF), fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                ffLog.forEach { Text("• $it", color = Color.White, fontSize = 12.sp, maxLines = 2, modifier = Modifier.padding(top = 4.dp)) }
            }
        }

        Glass(Crimson) {
            Title("TRIGGER 2 · OFFLINE SMS", Crimson)
            Text("Rings when an SMS containing your keyword arrives. Works with Wi-Fi and mobile data fully OFF.",
                color = Color(0xCCFFFFFF), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            RuleSwitch("Rule enabled", sms) {
                sms = it; Prefs.put(ctx, "offline", it); changed()
                if (it) launcher.launch(arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS))
            }
            if (sms) {
                Field(code, "Secret SMS keyword") { code = it; Prefs.put(ctx, "code", it) }
                Spacer(Modifier.height(8.dp))
                Field(num, "Partner phone number (filter)") { num = it; Prefs.put(ctx, "partner", it) }
                RuleSwitch("Allow ANY number with the keyword", any) { any = it; Prefs.put(ctx, "any", it) }
                Spacer(Modifier.height(6.dp))
                Neon("SHARE INVITE TEXT", Cyan, false) {
                    val c = Prefs.str(ctx, "code", Prefs.CODE_DEFAULT).ifBlank { Prefs.CODE_DEFAULT }
                    val msg = "Text $c to my number to ring my phone offline 🔥 (Free Fire duo!)"
                    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("duo", msg))
                    Toast.makeText(ctx, "Invite copied", Toast.LENGTH_SHORT).show()
                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, msg),
                        "Share invite").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                Spacer(Modifier.height(8.dp))
                Neon("SEND RING SMS TO PARTNER (optional)", Crimson, false) { sendRing(ctx) }
                Text("SMS is plain text; the keyword acts as a shared secret.", color = Color(0x99FFFFFF), fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun GameZone(act: ComponentActivity, tick: Int) {
    val ctx: Context = act; val pm = ctx.packageManager
    var games by remember { mutableStateOf(Prefs.str(ctx, "games").split(",").filter { it.isNotBlank() }) }
    LaunchedEffect(Unit) {
        if (games.isEmpty()) {
            val d = Prefs.FF_PKGS.filter { pm.getLaunchIntentForPackage(it) != null }
            if (d.isNotEmpty()) { games = d; Prefs.put(ctx, "games", d.joinToString(",")) }
        }
    }
    var sel by remember { mutableStateOf(Prefs.str(ctx, "sel")) }
    LaunchedEffect(games) { if (sel !in games) sel = games.firstOrNull() ?: ""; Prefs.put(ctx, "sel", sel) }
    var sheet by remember { mutableStateOf(false) }
    Title("GAME LIBRARY · tap to select, hold to remove")
    Spacer(Modifier.height(10.dp))
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(games) { pkg ->
            val label = remember(pkg) { runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg) }
            val icon = remember(pkg) { runCatching { pm.getApplicationIcon(pkg).toBitmap(160, 160).asImageBitmap() }.getOrNull() }
            val on = pkg == sel; val s = RoundedCornerShape(20.dp)
            Column(Modifier.width(110.dp).clip(s).background(Color(0x14FFFFFF)).border(if (on) 2.dp else 1.dp, if (on) Cyan else Color(0x33FFFFFF), s)
                .combinedClickable(onClick = { sel = pkg; Prefs.put(ctx, "sel", pkg) }, onLongClick = {
                    games = games - pkg; Prefs.put(ctx, "games", games.joinToString(",")) }).padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                icon?.let { Image(it, null, Modifier.size(64.dp).clip(RoundedCornerShape(16.dp))) }
                Spacer(Modifier.height(6.dp))
                Text(label, color = Color.White, fontSize = 12.sp, maxLines = 1, fontWeight = FontWeight.Bold)
            }
        }
        item {
            Box(Modifier.size(width = 110.dp, height = 120.dp).clip(RoundedCornerShape(20.dp)).border(1.dp, Crimson, RoundedCornerShape(20.dp))
                .combinedClickable(onClick = { sheet = true }), contentAlignment = Alignment.Center) {
                Text("+ ADD\nGAME", color = Crimson, fontWeight = FontWeight.Black, fontSize = 14.sp)
            }
        }
    }
    if (sheet) ModalBottomSheet(onDismissRequest = { sheet = false }, containerColor = Color(0xFF12152A)) {
        AppPicker(ctx) { pkg ->
            if (pkg !in games) { games = games + pkg; Prefs.put(ctx, "games", games.joinToString(",")) }
            sel = pkg; Prefs.put(ctx, "sel", pkg); sheet = false
        }
    }
    if (sel.isNotBlank()) { Spacer(Modifier.height(14.dp)); Tuner(act, sel, tick) }
}

@Composable
fun AppPicker(ctx: Context, pick: (String) -> Unit) {
    val pm = ctx.packageManager
    val apps by produceState(emptyList<Pair<String, String>>()) {
        value = withContext(Dispatchers.Default) {
            pm.getInstalledApplications(0).filter { pm.getLaunchIntentForPackage(it.packageName) != null && it.packageName != ctx.packageName }
                .map { pm.getApplicationLabel(it).toString() to it.packageName }.sortedBy { it.first.lowercase() }
        }
    }
    var q by remember { mutableStateOf("") }
    Column(Modifier.padding(16.dp).heightIn(max = 520.dp)) {
        Field(q, "Search installed apps") { q = it }
        Spacer(Modifier.height(8.dp))
        LazyColumn {
            items(apps.filter { it.first.contains(q, true) || it.second.contains(q, true) }) { (label, pkg) ->
                Column(Modifier.fillMaxWidth().combinedClickable(onClick = { pick(pkg) }).padding(vertical = 10.dp)) {
                    Text(label, color = Color.White, fontWeight = FontWeight.Bold)
                    Text(pkg, color = Color(0x88FFFFFF), fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
fun Tuner(act: ComponentActivity, pkg: String, tick: Int = 0) {
    val ctx: Context = act; val k = "g_${pkg}_"
    var fps by remember(pkg) { mutableIntStateOf(Prefs.int(ctx, k + "fps", 60)) }
    // tick: the in-game sidebar can change the mode, so re-read it whenever the app resumes
    var mode by remember(pkg, tick) { mutableIntStateOf(Prefs.int(ctx, k + "mode", PerfEngine.mode(ctx).ordinal)) }
    var boosting by remember { mutableStateOf<PerfMode?>(null) }
    var afterBoost by remember { mutableStateOf<(() -> Unit)?>(null) }
    val scope = rememberCoroutineScope()
    var bright by remember(pkg) { mutableFloatStateOf(Prefs.int(ctx, k + "br", 70) / 100f) }
    var auto by remember(pkg) { mutableStateOf(Prefs.bool(ctx, k + "auto", false)) }
    var audio by remember(pkg) { mutableFloatStateOf(Prefs.int(ctx, k + "au", 80) / 100f) }
    var preset by remember(pkg) { mutableIntStateOf(Prefs.int(ctx, k + "ps", 0)) }
    var sens by remember(pkg) { mutableFloatStateOf(Prefs.int(ctx, k + "sv", 50) / 100f) }
    var side by remember { mutableStateOf(Prefs.bool(ctx, "overlay", false)) }
    val rates = remember { Booster.rates(act) }
    val fpsOpts = listOf(60, 90, 120, 144)
    val presets = listOf("General", "Red Dot", "2x", "4x", "AWM")

    Glass {
        Title("TURBO ENGINE · ${pkg.substringAfterLast('.').uppercase()}")
        Spacer(Modifier.height(12.dp))
        Text("FPS / REFRESH TARGET  (device supports: ${rates.joinToString("/")} Hz)", color = Color(0xCCFFFFFF), fontSize = 11.sp)
        Spacer(Modifier.height(6.dp))
        Seg(fpsOpts.map { "$it FPS" }, fpsOpts.indexOf(fps).coerceAtLeast(0), on = { i -> rates.any { it >= fpsOpts[i] - 1 } }) {
            fps = fpsOpts[it]; Prefs.put(ctx, k + "fps", fps); Booster.applyRate(act, fps)
        }
        Spacer(Modifier.height(14.dp))
        Text("PERFORMANCE ENGINE", color = Color(0xCCFFFFFF), fontSize = 11.sp)
        Spacer(Modifier.height(6.dp))
        PerfSwitcher(PerfMode.of(mode)) { m ->
            mode = m.ordinal; PerfEngine.setMode(ctx, m, pkg)
            if (m != PerfMode.BALANCE && !ctx.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted)
                Toast.makeText(ctx, "Grant DND access for full ${m.label} Mode", Toast.LENGTH_SHORT).show()
            if (m == PerfMode.BALANCE) scope.launch {            // Balance applies instantly; High/Ultra get the Deep Boost animation
                val r = PerfEngine.run(ctx, m, pkg, act)
                fps = fpsOpts.minByOrNull { abs(it - r.targetHz) } ?: fps; Prefs.put(ctx, k + "fps", fps)
                Toast.makeText(ctx, "Balance · +${r.freedMb} MB · ${r.hz} Hz", Toast.LENGTH_SHORT).show()
            } else { afterBoost = null; boosting = m }
        }
        PerfModeInfo(PerfMode.of(mode))
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            VSlider("BRIGHTNESS", bright, Cyan) { bright = it; Prefs.put(ctx, k + "br", (it * 100).toInt()); Booster.brightness(ctx, it, auto) }
            VSlider("GAME AUDIO", audio, Crimson) { audio = it; Prefs.put(ctx, k + "au", (it * 100).toInt()); Booster.musicVol(ctx, it) }
            VSlider("TOUCH SENS", sens, Color(0xFFB026FF)) { sens = it; Prefs.put(ctx, k + "sv", (it * 100).toInt()) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Auto-brightness override", color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Switch(auto, { auto = it; Prefs.put(ctx, k + "auto", it); Booster.brightness(ctx, bright, it) },
                colors = SwitchDefaults.colors(checkedTrackColor = Cyan, checkedThumbColor = Obsidian))
        }
        Spacer(Modifier.height(10.dp))
        Text("SENSITIVITY GUIDE PRESET (saved per game)", color = Color(0xCCFFFFFF), fontSize = 11.sp)
        Spacer(Modifier.height(6.dp))
        Seg(presets, preset) { preset = it; Prefs.put(ctx, k + "ps", it) }
        Text("Profile: ${presets[preset]} @ ${(sens * 100).toInt()} — enter this in the game's own sensitivity settings.",
            color = Color(0x99FFFFFF), fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Floating in-game sidebar", color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Switch(side, {
                if (it && !Settings.canDrawOverlays(ctx)) {
                    ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
                } else {
                    side = it; Prefs.put(ctx, "overlay", it)
                    val i = Intent(ctx, OverlayService::class.java)
                    if (it) ContextCompat.startForegroundService(ctx, i) else ctx.stopService(i)
                }
            }, colors = SwitchDefaults.colors(checkedTrackColor = Cyan, checkedThumbColor = Obsidian))
        }
        Neon("LAUNCH & BOOST", PerfMode.of(mode).color) {
            if (ctx.packageManager.getLaunchIntentForPackage(pkg) == null) { Toast.makeText(ctx, "Game not installed", Toast.LENGTH_SHORT).show(); return@Neon }
            val m = PerfMode.of(mode)
            PerfEngine.setMode(ctx, m, pkg)
            if (m != PerfMode.ULTRA) Booster.brightness(ctx, bright, auto)   // Ultra locks its own brightness
            afterBoost = {
                if (m != PerfMode.ULTRA) Booster.musicVol(ctx, audio)       // Ultra sets the 80% clarity level
                if (side && Settings.canDrawOverlays(ctx)) ContextCompat.startForegroundService(ctx, Intent(ctx, OverlayService::class.java))
                ctx.packageManager.getLaunchIntentForPackage(pkg)?.let { ctx.startActivity(it) }
            }
            boosting = m
        }
        boosting?.let { m ->
            BoostDialog(m, pkg, act) { r ->
                fps = fpsOpts.minByOrNull { abs(it - r.targetHz) } ?: fps; Prefs.put(ctx, k + "fps", fps)
                boosting = null; afterBoost?.invoke(); afterBoost = null
            }
        }
    }
}

@Composable
fun RowScope.Tile(l: String, v: String, c: Color) = Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
    Text(v, color = c, fontSize = 15.sp, fontWeight = FontWeight.Black); Text(l, color = Color(0x99FFFFFF), fontSize = 11.sp)
}

@Composable
fun Telemetry(ctx: Context, changed: () -> Unit = {}) {
    var t by remember { mutableFloatStateOf(0f) }
    var ram by remember { mutableLongStateOf(0L) }
    var ping by remember { mutableIntStateOf(-1) }
    var th by remember { mutableStateOf("--") }
    val scope = rememberCoroutineScope()
    val lo = LocalLifecycleOwner.current
    LaunchedEffect(lo) {
        lo.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { t = Booster.batteryTemp(ctx); ram = Booster.freeRamMb(ctx); th = Booster.thermal(ctx); ping = Booster.ping(); delay(3000) }
        }
    }
    Glass {
        Title("LIVE TELEMETRY"); Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth()) {
            Tile("TEMP", "%.1f°C".format(t), if (t > 42f) Crimson else Cyan)
            Tile("THERMAL", th, if (th == "COOL" || th == "N/A" || th == "--") Cyan else Crimson)
            Tile("FREE RAM", "$ram MB", Cyan)
            Tile("PING", if (ping < 0) "--" else "$ping ms", if (ping in 0..80) Cyan else Crimson)
        }
        val warn = PerfEngine.guard(ctx, t)   // Thermal & FPS Guard (battery > 42°C or Android THROTTLE)
        if (warn != null) {
            Text(warn, color = Crimson, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
            if (PerfEngine.mode(ctx) != PerfMode.BALANCE) {
                Spacer(Modifier.height(8.dp))
                Neon("SWITCH TO BALANCE MODE", PerfMode.BALANCE.color) {
                    val pkg = Prefs.launchPkg(ctx)
                    PerfEngine.setMode(ctx, PerfMode.BALANCE, pkg)
                    scope.launch { PerfEngine.run(ctx, PerfMode.BALANCE, pkg); changed() }
                }
            }
        }
        Text("Polling pauses automatically when you switch to your game.", color = Color(0x88FFFFFF), fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
    }
}
