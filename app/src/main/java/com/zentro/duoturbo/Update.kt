// File: Update.kt
package com.zentro.duoturbo

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.DateFormat
import java.util.Date
import kotlin.coroutines.coroutineContext

class UpdateInfo(
    val versionName: String, val versionCode: Long, val apkUrl: String, val notes: String,
    val sizeBytes: Long, val sha256: String?, val force: Boolean,
)

sealed interface UpState {
    data object Idle : UpState
    data object Checking : UpState
    class UpToDate(val msg: String) : UpState
    class Available(val info: UpdateInfo) : UpState
    class Downloading(val info: UpdateInfo, val done: Long, val total: Long) : UpState
    class Ready(val info: UpdateInfo, val file: File) : UpState
    class NeedsPermission(val info: UpdateInfo, val file: File) : UpState
    class Failed(val msg: String, val info: UpdateInfo? = null) : UpState
}

object Updater {
    var state by mutableStateOf<UpState>(UpState.Idle)
        private set

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private const val PLACEHOLDER = "YOUR_GITHUB_USER"
    private const val EVERY_MS = 6 * 3600_000L

    private fun post(s: UpState) { main.post { state = s } }

    fun sourceUrl(c: Context) = Prefs.str(c, "upd_url").trim().ifBlank { BuildConfig.UPDATE_URL }

    fun start(c: Context) {
        val app = c.applicationContext
        if (job?.isActive != true) File(app.cacheDir, "updates").deleteRecursively()
        check(app, manual = false)
    }

    fun check(c: Context, manual: Boolean) {
        val app = c.applicationContext
        if (state is UpState.Checking || state is UpState.Downloading) return
        if (!manual) {
            if (!Prefs.bool(app, "upd_auto", true)) return
            if (System.currentTimeMillis() - Prefs.long(app, "upd_last", 0L) < EVERY_MS) return
        }
        if (manual) state = UpState.Checking
        job = scope.launch {
            val res = runCatching { withContext(Dispatchers.IO) { fetch(app) } }
            Prefs.put(app, "upd_last", System.currentTimeMillis())
            res.onSuccess { info ->
                state = when {
                    !isNewer(info) -> if (manual) UpState.UpToDate("You're on the latest version (v${BuildConfig.VERSION_NAME}).") else UpState.Idle
                    !manual && !info.force && Prefs.str(app, "upd_skip") == info.versionName -> UpState.Idle
                    else -> UpState.Available(info)
                }
            }.onFailure { e ->
                if (e is CancellationException) throw e
                state = if (manual) UpState.Failed(e.message ?: "Update check failed") else UpState.Idle
            }
        }
    }

    fun later(c: Context) {
        (state as? UpState.Available)?.let { Prefs.put(c, "upd_skip", it.info.versionName) }
        state = UpState.Idle
    }

    fun close() { state = UpState.Idle }

    fun cancelDownload() {
        val s = state as? UpState.Downloading ?: return
        job?.cancel(); appCtx?.let { File(it.cacheDir, "updates").deleteRecursively() }
        post(UpState.Available(s.info))
    }

    private var appCtx: Context? = null

    fun download(c: Context, info: UpdateInfo) {
        val app = c.applicationContext; appCtx = app
        state = UpState.Downloading(info, 0, info.sizeBytes)
        job = scope.launch {
            try {
                val f = withContext(Dispatchers.IO) { fetchApk(app, info) }
                val problem = withContext(Dispatchers.IO) { verify(app, f) }
                if (problem != null) { f.delete(); state = UpState.Failed(problem, info); return@launch }
                state = UpState.Ready(info, f)
                install(app, info, f)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { state = UpState.Failed(e.message ?: "Download failed", info) }
        }
    }

    fun install(c: Context, info: UpdateInfo, f: File) {
        val app = c.applicationContext
        if (!app.packageManager.canRequestPackageInstalls()) {
            state = UpState.NeedsPermission(info, f)
            app.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        state = UpState.Ready(info, f)
        runCatching {
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", f)
            app.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { state = UpState.Failed("Couldn't open the installer: ${it.message}", info) }
    }

    private fun open(url: String): HttpURLConnection {
        val u = URL(url)
        require(u.protocol == "https") { "Update links must be https://" }
        return (u.openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000; readTimeout = 20_000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", "ZentroDuoTurbo/${BuildConfig.VERSION_NAME}")
            setRequestProperty("Accept", "application/vnd.github+json, application/json")
        }
    }

    private fun fetch(c: Context): UpdateInfo {
        val url = sourceUrl(c)
        if (url.contains(PLACEHOLDER) || url.isBlank())
            error("Update source isn't configured yet. Set the URL in Settings, or build with -PupdateUrl=… (see README).")
        val conn = open(url)
        try {
            if (conn.responseCode !in 200..299) error("Update server answered ${conn.responseCode}")
            return parse(conn.inputStream.bufferedReader().use { it.readText() })
        } finally { conn.disconnect() }
    }

    internal fun parse(json: String): UpdateInfo {
        val o = JSONObject(json)
        return if (o.has("tag_name")) parseGithub(o) else parseVersionJson(o)
    }

    private fun parseGithub(o: JSONObject): UpdateInfo {
        val body = o.optString("body")
        val assets = o.optJSONArray("assets") ?: JSONArray()
        var apk: JSONObject? = null
        for (i in 0 until assets.length()) assets.getJSONObject(i).let { if (apk == null && it.optString("name").endsWith(".apk", true)) apk = it }
        val a = apk ?: error("Latest release has no .apk file attached.")
        val code = Regex("""versionCode\s*[:=]\s*(\d+)""", RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val sha = Regex("""sha256\s*[:=]\s*([0-9a-fA-F]{64})""", RegexOption.IGNORE_CASE).find(body)?.groupValues?.get(1)
            ?: a.optString("digest").removePrefix("sha256:").takeIf { it.length == 64 }
        val notes = body.lines().filterNot { it.trim().startsWith("versionCode", true) || it.trim().startsWith("sha256", true) }.joinToString("\n").trim()
        return UpdateInfo(o.getString("tag_name").removePrefix("v").removePrefix("V"), code, a.getString("browser_download_url"),
            notes.ifBlank { o.optString("name") }, a.optLong("size", 0L), sha, false)
    }

    private fun parseVersionJson(o: JSONObject): UpdateInfo {
        val log = o.opt("changelog") ?: o.opt("notes")
        val notes = if (log is JSONArray) (0 until log.length()).joinToString("\n") { "• " + log.getString(it) } else log?.toString().orEmpty()
        return UpdateInfo(o.getString("versionName"), o.optLong("versionCode", 0L), o.getString("apkUrl"), notes,
            o.optLong("sizeBytes", 0L), o.optString("sha256").takeIf { it.length == 64 }, o.optBoolean("mandatory", false))
    }

    internal fun isNewer(i: UpdateInfo): Boolean =
        if (i.versionCode > 0) i.versionCode > BuildConfig.VERSION_CODE else compareVersions(i.versionName, BuildConfig.VERSION_NAME) > 0

    internal fun compareVersions(a: String, b: String): Int {
        fun nums(v: String) = Regex("""\d+""").findAll(v).map { it.value.toLong() }.toList()
        val x = nums(a); val y = nums(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0L }.compareTo(y.getOrElse(i) { 0L })
            if (d != 0) return d
        }
        return 0
    }

    private suspend fun fetchApk(c: Context, info: UpdateInfo): File {
        val dir = File(c.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
        val name = "ZentroDuoTurbo-" + info.versionName.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".apk"
        val part = File(dir, "$name.part"); val out = File(dir, name)
        val conn = open(info.apkUrl)
        try {
            if (conn.responseCode !in 200..299) error("Download failed (${conn.responseCode})")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: info.sizeBytes
            val sha = MessageDigest.getInstance("SHA-256")
            var done = 0L; var last = 0L
            conn.inputStream.use { ins ->
                part.outputStream().buffered().use { os ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = ins.read(buf); if (n < 0) break
                        os.write(buf, 0, n); sha.update(buf, 0, n); done += n
                        coroutineContext.ensureActive()
                        val now = System.currentTimeMillis()
                        if (now - last > 100) { last = now; post(UpState.Downloading(info, done, total)) }
                    }
                }
            }
            post(UpState.Downloading(info, done, total.coerceAtLeast(done)))
            val hex = sha.digest().joinToString("") { "%02x".format(it) }
            if (info.sha256 != null && !hex.equals(info.sha256, true)) { part.delete(); error("Checksum mismatch — the download is corrupted or was tampered with.") }
            if (!part.renameTo(out)) error("Couldn't save the update file.")
            return out
        } finally { conn.disconnect() }
    }

    @Suppress("DEPRECATION")
    private fun verify(c: Context, f: File): String? {
        val pm = c.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val apk = pm.getPackageArchiveInfo(f.path, flags) ?: return "The downloaded file isn't a valid APK."
        if (apk.packageName != c.packageName) return "That APK is for a different app (${apk.packageName})."
        val newCode = if (Build.VERSION.SDK_INT >= 28) apk.longVersionCode else apk.versionCode.toLong()
        if (newCode <= BuildConfig.VERSION_CODE) return "The update's versionCode ($newCode) isn't higher than the installed one (${BuildConfig.VERSION_CODE}), so Android would refuse it."
        val mine = pm.getPackageInfo(c.packageName, flags)
        val a = signers(apk, false); val b = signers(mine, true)
        if (a.isNotEmpty() && b.isNotEmpty() && !a.all { it in b })
            return "This APK is signed with a different key than the installed app, so Android can't update over it without uninstalling (which would delete your data). Sign every release with the same keystore — see README."
        return null
    }

    @Suppress("DEPRECATION")
    private fun signers(p: PackageInfo, history: Boolean): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val si = p.signingInfo ?: return emptySet()
            if (history && !si.hasMultipleSigners()) si.signingCertificateHistory else si.apkContentsSigners
        } else p.signatures
        return sigs.orEmpty().map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }.toSet()
    }
}

private fun mb(b: Long) = "%.1f".format(b / 1048576f)

/** Neon-Glass + 3D Bubble OTA update popup. */
@Composable
fun UpdateHost() {
    val ctx = LocalContext.current
    val st = Updater.state
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e ->
            val s = Updater.state
            if (e == Lifecycle.Event.ON_RESUME && s is UpState.NeedsPermission && ctx.packageManager.canRequestPackageInstalls()) Updater.install(ctx, s.info, s.file)
        }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }
    val info = when (st) {
        is UpState.Available -> st.info; is UpState.Downloading -> st.info; is UpState.Ready -> st.info
        is UpState.NeedsPermission -> st.info; is UpState.Failed -> st.info; else -> null
    } ?: return
    val busy = st is UpState.Downloading
    val shape = RoundedCornerShape(26.dp)

    Dialog(onDismissRequest = { if (!busy && !info.force) Updater.later(ctx) },
        properties = DialogProperties(dismissOnBackPress = !busy && !info.force, dismissOnClickOutside = false)) {
        Column(
            Modifier.fillMaxWidth()
                .shadow(24.dp, shape, ambientColor = ZPink, spotColor = ZOrange)
                .clip(shape)
                .background(ZGlassGradient)
                .border(1.5.dp, ZAuroraGradient, shape)
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            ZBubble(56.dp, if (st is UpState.Failed) "⚠" else "♛", golden = st !is UpState.Failed)
            Spacer(Modifier.height(10.dp))
            Text(
                if (st is UpState.Failed) "UPDATE PROBLEM" else "NEW UPDATE AVAILABLE",
                color = if (st is UpState.Failed) Crimson else ZGold,
                fontSize = 12.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 3.sp
            )
            Spacer(Modifier.height(4.dp))
            GradientText("v${BuildConfig.VERSION_NAME}  →  v${info.versionName}", 22.sp, ZAuroraGradient)
            if (info.sizeBytes > 0) Text("${mb(info.sizeBytes)} MB", color = ZMuted, fontSize = 11.sp)
            Spacer(Modifier.height(12.dp))

            if (st is UpState.Available || st is UpState.Failed) {
                Column(Modifier.fillMaxWidth()) {
                    Text("WHAT'S NEW", color = Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 165.dp).padding(top = 6.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0x55070A18))
                            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(14.dp))
                            .verticalScroll(rememberScrollState()).padding(12.dp)
                    ) {
                        Text(info.notes.ifBlank { "Bug fixes and improvements." }, color = ZWhite, fontSize = 12.sp)
                    }
                    Text(
                        "Your chats and settings are kept — the update installs over the current app.",
                        color = ZMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }
            Spacer(Modifier.height(14.dp))

            when (st) {
                is UpState.Available -> {
                    Neon("UPDATE NOW", ZOrange) { Updater.download(ctx, info) }
                    if (!info.force) { Spacer(Modifier.height(8.dp)); Neon("LATER", Cyan, false) { Updater.later(ctx) } }
                }
                is UpState.Downloading -> {
                    val f = if (st.total > 0) (st.done.toFloat() / st.total).coerceIn(0f, 1f) else 0f
                    Box(Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x33FFFFFF))) {
                        Box(
                            Modifier.fillMaxWidth(f.coerceAtLeast(0.03f)).fillMaxHeight()
                                .clip(RoundedCornerShape(8.dp))
                                .background(Brush.horizontalGradient(listOf(ZOrange, ZPink, Cyan)))
                        )
                    }
                    Text(
                        if (st.total > 0) "${(f * 100).toInt()}%  ·  ${mb(st.done)} / ${mb(st.total)} MB" else "${mb(st.done)} MB",
                        color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp, bottom = 12.dp)
                    )
                    Neon("CANCEL", Cyan, false) { Updater.cancelDownload() }
                }
                is UpState.Ready -> {
                    Text("Download complete. Confirm in Android's installer to finish.", color = ZWhite, fontSize = 13.sp)
                    Spacer(Modifier.height(10.dp))
                    Neon("INSTALL NOW", ZOrange) { Updater.install(ctx, st.info, st.file) }
                    Spacer(Modifier.height(8.dp)); Neon("CLOSE", Cyan, false) { Updater.close() }
                }
                is UpState.NeedsPermission -> {
                    Text("Allow Zentro Duo Turbo to install updates, then come back — the install continues automatically.", color = ZWhite, fontSize = 13.sp)
                    Spacer(Modifier.height(10.dp))
                    Neon("ALLOW & CONTINUE", ZOrange) { Updater.install(ctx, st.info, st.file) }
                    Spacer(Modifier.height(8.dp)); Neon("CANCEL", Cyan, false) { Updater.close() }
                }
                is UpState.Failed -> {
                    Text(st.msg, color = Crimson, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    Neon("TRY AGAIN", Crimson) { Updater.download(ctx, info) }
                    Spacer(Modifier.height(8.dp)); Neon("CLOSE", Cyan, false) { Updater.close() }
                }
                else -> {}
            }
        }
    }
}

@Composable
fun AppSettings(ctx: Context) {
    val st = Updater.state
    var auto by remember { mutableStateOf(Prefs.bool(ctx, "upd_auto", true)) }
    var url by remember { mutableStateOf(Prefs.str(ctx, "upd_url")) }
    val last = Prefs.long(ctx, "upd_last", 0L)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ZHeader("SETTINGS", "App version and updates")
        Glass(Cyan) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ZBubble(42.dp, "♛", golden = true)
                Spacer(Modifier.width(12.dp))
                Column {
                    Title("APP UPDATE")
                    Text("Installed: v${BuildConfig.VERSION_NAME}  (build ${BuildConfig.VERSION_CODE})", color = ZWhite, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
            val (msg, col) = when (st) {
                UpState.Checking -> "Checking for updates…" to Cyan
                is UpState.UpToDate -> st.msg to ZGreen
                is UpState.Available -> "Update v${st.info.versionName} is available." to Crimson
                is UpState.Downloading -> "Downloading v${st.info.versionName}…" to Cyan
                is UpState.Ready, is UpState.NeedsPermission -> "Update downloaded — ready to install." to Crimson
                is UpState.Failed -> st.msg to Crimson
                UpState.Idle -> (if (last > 0) "Last checked ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(last))}" else "Not checked yet") to ZMuted
            }
            Text(msg, color = col, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp, bottom = 12.dp))
            Neon("CHECK FOR UPDATES", Cyan) { Updater.check(ctx, manual = true) }
            Spacer(Modifier.height(8.dp))
            ZSwitchRow("Check automatically on startup", auto) { auto = it; Prefs.put(ctx, "upd_auto", it) }
            Spacer(Modifier.height(6.dp))
            Field(url, "Update source URL (optional override)") { url = it; Prefs.put(ctx, "upd_url", it) }
            Text("Default: ${BuildConfig.UPDATE_URL}\nGitHub Releases API (…/releases/latest) or a raw version.json. Must be https.",
                color = ZMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
        }
    }
}