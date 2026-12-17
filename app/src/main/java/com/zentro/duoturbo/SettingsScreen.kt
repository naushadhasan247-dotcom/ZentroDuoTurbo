package com.zentro.duoturbo

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    act: ComponentActivity,
    sub: Int,
    onSub: (Int) -> Unit,
    ok: Int,
    total: Int,
    tick: Int,
    launcher: ManagedActivityResultLauncher<Array<String>, Map<String, Boolean>>,
    roomCode: String,
    onRoomCleared: () -> Unit,
    onChanged: () -> Unit
) {
    val ctx: Context = act
    val myZid = remember { Ids.myZid(ctx) }
    var nick by remember { mutableStateOf(Prefs.str(ctx, "nick").ifBlank { "Duo" + myZid.takeLast(4) }) }
    var ffl by remember { mutableStateOf(Prefs.bool(ctx, "ffl", true)) }
    var sms by remember { mutableStateOf(Prefs.bool(ctx, "offline", false)) }
    var side by remember(tick) { mutableStateOf(Prefs.bool(ctx, "overlay", false)) }
    var mode by remember(tick) { mutableStateOf(PerfEngine.mode(ctx)) }
    var ovlSide by remember { mutableIntStateOf(if (Prefs.str(ctx, "ovl_side", "left") == "right") 1 else 0) }
    var updAuto by remember { mutableStateOf(Prefs.bool(ctx, "upd_auto", true)) }
    var updUrl by remember { mutableStateOf(Prefs.str(ctx, "upd_url")) }

    val pct = if (total == 0) 100 else ((ok.toFloat() / total) * 100f).roundToInt().coerceIn(0, 100)

    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        when (sub) {
            0 -> {
                ZHeader("Settings", "Customize Your App")

                Glass(ZPink) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ZBubble(52.dp, "♛", golden = true)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(nick, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("ID: $myZid", color = Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text(
                                "${Backend.kind(ctx).uppercase()}  •  ${if (ok == total) "ALL READY" else "$ok/$total PERMS"}",
                                color = if (ok == total) ZGreen else ZOrange,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        MiniBtn("Copy", ZViolet) {
                            ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Zentro ID", myZid))
                            Toast.makeText(ctx, "ID copied: $myZid", Toast.LENGTH_SHORT).show()
                        }
                    }
                }

                Glass(Cyan) {
                    Title("QUICK CONTROLS")
                    Spacer(Modifier.height(6.dp))
                    ZSwitchRowC("Alarm Notification (Free Fire)", ffl, ZPink) { ffl = it; Prefs.put(ctx, "ffl", it) }
                    ZSwitchRowC("Offline SMS Trigger", sms, ZOrange) {
                        sms = it; Prefs.put(ctx, "offline", it); onChanged()
                        if (it) launcher.launch(arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS))
                    }
                    ZSwitchRowC("Floating In-Game Sidebar", side, Cyan) {
                        if (it && !Settings.canDrawOverlays(ctx)) {
                            ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
                        } else {
                            side = it; Prefs.put(ctx, "overlay", it)
                            val i = Intent(ctx, OverlayService::class.java)
                            if (it) ContextCompat.startForegroundService(ctx, i) else ctx.stopService(i)
                        }
                    }
                    Text("Sidebar edge (landscape play)", color = ZMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp, bottom = 6.dp))
                    Seg(listOf("LEFT", "RIGHT"), ovlSide) {
                        ovlSide = it
                        Prefs.put(ctx, "ovl_side", if (it == 1) "right" else "left")
                        if (side) {
                            val i = Intent(ctx, OverlayService::class.java)
                            ctx.stopService(i)
                            ContextCompat.startForegroundService(ctx, i)
                        }
                    }
                }

                Glass(ZOrange) {
                    Column(Modifier.fillMaxWidth().clickable { onSub(2) }) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Title("READINESS & TRIGGERS", ZOrange)
                            Text("$pct%  ($ok/$total)", color = if (ok == total) ZGreen else ZOrange, fontWeight = FontWeight.Black, fontSize = 13.sp)
                        }
                        Spacer(Modifier.height(8.dp))
                        Box(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x28FFFFFF))) {
                            Box(
                                Modifier.fillMaxWidth((pct / 100f).coerceIn(0.04f, 1f)).fillMaxHeight()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Brush.horizontalGradient(listOf(ZOrange, ZPink, Cyan)))
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text("Tap to configure Permissions, Siren MP3, Free Fire & SMS Triggers, and Game Tuner ›", color = ZMuted, fontSize = 11.sp)
                    }
                }

                SettingsNavRow("👤  Profile", "Nickname, Zentro ID & Blocked Users", ZPink) { onSub(1) }
                SettingsNavRow("⚡  Readiness & Triggers", "Permissions, Alarm Engine & Game Zone", Cyan) { onSub(2) }
                SettingsNavRow("🎛  Feed & Display", "Likes, stories, haptics & demo content", ZPink) { onSub(5) }
                SettingsNavRow("🛡  Advanced", "Performance Mode, Privacy Lock, Backend & Updates", ZViolet) { onSub(3) }
                SettingsNavRow("ℹ  About", "Version v${BuildConfig.VERSION_NAME}, Update Check & Share", ZGold) { onSub(4) }
            }

            1 -> {
                SettingsBackHeader("Profile", "Your Zentro identity & blocked list") { onSub(0) }
                Glass(ZPink) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        ZBubble(74.dp, "♛", golden = true)
                        Spacer(Modifier.height(10.dp))
                        GradientText(nick, 20.sp, ZGoldGradient)
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("ID: $myZid", color = Cyan, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.width(10.dp))
                            MiniBtn("Copy", Cyan) {
                                ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Zentro ID", myZid))
                                Toast.makeText(ctx, "ID copied", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Field(nick, "Display Nickname") {
                        nick = it.take(20)
                        Prefs.put(ctx, "nick", nick.trim())
                    }
                    Spacer(Modifier.height(10.dp))
                    ProfileInfoRow("Backend Engine", Backend.kind(ctx).replaceFirstChar { it.uppercase() }, Cyan)
                    ProfileInfoRow("Active Room", roomCode.ifBlank { "Not joined" }, if (roomCode.isNotBlank()) ZGreen else ZMuted)
                    ProfileInfoRow("Perf Mode", mode.label, mode.color)
                    Spacer(Modifier.height(10.dp))
                    Neon("SHARE PROFILE ID", Cyan, false) {
                        val msg = "Add me on Zentro Duo Turbo! My Zentro ID: $myZid"
                        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, msg), "Share Zentro ID").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    if (roomCode.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Neon("LEAVE CURRENT ROOM ($roomCode)", Crimson, false) {
                            Backend.get(ctx).leave(roomCode, Prefs.str(ctx, "slot", "a"))
                            Prefs.put(ctx, "room", "")
                            onRoomCleared()
                            Toast.makeText(ctx, "Left room", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                BlockedUsers(ctx)
            }

            2 -> {
                SettingsBackHeader("Readiness & Triggers", "All permissions, alarm triggers & game tuner") { onSub(0) }
                Readiness(ctx, tick, launcher)
                AutomationEngine(ctx, launcher, tick) { onChanged() }
                GameZone(act, tick)
                Telemetry(ctx) { onChanged() }
            }

            3 -> {
                SettingsBackHeader("Advanced", "Performance, stealth privacy, updates & backend") { onSub(0) }
                Glass(mode.color) {
                    Title("PERFORMANCE MODE", mode.color)
                    Spacer(Modifier.height(8.dp))
                    PerfSwitcher(mode) { m ->
                        mode = m
                        val pkg = Prefs.launchPkg(ctx)
                        PerfEngine.setMode(ctx, m, pkg)
                        Toast.makeText(ctx, "Mode set to ${m.label}", Toast.LENGTH_SHORT).show()
                    }
                    PerfModeInfo(mode)
                }

                DuoSettings(ctx)
                FreeAndShare(ctx)

                Glass(Cyan) {
                    val st = Updater.state
                    Title("AUTO-UPDATE")
                    Spacer(Modifier.height(6.dp))
                    ZSwitchRow("Check automatically on startup", updAuto) { updAuto = it; Prefs.put(ctx, "upd_auto", it) }
                    Spacer(Modifier.height(6.dp))
                    Field(updUrl, "Update source URL (optional override)") { updUrl = it; Prefs.put(ctx, "upd_url", it) }
                    val msg = when (st) {
                        UpState.Checking -> "Checking for updates…"
                        is UpState.UpToDate -> st.msg
                        is UpState.Available -> "Update v${st.info.versionName} available!"
                        is UpState.Failed -> st.msg
                        else -> "Current: v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})"
                    }
                    Text(msg, color = ZMuted, fontSize = 11.sp, modifier = Modifier.padding(vertical = 6.dp))
                    Neon("CHECK FOR UPDATES", Cyan, false) { Updater.check(ctx, manual = true) }
                }

                BackendPanel(ctx)
            }

            5 -> {
                SettingsBackHeader("Feed & Display", "Everything here changes the Feed right away") { onSub(0) }
                Glass(ZPink) {
                    Title("LIKES & TAPS", ZPink)
                    Spacer(Modifier.height(6.dp))
                    FxSwitch(ctx, "Double-tap photo to like", "fx_dbltap", true)
                    FxSwitch(ctx, "Vibrate when I like a post", "fx_haptic", true)
                    FxSwitch(ctx, "Hide like counts", "fx_hidelikes", false)
                    FxSwitch(ctx, "Ask before deleting a post", "fx_confirm_del", true)
                }
                Glass(Cyan) {
                    Title("STORIES")
                    Spacer(Modifier.height(6.dp))
                    FxSwitch(ctx, "Auto-advance stories", "fx_story_auto", true)
                    var secs by remember { mutableIntStateOf(Prefs.int(ctx, "fx_story_secs", 1)) }
                    Text("Seconds per story", color = ZMuted, fontSize = 11.sp, modifier = Modifier.padding(vertical = 6.dp))
                    Seg(listOf("3 SEC", "5 SEC", "8 SEC"), secs) { secs = it; Prefs.put(ctx, "fx_story_secs", it) }
                }
                Glass(ZGold) {
                    Title("CONTENT", ZGold)
                    Spacer(Modifier.height(6.dp))
                    FxSwitch(ctx, "Show demo posts & stories", "fx_demo", true)
                    Spacer(Modifier.height(10.dp))
                    Neon("ERASE MY POSTS & STORIES", Crimson, false) {
                        feedEraseMine(ctx)
                        Toast.makeText(ctx, "Your posts and stories were erased", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            else -> {
                SettingsBackHeader("About", "App version & diagnostics") { onSub(0) }
                Glass(ZGold) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        ZBubble(74.dp, "♛", golden = true)
                        Spacer(Modifier.height(12.dp))
                        GradientText("Zentro Duo Turbo", 24.sp, ZGoldGradient)
                        Text("Connect  •  Boost  •  Explore", color = Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(16.dp))
                    ProfileInfoRow("Version", "v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})", Color.White)
                    ProfileInfoRow("Package", ctx.packageName, ZMuted)
                    ProfileInfoRow("Active Cloud", Backend.kind(ctx).replaceFirstChar { it.uppercase() }, Cyan)
                    ProfileInfoRow("Permissions", "$ok / $total granted", if (ok == total) ZGreen else ZOrange)
                    Spacer(Modifier.height(12.dp))
                    Neon("CHECK FOR UPDATES", Cyan, true) { Updater.check(ctx, manual = true) }
                    Spacer(Modifier.height(8.dp))
                    Neon("INVITE A FRIEND", ZPink, false) {
                        val c = Prefs.str(ctx, "code", Prefs.CODE_DEFAULT).ifBlank { Prefs.CODE_DEFAULT }
                        val msg = "Join me on Zentro Duo Turbo! My Zentro ID is $myZid (Offline SMS code: $c)"
                        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, msg), "Invite friend").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsBackHeader(title: String, sub: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MiniBtn("‹ Back", Cyan) { onBack() }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Black)
            Text(sub, color = ZMuted, fontSize = 11.sp)
        }
    }
}

@Composable
private fun FxSwitch(ctx: Context, label: String, key: String, def: Boolean) {
    var v by remember { mutableStateOf(Prefs.bool(ctx, key, def)) }
    ZSwitchRow(label, v) { v = it; Prefs.put(ctx, key, it) }
}
