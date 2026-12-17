// GitHub path: app/src/main/java/com/zentro/duoturbo/WebRtcManager.kt
package com.zentro.duoturbo

import android.content.Context
import org.webrtc.*
import com.google.firebase.database.*
import java.util.concurrent.ConcurrentHashMap

/** Firebase RTDB signaller + WebRTC audio peer connections.
 * Call setup requires RECORD_AUDIO runtime permission before create/join.
 * Mesh rooms are intended for small groups (2-6 peers); use an SFU for larger rooms.
 */
class WebRtcManager(
    context: Context,
    private val uid: String,
    private val database: FirebaseDatabase = FirebaseDatabase.getInstance(),
    private val listener: Listener = Listener.NONE,
    private val turnServers: List<IceServer> = emptyList()
) {
    interface Listener {
        fun onState(peerId: String, state: PeerConnection.IceConnectionState) {}
        fun onError(message: String) {}
        fun onRemoteAudio(peerId: String) {}
        companion object { val NONE = object : Listener {} }
    }
    data class IceServer(val urls: List<String>, val username: String = "", val credential: String = "")

    private val appContext = context.applicationContext
    private val root = database.reference.child("webrtc")
    private val factory: PeerConnectionFactory
    private val audioSource: AudioSource
    private val audioTrack: AudioTrack
    private val peers = ConcurrentHashMap<String, PeerConnection>()
    private val listeners = ConcurrentHashMap<String, ValueEventListener>()
    private val seenCandidates = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var muted = false
    @Volatile private var speaker = true
    @Volatile private var closed = false

    init {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(appContext).createInitializationOptions())
        val encoder = DefaultVideoEncoderFactory(EglBase.create().eglBaseContext, true, true)
        val decoder = DefaultVideoDecoderFactory(EglBase.create().eglBaseContext)
        factory = PeerConnectionFactory.builder().setVideoEncoderFactory(encoder).setVideoDecoderFactory(decoder).createPeerConnectionFactory()
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
        }
        audioSource = factory.createAudioSource(constraints)
        audioTrack = factory.createAudioTrack("zentro_audio_$uid", audioSource).apply { setEnabled(true) }
        setSpeakerphone(speaker)
    }

    private fun iceConfig(): List<PeerConnection.IceServer> {
        val servers = mutableListOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
        )
        turnServers.forEach { s ->
            s.urls.forEach { url ->
                val b = PeerConnection.IceServer.builder(url)
                if (s.username.isNotBlank()) b.setUsername(s.username)
                if (s.credential.isNotBlank()) b.setPassword(s.credential)
                servers += b.createIceServer()
            }
        }
        return servers
    }

    /** Start a direct call. Caller creates offer; callee accepts by calling acceptDirect(). */
    fun callUser(callId: String, peerId: String) {
        checkReady(); val pc = peer(peerId, callId, "direct") ?: return
        pc.createOffer(object : SdpObserverAdapter() {
            override fun onCreateSuccess(desc: SessionDescription) {
                pc.setLocalDescription(SdpObserverAdapter(), desc)
                val call = root.child("direct").child(callId)
                call.child("meta").setValue(mapOf("from" to uid, "to" to peerId, "createdAt" to ServerValue.TIMESTAMP, "state" to "ringing"))
                call.child("offer").setValue(sdpMap(desc))
            }
            override fun onCreateFailure(error: String) = fail(error)
        }, MediaConstraints())
        watch(callPath("direct", callId, peerId), peerId, pc, "direct", callId)
    }

    fun acceptDirect(callId: String, callerId: String) {
        checkReady(); val pc = peer(callerId, callId, "direct") ?: return
        val ref = root.child("direct").child(callId)
        ref.child("offer").get().addOnSuccessListener { snap ->
            if (!snap.exists()) return@addOnSuccessListener fail("Call offer not found")
            pc.setRemoteDescription(SdpObserverAdapter(), parseSdp(snap, SessionDescription.Type.OFFER))
            pc.createAnswer(object : SdpObserverAdapter() {
                override fun onCreateSuccess(desc: SessionDescription) {
                    pc.setLocalDescription(SdpObserverAdapter(), desc)
                    ref.child("answer").setValue(sdpMap(desc))
                }
                override fun onCreateFailure(error: String) = fail(error)
            }, MediaConstraints())
        }.addOnFailureListener { fail(it.message ?: "Unable to read call offer") }
        watch(callPath("direct", callId, callerId), callerId, pc, "direct", callId)
    }

    /** Join a small mesh room. Existing participants receive an offer from this joining peer. */
    fun joinVoiceRoom(roomId: String, participantIds: List<String>) {
        checkReady()
        participantIds.filter { it.isNotBlank() && it != uid }.distinct().forEach { peerId ->
            val pc = peer(peerId, roomId, "rooms") ?: return@forEach
            val pair = pairKey(uid, peerId)
            val path = root.child("rooms").child(roomId).child("pairs").child(pair)
            // Deterministic offerer prevents both sides creating offers simultaneously.
            if (uid < peerId) {
                pc.createOffer(object : SdpObserverAdapter() {
                    override fun onCreateSuccess(desc: SessionDescription) {
                        pc.setLocalDescription(SdpObserverAdapter(), desc)
                        path.child("offer").setValue(sdpMap(desc))
                        path.child("offerFrom").setValue(uid)
                    }
                    override fun onCreateFailure(error: String) = fail(error)
                }, MediaConstraints())
            }
            watch(path, peerId, pc, "rooms", roomId)
        }
        root.child("rooms").child(roomId).child("participants").child(uid).setValue(mapOf("joinedAt" to ServerValue.TIMESTAMP))
            .addOnFailureListener { fail(it.message ?: "Could not publish room presence") }
    }

    private fun peer(peerId: String, sessionId: String, scope: String): PeerConnection? {
        peers[peerId]?.let { return it }
        val config = PeerConnection.RTCConfiguration(iceConfig()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        val pc = factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onIceCandidate(c: IceCandidate) {
                val node = if (scope == "direct") root.child("direct").child(sessionId) else root.child("rooms").child(sessionId).child("pairs").child(pairKey(uid, peerId))
                node.child("candidates").child(uid).push().setValue(mapOf("sdpMid" to c.sdpMid, "sdpMLineIndex" to c.sdpMLineIndex, "candidate" to c.sdp))
            }
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) { listener.onState(peerId, state) }
            override fun onTrack(transceiver: RtpTransceiver) { listener.onRemoteAudio(peerId) }
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) { listener.onRemoteAudio(peerId) }
            override fun onSignalingChange(state: PeerConnection.SignalingState) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
            override fun onAddStream(stream: MediaStream) {}
            override fun onRemoveStream(stream: MediaStream) {}
            override fun onDataChannel(channel: DataChannel) {}
            override fun onRenegotiationNeeded() {}
            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {}
            override fun onStandardizedIceConnectionChange(newState: PeerConnection.IceConnectionState) {}
        }) ?: run { fail("Unable to create WebRTC peer connection"); return null }
        pc.addTrack(audioTrack, listOf("zentro_audio"))
        peers[peerId] = pc
        return pc
    }

    private fun watch(path: DatabaseReference, peerId: String, pc: PeerConnection, scope: String, sessionId: String) {
        val answerListener = object : ValueEventListener {
            override fun onDataChange(s: DataSnapshot) {
                val answer = s.child("answer")
                if (answer.exists() && pc.remoteDescription == null) pc.setRemoteDescription(SdpObserverAdapter(), parseSdp(answer, SessionDescription.Type.ANSWER))
                val offer = s.child("offer")
                if (scope == "rooms" && offer.exists() && s.child("offerFrom").value?.toString() != uid && pc.remoteDescription == null) {
                    pc.setRemoteDescription(object : SdpObserverAdapter() {
                        override fun onSetSuccess() {
                            pc.createAnswer(object : SdpObserverAdapter() {
                                override fun onCreateSuccess(desc: SessionDescription) {
                                    pc.setLocalDescription(SdpObserverAdapter(), desc)
                                    path.child("answer").setValue(sdpMap(desc))
                                }
                                override fun onCreateFailure(error: String) = fail(error)
                            }, MediaConstraints())
                        }
                    }, parseSdp(offer, SessionDescription.Type.OFFER))
                }
                val candidates = if (scope == "direct") s.child("candidates").child(peerId) else s.child("candidates").child(peerId)
                candidates.children.forEach { c ->
                    val key = "$sessionId:$peerId:${c.key}"
                    if (seenCandidates.add(key)) runCatching {
                        pc.addIceCandidate(IceCandidate(c.child("sdpMid").value?.toString(), (c.child("sdpMLineIndex").value as? Long)?.toInt() ?: 0, c.child("candidate").value?.toString() ?: return@runCatching))
                    }
                }
            }
            override fun onCancelled(error: DatabaseError) = fail(error.message)
        }
        path.addValueEventListener(answerListener)
        listeners["$scope:$sessionId:$peerId"] = answerListener
    }

    private fun callPath(scope: String, id: String, peerId: String) = root.child(scope).child(id)
    private fun pairKey(a: String, b: String) = listOf(a, b).sorted().joinToString("__")
    private fun sdpMap(d: SessionDescription) = mapOf("type" to d.type.canonicalForm(), "sdp" to d.description)
    private fun parseSdp(s: DataSnapshot, fallback: SessionDescription.Type) = SessionDescription(
        runCatching { SessionDescription.Type.fromCanonicalForm(s.child("type").value?.toString() ?: fallback.canonicalForm()) }.getOrDefault(fallback),
        s.child("sdp").value?.toString() ?: ""
    )
    private fun checkReady() { check(!closed) { "WebRtcManager is closed" } }
    private fun fail(message: String) { listener.onError(message) }

    fun setMicMuted(value: Boolean) { muted = value; audioTrack.setEnabled(!value) }
    fun isMicMuted() = muted
    fun setSpeakerphone(enabled: Boolean) {
        speaker = enabled
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        audio.mode = android.media.AudioManager.MODE_IN_COMMUNICATION
        audio.isSpeakerphoneOn = enabled
    }
    fun isSpeakerphoneOn() = speaker

    fun leaveRoom(roomId: String) {
        root.child("rooms").child(roomId).child("participants").child(uid).removeValue()
        closePeers()
    }
    fun endCall(callId: String) {
        root.child("direct").child(callId).child("meta").child("state").setValue("ended")
        closePeers()
    }
    private fun closePeers() {
        listeners.forEach { (key, l) ->
            val parts = key.split(":", limit = 3)
            if (parts.size == 3) root.child(parts[0]).child(parts[1]).removeEventListener(l)
        }
        listeners.clear(); peers.values.forEach { it.close() }; peers.clear(); seenCandidates.clear()
    }
    fun dispose() {
        if (closed) return
        closed = true; closePeers(); audioTrack.dispose(); audioSource.dispose(); factory.dispose()
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        audio.mode = android.media.AudioManager.MODE_NORMAL
    }
}

open class SdpObserverAdapter : SdpObserver {
    override fun onCreateSuccess(desc: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String) {}
    override fun onSetFailure(error: String) {}
}
