package com.zentro.duoturbo

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.*
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.storage.FirebaseStorage

/** Secret rooms live under /rooms (strict a/b slot rules); Direct ID and Open Lobby live under /open. */
internal fun room(code: String): DatabaseReference =
    FirebaseDatabase.getInstance().getReference(if (Ids.isOpen(code)) "open" else "rooms").child(code)

class FirebaseDuoBackend : DuoBackendProvider {
    companion object {
        fun firebaseUid(): String? = runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull()
    }

    override val id = "firebase"
    override val pulseMs = 300L
    override fun uid() = firebaseUid()

    override fun configured(ctx: Context): String? =
        if (FirebaseApp.getApps(ctx).isEmpty()) "Firebase is not configured. Add app/google-services.json and rebuild (DUO_HUB_SETUP.md), or switch to Appwrite." else null

    override fun signIn(ctx: Context, done: (String?) -> Unit) {
        configured(ctx)?.let { return done(it) }
        if (uid() != null) return done(null)
        FirebaseAuth.getInstance().signInAnonymously()
            .addOnSuccessListener { done(null) }.addOnFailureListener { done(it.message ?: "Sign-in failed") }
    }

    override fun testConnection(ctx: Context, done: (Boolean, String) -> Unit) {
        configured(ctx)?.let { return done(false, it) }
        signIn(ctx) { err ->
            if (err != null) return@signIn done(false, "Firebase auth failed: $err (enable Authentication > Anonymous)")
            val ref = FirebaseDatabase.getInstance().getReference(".info/connected")
            val main = Handler(Looper.getMainLooper())
            var finished = false
            lateinit var l: ValueEventListener
            val finish = { ok: Boolean, msg: String ->
                if (!finished) { finished = true; ref.removeEventListener(l); done(ok, msg) }
            }
            l = object : ValueEventListener {
                override fun onDataChange(s: DataSnapshot) { if (s.value == true) finish(true, "Firebase connected and signed in") }
                override fun onCancelled(e: DatabaseError) { finish(false, e.message) }
            }
            ref.addValueEventListener(l)
            main.postDelayed({ finish(false, "Signed in, but the Realtime Database is unreachable (check the database URL in google-services.json)") }, 8000)
        }
    }

    // ---------- rooms ----------
    override fun join(ctx: Context, code: String, slot: String?, nick: String, zid: String, wantToken: Boolean, done: (String?, String?) -> Unit) {
        fun fail(e: Exception?) = done(e?.message ?: "Connection failed", null)
        fun claim(token: String) {
            val me = uid() ?: return fail(null)
            val members = room(code).child("members")
            val data = mapOf("uid" to me, "nick" to nick, "zid" to zid, "token" to token)
            if (slot != null) {
                members.child(slot).setValue(data).addOnFailureListener { fail(it) }.addOnSuccessListener { done(null, slot) }
                return
            }
            // Secret rooms: claim slot "a" or "b". The database rules, Chat.kt and the Backend interface all expect this.
            members.get().addOnFailureListener { fail(it) }.addOnSuccessListener { s ->
                val mine = listOf("a", "b").firstOrNull { s.child(it).child("uid").value == me }
                    ?: listOf("a", "b").firstOrNull { !s.child(it).exists() }
                    ?: return@addOnSuccessListener done("This room already has two players", null)
                members.child(mine).setValue(data).addOnFailureListener { fail(it) }.addOnSuccessListener { done(null, mine) }
            }
        }
        signIn(ctx) { err ->
            if (err != null) return@signIn done(err, null)
            if (wantToken) FirebaseMessaging.getInstance().token.addOnSuccessListener { claim(it) }.addOnFailureListener { fail(it) }
            else claim("")
        }
    }

    override fun leave(code: String, slot: String) { room(code).child("members").child(slot).removeValue() }
    override fun refreshToken(code: String, slot: String, token: String) {
        if (uid() != null) room(code).child("members").child(slot).child("token").setValue(token)
    }

    // ---------- private rooms / multi-member voice signalling / Free Fire invites ----------
    private fun safeKey(value: String) = value.replace(Regex("[^A-Za-z0-9_-]"), "_").take(100)
    private fun sha256(value: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /**
     * PIN rooms. The PIN hash lives in /roomSecrets/<code>, which no client can read: the database rules compare it
     * server-side. To get in, a player writes the same hash to /roomAuth/<code>/<myUid>; the write only succeeds with the
     * right PIN, and members/messages of that room are only readable/writable after that proof exists.
     */
    private fun roomHash(code: String, pin: String) = sha256("zentro-room:$code:$pin")

    override fun lockRoom(ctx: Context, code: String, pin: String, done: (String?) -> Unit) {
        if (Ids.isOpen(code)) return done("Only secret rooms can have a PIN")
        if (pin.length !in 4..12) return done("PIN must be 4–12 characters")
        signIn(ctx) { err ->
            if (err != null) return@signIn done(err)
            FirebaseDatabase.getInstance().getReference("roomSecrets").child(code).setValue(roomHash(code, pin))
                .addOnSuccessListener { unlockRoom(ctx, code, pin, done) }
                .addOnFailureListener { done("This code is already in use. Pick a new code, or use Join Room with its PIN.") }
        }
    }

    override fun unlockRoom(ctx: Context, code: String, pin: String, done: (String?) -> Unit) {
        signIn(ctx) { err ->
            if (err != null) return@signIn done(err)
            val me = uid() ?: return@signIn done("Sign in first")
            FirebaseDatabase.getInstance().getReference("roomAuth").child(code).child(me).setValue(roomHash(code, pin))
                .addOnSuccessListener { done(null) }
                .addOnFailureListener { done("Wrong PIN, or this room has no PIN") }
        }
    }

    fun sendFreeFireInvite(targetUid: String, targetZid: String, roomCode: String, senderNick: String, senderZid: String = "", done: (String?) -> Unit) {
        val me = uid() ?: return done("Sign in first")
        if (targetUid.isBlank() || targetUid == me) return done("Invalid invite target")
        val ref = FirebaseDatabase.getInstance().getReference("ffInvites").child(targetUid).push()
        ref.setValue(mapOf("fromUid" to me, "fromZid" to senderZid.take(32), "fromNick" to senderNick.take(24),
            "targetZid" to targetZid.take(32), "roomCode" to roomCode.take(64), "status" to "pending",
            "createdAt" to ServerValue.TIMESTAMP)).addOnSuccessListener { done(null) }
            .addOnFailureListener { done(it.message ?: "Invite failed") }
    }

    fun observeFreeFireInvites(onInvite: (String, String, String) -> Unit): Handle {
        val me = uid() ?: return Handle.NONE
        val ref = FirebaseDatabase.getInstance().getReference("ffInvites").child(me)
        val listener = object : ChildEventListener {
            override fun onChildAdded(s: DataSnapshot, previousChildName: String?) {
                if (s.child("status").value == "pending") onInvite(
                    s.child("fromZid").value?.toString().orEmpty(), s.child("fromNick").value?.toString().orEmpty(),
                    s.child("roomCode").value?.toString().orEmpty())
            }
            override fun onChildChanged(s: DataSnapshot, previousChildName: String?) {}
            override fun onChildRemoved(s: DataSnapshot) {}
            override fun onChildMoved(s: DataSnapshot, previousChildName: String?) {}
            override fun onCancelled(error: DatabaseError) {}
        }
        ref.addChildEventListener(listener)
        return Handle { ref.removeEventListener(listener) }
    }

    fun publishVoiceOffer(roomCode: String, peerUid: String, payload: Map<String, Any>) {
        val me = uid() ?: return
        room(roomCode).child("voice").child(safeKey(me)).child(safeKey(peerUid)).child("offer")
            .setValue(payload + ("from" to me) + ("at" to ServerValue.TIMESTAMP))
    }
    fun publishVoiceAnswer(roomCode: String, peerUid: String, payload: Map<String, Any>) {
        val me = uid() ?: return
        room(roomCode).child("voice").child(safeKey(peerUid)).child(safeKey(me)).child("answer")
            .setValue(payload + ("from" to me) + ("at" to ServerValue.TIMESTAMP))
    }
    fun publishVoiceCandidate(roomCode: String, peerUid: String, candidate: Map<String, Any>) {
        val me = uid() ?: return
        room(roomCode).child("voice").child(safeKey(me)).child(safeKey(peerUid)).child("candidates").push()
            .setValue(candidate + ("from" to me))
    }

    // ---------- parsing ----------
    private fun DataSnapshot.s(k: String) = child(k).value?.toString() ?: ""
    private fun DataSnapshot.toMsg() = DuoMsg(
        key!!, s("from"), s("zid"), s("nick"), s("type").ifBlank { "text" }, s("text"), s("url"), s("data"), s("path"),
        s("dur").toIntOrNull() ?: 0, s("wave"), s("reply"), s("at").toLongOrNull() ?: 0L, child("seen").value == true,
        child("react").children.joinToString("") { it.value.toString() }, child("vanish").value == true, s("fx").toIntOrNull() ?: 0,
        child("once").value == true, child("secret").value == true, child("moves").children.associate { it.key!! to it.value.toString() }
    )

    private fun listen(ref: Query, onData: (DataSnapshot) -> Unit, onErr: (String) -> Unit = {}): Handle {
        val l = object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) = onData(s)
            override fun onCancelled(e: DatabaseError) = onErr(e.message)
        }
        ref.addValueEventListener(l)
        return Handle { ref.removeEventListener(l) }
    }

    // ---------- observers ----------
    override fun observeMessages(code: String, onData: (List<DuoMsg>) -> Unit, onError: (String) -> Unit) =
        listen(room(code).child("msgs").limitToLast(30), { s -> onData(s.children.map { it.toMsg() }) }, onError)

    override fun observeMembers(code: String, onData: (List<DuoMember>) -> Unit) =
        listen(room(code).child("members"), { s ->
            onData(s.children.map { DuoMember(it.key ?: "", it.s("uid"), it.s("zid"), it.s("nick"), it.s("status")) })
        })

    override fun observeDevice(code: String, onData: (List<DuoDevice>) -> Unit) =
        listen(room(code).child("device"), { s ->
            onData(s.children.map { DuoDevice(it.key ?: "", it.s("bat").toIntOrNull() ?: 0, it.s("ring"), it.child("ff").value == true, it.s("at").toLongOrNull() ?: 0L) })
        })

    override fun observeVanish(code: String, onData: (Boolean) -> Unit) =
        listen(room(code).child("vanish"), { s -> onData(s.value == true) })

    override fun observePulse(code: String, partnerSlot: String, onPulse: () -> Unit): Handle {
        var first = true
        return listen(room(code).child("pulse").child(partnerSlot), { s ->
            if (!first && s.exists()) onPulse()
            first = false
        })
    }

    override fun observeRings(code: String, onRing: (String) -> Unit) = Handle.NONE   // FCM delivers rings

    override fun armPresence(code: String, slot: String, onUp: () -> Unit): Handle =
        listen(FirebaseDatabase.getInstance().getReference(".info/connected"), { s ->
            if (s.value == true) {
                room(code).child("members").child(slot).child("status").onDisconnect().setValue("offline")
                onUp()
            }
        })

    // ---------- writes ----------
    override fun setStatus(code: String, slot: String, status: String) {
        room(code).child("members").child(slot).child("status").setValue(status)
    }

    override fun send(code: String, fields: Map<String, Any>, onFail: (String) -> Unit) {
        room(code).child("msgs").push().setValue(fields + ("at" to ServerValue.TIMESTAMP))
            .addOnFailureListener { onFail("Send failed: ${it.message}") }
    }

    /** Firebase Storage first; if it isn't enabled or fails, store Base64 in the Realtime Database. */
    override fun sendMedia(code: String, bytes: ByteArray, ext: String, fields: Map<String, Any>, onFail: (String) -> Unit) {
        val ref = room(code).child("msgs").push()
        val msg = fields + ("at" to ServerValue.TIMESTAMP)
        fun db() { ref.setValue(msg + ("data" to Base64.encodeToString(bytes, Base64.NO_WRAP))).addOnFailureListener { onFail("Send failed: ${it.message}") } }
        runCatching {
            val st = FirebaseStorage.getInstance().apply { maxUploadRetryTimeMillis = 8000 }
            val f = st.getReference("${if (Ids.isOpen(code)) "open" else "rooms"}/$code/${ref.key}.$ext")
            f.putBytes(bytes).continueWithTask { if (!it.isSuccessful) throw it.exception!!; f.downloadUrl }
                .addOnSuccessListener { ref.setValue(msg + mapOf("url" to it.toString(), "path" to f.path)) }
                .addOnFailureListener { db() }
        }.onFailure { db() }
    }

    override fun markSeen(code: String, id: String) { room(code).child("msgs").child(id).child("seen").setValue(true) }
    override fun react(code: String, id: String, uid: String, emoji: String) { room(code).child("msgs").child(id).child("react").child(uid).setValue(emoji) }
    override fun move(code: String, id: String, k: String, v: String) { room(code).child("msgs").child(id).child("moves").child(k).setValue(v) }

    override fun delete(code: String, m: DuoMsg) {
        if (m.path.isNotBlank()) runCatching { FirebaseStorage.getInstance().getReference(m.path).delete() }
        room(code).child("msgs").child(m.id).removeValue()
    }

    override fun setVanish(code: String, on: Boolean) { room(code).child("vanish").setValue(on) }

    override fun publishDevice(code: String, slot: String, data: Map<String, Any>?) {
        val node = room(code).child("device").child(slot)
        if (data == null) node.removeValue() else node.setValue(data + ("at" to ServerValue.TIMESTAMP))
    }

    override fun sendPulse(code: String, slot: String) { room(code).child("pulse").child(slot).setValue(ServerValue.TIMESTAMP) }

    override fun ring(code: String, zid: String, kind: String?, onResult: (String?) -> Unit) {
        val data = mutableMapOf<String, Any>("from" to (uid() ?: ""), "zid" to zid, "at" to ServerValue.TIMESTAMP)
        if (kind != null) data["kind"] = kind
        room(code).child("rings").push().setValue(data)
            .addOnSuccessListener { onResult(null) }.addOnFailureListener { onResult(it.message ?: "failed") }
    }

    override fun fetchMessage(code: String, id: String, onResult: (DuoMsg?) -> Unit) {
        room(code).child("msgs").child(id).get().addOnFailureListener { onResult(null) }
            .addOnSuccessListener { onResult(if (it.exists()) it.toMsg() else null) }
    }

    // ---------- blocks ----------
    private fun blocks(me: String) = FirebaseDatabase.getInstance().getReference("blocks").child(me)

    override fun pushBlock(myZid: String, target: String, nick: String, blocked: Boolean) {
        if (uid() == null) return
        if (blocked) blocks(myZid).child(target).setValue(nick.ifBlank { target }) else blocks(myZid).child(target).removeValue()
    }

    override fun pullBlocks(myZid: String, onResult: (List<Pair<String, String>>) -> Unit) {
        if (uid() == null) return
        blocks(myZid).get().addOnSuccessListener { s -> onResult(s.children.map { (it.key ?: "") to (it.value?.toString() ?: "") }.filter { it.first.isNotBlank() }) }
    }
}
