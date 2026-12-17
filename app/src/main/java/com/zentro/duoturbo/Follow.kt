package com.zentro.duoturbo

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.MutableData
import com.google.firebase.database.Transaction
import com.google.firebase.database.ValueEventListener
import java.util.concurrent.ConcurrentHashMap

/**
 * Social layer on Firebase Realtime Database: followers/following, XP + level, online presence.
 *
 * Data layout:
 *   profiles/{uid}            = { zid, nick, xp }
 *   zidIndex/{ZID}            = uid            (lets people find you by Gamer ID)
 *   following/{me}/{target}   = true
 *   followers/{target}/{me}   = true
 *   presence/{uid}            = true           (only while the app is open)
 *
 * Everything here quietly does nothing when Firebase is not set up (no google-services.json),
 * so the rest of the app keeps working.
 */
object Follow {
    /** One person in a list. XP is 1000 per level. */
    data class Person(val uid: String, val zid: String, val nick: String, val xp: Int = 0, val online: Boolean = false)

    const val XP_PER_LEVEL = 1000

    fun levelOf(xp: Int) = xp / XP_PER_LEVEL + 1
    fun levelTitle(level: Int) = when {
        level < 5 -> "Rookie"
        level < 10 -> "Rising Player"
        level < 20 -> "Pro Gamer"
        else -> "Legend"
    }

    private fun root() = FirebaseDatabase.getInstance().reference

    /** Database keys cannot contain . # $ [ ] / so normalise the Gamer ID. */
    private fun key(zid: String) = zid.trim().uppercase().replace(Regex("[.#\$\\[\\]/]"), "_")

    /** Gives you the Firebase uid, signing in anonymously if nobody is signed in yet. */
    fun ensureSignedIn(onReady: (String?) -> Unit) {
        try {
            val auth = FirebaseAuth.getInstance()
            val cur = auth.currentUser
            if (cur != null) {
                onReady(cur.uid)
                return
            }
            auth.signInAnonymously()
                .addOnSuccessListener { onReady(it.user?.uid) }
                .addOnFailureListener { onReady(null) }
        } catch (e: Exception) {
            onReady(null)
        }
    }

    /** Publish my public profile so others can find and follow me by Gamer ID. Keeps XP untouched. */
    fun register(uid: String, zid: String, nick: String) {
        runCatching {
            root().child("profiles").child(uid).updateChildren(mapOf("zid" to zid, "nick" to nick.take(20)))
            root().child("zidIndex").child(key(zid)).setValue(uid)
        }
    }

    /** Add XP safely (transaction, so two devices never overwrite each other). */
    fun addXp(uid: String, amount: Int) {
        runCatching {
            root().child("profiles").child(uid).child("xp").runTransaction(object : Transaction.Handler {
                override fun doTransaction(d: MutableData): Transaction.Result {
                    val cur = d.getValue(Int::class.java) ?: 0
                    d.value = cur + amount
                    return Transaction.success(d)
                }

                override fun onComplete(e: DatabaseError?, committed: Boolean, s: DataSnapshot?) {}
            })
        }
    }

    /** Mark me as online while the app is open. Returns a function that marks me offline again. */
    fun goOnline(uid: String): () -> Unit {
        return runCatching {
            val db = FirebaseDatabase.getInstance()
            val ref = db.reference.child("presence").child(uid)
            val conn = db.getReference(".info/connected")
            val l = object : ValueEventListener {
                override fun onDataChange(s: DataSnapshot) {
                    if (s.getValue(Boolean::class.java) == true) {
                        ref.onDisconnect().removeValue()
                        ref.setValue(true)
                    }
                }

                override fun onCancelled(e: DatabaseError) {}
            }
            conn.addValueEventListener(l)
            val stop: () -> Unit = {
                conn.removeEventListener(l)
                ref.removeValue()
            }
            stop
        }.getOrDefault({})
    }

    /** Live follower count, following count and my XP. Returns a function that stops listening. */
    fun observe(uid: String, onChange: (followers: Int, following: Int, xp: Int) -> Unit): () -> Unit {
        var a = 0
        var b = 0
        var x = 0
        val fr = root().child("followers").child(uid)
        val fg = root().child("following").child(uid)
        val fx = root().child("profiles").child(uid).child("xp")
        val l1 = object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) { a = s.childrenCount.toInt(); onChange(a, b, x) }
            override fun onCancelled(e: DatabaseError) {}
        }
        val l2 = object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) { b = s.childrenCount.toInt(); onChange(a, b, x) }
            override fun onCancelled(e: DatabaseError) {}
        }
        val l3 = object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) { x = s.getValue(Int::class.java) ?: 0; onChange(a, b, x) }
            override fun onCancelled(e: DatabaseError) {}
        }
        fr.addValueEventListener(l1)
        fg.addValueEventListener(l2)
        fx.addValueEventListener(l3)
        return {
            fr.removeEventListener(l1)
            fg.removeEventListener(l2)
            fx.removeEventListener(l3)
        }
    }

    /** Follow the person who owns [targetZid]. */
    fun follow(me: String, targetZid: String, done: (Boolean, String) -> Unit) {
        val k = key(targetZid)
        if (k.isEmpty()) {
            done(false, "Enter a Gamer ID")
            return
        }
        root().child("zidIndex").child(k).get()
            .addOnSuccessListener { snap ->
                val target = snap.value?.toString()
                when {
                    target.isNullOrBlank() -> done(false, "Gamer ID not found")
                    target == me -> done(false, "You can't follow yourself")
                    else -> root()
                        .updateChildren(mapOf("following/$me/$target" to true, "followers/$target/$me" to true))
                        .addOnSuccessListener { done(true, "Followed") }
                        .addOnFailureListener { done(false, it.message ?: "Could not follow") }
                }
            }
            .addOnFailureListener { done(false, it.message ?: "Network error") }
    }

    fun unfollow(me: String, target: String, done: (Boolean) -> Unit) {
        root()
            .updateChildren(mapOf<String, Any?>("following/$me/$target" to null, "followers/$target/$me" to null))
            .addOnCompleteListener { done(it.isSuccessful) }
    }

    /** kind = "followers" or "following". Returns up to 50 people with name, XP and online status. */
    fun list(kind: String, uid: String, cb: (List<Person>) -> Unit) {
        root().child(kind).child(uid).get()
            .addOnSuccessListener { snap ->
                val ids = snap.children.mapNotNull { it.key }.take(50)
                if (ids.isEmpty()) {
                    cb(emptyList())
                    return@addOnSuccessListener
                }
                val out = ConcurrentHashMap<String, Person>()
                ids.forEach { id ->
                    root().child("profiles").child(id).get().addOnCompleteListener { t ->
                        val p = if (t.isSuccessful) t.result else null
                        val zid = p?.child("zid")?.value?.toString() ?: ""
                        val nick = p?.child("nick")?.value?.toString() ?: "Player"
                        val xp = p?.child("xp")?.getValue(Int::class.java) ?: 0
                        root().child("presence").child(id).get().addOnCompleteListener { pt ->
                            val on = pt.isSuccessful && pt.result?.exists() == true
                            out[id] = Person(id, zid, nick, xp, on)
                            if (out.size == ids.size) cb(ids.mapNotNull { out[it] })
                        }
                    }
                }
            }
            .addOnFailureListener { cb(emptyList()) }
    }
}
