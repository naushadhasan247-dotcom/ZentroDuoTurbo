package com.zentro.duoturbo

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

fun normalPhrase(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

fun micAllowed(c: Context) = ContextCompat.checkSelfPermission(c, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private var active: SpeechRecognizer? = null

fun stopListening() { active?.destroy(); active = null }

/** In-app recognition with no Google dialog, so the calculator disguise stays on screen. */
fun listenOnce(c: Context, done: (List<String>) -> Unit) {
    if (active != null) return
    if (!micAllowed(c) || !SpeechRecognizer.isRecognitionAvailable(c)) return done(emptyList())
    val r = SpeechRecognizer.createSpeechRecognizer(c)
    active = r
    fun finish(words: List<String>) { if (active === r) { stopListening(); done(words) } }
    r.setRecognitionListener(object : RecognitionListener {
        override fun onResults(b: Bundle?) = finish(b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: emptyList())
        override fun onError(error: Int) = finish(emptyList())
        override fun onReadyForSpeech(p: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(v: Float) {}
        override fun onBufferReceived(b: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(b: Bundle?) {}
        override fun onEvent(type: Int, b: Bundle?) {}
    })
    r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, c.packageName)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5))
}

@Composable
fun VoiceSetup(ctx: Context) {
    var phrase by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(Prefs.str(ctx, "voice").isNotBlank()) }
    fun toast(t: String) = Toast.makeText(ctx, t, Toast.LENGTH_SHORT).show()
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { toast(if (it) "Mic allowed" else "Mic permission denied") }
    DisposableEffect(Unit) { onDispose { stopListening() } }
    Text("Voice passphrase: ${if (saved) "SET" else "not set"} (long-press AC or = on the calculator)", color = Color.White, fontSize = 12.sp)
    Field(phrase, "Secret phrase, e.g. Open Zentro") { phrase = it.take(60) }
    Spacer(Modifier.height(8.dp))
    Neon("🎤 RECORD PHRASE", Cyan, false) {
        if (!micAllowed(ctx)) perm.launch(Manifest.permission.RECORD_AUDIO)
        else { toast("Speak now"); listenOnce(ctx) { w -> if (w.isEmpty()) toast("Didn't catch that") else phrase = w.first() } }
    }
    Spacer(Modifier.height(8.dp))
    Neon("SAVE PHRASE", Cyan) {
        val p = normalPhrase(phrase)
        if (Prefs.str(ctx, "pin").isBlank()) toast("Save a PIN first (it's your fallback)")
        else if (p.length < 4) toast("Use at least 4 letters or digits")
        else if (!micAllowed(ctx)) perm.launch(Manifest.permission.RECORD_AUDIO)
        else { Prefs.put(ctx, "voice", hash(p)); saved = true; phrase = ""; toast("Phrase saved") }
    }
    if (saved) { Spacer(Modifier.height(8.dp)); Neon("REMOVE PHRASE", Crimson, false) { Prefs.put(ctx, "voice", ""); saved = false } }
    Spacer(Modifier.height(8.dp))
}
