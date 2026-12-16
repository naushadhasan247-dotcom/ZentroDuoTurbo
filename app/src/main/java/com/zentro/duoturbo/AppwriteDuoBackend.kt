package com.zentro.duoturbo

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.appwrite.Client
import io.appwrite.ID
import io.appwrite.Permission
import io.appwrite.Query
import io.appwrite.Role
import io.appwrite.exceptions.AppwriteException
import io.appwrite.models.InputFile
import io.appwrite.services.Account
import io.appwrite.services.Databases
import io.appwrite.services.Realtime
import io.appwrite.services.Storage
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject

/**
 * Appwrite implementation. ONE collection holds every record type, told apart by the `kind` attribute:
 * msg, member, device, pulse, ring, vanish, block. See README for the attribute list.
 *
 * Note: Appwrite has no push service wired in here, so remote rings/voice walkie only work while the app is running
 * (Appwrite Realtime). Firebase + the Cloud Functions remain the choice for rings with the app closed.
 */
class AppwriteDuoBackend(private val app: Context, private val cfg: AwCfg) : DuoBackendProvider {
    override val id = "appwrite"
    override val pulseMs = 1200L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private fun ui(f: () -> Unit) { main.post(f) }

    private val client by lazy { Client(app).setEndpoint(cfg.endpoint).setProject(cfg.project) }
    private val account by lazy { Account(client) }
    private val dbs by lazy { Databases(client) }
    private val storage by lazy { Storage(client) }
    private val realtime by lazy { Realtime(client) }

    @Volatile private var me: String? = Prefs.str(app, "aw_uid").ifBlank { null }
    @Volatile private var signed = false
    override fun uid() = me

    // ---------- helpers ----------
    private fun err(e: Throwable): String = (e as? AppwriteException)?.let { "${it.message ?: "Appwrite error"} (code ${it.code})" } ?: (e.message ?: "Unknown error")

    private fun sid(s: String): String {
        val c = s.map { if (it.isLetterOrDigit() || it == '-' || it == '_' || it == '.') it else '_' }.joinToString("")
        return if (c.length <= 36 && c.isNotEmpty() && c[0].isLetterOrDigit()) c else "x" + Integer.toHexString(s.hashCode()) + c.takeLast(20).filter { it.isLetterOrDigit() }
    }

    /** Subscribe to every change in the collection; returns a function that stops listening. */
    private fun subscribe(f: (payload: Map<*, *>, events: List<String>) -> Unit): () -> Unit {
        val s = realtime.subscribe("databases.${cfg.db}.collections.${cfg.col}.documents") { ev ->
            (ev.payload as? Map<*, *>)?.let { f(it, ArrayList<String>(ev.events)) }
        }
        return { runCatching { s.close() } }
    }

    private fun perms() = listOf(Permission.read(Role.any()), Permission.update(Role.any()), Permission.delete(Role.any()))
    private fun viewUrl(fileId: String) = "${cfg.endpoint}/storage/buckets/${cfg.bucket}/files/$fileId/view?project=${cfg.project}"

    private suspend fun ensure() {
        if (signed && me != null) return
        val u = try { account.get() } catch (e: AppwriteException) { account.createAnonymousSession(); account.get() }
        me = u.id; signed = true; Prefs.put(app, "aw_uid", u.id)
    }

    private suspend fun upsert(docId: String, data: Map<String, Any>) {
        try { dbs.updateDocument(cfg.db, cfg.col, docId, data) }
        catch (e: AppwriteException) { dbs.createDocument(cfg.db, cfg.col, docId, data, perms()) }
    }

    private suspend fun getDocOrNull(docId: String): Map<String, Any>? =
        try { dbs.getDocument(cfg.db, cfg.col, docId).data } catch (e: AppwriteException) { if (e.code == 404) null else throw e }

    private suspend fun list(vararg q: String): List<Pair<String, Map<String, Any>>> =
        dbs.listDocuments(cfg.db, cfg.col, listOf(*q)).documents.map { it.id to it.data }

    private fun Map<String, Any>.s(k: String) = this[k]?.toString() ?: ""
    private fun Map<String, Any>.n(k: String) = (this[k] as? Number)?.toLong() ?: s(k).toLongOrNull() ?: 0L
    private fun Map<String, Any>.b(k: String) = this[k] == true
    private fun Map<*, *>.sv(k: String) = this[k]?.toString() ?: ""

    private fun json(s: String): Map<String, String> = runCatching {
        val o = JSONObject(s); o.keys().asSequence().associateWith { o.getString(it) }
    }.getOrDefault(emptyMap())

    private fun toMsg(id: String, d: Map<String, Any>) = DuoMsg(
        id, d.s("fromUid"), d.s("zid"), d.s("nick"), d.s("type").ifBlank { "text" }, d.s("text"), d.s("url"), "", d.s("path"),
        d.n("dur").toInt(), d.s("wave"), d.s("reply"), d.n("at"), d.b("seen"), json(d.s("react")).values.joinToString(""),
        d.b("vanish"), d.n("fx").toInt(), d.b("once"), d.b("secret"), json(d.s("moves"))
    )

    /**
     * Keeps `load` fresh: runs it immediately, whenever Realtime reports a change for this room/kind, and as a
     * safety net every [periodMs] in case the websocket silently dropped.
     */
    private fun live(code: String, kinds: Set<String>, periodMs: Long, load: suspend () -> Unit, onError: (String) -> Unit = {}): Handle {
        val kick = Channel<Unit>(Channel.CONFLATED)
        var stop: (() -> Unit)? = null
        val job = scope.launch {
            runCatching { ensure() }
            stop = runCatching { subscribe { p, _ -> if (p.sv("room") == code && p.sv("kind") in kinds) kick.trySend(Unit) } }.getOrNull()
            var reported = false
            while (isActive) {
                runCatching { load() }.onFailure { if (!reported) { reported = true; ui { onError(err(it)) } } }.onSuccess { reported = false }
                withTimeoutOrNull(periodMs) { kick.receive() }
            }
        }
        return Handle { job.cancel(); stop?.invoke() }
    }

    // ---------- session / test ----------
    override fun configured(ctx: Context): String? = cfg.missing()?.let { "Appwrite setting missing: $it. Fill it in under Backend Engine." }

    override fun signIn(ctx: Context, done: (String?) -> Unit) {
        configured(ctx)?.let { return done(it) }
        scope.launch { val r = runCatching { ensure() }; ui { done(r.exceptionOrNull()?.let { err(it) }) } }
    }

    override fun testConnection(ctx: Context, done: (Boolean, String) -> Unit) {
        configured(ctx)?.let { return done(false, it) }
        scope.launch {
            val r = runCatching {
                ensure()
                runCatching { dbs.listDocuments(cfg.db, cfg.col, listOf(Query.limit(1))) }.getOrElse { throw IllegalStateException("Database/Collection: ${err(it)}") }
                runCatching { storage.listFiles(cfg.bucket, listOf(Query.limit(1))) }.getOrElse { throw IllegalStateException("Storage bucket: ${err(it)}") }
            }
            ui { if (r.isSuccess) done(true, "Appwrite connected: session, database, collection and bucket are OK") else done(false, "Appwrite: ${r.exceptionOrNull()?.let { err(it) }}") }
        }
    }

    // ---------- rooms ----------
    private fun mid(code: String, slot: String) = sid("m_${code}_$slot")

    override fun join(ctx: Context, code: String, slot: String?, nick: String, zid: String, wantToken: Boolean, done: (String?, String?) -> Unit) {
        configured(ctx)?.let { return done(it, null) }
        scope.launch {
            val r = runCatching {
                ensure()
                val mine = me!!
                fun data(s: String) = mapOf<String, Any>("room" to code, "kind" to "member", "slot" to s, "fromUid" to mine, "zid" to zid,
                    "nick" to nick.take(64), "status" to "online", "at" to System.currentTimeMillis())
                if (slot != null) { upsert(mid(code, slot), data(slot)); return@runCatching slot }
                for (s in listOf("a", "b")) {
                    val ex = getDocOrNull(mid(code, s))
                    if (ex == null) {
                        try { dbs.createDocument(cfg.db, cfg.col, mid(code, s), data(s), perms()); return@runCatching s }
                        catch (e: AppwriteException) { if (e.code == 409) continue else throw e }
                    } else if (ex.s("fromUid") == mine) { dbs.updateDocument(cfg.db, cfg.col, mid(code, s), data(s)); return@runCatching s }
                }
                throw IllegalStateException("This room already has two players")
            }
            ui { if (r.isSuccess) done(null, r.getOrNull()) else done(r.exceptionOrNull()?.let { err(it) }, null) }
        }
    }

    override fun leave(code: String, slot: String) {
        scope.launch { runCatching { dbs.deleteDocument(cfg.db, cfg.col, mid(code, slot)) } }
    }

    override fun refreshToken(code: String, slot: String, token: String) {}

    // ---------- observers ----------
    override fun observeMessages(code: String, onData: (List<DuoMsg>) -> Unit, onError: (String) -> Unit) =
        live(code, setOf("msg"), 5000, {
            val l = list(Query.equal("room", code), Query.equal("kind", "msg"), Query.orderDesc("at"), Query.limit(30))
                .map { toMsg(it.first, it.second) }.sortedBy { it.at }
            ui { onData(l) }
        }, onError)

    override fun observeMembers(code: String, onData: (List<DuoMember>) -> Unit) =
        live(code, setOf("member"), 8000, {
            val l = list(Query.equal("room", code), Query.equal("kind", "member"), Query.orderDesc("at"), Query.limit(100))
                .map { (_, d) -> DuoMember(d.s("slot"), d.s("fromUid"), d.s("zid"), d.s("nick"), d.s("status")) }
            ui { onData(l) }
        })

    override fun observeDevice(code: String, onData: (List<DuoDevice>) -> Unit) =
        live(code, setOf("device"), 15000, {
            val l = list(Query.equal("room", code), Query.equal("kind", "device"), Query.orderDesc("at"), Query.limit(10))
                .map { (_, d) -> DuoDevice(d.s("slot"), d.n("bat").toInt(), d.s("ring"), d.b("ff"), d.n("at")) }
            ui { onData(l) }
        })

    override fun observeVanish(code: String, onData: (Boolean) -> Unit) =
        live(code, setOf("vanish"), 8000, {
            val d = getDocOrNull(sid("v_$code"))
            ui { onData(d?.b("vanish") == true) }
        })

    override fun observePulse(code: String, partnerSlot: String, onPulse: () -> Unit): Handle {
        var stop: (() -> Unit)? = null
        val job = scope.launch {
            runCatching { ensure() }
            stop = runCatching {
                subscribe { p, _ -> if (p.sv("room") == code && p.sv("kind") == "pulse" && p.sv("slot") == partnerSlot) ui(onPulse) }
            }.getOrNull()
        }
        return Handle { job.cancel(); stop?.invoke() }
    }

    override fun observeRings(code: String, onRing: (String) -> Unit): Handle {
        var stop: (() -> Unit)? = null
        val job = scope.launch {
            runCatching { ensure() }
            stop = runCatching {
                subscribe { p, events ->
                    if (p.sv("room") != code || p.sv("kind") != "ring" || p.sv("fromUid") == me) return@subscribe
                    if (events.none { it.endsWith(".create") }) return@subscribe
                    val at = (p["at"] as? Number)?.toLong() ?: 0L
                    val docId = p.sv("\$id")
                    if (docId.isNotBlank()) scope.launch { runCatching { dbs.deleteDocument(cfg.db, cfg.col, docId) } }
                    if (System.currentTimeMillis() - at < 60_000) ui { onRing(p.sv("zid")) }
                }
            }.getOrNull()
        }
        return Handle { job.cancel(); stop?.invoke() }
    }

    override fun armPresence(code: String, slot: String, onUp: () -> Unit): Handle { ui(onUp); return Handle.NONE }

    // ---------- writes ----------
    private fun bg(onFail: ((String) -> Unit)? = null, block: suspend () -> Unit) {
        scope.launch { runCatching { ensure(); block() }.onFailure { e -> onFail?.let { f -> ui { f(err(e)) } } } }
    }

    override fun setStatus(code: String, slot: String, status: String) {
        bg { runCatching { dbs.updateDocument(cfg.db, cfg.col, mid(code, slot), mapOf("status" to status, "at" to System.currentTimeMillis())) } }
    }

    private fun msgDoc(code: String, f: Map<String, Any>): Map<String, Any> {
        val m = mutableMapOf<String, Any>("room" to code, "kind" to "msg", "at" to System.currentTimeMillis())
        f.forEach { (k, v) -> m[if (k == "from") "fromUid" else k] = if (k == "text" && v is String) v.take(1000) else v }
        return m
    }

    override fun send(code: String, fields: Map<String, Any>, onFail: (String) -> Unit) {
        bg({ onFail("Send failed: $it") }) { dbs.createDocument(cfg.db, cfg.col, ID.unique(), msgDoc(code, fields), perms()) }
    }

    override fun sendMedia(code: String, bytes: ByteArray, ext: String, fields: Map<String, Any>, onFail: (String) -> Unit) {
        bg({ onFail("Send failed: $it") }) {
            val mime = if (ext == "m4a") "audio/mp4" else "image/jpeg"
            val f = storage.createFile(cfg.bucket, ID.unique(), InputFile.fromBytes(bytes, "duo_${System.currentTimeMillis()}.$ext", mime),
                listOf(Permission.read(Role.any()), Permission.delete(Role.any())))
            dbs.createDocument(cfg.db, cfg.col, ID.unique(), msgDoc(code, fields) + mapOf("url" to viewUrl(f.id), "path" to f.id), perms())
        }
    }

    override fun markSeen(code: String, id: String) { bg { dbs.updateDocument(cfg.db, cfg.col, id, mapOf("seen" to true)) } }

    private fun mergeJson(id: String, field: String, k: String, v: String) {
        bg {
            val o = JSONObject(getDocOrNull(id)?.s(field)?.ifBlank { "{}" } ?: "{}")
            o.put(k, v)
            dbs.updateDocument(cfg.db, cfg.col, id, mapOf(field to o.toString()))
        }
    }

    override fun react(code: String, id: String, uid: String, emoji: String) = mergeJson(id, "react", uid, emoji)
    override fun move(code: String, id: String, k: String, v: String) = mergeJson(id, "moves", k, v)

    override fun delete(code: String, m: DuoMsg) {
        bg {
            if (m.path.isNotBlank()) runCatching { storage.deleteFile(cfg.bucket, m.path) }
            dbs.deleteDocument(cfg.db, cfg.col, m.id)
        }
    }

    override fun setVanish(code: String, on: Boolean) {
        bg { upsert(sid("v_$code"), mapOf("room" to code, "kind" to "vanish", "vanish" to on, "at" to System.currentTimeMillis())) }
    }

    override fun publishDevice(code: String, slot: String, data: Map<String, Any>?) {
        val id = sid("d_${code}_$slot")
        bg {
            if (data == null) runCatching { dbs.deleteDocument(cfg.db, cfg.col, id) }
            else upsert(id, data + mapOf("room" to code, "kind" to "device", "slot" to slot, "at" to System.currentTimeMillis()))
        }
    }

    override fun sendPulse(code: String, slot: String) {
        bg { upsert(sid("p_${code}_$slot"), mapOf("room" to code, "kind" to "pulse", "slot" to slot, "at" to System.currentTimeMillis())) }
    }

    override fun ring(code: String, zid: String, kind: String?, onResult: (String?) -> Unit) {
        scope.launch {
            val r = runCatching {
                ensure()
                dbs.createDocument(cfg.db, cfg.col, ID.unique(),
                    mapOf("room" to code, "kind" to "ring", "type" to (kind ?: "ring"), "fromUid" to me!!, "zid" to zid, "at" to System.currentTimeMillis()), perms())
            }
            ui { onResult(r.exceptionOrNull()?.let { err(it) }) }
        }
    }

    override fun fetchMessage(code: String, id: String, onResult: (DuoMsg?) -> Unit) {
        scope.launch {
            val m = runCatching { ensure(); getDocOrNull(id)?.let { toMsg(id, it) } }.getOrNull()
            ui { onResult(m) }
        }
    }

    // ---------- blocks ----------
    override fun pushBlock(myZid: String, target: String, nick: String, blocked: Boolean) {
        val id = sid("b_${myZid}_$target")
        bg {
            if (blocked) upsert(id, mapOf("room" to "blocks_$myZid", "kind" to "block", "zid" to myZid, "targetUid" to target, "nick" to nick.take(64), "at" to System.currentTimeMillis()))
            else runCatching { dbs.deleteDocument(cfg.db, cfg.col, id) }
        }
    }

    override fun pullBlocks(myZid: String, onResult: (List<Pair<String, String>>) -> Unit) {
        scope.launch {
            val l = runCatching {
                ensure()
                list(Query.equal("room", "blocks_$myZid"), Query.equal("kind", "block"), Query.orderDesc("at"), Query.limit(100))
                    .map { (_, d) -> d.s("targetUid") to d.s("nick").ifBlank { d.s("targetUid") } }.filter { it.first.isNotBlank() }
            }.getOrNull()
            if (l != null) ui { onResult(l) }
        }
    }
}
