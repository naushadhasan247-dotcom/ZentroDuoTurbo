package com.zentro.duoturbo

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/** Joins [code] through the active backend and remembers it. done(null) = success. */
private fun enter(c: Context, code: String, slot: String?, nick: String, wantToken: Boolean, done: (String?) -> Unit) {
    Backend.get(c).join(c, code, slot, nick, Ids.myZid(c), wantToken) { err, s ->
        if (err != null) return@join done(err)
        Prefs.put(c, "room", code); Prefs.put(c, "nick", nick); Prefs.put(c, "slot", s ?: "a")
        Blocks.sync(c)
        done(null)
    }
}

/** Small bordered button used in lists. */
@Composable
fun MiniBtn(t: String, c: Color = Cyan, click: () -> Unit) {
    val s = RoundedCornerShape(12.dp)
    Box(Modifier.clip(s).background(Brush.linearGradient(listOf(c.copy(alpha = 0.22f), c.copy(alpha = 0.08f))))
        .border(1.dp, c.copy(alpha = 0.75f), s).clickable { click() }.padding(horizontal = 14.dp, vertical = 8.dp)) {
        Text(t, color = c, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun DuoHub(ctx: Context) {
    fun toast(t: String) = Toast.makeText(ctx, t, Toast.LENGTH_SHORT).show()
    val generation = Bk.rev                       // backend switched -> rebuild state
    val be = remember(generation) { Backend.get(ctx) }
    val problem = be.configured(ctx)
    var code by remember(generation) { mutableStateOf(Prefs.str(ctx, "room")) }
    var mode by remember { mutableIntStateOf(Prefs.int(ctx, "mode", 0)) }
    var input by remember { mutableStateOf("") }
    var friend by remember { mutableStateOf("") }
    var nick by remember { mutableStateOf(Prefs.str(ctx, "nick").ifBlank { "Duo" + Ids.myZid(ctx).takeLast(4) }) }
    var busy by remember { mutableStateOf(false) }
    val myZid = remember { Ids.myZid(ctx) }

    if (problem != null) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ZHeader("DUO HUB", "Chat, rooms and rings with your duo")
            Glass(Crimson) { Title("DUO HUB · SETUP NEEDED", Crimson); Text(problem, color = Color.White, fontSize = 13.sp) }
            HubExtras(ctx)
        }
        return
    }

    if (code.isBlank()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ZHeader("DUO HUB", "Chat, rooms and rings with your duo")
            Glass(Cyan) {
                Seg(listOf("Secret Room", "Direct ID", "Open Lobby"), mode) { mode = it; Prefs.put(ctx, "mode", it) }
                Spacer(Modifier.height(12.dp))
                when (mode) {
                    0 -> {
                        Title("PAIR YOUR DUO")
                        Field(input, "Secret code, e.g. DUO-7749") { input = it.uppercase().filter { ch -> ch.isLetterOrDigit() || ch == '-' }.take(12) }
                        Field(nick, "Nickname") { nick = it.take(20) }
                        Spacer(Modifier.height(8.dp))
                        Neon(if (busy) "CONNECTING…" else "JOIN ROOM", Cyan) {
                            if (busy) return@Neon
                            if (input.length < 6 || nick.isBlank()) toast("Code (6+ characters) and nickname required")
                            else if (input.startsWith("DM-")) toast("Codes starting with DM- are reserved for Direct ID")
                            else { busy = true; enter(ctx, input, null, nick.trim(), true) { err -> busy = false; if (err == null) code = input else toast(err) } }
                        }
                    }
                    1 -> {
                        Title("MY ZENTRO ID")
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
                            GradientText(myZid, 30.sp, ZAuroraGradient, modifier = Modifier.weight(1f))
                            MiniBtn("COPY") {
                                ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Zentro ID", myZid)); toast("ID copied")
                            }
                        }
                        Text("Permanent for this device. Share it with your friend; they enter yours, you enter theirs.", color = ZMuted, fontSize = 12.sp)
                        Spacer(Modifier.height(8.dp))
                        Field(friend, "Friend's ID, e.g. ZT-4821") { friend = it.uppercase().filter { ch -> ch.isLetterOrDigit() || ch == '-' }.take(7) }
                        Field(nick, "Nickname") { nick = it.take(20) }
                        Spacer(Modifier.height(8.dp))
                        Neon(if (busy) "CONNECTING…" else "START DIRECT CHAT", Cyan) {
                            if (busy) return@Neon
                            val fz = Ids.normalize(friend)
                            if (fz == null) toast("Enter a valid ID like ZT-4821")
                            else if (fz == myZid) toast("That's your own ID")
                            else if (nick.isBlank()) toast("Nickname required")
                            else {
                                val dm = Ids.directCode(myZid, fz)
                                busy = true
                                enter(ctx, dm, myZid, nick.trim(), true) { err -> busy = false; if (err == null) { Prefs.put(ctx, "peer", fz); code = dm } else toast(err) }
                            }
                        }
                    }
                    else -> {
                        Title("OPEN LOBBY")
                        Text("A shared public room. Anyone can read and post, so don't share private info. Long-press a message to block someone.", color = ZMuted, fontSize = 12.sp)
                        Spacer(Modifier.height(8.dp))
                        Field(nick, "Nickname") { nick = it.take(20) }
                        Spacer(Modifier.height(8.dp))
                        Neon(if (busy) "CONNECTING…" else "ENTER OPEN LOBBY", Cyan) {
                            if (busy) return@Neon
                            busy = true
                            val n = nick.trim().ifBlank { "Duo" + myZid.takeLast(4) }
                            enter(ctx, Ids.LOBBY, myZid, n, false) { err -> busy = false; if (err == null) code = Ids.LOBBY else toast(err) }
                        }
                    }
                }
            }
            HubExtras(ctx)
        }
        return
    }

    LockGate(ctx) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            DuoSettings(ctx); FreeAndShare(ctx)
            Chat(ctx, code) {
                Backend.get(ctx).leave(code, Prefs.str(ctx, "slot", "a"))
                Prefs.put(ctx, "room", ""); code = ""
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Backend Engine + Blocked Users (shown in the hub before joining and inside Duo Settings)
// ---------------------------------------------------------------------------------------------
@Composable
fun HubExtras(ctx: Context) { BackendPanel(ctx); BlockedUsers(ctx) }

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
                Prefs.put(ctx, "backend", k); Prefs.put(ctx, "room", "")   // rooms don't carry over between clouds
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

/** High-priority data messages arrive here even when the app is closed (Firebase backend). */
class DuoMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(m: RemoteMessage) {
        val code = Prefs.str(this, "room")
        if (code.isBlank() || Ids.modeOf(code) == 2 || m.data["code"] != code) return          // never act on Open Lobby traffic
        if (Blocks.has(this, m.data["fromZid"] ?: "")) return                                   // blocked users can't ring, wake or talk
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
