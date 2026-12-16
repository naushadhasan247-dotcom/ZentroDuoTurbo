package com.zentro.duoturbo

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// ---------------------------------------------------------------------------------------------
// Instagram-style home feed: stories bar, photo/text posts, double-tap like, comments, save, share.
// Everything is stored on this device (SharedPreferences + app files). No cloud sync yet.
// ---------------------------------------------------------------------------------------------

private const val K_POSTS = "feed_posts"
private const val K_STORIES = "feed_stories"
private const val DAY_MS = 24L * 60L * 60L * 1000L

private data class FeedComment(val who: String, val text: String)

private data class FeedPost(
    val id: Long,
    val author: String,
    val text: String,
    val img: String,
    val ts: Long,
    val likes: Int,
    val liked: Boolean,
    val saved: Boolean,
    val hue: Int,
    val comments: List<FeedComment>
)

private data class FeedStory(
    val id: Long,
    val author: String,
    val text: String,
    val img: String,
    val ts: Long,
    val hue: Int
)

private val FeedGrads = listOf(
    listOf(Color(0xFFFF7A18), Color(0xFFFF35B8)),
    listOf(Color(0xFF39DFFF), Color(0xFF743BFF)),
    listOf(Color(0xFF49F5B8), Color(0xFF286BFF)),
    listOf(Color(0xFFFFD36B), Color(0xFFFF426E)),
    listOf(Color(0xFF743BFF), Color(0xFFFF35B8))
)

private fun feedGrad(seed: Int): Brush = Brush.linearGradient(FeedGrads[Math.floorMod(seed, FeedGrads.size)])

private fun feedAgo(ts: Long): String {
    val s = (System.currentTimeMillis() - ts) / 1000
    return when {
        s < 60 -> "just now"
        s < 3600 -> "${s / 60}m ago"
        s < 86400 -> "${s / 3600}h ago"
        else -> "${s / 86400}d ago"
    }
}

// ---------- storage ----------

private fun seedPosts(): List<FeedPost> {
    val now = System.currentTimeMillis()
    return listOf(
        FeedPost(1, "zentro.team", "Welcome to Zentro ✨\nShare moments with your duo.", "", now - 20 * 60_000L, 128, false, false, 0,
            listOf(FeedComment("duo.squad", "Loving the new look 🔥"))),
        FeedPost(2, "duo.squad", "Squad up tonight? 🎮", "", now - 3 * 3_600_000L, 64, false, false, 1, emptyList()),
        FeedPost(3, "nova", "Good vibes only 🌈", "", now - 26 * 3_600_000L, 301, false, false, 2,
            listOf(FeedComment("zentro.team", "Same! 😍"), FeedComment("duo.squad", "🙌")))
    )
}

private fun seedStories(): List<FeedStory> {
    val now = System.currentTimeMillis()
    return listOf(
        FeedStory(-1, "zentro.team", "New update is live ⚡", "", now - 30 * 60_000L, 3),
        FeedStory(-2, "duo.squad", "Game night 🎮", "", now - 2 * 3_600_000L, 1),
        FeedStory(-3, "nova", "Sunset ☀️", "", now - 5 * 3_600_000L, 0)
    )
}

private fun loadPosts(c: Context): List<FeedPost> {
    val raw = Prefs.str(c, K_POSTS)
    if (raw.isBlank()) return seedPosts()
    return runCatching {
        val a = JSONArray(raw)
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val ca = o.optJSONArray("c") ?: JSONArray()
            val cms = (0 until ca.length()).map { j ->
                val co = ca.getJSONObject(j)
                FeedComment(co.optString("w"), co.optString("t"))
            }
            FeedPost(
                id = o.getLong("id"),
                author = o.optString("a"),
                text = o.optString("t"),
                img = o.optString("i"),
                ts = o.optLong("ts"),
                likes = o.optInt("l"),
                liked = o.optBoolean("lk"),
                saved = o.optBoolean("sv"),
                hue = o.optInt("h"),
                comments = cms
            )
        }
    }.getOrElse { seedPosts() }
}

private fun savePosts(c: Context, l: List<FeedPost>) {
    val a = JSONArray()
    for (p in l) {
        val o = JSONObject()
        o.put("id", p.id)
        o.put("a", p.author)
        o.put("t", p.text)
        o.put("i", p.img)
        o.put("ts", p.ts)
        o.put("l", p.likes)
        o.put("lk", p.liked)
        o.put("sv", p.saved)
        o.put("h", p.hue)
        val ca = JSONArray()
        for (cm in p.comments) {
            val co = JSONObject()
            co.put("w", cm.who)
            co.put("t", cm.text)
            ca.put(co)
        }
        o.put("c", ca)
        a.put(o)
    }
    Prefs.put(c, K_POSTS, a.toString())
}

private fun loadMyStories(c: Context): List<FeedStory> {
    val raw = Prefs.str(c, K_STORIES)
    if (raw.isBlank()) return emptyList()
    val limit = System.currentTimeMillis() - DAY_MS
    return runCatching {
        val a = JSONArray(raw)
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            FeedStory(o.getLong("id"), o.optString("a"), o.optString("t"), o.optString("i"), o.optLong("ts"), o.optInt("h"))
        }.filter { it.ts > limit }
    }.getOrElse { emptyList() }
}

private fun saveMyStories(c: Context, l: List<FeedStory>) {
    val a = JSONArray()
    for (s in l) {
        val o = JSONObject()
        o.put("id", s.id)
        o.put("a", s.author)
        o.put("t", s.text)
        o.put("i", s.img)
        o.put("ts", s.ts)
        o.put("h", s.hue)
        a.put(o)
    }
    Prefs.put(c, K_STORIES, a.toString())
}

/** Settings > Feed & Display > Erase: removes everything the user created, keeps the built-in demo posts. */
fun feedEraseMine(c: Context) {
    val keep = loadPosts(c).filter { it.id in 1L..3L }
    loadPosts(c).filter { it.id !in 1L..3L && it.img.isNotBlank() }.forEach { runCatching { File(it.img).delete() } }
    loadMyStories(c).filter { it.img.isNotBlank() }.forEach { runCatching { File(it.img).delete() } }
    savePosts(c, keep)
    saveMyStories(c, emptyList())
}

// ---------- images ----------

private fun copyImage(c: Context, uri: Uri): String = runCatching {
    val f = File(c.filesDir, "feed_${System.currentTimeMillis()}.jpg")
    c.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
    if (f.exists() && f.length() > 0) f.absolutePath else ""
}.getOrDefault("")

private fun decodeImg(path: String): ImageBitmap? = runCatching {
    val bounds = BitmapFactory.Options()
    bounds.inJustDecodeBounds = true
    BitmapFactory.decodeFile(path, bounds)
    var s = 1
    while (bounds.outWidth / s > 1400 || bounds.outHeight / s > 1400) s *= 2
    val opts = BitmapFactory.Options()
    opts.inSampleSize = s
    BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
}.getOrNull()

@Composable
private fun FeedImage(path: String, modifier: Modifier) {
    val bmp by produceState<ImageBitmap?>(null, path) {
        value = withContext(Dispatchers.IO) { decodeImg(path) }
    }
    val b = bmp
    if (b != null) Image(b, null, modifier, contentScale = ContentScale.Crop)
    else Box(modifier.background(Color(0x22FFFFFF)))
}

// ---------- small pieces ----------

@Composable
private fun FeedAvatar(name: String, size: Dp, ring: Brush) {
    Box(Modifier.size(size).clip(CircleShape).background(ring).padding(2.5.dp)) {
        Box(Modifier.fillMaxSize().clip(CircleShape).background(Obsidian).padding(2.dp)) {
            Box(
                Modifier.fillMaxSize().clip(CircleShape).background(feedGrad(name.hashCode())),
                contentAlignment = Alignment.Center
            ) {
                Text(name.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Black, fontSize = (size.value * 0.34f).sp)
            }
        }
    }
}

private val SeenRing: Brush = SolidColor(Color(0x55FFFFFF))

@Composable
private fun FeedInput(v: String, hint: String, lines: Int, onC: (String) -> Unit) {
    OutlinedTextField(
        value = v, onValueChange = onC, label = { Text(hint) },
        minLines = lines, maxLines = lines + 2,
        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = Color.White, unfocusedTextColor = Color.White,
            focusedBorderColor = Cyan, unfocusedBorderColor = Color(0x55FFFFFF),
            focusedLabelColor = Cyan, unfocusedLabelColor = Color(0x99FFFFFF), cursorColor = Cyan,
            focusedContainerColor = Color(0x14FFFFFF), unfocusedContainerColor = Color(0x0AFFFFFF)
        )
    )
}

// ---------- stories ----------

@Composable
private fun StoriesBar(
    me: String,
    mine: List<FeedStory>,
    others: List<Pair<String, List<FeedStory>>>,
    seen: List<String>,
    onOpen: (List<FeedStory>) -> Unit,
    onAdd: () -> Unit
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(70.dp)) {
                Box(Modifier.size(66.dp)) {
                    Box(Modifier.clickable { if (mine.isEmpty()) onAdd() else onOpen(mine) }) {
                        FeedAvatar(me, 66.dp, if (mine.isEmpty()) SeenRing else ZNeonGradient)
                    }
                    Box(
                        Modifier.align(Alignment.BottomEnd).size(22.dp).clip(CircleShape)
                            .background(Cyan).border(2.dp, Obsidian, CircleShape).clickable { onAdd() },
                        contentAlignment = Alignment.Center
                    ) { Text("+", color = Obsidian, fontWeight = FontWeight.Black, fontSize = 15.sp) }
                }
                Spacer(Modifier.height(4.dp))
                Text("Your story", color = ZWhite, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        items(others, key = { it.first }) { (name, list) ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.width(70.dp).clickable { onOpen(list) }
            ) {
                FeedAvatar(name, 66.dp, if (name in seen) SeenRing else ZNeonGradient)
                Spacer(Modifier.height(4.dp))
                Text(name, color = ZWhite, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun StoryViewer(items: List<FeedStory>, auto: Boolean, secs: Int, onClose: () -> Unit) {
    if (items.isEmpty()) { onClose(); return }
    var idx by remember { mutableIntStateOf(0) }
    LaunchedEffect(idx, auto) {
        if (auto) {
            delay(secs * 1000L)
            if (idx < items.size - 1) idx++ else onClose()
        }
    }
    val s = items[idx.coerceIn(0, items.size - 1)]
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier.fillMaxSize().background(Color.Black)
                .pointerInput(items) {
                    detectTapGestures { off ->
                        if (off.x < size.width / 3f) {
                            if (idx > 0) idx--
                        } else {
                            if (idx < items.size - 1) idx++ else onClose()
                        }
                    }
                }
        ) {
            if (s.img.isNotBlank()) {
                FeedImage(s.img, Modifier.fillMaxSize())
                if (s.text.isNotBlank()) {
                    Text(
                        s.text, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(32.dp)
                            .background(Color(0x88000000), RoundedCornerShape(12.dp)).padding(12.dp)
                    )
                }
            } else {
                Box(Modifier.fillMaxSize().background(feedGrad(s.hue)), contentAlignment = Alignment.Center) {
                    Text(
                        s.text, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center, modifier = Modifier.padding(32.dp)
                    )
                }
            }
            Column(Modifier.fillMaxWidth().statusBarsPadding().padding(10.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    items.forEachIndexed { i, _ ->
                        Box(
                            Modifier.weight(1f).padding(horizontal = 2.dp).height(3.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(if (i <= idx) Color.White else Color(0x55FFFFFF))
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FeedAvatar(s.author, 36.dp, SeenRing)
                    Spacer(Modifier.width(8.dp))
                    Text(s.author, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Spacer(Modifier.width(8.dp))
                    Text(feedAgo(s.ts), color = Color(0xBBFFFFFF), fontSize = 12.sp)
                    Spacer(Modifier.weight(1f))
                    Text("✕", color = Color.White, fontSize = 22.sp, modifier = Modifier.clickable { onClose() }.padding(8.dp))
                }
            }
        }
    }
}

// ---------- posts ----------

@Composable
private fun PostCard(
    p: FeedPost,
    mine: Boolean,
    hideLikes: Boolean,
    dblTap: Boolean,
    haptic: Boolean,
    onLike: () -> Unit,
    onSave: () -> Unit,
    onComment: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    val hf = LocalHapticFeedback.current
    val like: () -> Unit = {
        if (haptic) hf.performHapticFeedback(HapticFeedbackType.LongPress)
        onLike()
    }
    var burst by remember { mutableStateOf(false) }
    val heart by animateFloatAsState(if (burst) 1.1f else 0f, spring(dampingRatio = 0.45f), label = "heart")
    LaunchedEffect(burst) { if (burst) { delay(650); burst = false } }

    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            FeedAvatar(p.author, 38.dp, ZNeonGradient)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(p.author, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(feedAgo(p.ts), color = ZMuted, fontSize = 11.sp)
            }
            if (mine) Text("🗑", fontSize = 18.sp, modifier = Modifier.clickable { onDelete() }.padding(8.dp))
        }

        Box(
            Modifier.fillMaxWidth().aspectRatio(1f)
                .pointerInput(p.id, p.liked, dblTap) {
                    detectTapGestures(onDoubleTap = {
                        if (dblTap) {
                            if (!p.liked) like()
                            burst = true
                        }
                    })
                }
        ) {
            if (p.img.isNotBlank()) {
                FeedImage(p.img, Modifier.fillMaxSize())
            } else {
                Box(Modifier.fillMaxSize().background(feedGrad(p.hue)), contentAlignment = Alignment.Center) {
                    Text(
                        p.text, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center,
                        maxLines = 8, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(28.dp)
                    )
                }
            }
            if (heart > 0.02f) {
                Text("❤️", fontSize = 84.sp, modifier = Modifier.align(Alignment.Center).scale(heart))
            }
        }

        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (p.liked) "❤️" else "🤍", fontSize = 26.sp, modifier = Modifier.clickable { like() }.padding(6.dp))
            Text("💬", fontSize = 24.sp, modifier = Modifier.clickable { onComment() }.padding(6.dp))
            Text("📤", fontSize = 24.sp, modifier = Modifier.clickable { onShare() }.padding(6.dp))
            Spacer(Modifier.weight(1f))
            Text("🔖", fontSize = 24.sp, modifier = Modifier.alpha(if (p.saved) 1f else 0.4f).clickable { onSave() }.padding(6.dp))
        }

        Column(Modifier.padding(horizontal = 14.dp)) {
            if (!hideLikes) {
                Text(
                    if (p.likes == 1) "1 like" else "${p.likes} likes",
                    color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp
                )
            }
            if (p.img.isNotBlank() && p.text.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text("${p.author}  ${p.text}", color = ZWhite, fontSize = 13.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            if (p.comments.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "View all ${p.comments.size} comments", color = ZMuted, fontSize = 13.sp,
                    modifier = Modifier.clickable { onComment() }
                )
            }
        }
    }
}

@Composable
private fun CommentsDialog(p: FeedPost, onAdd: (String) -> Unit, onClose: () -> Unit) {
    var t by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(ZSurface)
                .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(24.dp)).padding(16.dp)
        ) {
            Text("Comments", color = Color.White, fontWeight = FontWeight.Black, fontSize = 16.sp)
            Spacer(Modifier.height(8.dp))
            if (p.comments.isEmpty()) {
                Text("No comments yet. Be the first!", color = ZMuted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 12.dp))
            } else {
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(p.comments) { cm ->
                        Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
                            FeedAvatar(cm.who, 30.dp, SeenRing)
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(cm.who, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                Text(cm.text, color = ZWhite, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            FeedInput(t, "Add a comment…", 1) { t = it.take(300) }
            Spacer(Modifier.height(10.dp))
            Neon("SEND", ZPink, true) {
                if (t.isNotBlank()) { onAdd(t.trim()); t = "" }
            }
        }
    }
}

// ---------- composer (new post / new story) ----------

@Composable
private fun Composer(ctx: Context, startStory: Boolean, onDone: (String, String, Boolean) -> Unit, onClose: () -> Unit) {
    var mode by remember { mutableIntStateOf(if (startStory) 1 else 0) }
    var text by remember { mutableStateOf("") }
    var imgPath by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val p = withContext(Dispatchers.IO) { copyImage(ctx, uri) }
                if (p.isNotBlank()) {
                    imgPath = p
                } else {
                    Toast.makeText(ctx, "Could not load photo", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    Dialog(onDismissRequest = {
        if (imgPath.isNotBlank()) File(imgPath).delete()
        onClose()
    }) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(ZSurface)
                .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(24.dp)).padding(16.dp)
        ) {
            Text("Create", color = Color.White, fontWeight = FontWeight.Black, fontSize = 16.sp)
            Spacer(Modifier.height(10.dp))
            Seg(listOf("POST", "STORY"), mode) { mode = it }
            Spacer(Modifier.height(10.dp))
            FeedInput(text, if (mode == 0) "Write a caption…" else "Add text to your story…", 3) { text = it.take(400) }
            if (imgPath.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                FeedImage(imgPath, Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(16.dp)))
            }
            Spacer(Modifier.height(12.dp))
            Neon(if (imgPath.isBlank()) "📷  ADD PHOTO" else "📷  CHANGE PHOTO", Cyan, false) {
                Lock.picking = true
                picker.launch("image/*")
            }
            Spacer(Modifier.height(8.dp))
            Neon(if (mode == 0) "SHARE POST" else "SHARE STORY", ZPink, true) {
                if (text.isBlank() && imgPath.isBlank()) {
                    Toast.makeText(ctx, "Write something or add a photo", Toast.LENGTH_SHORT).show()
                } else {
                    onDone(text.trim(), imgPath, mode == 1)
                }
            }
        }
    }
}

// ---------- screen ----------

@Composable
fun FeedScreen(ctx: Context, onOpenChat: () -> Unit, onOpenBoost: () -> Unit) {
    val me = Prefs.str(ctx, "nick").ifBlank { "Duo" + Ids.myZid(ctx).takeLast(4) }
    var posts by remember { mutableStateOf(loadPosts(ctx)) }
    var myStories by remember { mutableStateOf(loadMyStories(ctx)) }
    val seen = remember { mutableStateListOf<String>() }
    var viewing by remember { mutableStateOf<List<FeedStory>?>(null) }
    var composing by remember { mutableStateOf<Boolean?>(null) }
    var commentsId by remember { mutableStateOf<Long?>(null) }
    var delId by remember { mutableStateOf<Long?>(null) }

    // Options from Settings > Feed & Display (read fresh every time this screen opens)
    val hideLikes = Prefs.bool(ctx, "fx_hidelikes", false)
    val haptic = Prefs.bool(ctx, "fx_haptic", true)
    val dblTap = Prefs.bool(ctx, "fx_dbltap", true)
    val confirmDel = Prefs.bool(ctx, "fx_confirm_del", true)
    val showDemo = Prefs.bool(ctx, "fx_demo", true)
    val storyAuto = Prefs.bool(ctx, "fx_story_auto", true)
    val storySecs = when (Prefs.int(ctx, "fx_story_secs", 1)) { 0 -> 3; 2 -> 8; else -> 5 }

    fun commit(n: List<FeedPost>) { posts = n; savePosts(ctx, n) }
    fun upd(id: Long, f: (FeedPost) -> FeedPost) { commit(posts.map { if (it.id == id) f(it) else it }) }

    fun doDelete(p: FeedPost) {
        if (p.img.isNotBlank()) runCatching { File(p.img).delete() }
        commit(posts.filter { it.id != p.id })
    }

    val others = remember(showDemo) { if (showDemo) seedStories().groupBy { it.author }.toList() else emptyList<Pair<String, List<FeedStory>>>() }
    val shown = if (showDemo) posts else posts.filter { it.id !in 1L..3L }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 12.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                GradientText("Zentro", 28.sp, ZGoldGradient, 1.sp)
                Spacer(Modifier.weight(1f))
                Text("➕", fontSize = 22.sp, modifier = Modifier.clickable { composing = false }.padding(8.dp))
                Text("⚡", fontSize = 22.sp, modifier = Modifier.clickable { onOpenBoost() }.padding(8.dp))
                Text("💬", fontSize = 22.sp, modifier = Modifier.clickable { onOpenChat() }.padding(8.dp))
            }
        }
        item {
            StoriesBar(
                me = me, mine = myStories, others = others, seen = seen,
                onOpen = { list ->
                    list.firstOrNull()?.let { if (it.author !in seen) seen.add(it.author) }
                    viewing = list
                },
                onAdd = { composing = true }
            )
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x22FFFFFF)))
        }
        if (shown.isEmpty()) {
            item {
                Column(Modifier.fillMaxWidth().padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("📷", fontSize = 48.sp)
                    Spacer(Modifier.height(8.dp))
                    Text("No posts yet", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text("Tap ➕ to share your first moment.", color = ZMuted, fontSize = 13.sp)
                }
            }
        }
        items(shown, key = { it.id }) { p ->
            PostCard(
                p = p,
                mine = p.author == me,
                hideLikes = hideLikes,
                dblTap = dblTap,
                haptic = haptic,
                onLike = { upd(p.id) { it.copy(liked = !it.liked, likes = (it.likes + if (it.liked) -1 else 1).coerceAtLeast(0)) } },
                onSave = { upd(p.id) { it.copy(saved = !it.saved) } },
                onComment = { commentsId = p.id },
                onShare = {
                    val msg = "${p.author} on Zentro: ${p.text}"
                    ctx.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, msg), "Share post"
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                },
                onDelete = { if (confirmDel) delId = p.id else doDelete(p) }
            )
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x14FFFFFF)))
        }
    }

    viewing?.let { list -> StoryViewer(list, storyAuto, storySecs) { viewing = null } }

    composing?.let { startStory ->
        Composer(ctx, startStory, onDone = { text, img, isStory ->
            val now = System.currentTimeMillis()
            val hue = (now % 5).toInt()
            if (isStory) {
                val n = myStories + FeedStory(now, me, text, img, now, hue)
                myStories = n
                saveMyStories(ctx, n)
            } else {
                commit(listOf(FeedPost(now, me, text, img, now, 0, false, false, hue, emptyList())) + posts)
            }
            composing = null
        }, onClose = { composing = null })
    }

    delId?.let { id ->
        AlertDialog(
            onDismissRequest = { delId = null },
            containerColor = ZSurface,
            title = { Text("Delete post?", color = Color.White, fontWeight = FontWeight.Bold) },
            text = { Text("This removes it from your feed.", color = ZMuted) },
            confirmButton = {
                TextButton(onClick = {
                    posts.firstOrNull { it.id == id }?.let { doDelete(it) }
                    delId = null
                }) { Text("Delete", color = Crimson, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { delId = null }) { Text("Cancel", color = Cyan) } }
        )
    }

    commentsId?.let { id ->
        val cp = posts.firstOrNull { it.id == id }
        if (cp == null) {
            commentsId = null
        } else {
            CommentsDialog(cp, onAdd = { msg ->
                upd(id) { it.copy(comments = it.comments + FeedComment(me, msg)) }
            }, onClose = { commentsId = null })
        }
    }
}
