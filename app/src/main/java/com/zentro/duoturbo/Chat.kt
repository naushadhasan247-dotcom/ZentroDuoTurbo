package com.zentro.duoturbo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val images = LruCache<String, ImageBitmap>(30)
private suspend fun bytesOf(m: DuoMsg): ByteArray = withContext(Dispatchers.IO) {
    if (m.url.isNotBlank()) URL(m.url).readBytes() else Base64.decode(m.data, Base64.NO_WRAP)
}

/** Max 800px, about 150KB JPEG. ImageDecoder (Android 9+) also applies photo rotation. */
internal fun compress(c: Context, uri: Uri): ByteArray {
    val bmp = if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.contentResolver, uri)) { d, info, _ ->
        val scale = minOf(1f, 800f / maxOf(info.size.width, info.size.height))
        d.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    } else {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        c.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, o) }
        val opt = BitmapFactory.Options().apply { inSampleSize = 1; while (maxOf(o.outWidth, o.outHeight) / inSampleSize > 800) inSampleSize *= 2 }
        c.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, opt)!! }
    }
    var q = 85
    var out: ByteArray
    do { val b = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.JPEG, q, b); out = b.toByteArray(); q -= 10 } while (out.size > 150_000 && q > 30)
    return out
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Chat(ctx: Context, code: String, left: () -> Unit) {
    fun toast(t: String) = Toast.makeText(ctx, t, Toast.LENGTH_SHORT).show()
    val be = remember(code) { Backend.get(ctx) }
    val scope = rememberCoroutineScope()
    val nick = Prefs.str(ctx, "nick")
    val slot = Prefs.str(ctx, "slot", "a")
    val myZid = remember { Ids.myZid(ctx) }
    val mode = Ids.modeOf(code)               // 0 Secret Room, 1 Direct ID, 2 Open Lobby
    var raw by remember { mutableStateOf(listOf<DuoMsg>()) }
    var members by remember { mutableStateOf(listOf<DuoMember>()) }
    var draft by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf("") }
    var zoom by remember { mutableStateOf<ImageBitmap?>(null) }
    var visible by remember { mutableStateOf(true) }
    var recording by remember { mutableStateOf(false) }
    var secs by remember { mutableIntStateOf(0) }
    var slide by remember { mutableFloatStateOf(0f) }
    var lastRing by remember { mutableLongStateOf(0L) }
    var vanish by remember { mutableStateOf(false) }
    var card by remember { mutableStateOf(false) }
    var once by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<Pair<DuoMsg, ImageBitmap>?>(null) }
    var fx by remember { mutableIntStateOf(Prefs.int(ctx, "fx", 0)) }
    var dev by remember { mutableStateOf<DuoDevice?>(null) }
    var autoTr by remember { mutableStateOf(Prefs.bool(ctx, "autotr", true)) }
    var menu by remember { mutableStateOf(false) }
    var pickBlock by remember { mutableStateOf(false) }
    var showBlocked by remember { mutableStateOf(false) }

    // ---- who is the other person, and have I blocked them? ----
    val peerZid: String? = if (mode == 1) Ids.peerOf(code, myZid) else null
    val peerMember: DuoMember? = when (mode) {
        1 -> members.firstOrNull { it.slot == peerZid }
        0 -> members.firstOrNull { it.uid != uid() }
        else -> null
    }
    val blockZid: String? = if (mode == 1) peerZid else peerMember?.zid?.ifBlank { null }
    val peerSlot: String? = when (mode) { 1 -> peerZid; 0 -> if (slot == "a") "b" else "a"; else -> null }
    val peerBlocked = mode != 2 && blockZid != null && Blocks.has(ctx, blockZid)
    val canSend = !peerBlocked
    val msgs = raw.filter { !Blocks.has(ctx, it.zid) }       // blocked users' messages and media vanish immediately

    val statusText = peerMember?.let { when (it.status) { "online" -> "Online"; "typing" -> "Typing..."; "recording" -> "Recording audio..."; else -> "Offline" } }
    val partner = if (mode == 2) "${members.count { it.status.isNotBlank() && it.status != "offline" }} online"
        else if (peerMember == null) (if (mode == 1) "waiting for ${peerZid ?: "friend"}…" else "waiting for partner…")
        else peerMember.nick + " · " + statusText
    val title = when (mode) { 0 -> "$code · $partner"; 1 -> "DIRECT · $partner"; else -> "OPEN LOBBY · $partner" }

    DisposableEffect(code) {
        val h = if (mode == 2) Handle.NONE else be.observeDevice(code) { l -> dev = l.firstOrNull { it.slot != slot } }
        if (mode != 2) publishStatus(ctx)
        onDispose { h.close() }
    }
    fun remove(m: DuoMsg) {
        be.delete(code, m); File(ctx.cacheDir, "v_${m.id}.m4a").delete(); File(ctx.cacheDir, "v_${m.id}.wav").delete(); images.remove(m.id)
    }
    fun purge() { if (mode != 2 && !Lock.picking) raw.filter { it.vanish && (it.seen || it.from != uid()) }.forEach { remove(it) } }
    DisposableEffect(code) {
        val h = if (mode == 2) Handle.NONE else be.observeVanish(code) { vanish = it }
        onDispose { h.close() }
    }
    fun status(s: String) { be.setStatus(code, slot, s) }
    fun base(type: String) = mapOf<String, Any>("from" to (uid() ?: ""), "zid" to myZid, "nick" to nick, "type" to type, "reply" to reply, "vanish" to vanish)
    fun send(t: String, secret: Boolean = false) {
        if (t.isBlank() || !canSend) return
        be.send(code, base("text") + mapOf("text" to t.take(300), "secret" to secret), ::toast)
        reply = ""
    }

    // ---- voice recorder ----
    val rec = remember { arrayOfNulls<MediaRecorder>(1) }
    val wave = remember { mutableListOf<Int>() }
    var started by remember { mutableLongStateOf(0L) }
    val file = remember { File(ctx.cacheDir, "voice.m4a") }
    fun finish(keep: Boolean) {
        val r = rec[0] ?: return
        rec[0] = null; recording = false; slide = 0f
        val ms = SystemClock.elapsedRealtime() - started
        val ok = runCatching { r.stop() }.isSuccess
        r.release(); status("online")
        if (keep && ok && ms >= 800 && canSend) {
            val bars = wave.chunked((wave.size / 30).coerceAtLeast(1)).map { it.max() }.joinToString(",")
            be.sendMedia(code, file.readBytes(), "m4a", base("voice") + mapOf("dur" to (ms / 1000).toInt().coerceIn(1, 30), "wave" to bars, "fx" to fx), ::toast)
            reply = ""
        }
    }
    fun start() {
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else @Suppress("DEPRECATION") MediaRecorder()
        runCatching {
            r.setAudioSource(MediaRecorder.AudioSource.MIC); r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC); r.setAudioEncodingBitRate(32000); r.setAudioSamplingRate(22050)
            r.setOutputFile(file.absolutePath); r.prepare(); r.start()
            rec[0] = r; wave.clear(); started = SystemClock.elapsedRealtime(); secs = 0; recording = true; status("recording")
        }.onFailure { r.release(); toast("Mic unavailable") }
    }
    LaunchedEffect(recording) {
        while (recording) {
            delay(150)
            rec[0]?.let { wave.add((it.maxAmplitude / 1000).coerceIn(1, 20)) }
            secs = ((SystemClock.elapsedRealtime() - started) / 1000).toInt()
            if (secs >= 30) finish(true)
        }
    }
    val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { toast(if (it) "Now hold the mic to record" else "Microphone permission denied") }

    // ---- photos (system picker and camera app need no storage or camera permission) ----
    fun photo(uri: Uri) {
        if (!canSend) return
        val m = base("photo") + ("once" to once); reply = ""; once = false
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { compress(ctx, uri) } }
                .onSuccess { be.sendMedia(code, it, "jpg", m, ::toast) }.onFailure { toast("Couldn't read that photo") }
        }
    }
    val camUri = remember { FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", File(ctx.cacheDir, "camera.jpg")) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(::photo) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { if (it) photo(camUri) }

    // ---- live data, presence ----
    val owner = LocalLifecycleOwner.current
    DisposableEffect(code) {
        Blocks.sync(ctx)
        val h1 = be.observeMessages(code, { raw = it }, { toast(it) })
        val h2 = be.observeMembers(code) { members = it }
        val h3 = be.armPresence(code, slot) { if (visible) status("online") }
        // Appwrite has no push: rings arrive over Realtime while the app is open. Firebase returns a no-op here (FCM handles it).
        val h4 = if (mode == 2) Handle.NONE else be.observeRings(code) { z -> if (!Blocks.has(ctx, z)) Trigger.ring(ctx) }
        val life = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_PAUSE) { finish(false); visible = false; status("offline") }
            if (e == Lifecycle.Event.ON_STOP) purge()
            if (e == Lifecycle.Event.ON_RESUME) { visible = true; status("online") }
        }
        owner.lifecycle.addObserver(life)
        onDispose {
            purge(); finish(false); status("offline"); owner.lifecycle.removeObserver(life)
            h1.close(); h2.close(); h3.close(); h4.close()
        }
    }
    LaunchedEffect(raw, visible) { if (visible && mode != 2) raw.filter { it.from != uid() && !it.seen && !Blocks.has(ctx, it.zid) }.forEach { be.markSeen(code, it.id) } }
    LaunchedEffect(draft) { if (draft.isNotBlank() && canSend) { status("typing"); delay(2000); status("online") } }

    opened?.let { (m, img) ->
        DisposableEffect(m.id) { onDispose { remove(m) } }
        Dialog(onDismissRequest = { opened = null }, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
            Image(img, "View once photo", Modifier.fillMaxWidth().clickable { opened = null })
        }
    }
    zoom?.let { img ->
        var z by remember { mutableFloatStateOf(1f) }
        Dialog(onDismissRequest = { zoom = null }) {
            Image(img, "Photo", Modifier.fillMaxWidth().pointerInput(Unit) { detectTransformGestures { _, _, g, _ -> z = (z * g).coerceIn(1f, 5f) } }
                .graphicsLayer(scaleX = z, scaleY = z).clickable { zoom = null })
        }
    }
    if (pickBlock) {
        val cands = raw.filter { it.zid.isNotBlank() && it.zid != myZid && !Blocks.has(ctx, it.zid) }.distinctBy { it.zid }
        AlertDialog(onDismissRequest = { pickBlock = false }, containerColor = ZSurfaceDeep,
            titleContentColor = ZGold, textContentColor = ZWhite,
            title = { GradientText("BLOCK A PLAYER", 18.sp, ZNeonGradient, 1.sp) },
            text = { Column {
                if (cands.isEmpty()) Text("Nobody else has posted in the lobby yet.")
                cands.forEach { c -> Text("${c.nick} · ${c.zid}", modifier = Modifier.fillMaxWidth().clickable { Blocks.add(ctx, c.zid, c.nick); toast("${c.nick} blocked"); pickBlock = false }.padding(vertical = 10.dp)) }
            } },
            confirmButton = { TextButton({ pickBlock = false }) { Text("Close") } })
    }
    if (showBlocked) {
        val l = Blocks.list(ctx)
        AlertDialog(onDismissRequest = { showBlocked = false }, containerColor = ZSurfaceDeep,
            titleContentColor = ZGold, textContentColor = ZWhite,
            title = { GradientText("BLOCKED PLAYERS", 18.sp, ZNeonGradient, 1.sp) },
            text = { Column {
                if (l.isEmpty()) Text("Nobody blocked.")
                l.forEach { (z, n) -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text(if (n == z) z else "$n · $z", modifier = Modifier.weight(1f)); TextButton({ Blocks.remove(ctx, z) }) { Text("Unblock") } } }
            } },
            confirmButton = { TextButton({ showBlocked = false }) { Text("Close") } })
    }

    Column(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF090719), Color(0xFF10102A), Color(0xFF080B18))))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Glass(ZPink) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Title(title, ZPink) }
                Box {
                    Text("⋮", color = Color.White, fontSize = 24.sp, modifier = Modifier.clickable { menu = true }.padding(horizontal = 12.dp))
                    DropdownMenu(menu, { menu = false }) {
                        if (mode != 2 && blockZid != null) {
                            if (peerBlocked) DropdownMenuItem({ Text("Unblock User") }, { Blocks.remove(ctx, blockZid); menu = false })
                            else DropdownMenuItem({ Text("Block User") }, { Blocks.add(ctx, blockZid, peerMember?.nick ?: blockZid); toast("User blocked"); menu = false })
                        }
                        if (mode == 2) DropdownMenuItem({ Text("Block a user…") }, { pickBlock = true; menu = false })
                        DropdownMenuItem({ Text("Blocked users (${Blocks.list(ctx).size})") }, { showBlocked = true; menu = false })
                    }
                }
            }
            ZSwitchRow("Auto-Translate English → Hindi", autoTr) { autoTr = it; Prefs.put(ctx, "autotr", it) }
            if (mode != 2 && peerSlot != null && canSend) Pulse(ctx, code, peerSlot)
            val d = dev
            if (d != null && !peerBlocked && mode != 2) Text(
                "🔋 ${d.bat}% · ${d.ring} · " + (if (d.ff) "🎮 In Free Fire" else "Not in Free Fire") + " · " +
                    SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(d.at)), color = ZMuted, fontSize = 12.sp)
            if (mode != 2) ZSwitchRow("Vanish Mode", vanish) { be.setVanish(code, it) }
            if (mode != 2 && canSend) Neon("🔔 RING DUO LOUDLY", Crimson) {
                if (System.currentTimeMillis() - lastRing < 30_000) toast("Wait 30 seconds between rings") else {
                    lastRing = System.currentTimeMillis()
                    be.ring(code, myZid, null) { err -> toast(if (err == null) "Ring sent to server" else "Ring failed: $err") }
                }
            }
        }
        Glass(ZViolet) {
            Box(
                Modifier.fillMaxWidth().height(420.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .border(1.dp, Cyan.copy(alpha = .28f), RoundedCornerShape(18.dp))
            ) {
            Wall.img?.let {
                Image(it, null, Modifier.matchParentSize().blur(Wall.blur.dp), contentScale = ContentScale.Crop)
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = Wall.dim)))
            }
            LazyColumn(Modifier.fillMaxSize(), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(msgs.asReversed(), key = { it.id }) { m ->
                    Bubble(ctx, m, m.from == uid(), autoTr, { zoom = it },
                        onReply = { reply = "${m.nick}: " + (if (m.type == "text" && !m.secret) m.text.take(60) else if (m.secret) "secret message" else m.type) },
                        onReact = { be.react(code, m.id, uid() ?: return@Bubble, it) },
                        onDelete = { remove(m) },
                        onMove = { k, v -> be.move(code, m.id, k, v) },
                        onOnce = { opened = m to it },
                        onBlock = if (m.from != uid() && m.zid.isNotBlank() && m.zid != myZid) ({ Blocks.add(ctx, m.zid, m.nick); toast("${m.nick} blocked") }) else null)
                }
            }
            }
            if (!canSend) {
                Text("⛨  YOU BLOCKED THIS USER · TAP TO UNBLOCK", color = Crimson, fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(12.dp)).background(Crimson.copy(alpha = 0.15f))
                        .clickable { blockZid?.let { Blocks.remove(ctx, it); toast("User unblocked") } }.padding(14.dp))
            } else {
            Box(Modifier.padding(top = 8.dp)) { MiniBtn("+ Gaming Card", Cyan) { card = true } }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
                Text("+ PLAY MINI-GAME", color = ZGold, fontWeight = FontWeight.Bold, fontSize = 11.sp, letterSpacing = 1.sp)
                listOf("ttt" to "Tic-Tac-Toe", "rps" to "R·P·S").forEach { (g, label) ->
                    MiniBtn(label, Cyan) { be.send(code, base("game") + mapOf("text" to g, "vanish" to false), ::toast); reply = "" }
                }
            }
            if (card) {
                var team by remember { mutableStateOf("") }
                fun post(type: String, t: String) { be.send(code, base(type) + ("text" to t), ::toast); reply = ""; card = false }
                AlertDialog(onDismissRequest = { card = false }, containerColor = ZSurfaceDeep,
                    titleContentColor = ZGold, textContentColor = ZWhite,
                    title = { GradientText("GAMING CARD", 18.sp, ZNeonGradient, 1.sp) },
                    text = { Field(team, "Free Fire team code") { team = it.filter(Char::isLetterOrDigit).take(20) } },
                    confirmButton = { TextButton({ if (team.isNotBlank()) post("code", team) }) { Text("Send code") } },
                    dismissButton = { TextButton({
                        val k = "g_${Prefs.launchPkg(ctx)}_"
                        post("sens", "🎯 SENSITIVITY\n" + listOf("General", "Red Dot", "2x", "4x", "AWM")[Prefs.int(ctx, k + "ps", 0)] + " @ " + Prefs.int(ctx, k + "sv", 50))
                    }) { Text("Share my sensitivity") } })
            }
            listOf("Come Online!", "5 Mins", "Lobby Ready", "Last Match").chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    pair.forEach { Neon(it, Cyan, false, Modifier.weight(1f)) { send(it) } }
                }
            }
            if (reply.isNotBlank()) Text("↩ $reply   ✕", color = Cyan, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp).clickable { reply = "" })
            if (!recording) Row(horizontalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                MiniBtn("🖼 Gallery", ZWhite) { Lock.picking = true; gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                MiniBtn("📷 Camera", ZWhite) { Lock.picking = true; runCatching { camera.launch(camUri) }.onFailure { toast("No camera app") } }
                MiniBtn(if (once) "① View once: ON" else "① 1x", if (once) Crimson else ZMuted) { once = !once }
            }
            if (!recording) Seg(VOICE_FX, fx) { fx = it; Prefs.put(ctx, "fx", it) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    if (recording) Text("● 0:%02d   ‹‹ slide to cancel".format(secs), color = Crimson,
                        modifier = Modifier.offset { IntOffset((slide / 2).roundToInt(), 0) })
                    else Field(draft, "Message") { draft = it }
                }
                if (draft.isNotBlank() && !recording) {
                    Text("🙈", fontSize = 24.sp, modifier = Modifier.clickable { send(draft.trim(), true); draft = "" }.padding(8.dp))
                    Text("➤", color = Color.White, fontSize = 22.sp, modifier = Modifier.clip(CircleShape).background(ZNeonGradient).clickable { send(draft.trim()); draft = "" }.padding(12.dp)) }
                else Text("🎤", fontSize = if (recording) 38.sp else 26.sp, modifier = Modifier.clip(CircleShape).background(if (recording) SolidColor(Crimson) else ZNeonGradient).pointerInput(code) {
                    awaitEachGesture {
                        val down = awaitFirstDown(); down.consume()
                        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                            micPerm.launch(Manifest.permission.RECORD_AUDIO); return@awaitEachGesture
                        }
                        start()
                        var released = false
                        try {
                            while (rec[0] != null) {
                                val p = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                p.consume()
                                slide = (p.position.x - down.position.x).coerceAtMost(0f)
                                if (slide < -100.dp.toPx()) finish(false)
                                else if (!p.pressed) { released = true; break }
                            }
                        } finally { finish(released) }
                    }
                }.padding(12.dp))
            }
            }
        }
        Neon("LEAVE ${if (mode == 0) "ROOM" else if (mode == 1) "CHAT" else "LOBBY"}", Crimson, false) { left() }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bubble(ctx: Context, m: DuoMsg, mine: Boolean, autoTr: Boolean, zoom: (ImageBitmap) -> Unit, onReply: () -> Unit, onReact: (String) -> Unit, onDelete: () -> Unit,
    onMove: (String, String) -> Unit, onOnce: (ImageBitmap) -> Unit, onBlock: (() -> Unit)?) {
    var menu by remember { mutableStateOf(false) }
    var drag by remember { mutableFloatStateOf(0f) }
    val reply by rememberUpdatedState(onReply)
    Box(Modifier.fillMaxWidth().offset { IntOffset(drag.roundToInt(), 0) }.pointerInput(m.id) {
        detectHorizontalDragGestures(onDragEnd = { if (drag > 60.dp.toPx()) reply(); drag = 0f }, onDragCancel = { drag = 0f }) { _, d ->
            drag = (drag + d).coerceIn(0f, 90.dp.toPx()) }
    }, contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        val bubbleShape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = if (mine) 4.dp else 18.dp, bottomStart = if (mine) 18.dp else 4.dp)
        val bubbleBg = if (mine) Brush.linearGradient(listOf(ZOrange.copy(alpha = 0.30f), ZPink.copy(alpha = 0.30f), ZViolet.copy(alpha = 0.36f)))
            else Brush.linearGradient(listOf(ZBlue.copy(alpha = 0.36f), Cyan.copy(alpha = 0.14f)))
        Column(Modifier.widthIn(max = 260.dp).clip(bubbleShape).background(bubbleBg)
            .border(1.2.dp, Brush.linearGradient(listOf((if (mine) ZOrange else Cyan).copy(alpha = 0.85f), ZPink.copy(alpha = 0.55f), ZBlue.copy(alpha = 0.65f))), bubbleShape)
            .combinedClickable(onClick = {}, onLongClick = { menu = true }).padding(10.dp)) {
            if (m.reply.isNotBlank()) Text("┃ ${m.reply}", color = ZMuted, fontSize = 11.sp, maxLines = 2)
            when (m.type) {
                "photo" -> if (m.once) {
                    val scope = rememberCoroutineScope()
                    var busy by remember { mutableStateOf(false) }
                    Text(if (mine) "① View once photo · sent" else "① View once photo · tap to open", color = Cyan, modifier = Modifier.clickable {
                        if (!mine && !busy) { busy = true; scope.launch {
                            runCatching { bytesOf(m).let { BitmapFactory.decodeByteArray(it, 0, it.size).asImageBitmap() } }
                                .onSuccess(onOnce).onFailure { Toast.makeText(ctx, "Couldn't open", Toast.LENGTH_SHORT).show() }
                            busy = false
                        } }
                    }.padding(8.dp))
                } else {
                    val img by produceState(images.get(m.id), m.id, m.url) {
                        if (value == null) value = runCatching { bytesOf(m).let { BitmapFactory.decodeByteArray(it, 0, it.size).asImageBitmap() } }
                            .getOrNull()?.also { images.put(m.id, it) }
                    }
                    img?.let { b -> Image(b, "Photo", Modifier.size(220.dp).combinedClickable(onClick = { zoom(b) }, onLongClick = { menu = true }), contentScale = ContentScale.Crop) }
                        ?: Text("Loading photo…", color = Color.White)
                }
                "voice" -> Voice(ctx, m)
                "code" -> {
                    Text("🎮 FREE FIRE TEAM CODE", color = Cyan, fontSize = 11.sp)
                    Text(m.text, color = Color.White, fontSize = 24.sp)
                    Text("📋 Copy Code", color = Cyan, modifier = Modifier.clickable {
                        ctx.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Team code", m.text))
                        Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show()
                    }.padding(vertical = 6.dp))
                }
                "game" -> Game(m.text, mine, uid() ?: "", m.moves, onMove)
                else -> {
                    var shown by remember(m.id) { mutableStateOf(mine || !m.secret) }
                    Text(if (shown) m.text else "▓▒░▓▒░▓  tap to reveal", color = Color.White, fontSize = 14.sp,
                        modifier = if (shown) Modifier else Modifier.clickable { shown = true })
                    if (shown && m.type != "game") Translated(ctx, m, mine, autoTr)
                }
            }
            val time = if (m.at > 0) SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(m.at)) else ""
            Text(time + if (!mine) "" else if (m.seen) "  ✓✓ Seen" else "  ✓ Sent", color = if (m.seen && mine) Cyan else ZMuted, fontSize = 10.sp)
            if (m.reacts.isNotBlank()) Text(m.reacts, fontSize = 14.sp)
        }
        DropdownMenu(menu, { menu = false }) {
            listOf("❤️", "😂", "🔥", "👍").forEach { e -> DropdownMenuItem({ Text(e) }, { onReact(e); menu = false }) }
            if (mine) DropdownMenuItem({ Text("Delete message") }, { onDelete(); menu = false })
            if (onBlock != null) DropdownMenuItem({ Text("Block ${m.nick}") }, { onBlock(); menu = false })
        }
    }
}

@Composable
private fun Voice(ctx: Context, m: DuoMsg) {
    var player by remember(m.id) { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember(m.id) { mutableStateOf(false) }
    var progress by remember(m.id) { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    var fx by remember(m.id) { mutableIntStateOf(m.fx) }
    DisposableEffect(m.id) { onDispose { player?.release(); player = null } }
    LaunchedEffect(playing) {
        while (playing) { player?.let { progress = it.currentPosition / it.duration.coerceAtLeast(1).toFloat() }; delay(100) }
    }
    fun toggle() {
        val p = player
        if (p != null) { if (playing) p.pause() else p.start(); playing = !playing; return }
        scope.launch {
            runCatching {
                val f = File(ctx.cacheDir, "v_${m.id}.m4a")
                if (!f.exists()) f.writeBytes(bytesOf(m))
                val out = withContext(Dispatchers.IO) { fxFile(f, fx) }
                player = MediaPlayer().apply {
                    setDataSource(out.absolutePath); prepare(); applyFx(fx)
                    setOnCompletionListener { playing = false; progress = 0f }
                    start()
                }
                playing = true
            }.onFailure { Toast.makeText(ctx, "Can't play voice note", Toast.LENGTH_SHORT).show() }
        }
    }
    val bars = m.wave.split(",").mapNotNull { it.toIntOrNull() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (playing) "⏸" else "▶", color = Color.White, fontSize = 22.sp, modifier = Modifier.clickable { toggle() }.padding(8.dp))
        Canvas(Modifier.width(130.dp).height(28.dp)) {
            val w = size.width / bars.size.coerceAtLeast(1)
            bars.forEachIndexed { i, v ->
                val h = size.height * (v / 20f).coerceAtLeast(0.12f)
                drawRect(if (i < progress * bars.size) Cyan else ZMuted, androidx.compose.ui.geometry.Offset(i * w, (size.height - h) / 2),
                    androidx.compose.ui.geometry.Size(w * 0.6f, h))
            }
        }
        Text("  0:%02d".format(m.dur), color = Color.White, fontSize = 11.sp)
        Text("  ${VOICE_FX[fx.coerceIn(0, 3)]} ▾", color = Cyan, fontSize = 11.sp, modifier = Modifier.clickable {
            player?.release(); player = null; playing = false; progress = 0f; fx = (fx + 1) % 4 })
    }
}

/** Hindi translation shown right below the original text: automatic for incoming English, one tap for any message. */
@Composable
private fun Translated(ctx: Context, m: DuoMsg, mine: Boolean, auto: Boolean) {
    var tr by remember(m.id, m.text) { mutableStateOf<String?>(null) }
    var hidden by remember(m.id) { mutableStateOf(false) }
    var busy by remember(m.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(m.id, m.text, auto) { if (auto && !mine && tr == null) tr = Hindi.auto(m.text) }
    val t = tr
    if (t != null && !hidden) Text("हिं: $t", color = Cyan, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
    Text(if (busy) "🌐 Translating…" else if (t == null) "🌐 Translate" else if (hidden) "🌐 Show Hindi" else "🌐 Hide Hindi",
        color = Cyan, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp).clickable {
            if (busy) return@clickable
            if (t != null) hidden = !hidden
            else { busy = true; scope.launch {
                tr = Hindi.manual(m.text); hidden = false
                if (tr == null) Toast.makeText(ctx, "Already Hindi, or nothing to translate", Toast.LENGTH_SHORT).show()
                busy = false
            } }
        })
}
