package com.zentro.duoturbo

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class AlarmActivity : ComponentActivity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        if (intent.getBooleanExtra("ensure", false)) runCatching {
            androidx.core.content.ContextCompat.startForegroundService(this, Intent(this, AlarmService::class.java)) }
        setShowWhenLocked(true); setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        getSystemService(KeyguardManager::class.java).requestDismissKeyguard(this, null)
        window.statusBarColor = 0xFF03040B.toInt(); window.navigationBarColor = 0xFF03040B.toInt()
        setContent { ZentroTheme { AlarmUi(onLaunch = { stop(true) }, onDismiss = { stop(false) }) } }
    }

    private fun stop(launch: Boolean) {
        startService(Intent(this, AlarmService::class.java).setAction("STOP"))
        getSystemService(android.app.NotificationManager::class.java).cancel(9)
        if (launch) {
            val pkg = Prefs.duoGame(this)
            packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        finishAndRemoveTask()
    }
}

@Composable
fun AlarmUi(onLaunch: () -> Unit, onDismiss: () -> Unit) {
    val t = rememberInfiniteTransition(label = "pulse")
    val r by t.animateFloat(0.4f, 1f, infiniteRepeatable(tween(700, easing = FastOutSlowInEasing), RepeatMode.Restart), label = "r")
    val r2 = (r + 0.5f) % 1f   // second ripple, half a cycle behind
    Box(Modifier.fillMaxSize().background(Obsidian)) {
        ZBackdrop()
        Column(Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Box(Modifier.size(260.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    drawCircle(ZPink.copy(alpha = 1f - r), radius = size.minDimension / 2 * r, style = androidx.compose.ui.graphics.drawscope.Stroke(6f))
                    drawCircle(ZOrange.copy(alpha = 1f - r2), radius = size.minDimension / 2 * r2, style = androidx.compose.ui.graphics.drawscope.Stroke(5f))
                    drawCircle(ZViolet.copy(alpha = 0.45f * (1f - r)), radius = size.minDimension / 2 * (r * 0.7f))
                }
                ZBubble(96.dp, "🔔")
            }
            Spacer(Modifier.height(24.dp))
            GradientText("DYNAMIC DUO", 34.sp, ZNeonGradient, 3.sp)
            Text("INVITING FOR FREE FIRE!", color = Color.White, fontSize = 22.sp,
                fontWeight = FontWeight.Black, textAlign = TextAlign.Center, letterSpacing = 1.sp)
            Spacer(Modifier.height(36.dp))
            Neon("STOP & OPEN FREE FIRE", Cyan, true, click = onLaunch)
            Spacer(Modifier.height(12.dp))
            Neon("DISMISS", Crimson, false, click = onDismiss)
        }
    }
}
