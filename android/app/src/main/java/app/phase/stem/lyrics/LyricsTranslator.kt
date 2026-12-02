package app.phase.stem.lyrics

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** English lines for a song's lyrics, one per original line ("" for blank lines). */
data class LyricsTranslation(val sourceLang: String, val engine: String, val lines: List<String>) {
    val sourceName: String get() = LyricsTranslator.languageName(sourceLang)
}

class TranslationException(message: String) : Exception(message)

/**
 * Translates lyrics into English. Languages Google ML Kit supports (Tamil,
 * Hindi, Telugu, Kannada, Spanish, Korean, … ~58) run on the phone after a
 * one-time model download; others (e.g. Malayalam) use the free MyMemory
 * service when online translation is allowed. Results are cached per song.
 */
class LyricsTranslator(private val http: OkHttpClient) {

    /** Detects the lyrics' language: script ranges first (exact for Indic), then ML Kit. */
    suspend fun detect(lines: List<String>): String? {
        val text = lines.joinToString("\n").take(4000)
        scriptLanguage(text)?.let { return it }
        val tag = runCatching {
            val id = LanguageIdentification.getClient()
            try { id.identifyLanguage(text).await() } finally { id.close() }
        }.getOrNull()
        return tag?.takeIf { it != "und" }?.substringBefore('-')
    }

    /** True when [lang] can be translated on the phone (no text leaves the device). */
    fun onDevice(lang: String) = TranslateLanguage.fromLanguageTag(lang) != null

    suspend fun translate(
        lines: List<String>,
        lang: String,
        allowOnline: Boolean,
        progress: (String) -> Unit,
    ): LyricsTranslation {
        if (lang == "en") throw TranslationException("These lyrics are already in English")
        val unique = lines.map { it.trim() }.filter { it.isNotEmpty() && it.any(Char::isLetter) }.distinct()
        if (unique.isEmpty()) throw TranslationException("Nothing to translate")
        val done = HashMap<String, String>()
        val engine: String
        val src = TranslateLanguage.fromLanguageTag(lang)
        if (src != null) {
            engine = "on-device"
            val translator = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(TranslateLanguage.ENGLISH).build())
            try {
                val have = runCatching {
                    RemoteModelManager.getInstance().isModelDownloaded(TranslateRemoteModel.Builder(src).build()).await()
                }.getOrDefault(false)
                if (!have) progress("Downloading ${languageName(lang)} translator (one time, ~30 MB)…")
                runCatching { translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await() }
                    .onFailure { throw TranslationException("Could not download the ${languageName(lang)} translator. Check your connection and try again.") }
                unique.forEachIndexed { i, line ->
                    progress("Translating ${i + 1}/${unique.size}…")
                    done[line] = translator.translate(line).await()
                }
            } finally {
                translator.close()
            }
        } else {
            if (!allowOnline) {
                throw TranslationException("${languageName(lang)} can't be translated on the phone. Turn on online translation in Settings.")
            }
            engine = "online"
            var count = 0
            val gate = Semaphore(4)
            coroutineScope {
                unique.map { line ->
                    async(Dispatchers.IO) {
                        gate.withPermit {
                            val en = myMemory(line, lang)
                            synchronized(done) {
                                done[line] = en
                                count++
                                progress("Translating $count/${unique.size}…")
                            }
                        }
                    }
                }.awaitAll()
            }
        }
        return LyricsTranslation(lang, engine, lines.map { l -> l.trim().let { done[it] ?: "" } })
    }

    private fun myMemory(line: String, lang: String): String {
        val url = "https://api.mymemory.translated.net/get".toHttpUrl().newBuilder()
            .addQueryParameter("q", line.take(450))
            .addQueryParameter("langpair", "$lang|en")
            .build()
        val req = Request.Builder().url(url).header("User-Agent", "Phase").build()
        http.newCall(req).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (r.code == 429 || body.contains("YOU USED ALL AVAILABLE FREE TRANSLATIONS")) {
                throw TranslationException("Today's free online translations are used up. Try again tomorrow.")
            }
            if (!r.isSuccessful) throw TranslationException("Translation service error (${r.code})")
            val o = JSONObject(body)
            val status = o.optInt("responseStatus", 200)
            if (status != 200) throw TranslationException(o.optString("responseDetails").ifBlank { "Translation failed" })
            return o.getJSONObject("responseData").optString("translatedText").trim()
        }
    }

    // ------------------------------------------------------------- cache --

    fun load(file: File, lines: List<String>): LyricsTranslation? = runCatching {
        if (!file.exists()) return null
        val o = JSONObject(file.readText())
        if (o.optInt("hash") != lines.hashCode()) return null
        val arr = o.getJSONArray("lines")
        LyricsTranslation(o.getString("lang"), o.getString("engine"), (0 until arr.length()).map { arr.getString(it) })
            .takeIf { it.lines.size == lines.size }
    }.getOrNull()

    suspend fun save(file: File, lines: List<String>, t: LyricsTranslation) = withContext(Dispatchers.IO) {
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(
                JSONObject().put("hash", lines.hashCode()).put("lang", t.sourceLang).put("engine", t.engine)
                    .put("lines", JSONArray(t.lines)).toString(),
            )
        }
    }

    companion object {
        /** Languages offered when picking the source by hand (most common for this app first). */
        val PICKABLE = listOf("ta", "ml", "hi", "te", "kn", "bn", "mr", "pa", "ur", "es", "fr", "pt", "de", "it", "ko", "ja", "zh", "ar", "tr", "ru", "id", "tl")

        fun languageName(tag: String): String =
            Locale.forLanguageTag(tag).getDisplayLanguage(Locale.ENGLISH).ifBlank { tag.uppercase() }

        /** Language from the dominant non-Latin script (Indic scripts are unambiguous enough). */
        fun scriptLanguage(text: String): String? {
            val counts = HashMap<String, Int>()
            for (ch in text) {
                val lang = when (ch.code) {
                    in 0x0B80..0x0BFF -> "ta"
                    in 0x0D00..0x0D7F -> "ml"
                    in 0x0C00..0x0C7F -> "te"
                    in 0x0C80..0x0CFF -> "kn"
                    in 0x0980..0x09FF -> "bn"
                    in 0x0A80..0x0AFF -> "gu"
                    in 0x0A00..0x0A7F -> "pa"
                    in 0x0B00..0x0B7F -> "or"
                    in 0x0D80..0x0DFF -> "si"
                    in 0x0E00..0x0E7F -> "th"
                    in 0xAC00..0xD7AF, in 0x1100..0x11FF -> "ko"
                    in 0x3040..0x30FF -> "ja"
                    else -> null
                } ?: continue
                counts[lang] = (counts[lang] ?: 0) + 1
            }
            val best = counts.maxByOrNull { it.value } ?: return null
            return best.key.takeIf { best.value >= 8 }
        }
    }
}

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { c ->
    addOnSuccessListener { c.resume(it) }
    addOnFailureListener { c.resumeWithException(it) }
    addOnCanceledListener { c.cancel() }
}
