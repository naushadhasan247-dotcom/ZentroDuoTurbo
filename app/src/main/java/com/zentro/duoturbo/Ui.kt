package com.zentro.duoturbo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ───────────── Premium theme: Neon Glass + 3D Bubble + Orange-Pink-Blue glow ─────────────
// Obsidian / Cyan / Crimson keep their names (used all over the app) but carry the new palette.
val Obsidian = Color(0xFF03040B)     // app background
val Cyan = Color(0xFF39DFFF)         // primary accent / "ok"
val Crimson = Color(0xFFFF426E)      // alarm / warning / "not granted"

val ZSurface = Color(0xFF101329)
val ZSurfaceDeep = Color(0xFF070A18)
val ZWhite = Color(0xFFF8F7FF)
val ZMuted = Color(0xFFA7ABC4)
val ZBlue = Color(0xFF286BFF)
val ZViolet = Color(0xFF743BFF)
val ZPink = Color(0xFFFF35B8)
val ZOrange = Color(0xFFFFA52F)
val ZGold = Color(0xFFFFD36B)
val ZGreen = Color(0xFF49F5B8)

val ZNeonGradient = Brush.linearGradient(listOf(ZOrange, ZPink, ZViolet))
val ZAuroraGradient = Brush.linearGradient(listOf(ZGold, Cyan, ZBlue, ZViolet))
val ZGlassGradient = Brush.linearGradient(listOf(Color(0xBB26366D), Color(0x99202A50), Color(0xCC0C1027)))

/** Soft ambient orange / pink / blue glows behind the whole app. */
@Composable
fun ZBackdrop() {
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.size(300.dp).offset(x = (-110).dp, y = (-100).dp)
            .background(Brush.radialGradient(listOf(Color(0x66FF35B8), Color.Transparent))))
        Box(Modifier.size(260.dp).align(Alignment.CenterEnd).offset(x = 120.dp, y = (-60).dp)
            .background(Brush.radialGradient(listOf(Color(0x44FFA52F), Color.Transparent))))
        Box(Modifier.size(320.dp).align(Alignment.BottomStart).offset(x = (-120).dp, y = 110.dp)
            .background(Brush.radialGradient(listOf(Color(0x66286BFF), Color.Transparent))))
        Box(Modifier.size(280.dp).align(Alignment.BottomEnd).offset(x = 110.dp, y = 90.dp)
            .background(Brush.radialGradient(listOf(Color(0x66743BFF), Color.Transparent))))
    }
}

/** Text filled with a gradient brush. */
@Composable
fun GradientText(t: String, size: TextUnit, brush: Brush = ZNeonGradient, spacing: TextUnit = 0.sp,
                 weight: FontWeight = FontWeight.Black, modifier: Modifier = Modifier) =
    Text(t, modifier = modifier, style = TextStyle(brush = brush, fontSize = size, fontWeight = weight, letterSpacing = spacing))

/** Screen heading used at the top of the Duo Hub and Settings tabs. */
@Composable
fun ZHeader(title: String, sub: String) = Column(Modifier.padding(horizontal = 4.dp, vertical = 2.dp)) {
    GradientText(title, 22.sp, ZNeonGradient, 3.sp)
    Text(sub, color = ZMuted, fontSize = 12.sp)
}

/** App-wide dark Material theme: dialogs, dropdown menus, sliders, bottom sheets and text buttons all pick up the neon palette. */
@Composable
fun ZentroTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(
        primary = ZPink, onPrimary = Color.White, secondary = Cyan, onSecondary = Obsidian, tertiary = ZOrange,
        background = Obsidian, onBackground = ZWhite, surface = ZSurface, onSurface = ZWhite,
        surfaceVariant = ZSurfaceDeep, onSurfaceVariant = ZMuted, error = Crimson, outline = Color(0x55FFFFFF),
        surfaceContainerLowest = ZSurfaceDeep, surfaceContainerLow = ZSurface, surfaceContainer = ZSurface,
        surfaceContainerHigh = ZSurface, surfaceContainerHighest = ZSurface)) {
        CompositionLocalProvider(LocalContentColor provides ZWhite, content = content)
    }
}

/** Glossy 3D bubble with a glyph in it (the crown logo). */
@Composable
fun ZBubble(size: androidx.compose.ui.unit.Dp, glyph: String = "♛") {
    Box(Modifier.size(size).shadow(12.dp, CircleShape, ambientColor = ZPink, spotColor = ZPink)
        .clip(CircleShape).background(ZNeonGradient), contentAlignment = Alignment.Center) {
        Box(Modifier.matchParentSize().background(Brush.radialGradient(
            listOf(Color(0x88FFFFFF), Color.Transparent), center = androidx.compose.ui.geometry.Offset(size.value * 1.2f, size.value * 0.9f))))
        Text(glyph, color = Color.White, fontSize = (size.value * 0.5f).sp, fontWeight = FontWeight.Black)
    }
}

// ───────────── Shared components (names / signatures unchanged) ─────────────

@Composable
fun Glass(glow: Color = Cyan, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    Column(Modifier.fillMaxWidth()
        .shadow(14.dp, shape, ambientColor = glow, spotColor = glow)
        .clip(shape)
        .background(ZGlassGradient)
        .border(1.dp, Brush.linearGradient(listOf(glow.copy(alpha = 0.75f), ZPink.copy(alpha = 0.25f), ZBlue.copy(alpha = 0.55f))), shape)
        .padding(16.dp), content = content)
}

@Composable
fun Title(t: String, c: Color = Cyan) = Text(t, color = c, fontWeight = FontWeight.Bold, fontSize = 13.sp, letterSpacing = 2.sp)

@Composable
fun Neon(t: String, c: Color, filled: Boolean = true, m: Modifier = Modifier, click: () -> Unit) {
    val h = LocalHapticFeedback.current
    val s = RoundedCornerShape(18.dp)
    val bg: Brush = if (filled) Brush.linearGradient(listOf(c, lerp(c, ZPink, 0.35f))) else SolidColor(c.copy(alpha = 0.12f))
    Box(m.fillMaxWidth()
        .then(if (filled) Modifier.shadow(10.dp, s, ambientColor = c, spotColor = c) else Modifier)
        .clip(s).background(bg).border(1.dp, if (filled) c.copy(alpha = 0.6f) else c, s)
        .clickable { h.performHapticFeedback(HapticFeedbackType.LongPress); click() },
        contentAlignment = Alignment.Center) {
        if (filled) Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to Color(0x55FFFFFF), 0.5f to Color.Transparent)))   // glossy bubble highlight
        Text(t, color = if (filled) Obsidian else c, fontWeight = FontWeight.Black, letterSpacing = 1.sp,
            modifier = Modifier.padding(vertical = 14.dp))
    }
}

@Composable
fun Field(v: String, label: String, onC: (String) -> Unit) = OutlinedTextField(v, onC, label = { Text(label) },
    singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White,
        focusedBorderColor = Cyan, unfocusedBorderColor = Color(0x55FFFFFF), focusedLabelColor = Cyan,
        unfocusedLabelColor = Color(0x99FFFFFF), cursorColor = Cyan,
        focusedContainerColor = Color(0x14FFFFFF), unfocusedContainerColor = Color(0x0AFFFFFF)))

@Composable
fun Seg(opts: List<String>, sel: Int, on: (Int) -> Boolean = { true }, pick: (Int) -> Unit) {
    val h = LocalHapticFeedback.current
    val outer = RoundedCornerShape(18.dp)
    Row(Modifier.fillMaxWidth().clip(outer).background(Color(0x66070A18))
        .border(1.dp, Color(0x33FFFFFF), outer).padding(3.dp)) {
        opts.forEachIndexed { i, o ->
            val s = i == sel; val en = on(i)
            Box(Modifier.weight(1f).clip(RoundedCornerShape(15.dp))
                .background(if (s) ZNeonGradient else SolidColor(Color.Transparent))
                .clickable(enabled = en) { h.performHapticFeedback(HapticFeedbackType.LongPress); pick(i) }.padding(vertical = 10.dp),
                contentAlignment = Alignment.Center) {
                Text(o, color = if (s) Color.White else if (en) Color.White else Color(0x44FFFFFF), fontSize = 11.sp, fontWeight = FontWeight.Bold)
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
    val track = RoundedCornerShape(22.dp)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("${(v * 100).toInt()}%", color = color, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Box(Modifier.width(64.dp).height(170.dp)
            .shadow(8.dp, track, ambientColor = color, spotColor = color)
            .clip(track).background(Color(0x33070A18)).border(1.dp, color.copy(alpha = 0.45f), track)
            .onSizeChanged { hPx = it.height.toFloat() }
            .pointerInput(Unit) { detectTapGestures { upd(it.y) } }
            .pointerInput(Unit) { detectVerticalDragGestures { c, _ -> upd(c.position.y) } },
            contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(v.coerceIn(0.02f, 1f))
                .background(Brush.verticalGradient(listOf(color, color.copy(alpha = 0.35f))))) {
                Box(Modifier.fillMaxWidth().height(5.dp).background(Color(0x99FFFFFF)))   // bubble sheen on the fill edge
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(label, color = Color(0xCCFFFFFF), fontSize = 11.sp)
    }
}
