package com.zentro.duoturbo

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlin.random.Random

/** Joins [code] through the active backend and remembers it. done(null) = success. */
private fun enter(c: Context, code: String, slot: String?, nick: String, wantToken: Boolean, done: (String?) -> Unit) {
    Backend.get(c).join(c, code, slot, nick, Ids.myZid(c), wantToken) { err, s ->
        if (err != null) return@join done(if (err.contains("ermission", true)) "This room is private. Type its PIN first." else err)
        Prefs.put(c, "room", code)
        Prefs.put(c, "nick", nick)
        Prefs.put(c, "slot", s ?: "a")
        saveRecentRoom(c, code, nick)
        Blocks.sync(c)
        done(null)
    }
}

private data class RecentRoom(val code: String, val label: String, val mode: Int)

private fun saveRecentRoom(c: Context, code: String, nick: String) {
    if (code.isBlank() || Ids.modeOf(code) == 2) return
    val m = Ids.modeOf(code)
    val label = if (m == 1) "Direct · ${Ids.peerOf(code, Ids.myZid(c))}" else "Room · $code"
    val existing = loadRecentRooms(c).filter { it.code != code }
    val updated = (listOf(RecentRoom(code, label, m)) + existing).take(10)
    Prefs.put(c, "recent_rooms", updated.joinToString("\u001e") { "${it.code}\u001f${it.label}\u001f${it.mode}" })
}

private fun loadRecentRooms(c: Context): List<RecentRoom> {
    val raw = Prefs.str(c, "recent_rooms")
    if (raw.isBlank()) return emptyList()
    return raw.split("\u001e").mapNotNull { row ->
        val p = row.split("\u001f")
        if (p.size >= 3 && p[0].isNotBlank()) RecentRoom(p[0], p[1], p[2].toIntOrNull() ?: 0) else null
    }
}

/** Masked PIN input (same look as Field). */
@Composable
private fun PinField(v: String, label: String, onC: (String) -> Unit) = androidx.compose.material3.OutlinedTextField(
    v, onC, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
    colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White,
        focusedBorderColor = Cyan, unfocusedBorderColor = Color(0x55FFFFFF), focusedLabelColor = Cyan,
        unfocusedLabelColor = Color(0x99FFFFFF), cursorColor = Cyan,
        focusedContainerColor = Color(0x14FFFFFF), unfocusedContainerColor = Color(0x0AFFFFFF)))

@Composable
fun MiniBtn(t: String, c: Color = Cyan, click: () -> Unit) {
    val s = RoundedCornerShape(12.dp)
    Box(
        Modifier.clip(s)
            .background(Brush.linearGradient(listOf(c.copy(alpha = 0.22f), c.copy(alpha = 0.08f))))
            .border(1.dp, c.copy(alpha = 0.75f), s)
            .clickable { click() }
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(t, color = c, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun ChatScreen(
    ctx: Context,
    roomCode: String,
    onRoomChange: (String) -> Unit,
    onGoRooms: () -> Unit
) {
    fun toast(t: String) = Toast.makeText(ctx, t, Toast.LENGTH_SHORT).show()
    val generation = Bk.rev
    val be = remember(generation) { Backend.get(ctx) }
    val problem = be.configured(ctx)
    val myZid = remember { Ids.myZid(ctx) }
    var nick by remember { mutableStateOf(Prefs.str(ctx, "nick").ifBlank { "Duo" + myZid.takeLast(4) }) }
    var search by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var showDirectDialog by remember { mutableStateOf(false) }
    var friendInput by remember { mutableStateOf("") }

    if (problem != null) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ZHeader("Chat", "Talk • Connect • Share")
            Glass(Crimson) {
                Title("CHAT · SETUP NEEDED", Crimson)
                Spacer(Modifier.height(6.dp))
                Text(problem, color = Color.White, fontSize = 13.sp)
            }
            HubExtras(ctx)
        }
        return
    }

    if (roomCode.isNotBlank()) {
        LockGate(ctx) {
            Chat(ctx, roomCode) {
                Backend.get(ctx).leave(roomCode, Prefs.str(ctx, "slot", "a"))
                Prefs.put(ctx, "room", "")
                onRoomChange("")
            }
        }
        return
    }

    val recents = remember(roomCode, generation) { loadRecentRooms(ctx) }
    val directTarget = Ids.normalize(search)
    val filteredRecents = recents.filter {
        search.isBlank() || it.code.contains(search, true) || it.label.contains(search, true)
    }

    val ringPalettes = remember {
        listOf(
            Brush.linearGradient(listOf(ZOrange, ZPink)),
            Brush.linearGradient(listOf(Cyan, ZBlue)),
            Brush.linearGradient(listOf(ZPink, ZViolet)),
            Brush.linearGradient(listOf(ZGold, ZOrange))
        )
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ZBubble(38.dp, "💬")
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                GradientText("Chat", 21.sp, ZNeonGradient, 1.sp)
                Text("Talk • Connect • Share", color = ZMuted, fontSize = 11.sp)
            }
            Box(
                Modifier.size(38.dp).clip(CircleShape)
                    .background(ZNeonGradient)
                    .clickable { showDirectDialog = true },
                contentAlignment = Alignment.Center
            ) {
                Text("+", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Black)
            }
        }

        Spacer(Modifier.height(10.dp))

        Field(search, "Search by ID (e.g. ZT-4821) or room") {
            search = it.uppercase().filter { ch -> ch.isLetterOrDigit() || ch == '-' || ch == ' ' }.take(16)
        }

        Spacer(Modifier.height(8.dp))

        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(ZGreen.copy(alpha = 0.12f))
                .border(1.dp, ZGreen.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(ZGreen))
            Spacer(Modifier.width(8.dp))
            Text("My ID: $myZid  •  ${Backend.kind(ctx).replaceFirstChar { it.uppercase() }} Ready", color = ZGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }

        Spacer(Modifier.height(10.dp))

        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (directTarget != null && directTarget != myZid) {
                item {
                    DmListRow(
                        title = "Start Direct Chat · $directTarget",
                        sub = if (busy) "Connecting…" else "Tap to connect with $directTarget",
                        badge = "NEW",
                        ringBrush = ringPalettes[0],
                        online = true
                    ) {
                        if (!busy) {
                            val dm = Ids.directCode(myZid, directTarget)
                            busy = true
                            enter(ctx, dm, myZid, nick.trim().ifBlank { "Duo" + myZid.takeLast(4) }, true) { err ->
                                busy = false
                                if (err == null) {
                                    Prefs.put(ctx, "peer", directTarget)
                                    onRoomChange(dm)
                                } else toast(err)
                            }
                        }
                    }
                }
            }

            items(filteredRecents, key = { it.code }) { r ->
                val ring = ringPalettes[(r.code.hashCode() and 0x7FFFFFFF) % ringPalettes.size]
                val isDirect = r.mode == 1
                DmListRow(
                    title = r.label,
                    sub = if (isDirect) "Direct ID • Tap to resume" else "Secret Room • ${r.code}",
                    badge = if (isDirect) "DM" else "ROOM",
                    ringBrush = ring,
                    online = null
                ) {
                    if (!busy) {
                        busy = true
                        val slot = if (isDirect) myZid else null
                        enter(ctx, r.code, slot, nick.trim().ifBlank { "Duo" + myZid.takeLast(4) }, true) { err ->
                            busy = false
                            if (err == null) onRoomChange(r.code) else toast(err)
                        }
                    }
                }
            }

            if (search.isBlank() || "OPEN LOBBY".contains(search, true)) {
                item {
                    DmListRow(
                        title = "Open Lobby",
                        sub = "Shared public room • Real-time chat",
                        badge = "PUBLIC",
                        ringBrush = ZAuroraGradient,
                        online = true
                    ) {
                        if (!busy) {
                            busy = true
                            enter(ctx, Ids.LOBBY, myZid, nick.trim().ifBlank { "Duo" + myZid.takeLast(4) }, false) { err ->
                                busy = false
                                if (err == null) onRoomChange(Ids.LOBBY) else toast(err)
                            }
                        }
                    }
                }
            }

            if (filteredRecents.isEmpty() && directTarget == null) {
                item {
                    Glass(Cyan) {
                        Text(
                            "No saved chats yet. Enter a friend's ZT-XXXX ID above, tap + to start a Direct Chat, or create/join a Secret Room in Rooms.",
                            color = ZMuted,
                            fontSize = 12.sp
                        )
                        Spacer(Modifier.height(10.dp))
                        Neon("OPEN ROOMS TAB", Cyan, false) { onGoRooms() }
                    }
                }
            }
        }
    }

    if (showDirectDialog) {
        AlertDialog(
            onDismissRequest = { showDirectDialog = false },
            title = { Text("Start Direct Chat") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Your Zentro ID: $myZid", color = Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Field(friendInput, "Friend's ID, e.g. ZT-4821") {
                        friendInput = it.uppercase().filter { ch -> ch.isLetterOrDigit() || ch == '-' }.take(7)
                    }
                    Field(nick, "Your Nickname") { nick = it.take(20) }
                }
            },
            confirmButton = {
                TextButton({
                    val fz = Ids.normalize(friendInput)
                    if (fz == null) toast("Enter a valid ID like ZT-4821")
                    else if (fz == myZid) toast("That's your own ID")
                    else if (!busy) {
                        val dm = Ids.directCode(myZid, fz)
                        busy = true
                        enter(ctx, dm, myZid, nick.trim().ifBlank { "Duo" + myZid.takeLast(4) }, true) { err ->
                            busy = false
                            if (err == null) {
                                Prefs.put(ctx, "peer", fz)
                                showDirectDialog = false
                                onRoomChange(dm)
                            } else toast(err)
                        }
                    }
                }) { Text(if (busy) "Connecting…" else "Connect") }
            },
            dismissButton = { TextButton({ showDirectDialog = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun DmListRow(
    title: String,
    sub: String,
    badge: String,
    ringBrush: Brush,
    online: Boolean?,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(24.dp)
    Row(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(ZGlassGradient)
            .border(1.dp, Brush.verticalGradient(listOf(Color(0x55FFFFFF), Color(0x1FFFFFFF))), shape)
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GlassTile(title, ringBrush, online)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, color = ZMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Text(badge, color = ZMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(8.dp))
        Text("›", color = Color.White, fontSize = 20.sp)
    }
}

/** Rounded-square initial tile used by the Chat and Rooms cards. */
@Composable
private fun GlassTile(title: String, brush: Brush, online: Boolean?) {
    Box(Modifier.size(46.dp)) {
        Box(
            Modifier.matchParentSize().clip(RoundedCornerShape(15.dp)).background(brush, alpha = 0.35f),
            contentAlignment = Alignment.Center
        ) {
            Text(title.take(1).uppercase(), color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        }
        if (online == true) {
            Box(Modifier.align(Alignment.BottomEnd).size(11.dp).clip(RoundedCornerShape(50)).background(ZGreen))
        }
    }
}

@Composable
fun RoomsScreen(
    ctx: Context,
    activeRoom: String,
    onJoined: (String) -> Unit,
    onLeft: () -> Unit
) {
    fun toast(t: String) = Toast.makeText(ctx, t, Toast.LENGTH_SHORT).show()
    val generation = Bk.rev
    val be = remember(generation) { Backend.get(ctx) }
    val problem = be.configured(ctx)
    val myZid = remember { Ids.myZid(ctx) }

    var input by remember(activeRoom) {
        mutableStateOf(if (activeRoom.isNotBlank() && Ids.modeOf(activeRoom) == 0) activeRoom else "")
    }
    var friend by remember { mutableStateOf("") }
    var nick by remember { mutableStateOf(Prefs.str(ctx, "nick").ifBlank { "Duo" + myZid.takeLast(4) }) }
    var busy by remember { mutableStateOf(false) }
    var rpin by remember { mutableStateOf("") }
    var liveMembers by remember(activeRoom) { mutableStateOf(emptyList<DuoMember>()) }

    DisposableEffect(activeRoom, generation) {
        val handle = if (activeRoom.isNotBlank()) {
            be.observeMembers(activeRoom) { liveMembers = it }
        } else Handle.NONE
        onDispose { handle.close() }
    }

    if (problem != null) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ZHeader("Rooms", "Join • Create • Play")
            Glass(Crimson) {
                Title("ROOMS · SETUP NEEDED", Crimson)
                Text(problem, color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            }
            BackendPanel(ctx)
        }
        return
    }

    val recents = remember(activeRoom, generation) { loadRecentRooms(ctx) }

    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ZBubble(38.dp, "👥")
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                GradientText("Rooms", 21.sp, ZNeonGradient, 1.sp)
                Text("Join • Create • Play", color = ZMuted, fontSize = 11.sp)
            }
            MiniBtn("New Code", ZGold) {
                input = "DUO-${Random.nextInt(1000, 9999)}"
            }
        }

        Glass(ZPink) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                ZBubble(48.dp, "♛", golden = true)
                Spacer(Modifier.height(8.dp))
                Text("Room Code", color = ZMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                if (activeRoom.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    GradientText(activeRoom, 26.sp, ZAuroraGradient, 2.sp)
                    Text("Currently Active Room", color = ZGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(10.dp))
                Field(input, "Secret code, e.g. DUO-7749") {
                    input = it.uppercase().filter { ch -> ch.isLetterOrDigit() || ch == '-' }.take(12)
                }
                Spacer(Modifier.height(8.dp))
                Field(nick, "Nickname") { nick = it.take(20) }
                Spacer(Modifier.height(8.dp))
                PinField(rpin, "Room PIN (optional) \uD83D\uDD12 makes the room private") { rpin = it.filter { ch -> ch.isLetterOrDigit() }.take(12) }
                Text("Create & Join with a PIN = private room. Others need the same code and PIN. Use 6+ characters.", color = ZMuted, fontSize = 10.sp)
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Neon(if (busy) "Joining…" else "Join Room", ZOrange, true, Modifier.weight(1f)) {
                        if (busy) return@Neon
                        val c = input.trim()
                        if (c.length < 6 || nick.isBlank()) toast("Code (6+ characters) and nickname required")
                        else if (c.startsWith("DM-")) toast("Codes starting with DM- are reserved for Direct ID")
                        else {
                            busy = true
                            val go = {
                                enter(ctx, c, null, nick.trim(), true) { err ->
                                    busy = false
                                    if (err == null) onJoined(c) else toast(err)
                                }
                            }
                            if (rpin.isBlank()) go()
                            else Backend.get(ctx).unlockRoom(ctx, c, rpin) { e -> if (e != null) { busy = false; toast(e) } else go() }
                        }
                    }
                    Neon("＋ Create & Join", ZViolet, false, Modifier.weight(1f)) {
                        if (busy) return@Neon
                        val c = input.trim()
                        if (c.length < 6 || nick.isBlank()) toast("Create a room code first")
                        else if (c.startsWith("DM-")) toast("Codes starting with DM- are reserved for Direct ID")
                        else if (rpin.isNotBlank() && rpin.length < 4) toast("PIN must be at least 4 characters")
                        else {
                            busy = true
                            val go = {
                                enter(ctx, c, null, nick.trim(), true) { err ->
                                    busy = false
                                    if (err == null) onJoined(c) else toast(err)
                                }
                            }
                            if (rpin.isBlank()) go()
                            else Backend.get(ctx).lockRoom(ctx, c, rpin) { e -> if (e != null) { busy = false; toast(e) } else go() }
                        }
                    }
                    Neon("Share", ZBlue, false, Modifier.weight(1f)) {
                        val shareCode = input.trim().ifBlank { activeRoom.ifBlank { myZid } }
                        val msg = "Join my Zentro Duo Turbo room: $shareCode"
                        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Room Code", shareCode))
                        Toast.makeText(ctx, "Copied $shareCode", Toast.LENGTH_SHORT).show()
                        ctx.startActivity(
                            Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, msg), "Share Room")
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            }
        }

        Glass(ZViolet) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Title("DUO RADAR", Cyan)
                    Text("Find players around your active room", color = ZMuted, fontSize = 10.sp)
                }
                ZBubble(42.dp, "⌁")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(13.dp))
                        .background(ZSurfaceDeep.copy(alpha = .72f))
                        .border(1.dp, Cyan.copy(alpha = .35f), RoundedCornerShape(13.dp)).padding(10.dp)
                ) {
                    Text("ROOM MEMBERS", color = ZMuted, fontSize = 9.sp, fontWeight = FontWeight.Black)
                    Text("${liveMembers.size}", color = Cyan, fontSize = 22.sp, fontWeight = FontWeight.Black)
                }
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(13.dp))
                        .background(ZSurfaceDeep.copy(alpha = .72f))
                        .border(1.dp, ZPink.copy(alpha = .35f), RoundedCornerShape(13.dp)).padding(10.dp)
                ) {
                    Text("MY GAMER ID", color = ZMuted, fontSize = 9.sp, fontWeight = FontWeight.Black)
                    Text(myZid, color = ZPink, fontSize = 18.sp, fontWeight = FontWeight.Black)
                }
            }
            Title("ONLINE SQUAD", ZGold)
            if (activeRoom.isBlank()) {
                Text("Join or create a room to see its live member list here.", color = ZMuted, fontSize = 11.sp, lineHeight = 17.sp)
            } else if (liveMembers.isEmpty()) {
                Text("Waiting for squad members to appear in this room…", color = ZMuted, fontSize = 11.sp)
            } else {
                liveMembers.forEach { member ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ZRingAvatar(member.nick.ifBlank { member.zid }, 38.dp, online = member.status.equals("online", true))
                        Spacer(Modifier.width(9.dp))
                        Column(Modifier.weight(1f)) {
                            Text(member.nick.ifBlank { "Zentro Gamer" }, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text(member.zid, color = ZMuted, fontSize = 10.sp)
                        }
                        Text(member.status.uppercase(), color = if (member.status.equals("online", true)) ZGreen else ZMuted, fontSize = 9.sp, fontWeight = FontWeight.Black)
                    }
                }
            }
            Text("Live squad visibility uses the existing room presence backend; it is not a global player search.", color = ZMuted, fontSize = 9.sp, lineHeight = 14.sp)
        }

        Glass(Cyan) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Title("DIRECT ID CONNECT")
                    Text("My ID: $myZid", color = ZGold, fontSize = 15.sp, fontWeight = FontWeight.Black)
                }
                MiniBtn("Copy", Cyan) {
                    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Zentro ID", myZid))
                    toast("ID copied")
                }
            }
            Spacer(Modifier.height(8.dp))
            Field(friend, "Friend's ID, e.g. ZT-4821") {
                friend = it.uppercase().filter { ch -> ch.isLetterOrDigit() || ch == '-' }.take(7)
            }
            Spacer(Modifier.height(8.dp))
            Neon(if (busy) "Connecting…" else "Start Direct Chat", Cyan, false) {
                if (busy) return@Neon
                val fz = Ids.normalize(friend)
                if (fz == null) toast("Enter a valid ID like ZT-4821")
                else if (fz == myZid) toast("That's your own ID")
                else if (nick.isBlank()) toast("Nickname required")
                else {
                    val dm = Ids.directCode(myZid, fz)
                    busy = true
                    enter(ctx, dm, myZid, nick.trim(), true) { err ->
                        busy = false
                        if (err == null) {
                            Prefs.put(ctx, "peer", fz)
                            onJoined(dm)
                        } else toast(err)
                    }
                }
            }
        }

        if (activeRoom.isNotBlank() || recents.isNotEmpty()) {
            Glass(ZBlue) {
                Title("ACTIVE & RECENT ROOMS", ZGold)
                Spacer(Modifier.height(8.dp))
                if (activeRoom.isNotBlank()) {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(ZGreen))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(activeRoom, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Text("Active session", color = ZGreen, fontSize = 11.sp)
                        }
                        MiniBtn("Open", Cyan) { onJoined(activeRoom) }
                        Spacer(Modifier.width(6.dp))
                        MiniBtn("Leave", Crimson) {
                            Backend.get(ctx).leave(activeRoom, Prefs.str(ctx, "slot", "a"))
                            Prefs.put(ctx, "room", "")
                            onLeft()
                        }
                    }
                }
                recents.filter { it.code != activeRoom }.forEach { r ->
                    val card = RoundedCornerShape(22.dp)
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 5.dp)
                            .clip(card)
                            .background(ZGlassGradient)
                            .border(1.dp, Color(0x33FFFFFF), card)
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        GlassTile(r.label, ZAuroraGradient, null)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(r.code, color = ZMuted, fontSize = 11.sp)
                        }
                        MiniBtn("Join", ZViolet) {
                            if (!busy) {
                                busy = true
                                val slot = if (r.mode == 1) myZid else null
                                enter(ctx, r.code, slot, nick.trim().ifBlank { "Duo" + myZid.takeLast(4) }, true) { err ->
                                    busy = false
                                    if (err == null) onJoined(r.code) else toast(err)
                                }
                            }
                        }
                    }
                }
            }
        }

        Neon(if (busy) "Connecting…" else "⚡ Open Lobby", ZOrange, true) {
            if (busy) return@Neon
            busy = true
            val n = nick.trim().ifBlank { "Duo" + myZid.takeLast(4) }
            enter(ctx, Ids.LOBBY, myZid, n, false) { err ->
                busy = false
                if (err == null) onJoined(Ids.LOBBY) else toast(err)
            }
        }
    }
}

@Composable
fun DuoHub(ctx: Context) {
    var code by remember(Bk.rev) { mutableStateOf(Prefs.str(ctx, "room")) }
    ChatScreen(ctx, code, onRoomChange = { code = it }, onGoRooms = {})
}

@Composable
fun HubExtras(ctx: Context) {
    BackendPanel(ctx)
    BlockedUsers(ctx)
}

@Composable
fun BackendPanel(ctx: Context) {
    var kind by remember { mutableStateOf(Backend.kind(ctx)) }
    var ep by remember { mutableStateOf(Prefs.str(ctx, "aw_endpoint", Backend.DEFAULT_ENDPOINT)) }
    var pj by remember { mutableStateOf(Prefs.str(ctx, "aw_project")) }
    var db by remember { mutableStateOf(Prefs.str(ctx, "aw_db")) }
    var col by remember { mutableStateOf(Prefs.str(ctx, "aw_col")) }
    var bk by remember { mutableStateOf(Prefs.str(ctx, "aw_bucket")) }
    var status by remember { mutableStateOf("") }
    Glass(Cyan) {
        Title("BACKEND ENGINE")
        Spacer(Modifier.height(8.dp))
        Seg(listOf("Firebase", "Appwrite"), if (kind == "appwrite") 1 else 0) { i ->
            val k = if (i == 1) "appwrite" else "firebase"
            if (k != kind) {
                kind = k; status = ""
                Prefs.put(ctx, "backend", k); Prefs.put(ctx, "room", "")
                Bk.rev++
                Toast.makeText(ctx, "Switched to ${if (i == 1) "Appwrite" else "Firebase"}. Join a room again.", Toast.LENGTH_SHORT).show()
            }
        }
        if (kind == "appwrite") {
            Spacer(Modifier.height(8.dp))
            Field(ep, "Endpoint URL") { ep = it; Prefs.put(ctx, "aw_endpoint", it.trim()) }
            Field(pj, "Project ID") { pj = it; Prefs.put(ctx, "aw_project", it.trim()) }
            Field(db, "Database ID") { db = it; Prefs.put(ctx, "aw_db", it.trim()) }
            Field(col, "Collection ID") { col = it; Prefs.put(ctx, "aw_col", it.trim()) }
            Field(bk, "Storage Bucket ID") { bk = it; Prefs.put(ctx, "aw_bucket", it.trim()) }
            Text("Rings and walkie voice need the app running with Appwrite (no push service).", color = ZMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
        }
        Spacer(Modifier.height(8.dp))
        Neon("TEST CONNECTION", Cyan, false) {
            status = "Testing…"
            Backend.get(ctx).testConnection(ctx) { ok, msg -> status = (if (ok) "✅ " else "❌ ") + msg }
        }
        if (status.isNotBlank()) Text(status, color = Color.White, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
fun BlockedUsers(ctx: Context) {
    val list = Blocks.list(ctx)
    Glass(Crimson) {
        Title("BLOCKED USERS (${list.size})", Crimson)
        if (list.isEmpty()) Text("Nobody blocked. Long-press a message or use the ⋮ menu in chat.", color = ZMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        list.forEach { (z, n) ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text(if (n == z) z else "$n · $z", color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                MiniBtn("Unblock") { Blocks.remove(ctx, z); Toast.makeText(ctx, "$n unblocked", Toast.LENGTH_SHORT).show() }
            }
        }
    }
}

class DuoMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(m: RemoteMessage) {
        val code = Prefs.str(this, "room")
        if (code.isBlank() || Ids.modeOf(code) == 2 || m.data["code"] != code) return
        if (Blocks.has(this, m.data["fromZid"] ?: "")) return
        val id = m.data["id"]
        if (m.data["type"] == "voice" && id != null && Prefs.bool(this, "walkie", false))
            runCatching { androidx.core.content.ContextCompat.startForegroundService(this, android.content.Intent(this, WalkieService::class.java).putExtra("id", id)) }
        if (m.data["type"] == "free") freeNotification(this)
        if (m.data["type"] == "ring") Trigger.ring(this)
    }

    override fun onNewToken(token: String) {
        val code = Prefs.str(this, "room")
        if (code.isNotBlank() && Ids.modeOf(code) != 2 && Backend.kind(this) == "firebase")
            Backend.get(this).refreshToken(code, Prefs.str(this, "slot", "a"), token)
    }
}