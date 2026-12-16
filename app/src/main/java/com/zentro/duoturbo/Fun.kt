package com.zentro.duoturbo

import android.content.Context
import android.hardware.*
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*

/** Hold to tap the other person's phone. Both need the chat open. Pulses from a blocked user are ignored. */
@Composable
fun Pulse(ctx: Context, code: String, partnerSlot: String) {
    val mine = Prefs.str(ctx, "slot", "a")
    val be = remember(code) { Backend.get(ctx) }
    var held by remember { mutableStateOf(false) }
    DisposableEffect(code, partnerSlot) {
        // Chat only composes Pulse while the other person is not blocked, so a blocked user's pulses never reach this observer.
        val h = be.observePulse(code, partnerSlot) {
            runCatching { ctx.getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createOneShot(180, 255)) }
        }
        onDispose { h.close() }
    }
    LaunchedEffect(held) { while (held) { be.sendPulse(code, mine); delay(be.pulseMs) } }
    val pulseShape = RoundedCornerShape(24.dp)
    Box(Modifier.fillMaxWidth().padding(top = 8.dp).clip(pulseShape)
        .background(if (held) ZNeonGradient else SolidColor(ZPink.copy(alpha = 0.10f)))
        .border(1.5.dp, ZNeonGradient, pulseShape)
        .pointerInput(code) { detectTapGestures(onPress = { held = true; try { tryAwaitRelease() } finally { held = false } }) }
        .padding(12.dp), contentAlignment = Alignment.Center) { Text("💓 HOLD TO SEND PULSE", color = if (held) Color.White else ZPink, fontWeight = FontWeight.Bold) }
}

/** Tic-Tac-Toe and Rock-Paper-Scissors state lives in the message's "moves" child. */
@Composable
fun Game(kind: String, starterIsMe: Boolean, me: String, moves: Map<String, String>, move: (String, String) -> Unit) {
    if (kind == "rps") {
        val icons = mapOf("R" to "✊", "P" to "✋", "S" to "✌️")
        val my = moves[me]; val other = moves.entries.firstOrNull { it.key != me }?.value
        Text("ROCK · PAPER · SCISSORS", color = Cyan, fontSize = 11.sp)
        if (my == null) Row { icons.forEach { (k, v) -> Text(v, fontSize = 34.sp, modifier = Modifier.clickable { move(me, k) }.padding(10.dp)) } }
        else if (other == null) Text("${icons[my]}  waiting for partner…", color = Color.White)
        else Text("${icons[my]} vs ${icons[other]}  " + if (my == other) "Draw" else if (my + other in listOf("RS", "PR", "SP")) "You win!" else "You lose",
            color = Color.White, fontSize = 18.sp)
        return
    }
    val board = List(9) { i -> moves["c$i"]?.let { if ((it == me) == starterIsMe) "X" else "O" } ?: "" }
    val win = listOf("012", "345", "678", "036", "147", "258", "048", "246")
        .map { l -> l.map { board[it - '0'] } }.firstOrNull { it[0] != "" && it.toSet().size == 1 }?.get(0)
    val myMark = if (starterIsMe) "X" else "O"
    val turn = if (moves.size % 2 == 0) "X" else "O"
    Text("TIC-TAC-TOE · you are $myMark · " + if (win != null) (if (win == myMark) "You win!" else "You lose")
        else if (moves.size == 9) "Draw" else if (turn == myMark) "your turn" else "partner's turn", color = Cyan, fontSize = 11.sp)
    (0..2).forEach { r ->
        Row { (0..2).forEach { c ->
            val i = r * 3 + c
            Box(Modifier.size(52.dp).padding(2.dp).clip(RoundedCornerShape(12.dp)).background(Color(0x33FFFFFF))
                .border(1.dp, if (board[i] == "X") ZPink else if (board[i] == "O") Cyan else Color(0x33FFFFFF), RoundedCornerShape(12.dp))
                .clickable { if (win == null && turn == myMark && board[i] == "") move("c$i", me) },
                contentAlignment = Alignment.Center) { Text(board[i], color = if (board[i] == "X") ZPink else Cyan, fontSize = 24.sp, fontWeight = FontWeight.Black) }
        } }
    }
}

/** Two hard jolts within half a second locks Duo Hub. */
class Shake(private val c: Context) : SensorEventListener {
    private var last = 0L
    private val sm = c.getSystemService(SensorManager::class.java)
    fun start() { sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) } }
    fun stop() = sm.unregisterListener(this)
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    override fun onSensorChanged(e: SensorEvent) {
        if (!Prefs.bool(c, "shake", false)) return
        val (x, y, z) = e.values
        if (x * x + y * y + z * z < 700f) return // about 2.7g
        val now = SystemClock.elapsedRealtime()
        if (now - last in 120L..500L) { Lock.unlocked = false; Lock.calcOpen = false; Lock.panic++; last = 0 } else if (now - last > 500) last = now
    }
}
