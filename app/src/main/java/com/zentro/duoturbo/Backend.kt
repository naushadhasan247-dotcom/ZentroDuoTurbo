package com.zentro.duoturbo

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

// ---------------------------------------------------------------------------------------------
// Neutral models shared by every backend
// ---------------------------------------------------------------------------------------------
data class DuoMsg(
    val id: String, val from: String, val zid: String, val nick: String, val type: String, val text: String,
    val url: String, val data: String, val path: String, val dur: Int, val wave: String, val reply: String,
    val at: Long, val seen: Boolean, val reacts: String, val vanish: Boolean = false, val fx: Int = 0,
    val once: Boolean = false, val secret: Boolean = false, val moves: Map<String, String> = emptyMap()
)

data class DuoMember(val slot: String, val uid: String, val zid: String, val nick: String, val status: String)
data class DuoDevice(val slot: String, val bat: Int, val ring: String, val ff: Boolean, val at: Long)

/** Returned by every observe*() call. Call close() to stop listening. */
class Handle(private val onClose: () -> Unit) {
    private var closed = false
    fun close() { if (!closed) { closed = true; runCatching(onClose) } }
    companion object { val NONE = Handle {} }
}

/**
 * Everything Duo Hub needs from a cloud: chat, media, reactions, vanish mode, mini-games,
 * live status, pulses, remote rings and block lists. Callbacks always arrive on the main thread.
 */
interface DuoBackendProvider {
    val id: String                 // "firebase" | "appwrite"
    val pulseMs: Long              // how often a held pulse is re-sent
    fun uid(): String?
    /** null = ready to use, otherwise a human-readable reason it is not configured. */
    fun configured(ctx: Context): String?
    fun signIn(ctx: Context, done: (String?) -> Unit)
    fun testConnection(ctx: Context, done: (Boolean, String) -> Unit)

    /** slot == null -> secret room (claims "a" or "b"); otherwise joins with the given slot. done(error, slot). */
    fun join(ctx: Context, code: String, slot: String?, nick: String, zid: String, wantToken: Boolean, done: (String?, String?) -> Unit)
    fun leave(code: String, slot: String)
    fun refreshToken(code: String, slot: String, token: String)

    fun observeMessages(code: String, onData: (List<DuoMsg>) -> Unit, onError: (String) -> Unit): Handle
    fun observeMembers(code: String, onData: (List<DuoMember>) -> Unit): Handle
    fun observeDevice(code: String, onData: (List<DuoDevice>) -> Unit): Handle
    fun observeVanish(code: String, onData: (Boolean) -> Unit): Handle
    fun observePulse(code: String, partnerSlot: String, onPulse: () -> Unit): Handle
    /** Only needed by backends without push (Appwrite). Firebase rings arrive through FCM. */
    fun observeRings(code: String, onRing: (fromZid: String) -> Unit): Handle
    fun armPresence(code: String, slot: String, onUp: () -> Unit): Handle

    fun setStatus(code: String, slot: String, status: String)
    fun send(code: String, fields: Map<String, Any>, onFail: (String) -> Unit)
    fun sendMedia(code: String, bytes: ByteArray, ext: String, fields: Map<String, Any>, onFail: (String) -> Unit)
    fun markSeen(code: String, id: String)
    fun react(code: String, id: String, uid: String, emoji: String)
    fun move(code: String, id: String, k: String, v: String)
    fun delete(code: String, m: DuoMsg)
    fun setVanish(code: String, on: Boolean)
    fun publishDevice(code: String, slot: String, data: Map<String, Any>?)
    fun sendPulse(code: String, slot: String)
    fun ring(code: String, zid: String, kind: String?, onResult: (String?) -> Unit)
    fun fetchMessage(code: String, id: String, onResult: (DuoMsg?) -> Unit)

    /** PIN-protected secret rooms. Firebase implements them; other backends answer with an explanation. */
    fun lockRoom(ctx: Context, code: String, pin: String, done: (String?) -> Unit) = done("PIN rooms need the Firebase backend")
    fun unlockRoom(ctx: Context, code: String, pin: String, done: (String?) -> Unit) = done("PIN rooms need the Firebase backend")

    fun pushBlock(myZid: String, target: String, nick: String, blocked: Boolean)
    fun pullBlocks(myZid: String, onResult: (List<Pair<String, String>>) -> Unit)
}

// ---------------------------------------------------------------------------------------------
// Backend selection (Firebase / Appwrite), stored in SharedPreferences
// ---------------------------------------------------------------------------------------------
data class AwCfg(val endpoint: String, val project: String, val db: String, val col: String, val bucket: String) {
    fun missing(): String? = when {
        endpoint.isBlank() -> "Endpoint URL"
        project.isBlank() -> "Project ID"
        db.isBlank() -> "Database ID"
        col.isBlank() -> "Collection ID"
        bucket.isBlank() -> "Storage Bucket ID"
        else -> null
    }
}

/** Bumped whenever the backend changes so Duo Hub recomposes from scratch. */
object Bk { var rev by mutableIntStateOf(0) }

object Backend {
    const val DEFAULT_ENDPOINT = "https://cloud.appwrite.io/v1"
    @Volatile var active: DuoBackendProvider? = null
    private var cache: DuoBackendProvider? = null
    private var key = ""

    fun kind(c: Context) = Prefs.str(c, "backend", "firebase")
    fun cfg(c: Context) = AwCfg(
        Prefs.str(c, "aw_endpoint", DEFAULT_ENDPOINT).trim().trimEnd('/'), Prefs.str(c, "aw_project").trim(),
        Prefs.str(c, "aw_db").trim(), Prefs.str(c, "aw_col").trim(), Prefs.str(c, "aw_bucket").trim()
    )

    @Synchronized
    fun get(c: Context): DuoBackendProvider {
        val app = c.applicationContext
        val appwrite = kind(app) == "appwrite"
        val cfg = cfg(app)
        val k = if (appwrite) "aw|$cfg" else "fb"
        val cur = cache
        val be = if (cur != null && k == key) cur else {
            (if (appwrite) AppwriteDuoBackend(app, cfg) else FirebaseDuoBackend()).also { cache = it; key = k }
        }
        active = be
        return be
    }
}

internal fun uid(): String? = Backend.active?.uid() ?: FirebaseDuoBackend.firebaseUid()

// ---------------------------------------------------------------------------------------------
// Zentro ID, room codes and modes
// ---------------------------------------------------------------------------------------------
object Ids {
    const val LOBBY = "GLOBAL_DUO_LOBBY"
    private val zidRx = Regex("ZT-\\d{4}")

    /** Permanent per-device ID, e.g. ZT-4821 (6 characters after removing the dash). */
    fun myZid(c: Context): String {
        val s = Prefs.str(c, "zid")
        if (zidRx.matches(s)) return s
        return "ZT-${(1000..9999).random()}".also { Prefs.put(c, "zid", it) }
    }

    /** "4821", "zt4821", "ZT-4821" -> "ZT-4821"; anything else -> null. */
    fun normalize(s: String): String? {
        val d = s.filter { it.isDigit() }
        return if (d.length == 4) "ZT-$d" else null
    }

    fun directCode(a: String, b: String) = "DM-" + listOf(a, b).sorted().joinToString("-")
    fun peerOf(code: String, me: String): String? = zidRx.findAll(code).map { it.value }.firstOrNull { it != me }
    fun isOpen(code: String) = code == LOBBY || code.startsWith("DM-")

    /** 0 = Secret Room, 1 = Direct ID, 2 = Open Lobby */
    fun modeOf(code: String) = if (code == LOBBY) 2 else if (code.startsWith("DM-")) 1 else 0
}

// ---------------------------------------------------------------------------------------------
// Block list: SharedPreferences is the source of truth; the active backend is kept in sync.
// ---------------------------------------------------------------------------------------------
object Blocks {
    var rev by mutableIntStateOf(0)
    private fun clean(s: String) = s.replace('\n', ' ').replace('\t', ' ').trim()

    fun list(c: Context): List<Pair<String, String>> {
        @Suppress("UNUSED_VARIABLE") val r = rev   // read so Compose recomposes on change
        return Prefs.str(c, "blocked").lines().filter { it.isNotBlank() }.map {
            val p = it.split('\t'); p[0] to p.getOrElse(1) { p[0] }
        }
    }

    fun has(c: Context, zid: String): Boolean = zid.isNotBlank() && list(c).any { it.first == zid }

    private fun save(c: Context, l: List<Pair<String, String>>) {
        Prefs.put(c, "blocked", l.joinToString("\n") { "${it.first}\t${clean(it.second)}" }); rev++
    }

    fun add(c: Context, zid: String, nick: String) {
        if (zid.isBlank() || zid == Ids.myZid(c)) return
        save(c, list(c).filter { it.first != zid } + (zid to nick.ifBlank { zid }))
        runCatching { Backend.get(c).pushBlock(Ids.myZid(c), zid, clean(nick), true) }
    }

    fun remove(c: Context, zid: String) {
        save(c, list(c).filter { it.first != zid })
        runCatching { Backend.get(c).pushBlock(Ids.myZid(c), zid, "", false) }
    }

    /** Merge blocks made from another install of this Zentro ID. */
    fun sync(c: Context) {
        runCatching {
            Backend.get(c).pullBlocks(Ids.myZid(c)) { remote ->
                val local = list(c)
                val extra = remote.filter { r -> local.none { it.first == r.first } }
                if (extra.isNotEmpty()) save(c, local + extra)
            }
        }
    }
}
