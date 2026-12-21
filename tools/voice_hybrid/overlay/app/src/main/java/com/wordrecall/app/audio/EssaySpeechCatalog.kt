package com.wordrecall.app.audio

import android.content.Context
import android.net.Uri
import com.wordrecall.app.playback.Accent
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/**
 * A single in-memory locally generated essay playlist. Its text and pronunciations are never
 * sent to a network service and must be explicitly selected in the UI.
 */
internal object EssaySpeechCatalog {
    data class Prepared(val key: String, val uris: List<Uri>, val spelled: List<String>)
    private data class Registered(val key: String, val plans: List<JSONObject>)
    @Volatile private var active: Registered? = null
    @Volatile private var shortClip: Registered? = null
    private val registrations = java.util.concurrent.ConcurrentHashMap<String, Registered>()
    @Volatile private var cached: Pair<Accent, EssayPhonemizer>? = null

    fun prepare(context: Context, sentences: List<String>, accent: Accent, profile: VoiceProfile = VoiceProfile(), preview: Boolean = false): Prepared {
        require(sentences.size in 1..300 && sentences.sumOf { it.length } <= 30_000) { "请将作文拆成较短的几段。" }
        val app = context.applicationContext
        val lex = synchronized(this) {
            cached?.takeIf { it.first == accent }?.second ?: run {
                val file = if (accent == Accent.UK) "lexicon-gb-en.txt" else "lexicon-us-en.txt"
                EssayPhonemizer.fromLexicon(accent, app.assets.open("offline_voice/$file").reader()).also {
                    cached = accent to it
                }
            }
        }
        val out = sentences.map(lex::code)
        val sid = profile.english(accent)
        val key = keyFor(sentences, accent, sid, preview)
        val registration = Registered(key, out.map { JSONObject().put("sid", sid).put("phones", JSONArray(it.phones)).put("spelling", false) })
        synchronized(registrations) {
            if (registrations.size >= 32) {
                val keep = setOf(active?.key, shortClip?.key, key)
                registrations.keys.filter { it !in keep }.take(16).forEach { registrations.remove(it) }
            }
            registrations[key] = registration
            if (preview) shortClip = registration else active = registration
        }
        val uris = out.indices.map { i ->
            Uri.Builder().scheme("content").authority("${app.packageName}.synthetic")
                .appendPath("essay").appendPath(key).appendPath("$i.wav").build()
        }
        return Prepared(key, uris, out.flatMap { it.spelledTokens }.distinct())
    }

    fun keyFor(sentences: List<String>, accent: Accent, sid: Int = VoiceProfile().english(accent), preview: Boolean = false): String =
        digest("$accent-$sid-$preview:" + sentences.joinToString("\u0000"))

    private fun digest(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }

    fun clearDeletedEssay(context: Context, sentences: List<String>) {
        val keys = Accent.entries.flatMap { a -> listOf(false,true).map { keyFor(sentences, a, VoiceProfile(it).english(a)) } }
        if (active?.key in keys) active = null
        keys.forEach { registrations.remove(it) }
        val dir = File(context.applicationContext.cacheDir, "synthetic_speech_v1")
        for (key in keys) {
            for (i in sentences.indices) {
                val hash = digest("essay-clear-v2/essay/$key/$i.wav")
                File(dir, "$hash.wav").delete()
            }
        }
    }

    fun planFor(segments: List<String>): JSONObject? {
        if (segments.size != 3 || segments[0] != "essay") return null
        val current = registrations[segments[1]] ?: return null
        if (segments[1] != current.key || !segments[2].matches(Regex("[0-9]{1,3}[.]wav"))) return null
        return segments[2].removeSuffix(".wav").toIntOrNull()?.let { current.plans.getOrNull(it) }
    }
}
