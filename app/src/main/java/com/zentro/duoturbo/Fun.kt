// File: Fun.kt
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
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
        val h = be.observePulse(code, partnerSlot) {
            runCatching { ctx.getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createOneShot(180, 255)) }
        }
        onDispose { h.close() }
    }
    LaunchedEffect(held) { while (held) { be.sendPulse(code, mine); delay(be.pulseMs) } }
    val pulseShape = RoundedCornerShape(24.dp)
    Box(
        Modifier.fillMaxWidth().padding(top = 6.dp)
            .then(if (held) Modifier.shadow(14.dp, pulseShape, ambientColor = ZPink, spotColor = ZOrange) else Modifier)
            .clip(pulseShape)
            .background(if (held) ZNeonGradient else SolidColor(ZPink.copy(alpha = 0.12f)))
            .border(1.5.dp, if (held) ZGoldGradient else ZNeonGradient, pulseShape)
            .pointerInput(code) { detectTapGestures(onPress = { held = true; try { tryAwaitRelease() } finally { held = false } }) }
            .padding(vertical = 11.dp, horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        if (held) {
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(0f to Color(0x55FFFFFF), 0.5f to Color.Transparent)))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("💓", fontSize = 15.sp)
            Spacer(Modifier.width(8.dp))
            Text(
                if (held) "SENDING PULSE…" else "HOLD TO SEND PULSE",
                color = if (held) Color.White else ZPink,
                fontSize = 12.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.sp
            )
        }
    }
}

/** Tic-Tac-Toe and Rock-Paper-Scissors state lives in the message's "moves" child. */
@Composable
fun Game(kind: String, starterIsMe: Boolean, me: String, moves: Map<String, String>, move: (String, String) -> Unit) {
    if (kind == "rps") {
        val icons = mapOf("R" to "✊", "P" to "✋", "S" to "✌️")
        val my = moves[me]; val other = moves.entries.firstOrNull { it.key != me }?.value
        Text("ROCK · PAPER · SCISSORS", color = Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        Spacer(Modifier.height(6.dp))
        if (my == null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                icons.forEach { (k, v) ->
                    Box(
                        Modifier.size(48.dp)
                            .shadow(8.dp, CircleShape, ambientColor = ZPink, spotColor = ZBlue)
                            .clip(CircleShape)
                            .background(ZGlassGradient)
                            .border(1.dp, ZAuroraGradient, CircleShape)
                            .clickable { move(me, k) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(v, fontSize = 24.sp)
                    }
                }
            }
        } else if (other == null) {
            Text("${icons[my]}  waiting for partner…", color = ZWhite, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        } else {
            val res = if (my == other) "Draw" else if (my + other in listOf("RS", "PR", "SP")) "You win!" else "You lose"
            val col = if (res == "You win!") ZGreen else if (res == "Draw") ZGold else Crimson
            Text("${icons[my]} vs ${icons[other]}  ·  $res", color = col, fontSize = 16.sp, fontWeight = FontWeight.Black)
        }
        return
    }

    val board = List(9) { i -> moves["c$i"]?.let { if ((it == me) == starterIsMe) "X" else "O" } ?: "" }
    val win = listOf("012", "345", "678", "036", "147", "258", "048", "246")
        .map { l -> l.map { board[it - '0'] } }.firstOrNull { it[0] != "" && it.toSet().size == 1 }?.get(0)
    val myMark = if (starterIsMe) "X" else "O"
    val turn = if (moves.size % 2 == 0) "X" else "O"
    val status = if (win != null) (if (win == myMark) "You win!" else "You lose")
    else if (moves.size == 9) "Draw" else if (turn == myMark) "your turn" else "partner's turn"

    Text("TIC-TAC-TOE · $myMark · $status", color = Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    (0..2).forEach { r ->
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(vertical = 2.dp)) {
            (0..2).forEach { c ->
                val i = r * 3 + c
                val mark = board[i]
                val cellShape = RoundedCornerShape(14.dp)
                val borderCol = when (mark) {
                    "X" -> ZPink
                    "O" -> Cyan
                    else -> Color(0x44FFFFFF)
                }
                Box(
                    Modifier.size(50.dp)
                        .clip(cellShape)
                        .background(if (mark.isNotEmpty()) ZGlassGradient else SolidColor(Color(0x22070A18)))
                        .border(1.2.dp, borderCol, cellShape)
                        .clickable { if (win == null && turn == myMark && mark == "") move("c$i", me) },
                    contentAlignment = Alignment.Center
                ) {
                    if (mark.isNotEmpty()) {
                        Box(Modifier.matchParentSize().background(Brush.verticalGradient(0f to Color(0x33FFFFFF), 0.5f to Color.Transparent)))
                    }
                    Text(mark, color = if (mark == "X") ZPink else Cyan, fontSize = 22.sp, fontWeight = FontWeight.Black)
                }
            }
        }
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
        if (x * x + y * y + z * z < 700f) return
        val now = SystemClock.elapsedRealtime()
        if (now - last in 120L..500L) { Lock.unlocked = false; Lock.calcOpen = false; Lock.panic++; last = 0 } else if (now - last > 500) last = now
    }
}