package com.zentro.duoturbo

import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * On-device English -> Hindi translation (ML Kit Translate + Language ID). No API keys, works offline once the
 * ~30 MB model is downloaded; preload() starts that download on first launch.
 */
object Hindi {
    var ready by mutableStateOf(false)

    private val langId by lazy {
        LanguageIdentification.getClient(LanguageIdentificationOptions.Builder().setConfidenceThreshold(0.5f).build())
    }
    private val translator by lazy {
        Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(TranslateLanguage.ENGLISH).setTargetLanguage(TranslateLanguage.HINDI).build()
        )
    }
    private val cache = LruCache<String, String>(300)

    /** Download the offline English-Hindi model in the background (any network, no Wi-Fi restriction). */
    fun preload() {
        runCatching {
            translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).addOnSuccessListener { ready = true }
        }
    }

    private suspend fun <T> Task<T>.await(): T? = suspendCancellableCoroutine { c ->
        addOnSuccessListener { if (c.isActive) c.resume(it) }
        addOnFailureListener { if (c.isActive) c.resume(null) }
    }

    private fun hasDevanagari(t: String) = t.any { it in '\u0900'..'\u097F' }
    private fun hasLatin(t: String) = t.any { it in 'A'..'Z' || it in 'a'..'z' }

    /** BCP-47 tag from ML Kit: "en", "hi", "hi-Latn" (Hinglish), "und" (unknown), ... */
    private suspend fun detect(text: String): String = runCatching { langId.identifyLanguage(text).await() }.getOrNull() ?: "und"

    private suspend fun translate(text: String): String? {
        cache.get(text)?.let { return it }
        translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
        val out = runCatching { translator.translate(text).await() }.getOrNull()
        return out?.takeIf { it.isNotBlank() }?.also { cache.put(text, it); ready = true }
    }

    /**
     * Automatic mode: only clear English is translated. Hindi, Devanagari and Hinglish (hi-Latn) stay as sent;
     * unknown or other languages are left alone. Returns null when nothing should be shown.
     */
    suspend fun auto(text: String): String? {
        val t = text.trim()
        if (t.length < 2 || hasDevanagari(t) || !hasLatin(t)) return null
        return if (detect(t) == "en") translate(t) else null
    }

    /** One-tap button: translate unless the text is already Hindi / Hinglish. */
    suspend fun manual(text: String): String? {
        val t = text.trim()
        if (t.isEmpty() || hasDevanagari(t) || !hasLatin(t)) return null
        return if (detect(t).startsWith("hi")) null else translate(t)
    }
}
