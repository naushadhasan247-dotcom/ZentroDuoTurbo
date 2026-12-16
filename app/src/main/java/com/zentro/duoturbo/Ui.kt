package com.zentro.duoturbo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Obsidian = Color(0xFF0B0D17)
val Cyan = Color(0xFF00F0FF)
val Crimson = Color(0xFFFF0055)

@Composable
fun Glass(glow: Color = Cyan, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(Modifier.fillMaxWidth().clip(shape)
        .background(Brush.linearGradient(listOf(Color(0x26FFFFFF), Color(0x0AFFFFFF))))
        .border(1.dp, glow.copy(alpha = 0.3f), shape).padding(16.dp), content = content)
}

@Composable
fun Title(t: String, c: Color = Cyan) = Text(t, color = c, fontWeight = FontWeight.Bold, fontSize = 13.sp, letterSpacing = 2.sp)

@Composable
fun Neon(t: String, c: Color, filled: Boolean = true, m: Modifier = Modifier, click: () -> Unit) {
    val h = LocalHapticFeedback.current
    val s = RoundedCornerShape(16.dp)
    Box(m.fillMaxWidth().clip(s).background(if (filled) c else c.copy(alpha = 0.12f)).border(1.dp, c, s)
        .clickable { h.performHapticFeedback(HapticFeedbackType.LongPress); click() }.padding(vertical = 14.dp),
        contentAlignment = Alignment.Center) {
        Text(t, color = if (filled) Obsidian else c, fontWeight = FontWeight.Black, letterSpacing = 1.sp)
    }
}

@Composable
fun Field(v: String, label: String, onC: (String) -> Unit) = OutlinedTextField(v, onC, label = { Text(label) },
    singleLine = true, modifier = Modifier.fillMaxWidth(),
    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White,
        focusedBorderColor = Cyan, unfocusedBorderColor = Color(0x55FFFFFF), focusedLabelColor = Cyan,
        unfocusedLabelColor = Color(0x99FFFFFF), cursorColor = Cyan))

@Composable
fun Seg(opts: List<String>, sel: Int, on: (Int) -> Boolean = { true }, pick: (Int) -> Unit) {
    val h = LocalHapticFeedback.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0x14FFFFFF)).padding(3.dp)) {
        opts.forEachIndexed { i, o ->
            val s = i == sel; val en = on(i)
            Box(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(if (s) Cyan else Color.Transparent)
                .clickable(enabled = en) { h.performHapticFeedback(HapticFeedbackType.LongPress); pick(i) }.padding(vertical = 10.dp),
                contentAlignment = Alignment.Center) {
                Text(o, color = if (s) Obsidian else if (en) Color.White else Color(0x44FFFFFF), fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** Tactile ROG-style vertical slider with live % readout and haptic ticks every 5%. */
@Composable
fun VSlider(label: String, v: Float, color: Color, change: (Float) -> Unit) {
    val h = LocalHapticFeedback.current
    val cb by rememberUpdatedState(change)
    var hs by remember { mutableIntStateOf(-1) }
    var hPx by remember { mutableFloatStateOf(1f) }
    fun upd(y: Float) {
        val n = (1f - y / hPx).coerceIn(0f, 1f); val st = (n * 20).toInt()
        if (st != hs) { hs = st; h.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
        cb(n)
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("${(v * 100).toInt()}%", color = color, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Box(Modifier.width(64.dp).height(170.dp).clip(RoundedCornerShape(20.dp)).background(Color(0x1AFFFFFF))
            .onSizeChanged { hPx = it.height.toFloat() }
            .pointerInput(Unit) { detectTapGestures { upd(it.y) } }
            .pointerInput(Unit) { detectVerticalDragGestures { c, _ -> upd(c.position.y) } },
            contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(v.coerceIn(0.02f, 1f))
                .background(Brush.verticalGradient(listOf(color, color.copy(alpha = 0.35f)))))
        }
        Spacer(Modifier.height(6.dp))
        Text(label, color = Color(0xCCFFFFFF), fontSize = 11.sp)
    }
}
