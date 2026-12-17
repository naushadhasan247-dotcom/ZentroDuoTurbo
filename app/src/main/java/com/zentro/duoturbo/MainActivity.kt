package com.zentro.duoturbo

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.TrafficStats
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
import android.provider.OpenableColumns
import android.provider.Settings
import android.telephony.SmsManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalDensity
import kotlin.random.Random
import androidx.compose.ui.graphics.lerp as colorLerp

class MainActivity : ComponentActivity() {
    override fun onStop() {
        super.onStop()
        if (!Lock.picking) {
            Lock.unlocked = false
            Lock.calcOpen = false
        }
        publishStatus(this)
    }

    override fun onResume() {
        super.onResume()
        Lock.picking = false
        shaker.start()
    }

    private val shaker by lazy { Shake(this) }
    override fun onPause() {
        shaker.stop()
        super.onPause()
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        Hindi.preload()
        window.statusBarColor = 0xFF03040B.toInt()
        window.navigationBarColor = 0xFF03040B.toInt()
        if (stealthOn(this)) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        Updater.start(this)
        setContent {
            ZentroTheme {
                Box {
                    App(this@MainActivity)
                    val hidden = stealthOn(this@MainActivity) && !Lock.calcOpen
                    if (hidden) Calculator(this@MainActivity) else UpdateHost()
                }
            }
        }
    }
}

private enum class NavTab(val label: String) {
    HOME("Home"), CHAT("Chat"), ROOMS("Rooms"), PROFILE("Profile"), SETTINGS("Settings"), FEED("Feed")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun App(act: ComponentActivity) {
    val ctx: Context = act
    var tick by remember { mutableIntStateOf(0) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var settingsSub by rememberSaveable { mutableIntStateOf(0) }
    var roomCode by remember(Bk.rev) { mutableStateOf(Prefs.str(ctx, "room")) }

    // ---- Navigation back stack: tab numbers, oldest first, saved across rotation ("5,1,2") ----
    var navStack by rememberSaveable { mutableStateOf("") }
    var lastBack by remember { mutableLongStateOf(0L) }
    fun stackList(): List<Int> = navStack.split(",").mapNotNull { it.toIntOrNull() }
    /** Open a tab and remember where we came from, so Back returns there. */
    fun go(t: Int) {
        if (t == tab) return
        navStack = (stackList().filter { it != t && it != tab } + tab).takeLast(20).joinToString(",")
        tab = t
    }

    // Back button / back gesture: never closes the app straight away.
    //   1. inside a Settings sub-page -> back to the Settings list
    //   2. otherwise -> previous screen from the stack
    //   3. stack empty but not on Home -> Home
    //   4. on Home with empty stack -> "Press back again to exit", second press within 2s closes
    // Disabled while the stealth calculator is covering the app so nothing hidden is revealed.
    BackHandler(enabled = !(stealthOn(ctx) && !Lock.calcOpen)) {
        val st = stackList()
        if (tab == 4 && settingsSub != 0) {
            settingsSub = 0
        } else if (st.isNotEmpty()) {
            val prev = st.last()
            navStack = st.dropLast(1).joinToString(",")
            tab = prev
            if (prev != 4) settingsSub = 0
        } else if (tab != 0) {
            tab = 0
            settingsSub = 0
        } else {
            val now = System.currentTimeMillis()
            if (now - lastBack < 2000L) {
                act.finish()
            } else {
                lastBack = now
                Toast.makeText(ctx, "Press back again to exit", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Panic (shake lock) returns to Home and forgets the history so Back can't reopen the chat.
    LaunchedEffect(Lock.panic) { if (Lock.panic > 0) { navStack = ""; settingsSub = 0; tab = 0 } }
    LaunchedEffect(Lock.openDuo) { if (Lock.openDuo > 0) go(1) }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) {
                tick++
                roomCode = Prefs.str(ctx, "room")
            }
        }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }

    // ---- Online presence: shows the green dot to your followers while the app is open ----
    DisposableEffect(owner) {
        var uidNow: String? = null
        var stopPresence: () -> Unit = {}
        var gone = false
        fun online() {
            val u = uidNow ?: return
            stopPresence()
            stopPresence = Follow.goOnline(u)
        }
        val po = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) online()
            if (e == Lifecycle.Event.ON_PAUSE) { stopPresence(); stopPresence = {} }
        }
        Follow.ensureSignedIn { u ->
            if (!gone) {
                uidNow = u
                if (u != null && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) online()
            }
        }
        owner.lifecycle.addObserver(po)
        onDispose { gone = true; owner.lifecycle.removeObserver(po); stopPresence() }
    }
    // ---- XP: +10 every minute while the app is on screen; also publishes my profile so friends can find me ----
    LaunchedEffect(owner) {
        var uidNow: String? = null
        Follow.ensureSignedIn { u ->
            uidNow = u
            if (u != null) {
                val zid = Ids.myZid(ctx)
                Follow.register(u, zid, Prefs.str(ctx, "nick").ifBlank { "Duo${zid.takeLast(4)}" })
            }
        }
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(60_000L)
                uidNow?.let { Follow.addXp(it, 10) }
            }
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    val reqs = remember(tick) { buildReqs(ctx, launcher) }
    val okN = reqs.count { it.ok }
    var splash by rememberSaveable { mutableStateOf(!stealthOn(ctx)) }

    // ---- Swipe left/right between tabs, with a slide-in animation ----
    val slide = remember { Animatable(0f) }
    var shownTab by remember { mutableIntStateOf(tab) }
    LaunchedEffect(tab) {
        val from = NavOrder.indexOf(shownTab)
        val to = NavOrder.indexOf(tab)
        shownTab = tab
        // Tab sits on the right of the wheel -> page slides in from the right; left tab -> from the left.
        val dir = when {
            from >= 0 && to >= 0 && from != to -> {
                var diff = to - from
                if (diff > 2) diff -= 5
                if (diff < -2) diff += 5
                if (diff > 0) 1f else -1f
            }
            to < 0 -> 1f      // Feed opens from the right
            from < 0 -> -1f   // coming back from Feed
            else -> 0f
        }
        if (dir != 0f) slide.snapTo(dir)
        slide.animateTo(0f, tween(380, easing = FastOutSlowInEasing))
    }
    fun swipe(step: Int) {
        val pos = NavOrder.indexOf(tab)
        if (pos < 0 || (tab == 4 && settingsSub != 0)) return
        val next = NavOrder[(pos + step + 5) % 5]
        go(next)
        if (next != 4) settingsSub = 0
        Lock.unlocked = false
    }

    Box(Modifier.fillMaxSize().background(Obsidian)) {
        ZBackdrop()
        Column(Modifier.fillMaxSize()) {
            Box(
                Modifier.weight(1f).fillMaxWidth()
                    .pointerInput(Unit) {
                        var total = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { total = 0f },
                            onDragEnd = { if (abs(total) > 72.dp.toPx()) swipe(if (total < 0f) 1 else -1) }
                        ) { _, dx -> total += dx }
                    }
                    .graphicsLayer {
                        translationX = slide.value * size.width
                        translationY = abs(slide.value) * 28.dp.toPx()   // slides in from the side and rises up a little
                        alpha = 1f - 0.6f * abs(slide.value)
                    }
            ) {
                when (tab) {
                    0 -> HomeScreen(
                        act = act,
                        ok = okN,
                        total = reqs.size,
                        tick = tick,
                        onTick = { tick++ },
                        openReadiness = { settingsSub = 2; go(4) },
                        roomCode = roomCode,
                        onNavigate = { go(it) }
                    )
                    1 -> ChatScreen(
                        ctx = ctx,
                        roomCode = roomCode,
                        onRoomChange = { roomCode = it },
                        onGoRooms = { go(2) }
                    )
                    2 -> RoomsScreen(
                        ctx = ctx,
                        activeRoom = roomCode,
                        onJoined = { c -> roomCode = c; go(1) },
                        onLeft = { roomCode = "" }
                    )
                    3 -> ProfileScreen(ctx)
                    5 -> FeedScreen(ctx, onOpenChat = { go(1) }, onOpenBoost = { go(0) })
                    else -> SettingsScreen(
                        act = act,
                        sub = settingsSub,
                        onSub = { settingsSub = it },
                        ok = okN,
                        total = reqs.size,
                        tick = tick,
                        launcher = launcher,
                        roomCode = roomCode,
                        onRoomCleared = { roomCode = "" },
                        onChanged = { tick++ }
                    )
                }
            }
            // Room reserved for the wheel; the wheel itself is drawn as an overlay below so it can never be pushed off screen.
            Spacer(Modifier.navigationBarsPadding().height(136.dp))
        }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            BottomNav(tab) {
                go(it)
                if (it != 4) settingsSub = 0
                Lock.unlocked = false
            }
        }
        if (splash) Splash { splash = false }
    }
}

@Composable
private fun Splash(done: () -> Unit) {
    var go by remember { mutableStateOf(false) }
    val fade by animateFloatAsState(if (go) 0f else 1f, tween(450), label = "splashAlpha")
    val inf = rememberInfiniteTransition(label = "splash")
    val pulse by inf.animateFloat(0.92f, 1.08f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse")
    val spin by inf.animateFloat(0f, 360f, infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "spin")
    LaunchedEffect(Unit) { delay(1300); go = true; delay(450); done() }
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = fade }.background(Obsidian)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { },
        contentAlignment = Alignment.Center
    ) {
        ZBackdrop()
        Column(
            Modifier.fillMaxSize().padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(Modifier.size(164.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize().graphicsLayer { scaleX = pulse; scaleY = pulse }) {
                    rotate(spin) {
                        drawCircle(
                            Brush.sweepGradient(listOf(ZGold, ZOrange, ZPink, ZViolet, Cyan, ZGold)),
                            radius = size.minDimension / 2f - 4.dp.toPx(),
                            style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                }
                Box(Modifier.graphicsLayer { scaleX = pulse; scaleY = pulse }) { ZBubble(90.dp, "♛", golden = true) }
            }
            Spacer(Modifier.height(26.dp))
            GradientText("Zentro Duo", 34.sp, ZGoldGradient, spacing = 2.sp)
            Text("Turbo ⚡", color = Cyan, fontSize = 18.sp, fontWeight = FontWeight.Black, letterSpacing = 4.sp)
            Spacer(Modifier.height(10.dp))
            Text("Connect  •  Boost  •  Explore", color = ZMuted, fontSize = 12.sp, letterSpacing = 1.sp)
            Spacer(Modifier.height(34.dp))
            CircularProgressIndicator(Modifier.size(28.dp), color = ZPink, trackColor = Color(0x22FFFFFF), strokeWidth = 3.dp)
            Spacer(Modifier.height(8.dp))
            Text("Loading...", color = ZMuted, fontSize = 11.sp)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen(
    act: ComponentActivity,
    ok: Int,
    total: Int,
    tick: Int,
    onTick: () -> Unit,
    openReadiness: () -> Unit,
    roomCode: String,
    onNavigate: (Int) -> Unit
) {
    val ctx: Context = act
    val scope = rememberCoroutineScope()
    var boosting by remember { mutableStateOf<PerfMode?>(null) }
    var showTuner by remember { mutableStateOf(false) }

    var freeRamMb by remember { mutableLongStateOf(Booster.freeRamMb(ctx)) }
    var totalRamGb by remember { mutableFloatStateOf(0f) }
    var freeStorageGb by remember { mutableFloatStateOf(0f) }
    var totalStorageGb by remember { mutableFloatStateOf(0f) }
    var tempC by remember { mutableFloatStateOf(Booster.batteryTemp(ctx)) }
    var pingMs by remember { mutableIntStateOf(-1) }
    var dataMb by remember { mutableFloatStateOf(0f) }
    var mode by remember(tick) { mutableStateOf(PerfEngine.mode(ctx)) }

    val lo = LocalLifecycleOwner.current
    LaunchedEffect(lo, tick) {
        lo.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                freeRamMb = Booster.freeRamMb(ctx)
                val mi = ActivityManager.MemoryInfo()
                ctx.getSystemService(ActivityManager::class.java)?.getMemoryInfo(mi)
                totalRamGb = mi.totalMem / (1024f * 1024f * 1024f)

                runCatching {
                    val sf = StatFs(Environment.getDataDirectory().path)
                    freeStorageGb = sf.availableBytes / (1024f * 1024f * 1024f)
                    totalStorageGb = sf.totalBytes / (1024f * 1024f * 1024f)
                }

                val rx = TrafficStats.getUidRxBytes(Process.myUid()).coerceAtLeast(0L)
                val tx = TrafficStats.getUidTxBytes(Process.myUid()).coerceAtLeast(0L)
                dataMb = (rx + tx) / (1024f * 1024f)

                tempC = Booster.batteryTemp(ctx)
                pingMs = Booster.ping()
                mode = PerfEngine.mode(ctx)
                delay(3000)
            }
        }
    }

    val frac = if (total == 0) 1f else ok.toFloat() / total
    val pct = (frac * 100f).roundToInt().coerceIn(0, 100)
    val prog by animateFloatAsState(frac, tween(850), label = "homeRing")
    val allOk = ok == total

    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        val headShape = RoundedCornerShape(24.dp)
        Row(
            Modifier.fillMaxWidth()
                .shadow(12.dp, headShape, ambientColor = ZViolet, spotColor = ZViolet)
                .clip(headShape)
                .background(ZGlassGradient)
                .border(1.dp, ZAuroraGradient, headShape)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ZBubble(42.dp, "♛", golden = true)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                GradientText("ZentroDuo", 19.sp, ZGoldGradient, 1.sp)
                Text("TURBO  •  PLAY  •  CONNECT  •  NAV4", color = Cyan, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
            }
            val badgeCol = if (allOk) ZGreen else ZOrange
            Row(
                Modifier.clip(RoundedCornerShape(14.dp))
                    .background(badgeCol.copy(alpha = 0.14f))
                    .border(1.dp, badgeCol.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                    .clickable { openReadiness() }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(badgeCol))
                Spacer(Modifier.width(6.dp))
                Text(if (allOk) "READY" else "$ok/$total", color = badgeCol, fontSize = 11.sp, fontWeight = FontWeight.Black)
            }
        }

        // Live device telemetry. RAM is calculated from Android's ActivityManager data;
        // ping comes from Booster.ping() and remains Offline when no measurement is available.
        val ramUsedPct = if (totalRamGb <= 0f) 0 else
            (((totalRamGb - freeRamMb / 1024f) / totalRamGb) * 100f).roundToInt().coerceIn(0, 100)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TurboMetricRing(
                label = "RAM",
                value = "$ramUsedPct%",
                progress = ramUsedPct / 100f,
                accent = ZPink
            )
            TurboMetricRing(
                label = "PING",
                value = if (pingMs < 0) "--" else "${pingMs}ms",
                progress = if (pingMs < 0) 0f else (1f - pingMs / 300f).coerceIn(0.05f, 1f),
                accent = Cyan
            )
        }

        // TURBO BOOST bar + live performance mode line
        TurboBoostBar { boosting = PerfEngine.mode(ctx) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(if (allOk) ZGreen else ZOrange))
            Spacer(Modifier.width(8.dp))
            Text("${mode.label} Performance Mode", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
        Neon("\uD83D\uDD14 Test Alarm", ZViolet, false) { Trigger.ring(ctx) }

        // Tool grid. Every tile runs the real action that used to live on the old stat cards.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HomeTile("Game Tuner", "Optimize FPS", ZGreen, 0, Modifier.weight(1f)) { showTuner = true }
            HomeTile("Duo Link", "Play Together", ZViolet, 1, Modifier.weight(1f)) {
                if (roomCode.isBlank()) onNavigate(2) else onNavigate(1)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HomeTile("Speed Up", "Boost Now", ZOrange, 2, Modifier.weight(1f)) {
                scope.launch {
                    val before = Booster.freeRamMb(ctx)
                    Booster.ramBoost(ctx, Prefs.launchPkg(ctx))
                    delay(350)
                    freeRamMb = Booster.freeRamMb(ctx)
                    val gained = (freeRamMb - before).coerceAtLeast(0L)
                    Toast.makeText(ctx, "RAM boosted (+$gained MB)", Toast.LENGTH_SHORT).show()
                }
            }
            HomeTile(
                "Network",
                if (pingMs < 0) "Offline" else if (pingMs <= 100) "Stable Connection" else "Weak Connection",
                ZBlue, 3, Modifier.weight(1f)
            ) {
                scope.launch {
                    pingMs = Booster.ping()
                    Toast.makeText(ctx, if (pingMs < 0) "Network offline" else "Live ping: $pingMs ms", Toast.LENGTH_SHORT).show()
                }
            }
        }

        LiveRoomsCard(
            ctx = ctx,
            roomCode = roomCode,
            onJoin = { onNavigate(2) },
            onOpenChat = { onNavigate(1) },
            onOpenFeed = { onNavigate(5) }
        )
        Neon("\uD83D\uDCF0 Open Gaming Feed", ZPink, false) { onNavigate(5) }
    }

    boosting?.let { m ->
        BoostDialog(m, Prefs.launchPkg(ctx), act) { r ->
            boosting = null
            freeRamMb = Booster.freeRamMb(ctx)
            tempC = r.batteryC
            onTick()
            Toast.makeText(ctx, "${r.mode.label} · +${r.freedMb} MB · ${r.hz} Hz", Toast.LENGTH_SHORT).show()
        }
    }

    if (showTuner) {
        ModalBottomSheet(onDismissRequest = { showTuner = false }, containerColor = ZSurfaceDeep) {
            Column(
                Modifier.fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                GameZone(act, tick)
                Telemetry(ctx) { onTick() }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

/** Circular gauge used on Home for RAM usage and ping. progress is 0f..1f. */
@Composable
private fun TurboMetricRing(
    label: String,
    value: String,
    progress: Float,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val anim by animateFloatAsState(progress.coerceIn(0f, 1f), tween(700), label = "metricRing")
    Box(modifier.size(120.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(6.dp)) {
            val sw = 9.dp.toPx()
            val arcSize = Size(size.width - sw, size.height - sw)
            val topLeft = Offset(sw / 2f, sw / 2f)
            drawArc(
                color = Color(0x22FFFFFF),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = sw, cap = StrokeCap.Round)
            )
            drawArc(
                color = accent,
                startAngle = -90f,
                sweepAngle = 360f * anim,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = sw, cap = StrokeCap.Round)
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Black, maxLines = 1)
            Text(label, color = ZMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        }
    }
}

@Composable
private fun TurboBoostBar(onClick: () -> Unit) {
    val h = androidx.compose.ui.platform.LocalHapticFeedback.current
    val shape = RoundedCornerShape(34.dp)
    Row(
        Modifier.fillMaxWidth().height(68.dp)
            .shadow(16.dp, shape, ambientColor = ZPink, spotColor = ZViolet)
            .clip(shape).background(ZGlassGradient)
            .border(1.5.dp, ZAuroraGradient, shape)
            .clickable {
                h.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                onClick()
            }
            .padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text("\uD83D\uDE80", fontSize = 28.sp)
        Text(
            "TURBO BOOST",
            style = TextStyle(
                brush = ZAuroraGradient, fontSize = 24.sp, fontWeight = FontWeight.Black,
                fontStyle = FontStyle.Italic, letterSpacing = 1.sp
            )
        )
        Text("\u00BB", color = Cyan, fontSize = 30.sp, fontWeight = FontWeight.Black)
    }
}

@Composable
private fun HomeTile(title: String, sub: String, accent: Color, icon: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    Row(
        modifier.height(84.dp)
            .shadow(10.dp, shape, ambientColor = accent, spotColor = accent)
            .clip(shape).background(ZGlassGradient)
            .border(1.dp, Brush.linearGradient(listOf(accent.copy(alpha = .75f), ZPink.copy(alpha = .25f), ZBlue.copy(alpha = .55f))), shape)
            .clickable(onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Canvas(Modifier.size(34.dp)) { drawHomeIcon(icon, accent) }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, color = ZMuted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        ChevronDot()
    }
}

@Composable
private fun ChevronDot() {
    Box(
        Modifier.size(26.dp).clip(CircleShape).background(Color(0x22FFFFFF)).border(1.dp, Color(0x55FFFFFF), CircleShape),
        contentAlignment = Alignment.Center
    ) { Text("\u203A", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Black) }
}

private fun DrawScope.drawHomeIcon(i: Int, c: Color) {
    val w = size.width; val h = size.height; val sw = 2.2.dp.toPx()
    fun cr(r: Float) = androidx.compose.ui.geometry.CornerRadius(r, r)
    when (i) {
        0 -> {   // gamepad
            drawRoundRect(c, Offset(w * .04f, h * .24f), Size(w * .92f, h * .52f), cr(w * .26f), Stroke(sw))
            drawLine(c, Offset(w * .26f, h * .42f), Offset(w * .26f, h * .6f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * .17f, h * .51f), Offset(w * .35f, h * .51f), sw, StrokeCap.Round)
            drawCircle(c, sw * .7f, Offset(w * .68f, h * .44f))
            drawCircle(c, sw * .7f, Offset(w * .78f, h * .56f))
        }
        1 -> rotate(-35f) {   // chain link
            drawRoundRect(c, Offset(w * .0f, h * .36f), Size(w * .56f, h * .28f), cr(h * .14f), Stroke(sw))
            drawRoundRect(c, Offset(w * .44f, h * .36f), Size(w * .56f, h * .28f), cr(h * .14f), Stroke(sw))
        }
        2 -> {   // lightning bolt
            val p = Path().apply {
                moveTo(w * .58f, h * .04f); lineTo(w * .2f, h * .56f); lineTo(w * .46f, h * .56f)
                lineTo(w * .38f, h * .96f); lineTo(w * .8f, h * .4f); lineTo(w * .54f, h * .4f); close()
            }
            drawPath(p, c)
        }
        else -> for (k in 0..3) {   // signal bars
            val x = w * (.12f + k * .22f)
            drawLine(c, Offset(x, h * .92f), Offset(x, h * (.7f - k * .2f)), 4.dp.toPx(), StrokeCap.Round)
        }
    }
}

/** Animated voice-wave bars; only animates while the member is live. */
@Composable
private fun LiveWave(color: Color, live: Boolean, modifier: Modifier = Modifier) {
    val t = if (live) rememberInfiniteTransition(label = "liveWave")
        .animateFloat(0f, 1f, infiniteRepeatable(tween(1000, easing = LinearEasing)), label = "w").value else 0f
    val base = floatArrayOf(.35f, .6f, .85f, 1f, .75f, .95f, .6f, .4f, .3f)
    Canvas(modifier) {
        val gap = size.width / base.size
        base.forEachIndexed { i, b ->
            val k = if (live) .45f + .55f * abs(sin((t + i * .13f) * 6.2832f)) else .3f
            val hh = size.height * b * k
            val x = gap * (i + .5f)
            drawLine(color.copy(alpha = if (live) 1f else .35f), Offset(x, (size.height - hh) / 2f), Offset(x, (size.height + hh) / 2f), 2.5.dp.toPx(), StrokeCap.Round)
        }
    }
}

/** Real members of the room the user is in (from the active Firebase/Appwrite backend). */
@Composable
private fun LiveRoomsCard(ctx: Context, roomCode: String, onJoin: () -> Unit, onOpenChat: () -> Unit, onOpenFeed: () -> Unit) {
    var members by remember(roomCode) { mutableStateOf<List<DuoMember>>(emptyList()) }
    DisposableEffect(roomCode, Bk.rev) {
        var h: Handle = Handle.NONE
        var gone = false
        if (roomCode.isNotBlank()) runCatching {
            val be = Backend.get(ctx)
            be.signIn(ctx) { err ->
                if (err == null && !gone) h = be.observeMembers(roomCode) { members = it }
            }
        }
        onDispose { gone = true; h.close() }
    }
    val me = uid()
    fun isLive(m: DuoMember) = m.status.isNotBlank() && m.status != "offline"
    val liveCount = members.count { isLive(it) }
    val shown = (members.filter { isLive(it) } + members.filter { !isLive(it) }).take(3)
    val label = when (Ids.modeOf(roomCode)) { 2 -> "Open Lobby"; 1 -> "Direct Duo"; else -> "Secret Room" }
    val waveColors = listOf(ZPink, Cyan, ZGreen)

    Glass(ZViolet) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("\u25C9", color = ZPink, fontSize = 18.sp)
                Spacer(Modifier.width(8.dp))
                Text(
                    "Live Duo Rooms & Gaming Feed", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                    maxLines = 2, modifier = Modifier.weight(1f).clickable(onClick = onOpenFeed)
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier.clip(RoundedCornerShape(16.dp)).border(1.dp, ZAuroraGradient, RoundedCornerShape(16.dp))
                        .clickable(onClick = onJoin).padding(horizontal = 12.dp, vertical = 7.dp)
                ) { Text("Join Now \u00BB", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
            }
            if (shown.isEmpty()) {
                Text(
                    if (roomCode.isBlank()) "No live room yet. Tap Join Now to create or join a duo room." else "Connecting to room\u2026",
                    color = ZMuted, fontSize = 12.sp
                )
            }
            shown.forEachIndexed { idx, m ->
                val on = isLive(m)
                val name = m.nick.ifBlank { m.zid.ifBlank { "Player" } }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color(0x66070A18))
                        .clickable(onClick = onOpenChat).padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ZRingAvatar(name, 42.dp, online = on)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (on) "\u25CF LIVE" else "OFFLINE", color = if (on) ZGreen else ZMuted, fontSize = 10.sp, fontWeight = FontWeight.Black)
                        Text(
                            if (m.uid == me) "$name (you)" else name,
                            color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        Text("$label \u00B7 $liveCount online", color = ZMuted, fontSize = 11.sp, maxLines = 1)
                    }
                    LiveWave(waveColors[idx % waveColors.size], on, Modifier.size(width = 64.dp, height = 28.dp))
                    Spacer(Modifier.width(8.dp))
                    ChevronDot()
                }
            }
        }
    }
}

@Composable
private fun QuickHomeTool(label: String, symbol: String, accent: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(15.dp)
    Column(modifier.shadow(7.dp, shape, ambientColor = accent, spotColor = accent).clip(shape)
        .background(ZGlassGradient).border(1.dp, accent.copy(alpha = .5f), shape)
        .clickable(onClick = onClick).padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(symbol, color = accent, fontSize = 20.sp, fontWeight = FontWeight.Black)
        Spacer(Modifier.height(4.dp))
        Text(label, color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun ProfileScreen(ctx: Context) {
    val zid = remember { Ids.myZid(ctx) }
    var nick by remember { mutableStateOf(Prefs.str(ctx, "nick").ifBlank { "Duo${zid.takeLast(4)}" }) }
    var editOpen by remember { mutableStateOf(false) }
    var draftNick by remember { mutableStateOf(nick) }
    val clipboard = ctx.getSystemService(ClipboardManager::class.java)

    // ---- Followers / Following (Firebase). Counts are live; everything is empty if Firebase isn't set up. ----
    var followers by remember { mutableIntStateOf(0) }
    var following by remember { mutableIntStateOf(0) }
    var xp by remember { mutableIntStateOf(0) }
    val level = Follow.levelOf(xp)
    val intoLevel = xp % Follow.XP_PER_LEVEL
    var myUid by remember { mutableStateOf<String?>(null) }
    var followId by remember { mutableStateOf("") }
    var listKind by remember { mutableStateOf<String?>(null) }
    var listItems by remember { mutableStateOf<List<Follow.Person>>(emptyList()) }
    var listLoading by remember { mutableStateOf(false) }
    fun openList(kind: String) {
        listKind = kind
        listItems = emptyList()
        listLoading = true
        val u = myUid
        if (u == null) {
            listLoading = false
        } else {
            val src = if (kind == "board") "following" else kind
            Follow.list(src, u) { r ->
                listItems = if (kind == "board") {
                    (r + Follow.Person(u, zid, "$nick (you)", xp, true)).sortedByDescending { it.xp }
                } else r
                listLoading = false
            }
        }
    }
    DisposableEffect(Unit) {
        var stop: () -> Unit = {}
        var gone = false
        Follow.ensureSignedIn { u ->
            if (u != null && !gone) {
                myUid = u
                stop = Follow.observe(u) { a, b, x -> followers = a; following = b; xp = x }
            }
        }
        onDispose { gone = true; stop() }
    }
    LaunchedEffect(myUid, nick) { myUid?.let { Follow.register(it, zid, nick) } }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        ZHeader("Verified Gaming Profile", "Your Zentro gaming identity")

        Glass(ZPink) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box {
                    ZRingAvatar(nick, 86.dp, ringBrush = ZGoldGradient, online = true)
                    Box(
                        Modifier.align(Alignment.BottomEnd).size(25.dp).clip(CircleShape)
                            .background(ZBlue).border(2.dp, ZSurfaceDeep, CircleShape),
                        contentAlignment = Alignment.Center
                    ) { Text("✓", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Black) }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(nick, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Black)
                    Spacer(Modifier.width(6.dp))
                    Text("✓", color = Cyan, fontSize = 16.sp, fontWeight = FontWeight.Black)
                }
                Text("VERIFIED ZENTRO GAMER", color = ZGold, fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 1.8.sp)
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(ZSurfaceDeep.copy(alpha = .72f))
                        .border(1.dp, Cyan.copy(alpha = .45f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("GAMER ID", color = ZMuted, fontSize = 9.sp, fontWeight = FontWeight.Black, letterSpacing = 1.5.sp)
                        Text(zid, color = Cyan, fontSize = 17.sp, fontWeight = FontWeight.Black)
                    }
                    MiniBtn("Copy ID", Cyan) {
                        clipboard?.setPrimaryClip(ClipData.newPlainText("Zentro Gamer ID", zid))
                        Toast.makeText(ctx, "Gamer ID copied", Toast.LENGTH_SHORT).show()
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    ProfileMetric("$level", "Level")
                    ProfileMetric("$followers", "Followers") { openList("followers") }
                    ProfileMetric("$following", "Following") { openList("following") }
                }
                Spacer(Modifier.height(14.dp))
                Neon("✎  EDIT PROFILE", ZViolet, true, Modifier.fillMaxWidth()) {
                    draftNick = nick
                    editOpen = true
                }
            }
        }

        Glass(Cyan) {
            Title("FOLLOW GAMERS", Cyan)
            Text(
                "Enter a friend's Gamer ID to follow them. Tap Followers or Following above to see the lists.",
                color = ZMuted, fontSize = 11.sp, modifier = Modifier.padding(vertical = 6.dp)
            )
            Field(followId, "Friend's Gamer ID") { followId = it.take(24) }
            Spacer(Modifier.height(8.dp))
            Neon("FOLLOW", Cyan, true, Modifier.fillMaxWidth()) {
                val u = myUid
                if (u == null) {
                    Toast.makeText(ctx, "Connecting... try again in a moment", Toast.LENGTH_SHORT).show()
                } else {
                    Follow.follow(u, followId) { ok, msg ->
                        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                        if (ok) followId = ""
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Neon("LEADERBOARD", ZGold, false, Modifier.fillMaxWidth()) { openList("board") }
        }

        Glass(Cyan) {
            Title("GAMER LEVEL", Cyan)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Level $level · ${Follow.levelTitle(level)}", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text("Earn 10 XP every minute the app is open. 1,000 XP = 1 level", color = ZMuted, fontSize = 10.sp)
                }
                ZBubble(42.dp, "⚡", golden = true)
            }
            Spacer(Modifier.height(9.dp))
            Box(Modifier.fillMaxWidth().height(9.dp).clip(CircleShape).background(Color.White.copy(alpha = .10f))) {
                Box(Modifier.fillMaxWidth((intoLevel / Follow.XP_PER_LEVEL.toFloat()).coerceIn(0.02f, 1f)).fillMaxHeight().clip(CircleShape).background(ZAuroraGradient))
            }
            Text("$intoLevel / ${Follow.XP_PER_LEVEL} XP", color = Cyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }

        Glass(ZViolet) {
            Title("MY BADGES", ZGold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("⚡" to "Turbo", "♛" to "Founder", "🎯" to "Sharpshooter", "🤝" to "Duo Pro").forEach { (symbol, label) ->
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(13.dp))
                            .background(ZSurfaceDeep.copy(alpha = .75f))
                            .border(1.dp, ZViolet.copy(alpha = .45f), RoundedCornerShape(13.dp))
                            .padding(vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(symbol, fontSize = 21.sp)
                        Text(label, color = Color.White, fontSize = 8.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
            Text("Badge display is ready; achievements can be connected next.", color = ZMuted, fontSize = 10.sp)
        }

        Glass(Cyan) {
            Title("MY GAMING SPACE", Cyan)
            Text("Your posts, rooms, friends and match achievements will appear here.", color = ZMuted, fontSize = 12.sp, lineHeight = 18.sp)
        }
    }

    if (editOpen) {
        AlertDialog(
            onDismissRequest = { editOpen = false },
            containerColor = ZSurfaceDeep,
            titleContentColor = ZGold,
            textContentColor = ZWhite,
            title = { GradientText("EDIT PROFILE", 18.sp, ZNeonGradient, 1.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Display name", color = ZMuted, fontSize = 11.sp)
                    Field(draftNick, "Enter gamer name") { draftNick = it.take(20) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val clean = draftNick.trim()
                    if (clean.isNotBlank()) {
                        nick = clean
                        Prefs.put(ctx, "nick", clean)
                        Toast.makeText(ctx, "Profile updated", Toast.LENGTH_SHORT).show()
                        editOpen = false
                    } else Toast.makeText(ctx, "Name cannot be empty", Toast.LENGTH_SHORT).show()
                }) { Text("Save", color = Cyan) }
            },
            dismissButton = { TextButton(onClick = { editOpen = false }) { Text("Cancel", color = ZMuted) } }
        )
    }

    listKind?.let { kind ->
        AlertDialog(
            onDismissRequest = { listKind = null },
            containerColor = ZSurfaceDeep,
            title = {
                GradientText(
                    when (kind) { "followers" -> "FOLLOWERS"; "board" -> "LEADERBOARD"; else -> "FOLLOWING" },
                    18.sp, ZNeonGradient, 1.sp
                )
            },
            text = {
                Column(
                    Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (listLoading) {
                        Text("Loading...", color = ZMuted, fontSize = 12.sp)
                    } else if (listItems.isEmpty()) {
                        Text(
                            if (kind == "followers") "No followers yet." else "You are not following anyone yet.",
                            color = ZMuted, fontSize = 12.sp
                        )
                    }
                    listItems.forEachIndexed { i, p ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(9.dp).clip(CircleShape).background(if (p.online) ZGreen else ZMuted.copy(alpha = 0.4f)))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    (if (kind == "board") "${i + 1}. " else "") + p.nick.ifBlank { "Player" },
                                    color = Color.White, fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "Lv ${Follow.levelOf(p.xp)} · ${p.xp} XP" + (if (p.zid.isNotBlank()) " · ${p.zid}" else ""),
                                    color = Cyan, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (kind == "following") {
                                TextButton(onClick = {
                                    val u = myUid
                                    if (u != null) Follow.unfollow(u, p.uid) { ok -> if (ok) openList("following") }
                                }) { Text("Unfollow", color = Crimson) }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { listKind = null }) { Text("Close", color = Cyan) } }
        )
    }
}

@Composable
private fun ProfileMetric(value: String, label: String, onClick: (() -> Unit)? = null) {
    val m = if (onClick != null) Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick) else Modifier
    Column(m.padding(horizontal = 10.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Black)
        Text(label, color = ZMuted, fontSize = 10.sp)
    }
}

private val NavPalette = listOf(
    Color(0xFF2DE2FF) to Color(0xFF7A4BFF), // 0 Home
    Color(0xFFFF3FA4) to Color(0xFFFFB02E), // 1 Chat
    Color(0xFF35E08A) to Color(0xFF2DE2FF), // 2 Rooms
    Color(0xFFC4A8FF) to Color(0xFFFF3FA4), // 3 Profile
    Color(0xFFFFB02E) to Color(0xFFFF3FA4)  // 4 Settings
)

/** Order on the wheel: Home, Chat, Rooms, Settings, Profile (values are tab ids). */
private val NavOrder = listOf(0, 1, 2, 4, 3)

private class Floaty(val kind: Int, val born: Long, val seed: Int)

private val NavGold = Color(0xFFFFE2A0)

/**
 * Rotating wheel navigation with a gold rim. The tapped tab turns to the centre and releases a stream of
 * bubbles, hearts and roses that float up and fade. Signature is unchanged.
 */
@Composable
private fun BottomNav(selected: Int, onSelect: (Int) -> Unit) {
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val selPos = NavOrder.indexOf(selected)
    var target by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(selPos) {
        if (selPos >= 0) {
            var diff = (selPos - target) % 5f
            if (diff > 2.5f) diff -= 5f
            if (diff < -2.5f) diff += 5f
            target += diff
        }
    }
    val rot by animateFloatAsState(target, spring(dampingRatio = 0.62f, stiffness = 180f), label = "wheelRot")
    val spin by rememberInfiniteTransition(label = "ring").animateFloat(
        0f, 360f, infiniteRepeatable(tween(8000, easing = LinearEasing)), label = "spin"
    )
    val floaties = remember { mutableStateListOf<Floaty>() }
    var clock by remember { mutableLongStateOf(0L) }
    LaunchedEffect(floaties.size) {
        while (floaties.isNotEmpty()) {
            withFrameNanos { clock = System.nanoTime() / 1_000_000L }
            floaties.removeAll { clock - it.born > 1400L }
        }
    }

    // Not clipped as a whole, so the floating hearts can rise above the bar.
    Box(Modifier.fillMaxWidth().navigationBarsPadding()) {
    BoxWithConstraints(Modifier.fillMaxWidth().height(136.dp)) {
        val cx = maxWidth.value / 2f
        val cy = 52f
        val rad = 140f

        Canvas(Modifier.fillMaxSize().clipToBounds()) {
            val r = 170.dp.toPx()
            val c = Offset(size.width / 2f, 30.dp.toPx() + r)
            drawCircle(
                Brush.radialGradient(
                    listOf(Color(0xFF4A2178), Color(0xFF1C0C36), Color(0xFF07040D)),
                    center = Offset(c.x, c.y - r), radius = r
                ),
                radius = r, center = c
            )
            drawCircle(NavGold.copy(alpha = 0.18f), radius = r, center = c, style = Stroke(9.dp.toPx()))
            drawCircle(NavGold, radius = r, center = c, style = Stroke(2.dp.toPx()))
        }

        Canvas(Modifier.fillMaxSize()) {
            val rc = Offset(size.width / 2f, cy.dp.toPx())
            drawCircle(NavGold.copy(alpha = 0.13f), radius = 52.dp.toPx(), center = rc)   // soft glow behind the selected tab
            rotate(spin, rc) {
                drawCircle(
                    NavGold.copy(alpha = 0.8f), radius = 41.dp.toPx(), center = rc,
                    style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 12f)))
                )
            }
        }

        NavOrder.forEachIndexed { p, tabId ->
            var d = p - rot
            d = ((d + 2.5f) % 5f + 5f) % 5f - 2.5f
            val a = d * 0.46f
            val close = 1f - abs(d).coerceAtMost(1f)
            val box = 46f + 16f * close
            val x = cx + rad * sin(a)
            val y = cy + rad * (1f - cos(a)) * 1.15f
            val shape = RoundedCornerShape(19.dp)
            val colors = if (close > 0.5f) listOf(Color(0xFFC0267A), Color(0xFF5A1FB0), Color(0xFF1B0B45))
            else listOf(Color(0xFF35214F), Color(0xFF0E0819))
            Box(
                Modifier.offset((x - box / 2f).dp, (y - box / 2f).dp).size(box.dp)
                    .shadow((6f + 14f * close).dp, shape, ambientColor = NavGold, spotColor = NavGold)
                    .clip(shape)
                    .background(Brush.linearGradient(colors))
                    .border((1f + close).dp, NavGold.copy(alpha = 0.5f + 0.5f * close), shape)
                    .clickable {
                        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        val now = System.nanoTime() / 1_000_000L
                        repeat(26) { floaties.add(Floaty(it % 4, now + it * 35L, Random.nextInt())) }
                        onSelect(tabId)
                    },
                contentAlignment = Alignment.Center
            ) {
                Canvas(Modifier.size((21f + 6f * close).dp)) { drawNavIcon(tabId, Color.White) }
            }
        }

        // Floating bubbles, hearts and roses
        Canvas(Modifier.fillMaxSize()) {
            val s = 1.dp.toPx()
            floaties.forEach { f ->
                val t = (clock - f.born) / 1000f
                if (t < 0f || t > 1.3f) return@forEach
                val rnd = Random(f.seed)
                val drift = (rnd.nextFloat() - 0.5f) * 90f
                val speed = 80f + rnd.nextFloat() * 70f
                val r = (6f + rnd.nextFloat() * 5f) * s
                val x = size.width / 2f + (drift * t + sin(t * 6f + rnd.nextFloat() * 6f) * 7f) * s
                val y = (cy - 14f - speed * t) * s
                val alpha = ((1.3f - t) / 0.45f).coerceIn(0f, 1f)
                val at = Offset(x, y)
                when (f.kind) {
                    1 -> floatHeart(at, r, alpha)
                    3 -> floatRose(at, r, alpha)
                    else -> floatBubble(at, r, alpha)
                }
            }
        }

        val centerTab = NavOrder[Math.round(rot).mod(5)]
        Text(
            NavTab.entries[centerTab].label, color = NavGold, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)
        )
    }
    }
}

private fun DrawScope.floatBubble(c: Offset, r: Float, a: Float) {
    drawCircle(
        Brush.radialGradient(
            0f to Color.White.copy(alpha = 0.25f * a), 0.65f to Color(0x2278D2FF).copy(alpha = 0.10f * a),
            0.88f to Color(0xFFFFAAEB).copy(alpha = 0.35f * a), 1f to Color.White.copy(alpha = 0.9f * a),
            center = c, radius = r
        ),
        radius = r, center = c
    )
    drawCircle(Color.White.copy(alpha = a), radius = r * 0.2f, center = Offset(c.x - r * 0.35f, c.y - r * 0.4f))
}

private fun DrawScope.floatHeart(c: Offset, r: Float, a: Float) {
    val heart = Path().apply {
        moveTo(c.x, c.y + r * 0.85f)
        cubicTo(c.x - r * 1.6f, c.y - r * 0.15f, c.x - r * 0.75f, c.y - r * 1.35f, c.x, c.y - r * 0.45f)
        cubicTo(c.x + r * 0.75f, c.y - r * 1.35f, c.x + r * 1.6f, c.y - r * 0.15f, c.x, c.y + r * 0.85f)
        close()
    }
    drawCircle(Color(0xFFFF3D80).copy(alpha = 0.22f * a), radius = r * 1.4f, center = c)
    drawPath(
        heart,
        Brush.radialGradient(
            listOf(Color(0xFFFFE3EE), Color(0xFFFF5F98), Color(0xFFD9104F)),
            center = Offset(c.x - r * 0.35f, c.y - r * 0.45f), radius = r * 1.7f
        ),
        alpha = a
    )
}

private fun DrawScope.floatRose(c: Offset, r: Float, a: Float) {
    drawCircle(
        Brush.radialGradient(listOf(Color(0xFFFF6B9D), Color(0xFFB0083F)), center = c, radius = r),
        radius = r, center = c, alpha = a
    )
    for (i in 0 until 5) {
        val k = r * (0.2f + i * 0.14f)
        drawArc(
            Color(0xFFFFC2D5).copy(alpha = a), startAngle = i * 137f, sweepAngle = 160f, useCenter = false,
            topLeft = Offset(c.x - k, c.y - k), size = Size(k * 2f, k * 2f),
            style = Stroke(r * 0.1f, cap = StrokeCap.Round)
        )
    }
}

private fun DrawScope.drawNavIcon(i: Int, c: Color) {
    val w = size.width; val hh = size.height
    when (i) {
        0 -> {
            val p = Path().apply {
                moveTo(w * .5f, hh * .08f); lineTo(w * .94f, hh * .48f); lineTo(w * .8f, hh * .48f); lineTo(w * .8f, hh * .92f)
                lineTo(w * .58f, hh * .92f); lineTo(w * .58f, hh * .62f); lineTo(w * .42f, hh * .62f); lineTo(w * .42f, hh * .92f)
                lineTo(w * .2f, hh * .92f); lineTo(w * .2f, hh * .48f); lineTo(w * .06f, hh * .48f); close()
            }
            drawPath(p, c)
        }
        1 -> {
            drawRoundRect(
                c,
                topLeft = Offset(w * 0.08f, hh * 0.14f),
                size = Size(w * 0.84f, hh * 0.6f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.2f, w * 0.2f)
            )
            val tail = Path().apply {
                moveTo(w * 0.24f, hh * 0.7f)
                lineTo(w * 0.16f, hh * 0.9f)
                lineTo(w * 0.44f, hh * 0.72f)
                close()
            }
            drawPath(tail, c)
        }
        2 -> {
            drawCircle(c, w * 0.18f, Offset(w * 0.36f, hh * 0.3f))
            drawCircle(c.copy(alpha = 0.7f), w * 0.15f, Offset(w * 0.68f, hh * 0.34f))
            drawArc(c, 180f, 180f, true, Offset(w * 0.12f, hh * 0.54f), Size(w * 0.48f, hh * 0.46f))
            drawArc(c.copy(alpha = 0.7f), 180f, 180f, true, Offset(w * 0.48f, hh * 0.58f), Size(w * 0.4f, hh * 0.4f))
        }
        3 -> {
            drawCircle(c, w * .19f, Offset(w * .5f, hh * .30f))
            drawArc(c, 180f, 180f, true, Offset(w * .16f, hh * .48f), Size(w * .68f, hh * .48f))
        }
        5 -> {
            drawRoundRect(
                c,
                topLeft = Offset(w * 0.1f, hh * 0.1f),
                size = Size(w * 0.8f, hh * 0.8f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.22f, w * 0.22f),
                style = Stroke(w * 0.12f)
            )
            drawCircle(c, w * 0.16f, Offset(w * 0.5f, hh * 0.5f), style = Stroke(w * 0.1f))
        }
        else -> {
            val ctr = Offset(w / 2f, hh / 2f)
            drawCircle(c, w * .22f, ctr, style = Stroke(w * .12f))
            for (k in 0 until 8) {
                val a = k * Math.PI / 4
                drawLine(c,
                    Offset(ctr.x + (w * .3f * cos(a)).toFloat(), ctr.y + (w * .3f * sin(a)).toFloat()),
                    Offset(ctr.x + (w * .45f * cos(a)).toFloat(), ctr.y + (w * .45f * sin(a)).toFloat()),
                    strokeWidth = w * .13f, cap = StrokeCap.Round)
            }
        }
    }
}

@Composable
fun SettingsNavRow(title: String, sub: String, accent: Color, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(ZGlassGradient)
            .border(1.dp, accent.copy(alpha = 0.45f), shape)
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(sub, color = ZMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text("›", color = accent, fontSize = 22.sp, fontWeight = FontWeight.Black)
    }
}

@Composable
fun ProfileInfoRow(label: String, value: String, color: Color) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = ZMuted, fontSize = 12.sp)
        Text(value, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private class Req(val n: String, val ok: Boolean, val g: () -> Unit)

private fun buildReqs(ctx: Context, launcher: ManagedActivityResultLauncher<Array<String>, Map<String, Boolean>>): List<Req> {
    fun p(x: String) = ContextCompat.checkSelfPermission(ctx, x) == PackageManager.PERMISSION_GRANTED
    fun go(a: String, pkg: Boolean = true) = ctx.startActivity(Intent(a).apply {
        if (pkg) data = Uri.parse("package:${ctx.packageName}"); addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    })
    val offline = Prefs.bool(ctx, "offline", false)
    val sms = arrayOf(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
    return buildList {
        if (Build.VERSION.SDK_INT >= 33) add(
            Req("POST_NOTIFICATIONS", p(Manifest.permission.POST_NOTIFICATIONS),
                { launcher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) })
        )
        add(Req("SYSTEM_ALERT_WINDOW (overlay)", Settings.canDrawOverlays(ctx), { go(Settings.ACTION_MANAGE_OVERLAY_PERMISSION) }))
        add(
            Req("DND ACCESS (notification policy)", ctx.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted,
                { go(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS, false) })
        )
        add(Req("WRITE_SETTINGS (brightness)", Settings.System.canWrite(ctx), { go(Settings.ACTION_MANAGE_WRITE_SETTINGS) }))
        add(
            Req("IGNORE BATTERY OPTIMIZATION", ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName),
                { go(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) })
        )
        add(
            Req("NOTIFICATION ACCESS (Free Fire alarm)", NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName),
                { go(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, false) })
        )
        if (Build.VERSION.SDK_INT >= 34) add(
            Req("FULL SCREEN ALARM (lock screen)", ctx.getSystemService(NotificationManager::class.java).canUseFullScreenIntent(),
                { go(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT) })
        )
        if (offline) sms.forEach { x -> add(Req(x.substringAfterLast('.'), p(x), { launcher.launch(sms) })) }
    }
}

@Composable
fun Readiness(ctx: Context, tick: Int, launcher: ManagedActivityResultLauncher<Array<String>, Map<String, Boolean>>) {
    val rows = remember(tick) { buildReqs(ctx, launcher) }
    val okN = rows.count { it.ok }
    Glass(if (okN == rows.size) Cyan else Crimson) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Title("SYSTEM READINESS")
            Text("$okN/${rows.size}", color = if (okN == rows.size) Cyan else Crimson, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.height(8.dp))
        rows.forEach { r ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(if (r.ok) Cyan else Crimson))
                Spacer(Modifier.width(10.dp))
                Text(r.n, color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                if (!r.ok) Text(
                    "GRANT",
                    color = Crimson,
                    fontWeight = FontWeight.Black,
                    fontSize = 12.sp,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).border(1.dp, Crimson, RoundedCornerShape(8.dp))
                        .combinedClickableSafe(r.g).padding(horizontal = 10.dp, vertical = 5.dp)
                )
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
    if (n.length < 5) {
        Toast.makeText(ctx, "Save partner's number first", Toast.LENGTH_SHORT).show()
        return
    }
    if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
        Toast.makeText(ctx, "Grant SEND_SMS first", Toast.LENGTH_SHORT).show()
        return
    }
    runCatching {
        val sm = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
        sm.sendTextMessage(n, null, code, null, null)
        Toast.makeText(ctx, "Duo ring sent via SMS ⚡", Toast.LENGTH_SHORT).show()
    }.onFailure { Toast.makeText(ctx, "SMS failed: ${it.message}", Toast.LENGTH_LONG).show() }
}

@Composable
fun zSwitchColors() = SwitchDefaults.colors(
    checkedTrackColor = ZPink, checkedThumbColor = Color.White,
    checkedBorderColor = Color.Transparent, uncheckedTrackColor = Color(0x33FFFFFF), uncheckedThumbColor = ZMuted,
    uncheckedBorderColor = Color(0x44FFFFFF)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutomationEngine(
    ctx: Context,
    launcher: ManagedActivityResultLauncher<Array<String>, Map<String, Boolean>>,
    tick: Int,
    changed: () -> Unit
) {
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
                    if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
                }
            }.getOrNull() ?: "Custom siren"
            Prefs.put(ctx, "siren_uri", uri.toString()); Prefs.put(ctx, "siren_name", name); sirenName = name
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Glass(Crimson) {
            Title("ALARM ENGINE · ACTIONS", Crimson)
            Text(
                "On any trigger: alarm volume → 100%, siren loops, vibration, screen wakes with full-screen alert.",
                color = Color(0xCCFFFFFF), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp, bottom = 10.dp)
            )
            Neon("TEST ALARM NOW", Crimson) { Trigger.ring(ctx) }
            Spacer(Modifier.height(12.dp))
            Text("SIREN: $sirenName", color = Color.White, fontSize = 13.sp, maxLines = 1)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Neon("PICK MP3", Cyan, false, Modifier.weight(1f)) { pick.launch(arrayOf("audio/*")) }
                Neon("USE DEFAULT", Cyan, false, Modifier.weight(1f)) {
                    Prefs.put(ctx, "siren_uri", ""); Prefs.put(ctx, "siren_name", "Built-in siren"); sirenName = "Built-in siren"
                }
            }
        }

        Glass(Cyan) {
            Title("TRIGGER 1 · FREE FIRE NOTIFICATION")
            Text(
                "Rings when Free Fire India, MAX or Normal (or any app you add) posts a matching notification. Needs internet ON; Free Fire can be closed.",
                color = Color(0xCCFFFFFF), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)
            )
            ZSwitchRow("Rule enabled", ffl) { ffl = it; Prefs.put(ctx, "ffl", it) }
            if (ffl) {
                if (!access) Neon("GRANT NOTIFICATION ACCESS", Crimson) {
                    ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } else Text("● Listening for Free Fire notifications", color = Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Field(kw, "Keywords (comma separated)") { kw = it; Prefs.put(ctx, "ff_kw", it) }
                ZSwitchRow("Trigger on ANY Free Fire notification", ffAny) { ffAny = it; Prefs.put(ctx, "ff_any", it) }
                val pm = ctx.packageManager
                val inst = Prefs.FF_PKGS.mapNotNull { p ->
                    if (pm.getLaunchIntentForPackage(p) == null) null
                    else when (p) { "com.dts.freefireind" -> "India"; "com.dts.freefiremax" -> "MAX"; else -> "Normal" }
                }
                Text(
                    "Installed: ${if (inst.isEmpty()) "no Free Fire found" else inst.joinToString(" · ")}  (all 3 versions are always watched)",
                    color = Color(0x99FFFFFF), fontSize = 11.sp, modifier = Modifier.padding(vertical = 4.dp)
                )
                Spacer(Modifier.height(6.dp))
                Text("EXTRA WATCHED APPS (keyword match required) · tap ✕ to remove", color = Color(0xCCFFFFFF), fontSize = 11.sp)
                watch.forEach { p ->
                    val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() }.getOrDefault(p)
                    Text(
                        "✕  $label", color = Crimson, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.combinedClickableSafe { watch = watch - p; Prefs.put(ctx, "watch_pkgs", watch.joinToString(",")) }.padding(vertical = 6.dp)
                    )
                }
                Spacer(Modifier.height(4.dp))
                Neon("+ ADD APP TO WATCH", Cyan, false) { picker = true }
                if (picker) ModalBottomSheet(onDismissRequest = { picker = false }, containerColor = ZSurface) {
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
                if (ffLog.isEmpty()) Text(
                    "Nothing captured yet. After one real invite, refresh and tune the keywords to match its text.",
                    color = Color(0x88FFFFFF), fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp)
                )
                ffLog.forEach { Text("• $it", color = Color.White, fontSize = 12.sp, maxLines = 2, modifier = Modifier.padding(top = 4.dp)) }
            }
        }

        Glass(Crimson) {
            Title("TRIGGER 2 · OFFLINE SMS", Crimson)
            Text(
                "Rings when an SMS containing your keyword arrives. Works with Wi-Fi and mobile data fully OFF.",
                color = Color(0xCCFFFFFF), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp)
            )
            ZSwitchRow("Rule enabled", sms) {
                sms = it; Prefs.put(ctx, "offline", it); changed()
                if (it) launcher.launch(arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS))
            }
            if (sms) {
                Field(code, "Secret SMS keyword") { code = it; Prefs.put(ctx, "code", it) }
                Spacer(Modifier.height(8.dp))
                Field(num, "Partner phone number (filter)") { num = it; Prefs.put(ctx, "partner", it) }
                ZSwitchRow("Allow ANY number with the keyword", any) { any = it; Prefs.put(ctx, "any", it) }
                Spacer(Modifier.height(6.dp))
                Neon("SHARE INVITE TEXT", Cyan, false) {
                    val c = Prefs.str(ctx, "code", Prefs.CODE_DEFAULT).ifBlank { Prefs.CODE_DEFAULT }
                    val msg = "Text $c to my number to ring my phone offline 🔥 (Free Fire duo!)"
                    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("duo", msg))
                    Toast.makeText(ctx, "Invite copied", Toast.LENGTH_SHORT).show()
                    ctx.startActivity(
                        Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, msg), "Share invite")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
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
            Column(
                Modifier.width(110.dp).clip(s).background(Color(0x14FFFFFF))
                    .border(if (on) 2.dp else 1.dp, if (on) Cyan else Color(0x33FFFFFF), s)
                    .combinedClickable(
                        onClick = { sel = pkg; Prefs.put(ctx, "sel", pkg) },
                        onLongClick = { games = games - pkg; Prefs.put(ctx, "games", games.joinToString(",")) }
                    ).padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                icon?.let { Image(it, null, Modifier.size(64.dp).clip(RoundedCornerShape(16.dp))) }
                Spacer(Modifier.height(6.dp))
                Text(label, color = Color.White, fontSize = 12.sp, maxLines = 1, fontWeight = FontWeight.Bold)
            }
        }
        item {
            Box(
                Modifier.size(width = 110.dp, height = 120.dp).clip(RoundedCornerShape(20.dp))
                    .border(1.dp, Crimson, RoundedCornerShape(20.dp))
                    .combinedClickable(onClick = { sheet = true }),
                contentAlignment = Alignment.Center
            ) {
                Text("+ ADD\nGAME", color = Crimson, fontWeight = FontWeight.Black, fontSize = 14.sp, textAlign = TextAlign.Center)
            }
        }
    }
    if (sheet) ModalBottomSheet(onDismissRequest = { sheet = false }, containerColor = ZSurface) {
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
            pm.getInstalledApplications(0)
                .filter { pm.getLaunchIntentForPackage(it.packageName) != null && it.packageName != ctx.packageName }
                .map { pm.getApplicationLabel(it).toString() to it.packageName }
                .sortedBy { it.first.lowercase() }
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
            if (m == PerfMode.BALANCE) scope.launch {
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
            Switch(auto, { auto = it; Prefs.put(ctx, k + "auto", it); Booster.brightness(ctx, bright, it) }, colors = zSwitchColors())
        }
        Spacer(Modifier.height(10.dp))
        Text("SENSITIVITY GUIDE PRESET (saved per game)", color = Color(0xCCFFFFFF), fontSize = 11.sp)
        Spacer(Modifier.height(6.dp))
        Seg(presets, preset) { preset = it; Prefs.put(ctx, k + "ps", it) }
        Text(
            "Profile: ${presets[preset]} @ ${(sens * 100).toInt()} — enter this in the game's own sensitivity settings.",
            color = Color(0x99FFFFFF), fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp)
        )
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
            }, colors = zSwitchColors())
        }
        Neon("LAUNCH & BOOST", PerfMode.of(mode).color) {
            if (ctx.packageManager.getLaunchIntentForPackage(pkg) == null) {
                Toast.makeText(ctx, "Game not installed", Toast.LENGTH_SHORT).show()
                return@Neon
            }
            val m = PerfMode.of(mode)
            PerfEngine.setMode(ctx, m, pkg)
            if (m != PerfMode.ULTRA) Booster.brightness(ctx, bright, auto)
            afterBoost = {
                if (m != PerfMode.ULTRA) Booster.musicVol(ctx, audio)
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
    Text(v, color = c, fontSize = 15.sp, fontWeight = FontWeight.Black)
    Text(l, color = Color(0x99FFFFFF), fontSize = 11.sp)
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
            while (true) {
                t = Booster.batteryTemp(ctx); ram = Booster.freeRamMb(ctx); th = Booster.thermal(ctx); ping = Booster.ping()
                delay(3000)
            }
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
        val warn = PerfEngine.guard(ctx, t)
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
