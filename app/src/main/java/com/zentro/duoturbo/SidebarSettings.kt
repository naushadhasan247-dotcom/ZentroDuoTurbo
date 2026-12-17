package com.zentro.duoturbo

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Settings card for the game sidebar. Drop it anywhere inside SettingsScreen:
 *
 *     SidebarSettingsCard(ctx)
 */
@Composable
fun SidebarSettingsCard(ctx: Context) {
    var on by remember { mutableStateOf(SidebarPrefs.enabled(ctx)) }
    var side by remember { mutableStateOf(SidebarPrefs.side(ctx)) }
    var fps by remember { mutableStateOf(SidebarPrefs.showFps(ctx)) }
    var bat by remember { mutableStateOf(SidebarPrefs.showBat(ctx)) }
    var chat by remember { mutableStateOf(SidebarPrefs.showChat(ctx)) }
    var alpha by remember { mutableFloatStateOf(SidebarPrefs.alpha(ctx) / 100f) }

    Glass(ZViolet) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Game sidebar", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(
                "A very thin handle on the screen edge. Swipe it in while gaming to see FPS, battery, mode and live chat. Touch anywhere else and it hides.",
                color = ZMuted, fontSize = 11.sp
            )

            SbRow("Sidebar", "Show the handle over games", on) { v ->
                if (v && !ZSidebar.canDraw(ctx)) {
                    Toast.makeText(ctx, "Allow \"Display over other apps\" for Zentro", Toast.LENGTH_LONG).show()
                    ctx.startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } else {
                    on = v
                    SidebarPrefs.setEnabled(ctx, v)
                    ZSidebar.apply(ctx)
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Which side", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                    Text("Handle edge for landscape play", color = ZMuted, fontSize = 11.sp)
                }
                listOf("L" to "Left", "R" to "Right").forEach { (k, label) ->
                    val sel = side == k
                    val shape = RoundedCornerShape(14.dp)
                    Box(
                        Modifier.padding(start = 6.dp).clip(shape)
                            .background(if (sel) Brush.linearGradient(listOf(ZViolet, ZPink)) else Brush.linearGradient(listOf(Color(0x1AFFFFFF), Color(0x0DFFFFFF))))
                            .clickable { side = k; SidebarPrefs.setSide(ctx, k); ZSidebar.apply(ctx) }
                            .padding(horizontal = 14.dp, vertical = 7.dp)
                    ) { Text(label, color = Color.White, fontSize = 12.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium) }
                }
            }

            SbRow("Live FPS", "FPS, or screen Hz when FPS is unknown", fps) { fps = it; SidebarPrefs.setShowFps(ctx, it) }
            SbRow("Battery and temperature", "Keep an eye on heat", bat) { bat = it; SidebarPrefs.setShowBat(ctx, it) }
            SbRow("Live chat", "New messages while you play", chat) { chat = it; SidebarPrefs.setShowChat(ctx, it) }

            Column {
                Row(Modifier.fillMaxWidth()) {
                    Text("Handle visibility", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Text("${(alpha * 100).toInt()}%", color = ZMuted, fontSize = 12.sp)
                }
                Slider(
                    value = alpha,
                    onValueChange = { alpha = it },
                    onValueChangeFinished = { SidebarPrefs.setAlpha(ctx, (alpha * 100).toInt()); ZSidebar.apply(ctx) },
                    valueRange = 0.3f..1f
                )
            }
        }
    }
}

@Composable
private fun SbRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontWeight = FontWeight.Medium, fontSize = 13.sp)
            Text(sub, color = ZMuted, fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, colors = zSwitchColors())
    }
}
