package com.wordrecall.app.audio

import android.content.Context
import com.wordrecall.app.data.WordEntry
import com.wordrecall.app.playback.Accent
import com.wordrecall.app.playback.PlaybackStep
import com.wordrecall.app.playback.StepKind
import org.json.JSONObject

/** Resolves only packaged audio. Missing assets are reported, never replaced with device TTS/network audio. */
class AudioAssetCatalog(private val context: Context) {
    private val root = JSONObject(context.assets.open("audio_manifest.json").bufferedReader().use { it.readText() })
    private val items = root.getJSONArray("items")
    private val byId = buildMap {
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            put(item.getString("wordId"), item)
        }
    }

    fun manifestStatus(): String = root.optString("status", "unknown")

    private val plans by lazy {
        context.assets.open("offline_voice/plans.json").bufferedReader().use { JSONObject(it.readText()).getJSONObject("entries") }
    }

    fun uriFor(path: String): android.net.Uri? =
        if (assetExists(path)) android.net.Uri.parse("asset:///$path")
        else if (plans.has(path)) SyntheticSpeechProvider.uriFor(context, path)
        else null

    fun pathFor(word: WordEntry, step: PlaybackStep, accent: Accent): String? {
        val item = byId[word.id] ?: return null
        val english = item.optJSONObject(if (accent == Accent.US) "us" else "uk")
        val relative = when (step.kind) {
            StepKind.WORD -> english?.optString("word")
            StepKind.SPELLING -> english?.optString("spelling")
            StepKind.MEANING -> item.optJSONObject("zh")?.optString("definitions")
            StepKind.CORE_GLOSS -> "audio/zh/${word.id}/core.mp3"
            StepKind.EXAMPLE -> item.optJSONArray("examples")?.let { examples ->
                val index = step.exampleIndex
                if (examples.length() == 0) null else examples.optJSONObject(index)?.optString(if (accent == Accent.US) "english" else "englishUk")
            }
            StepKind.TRANSLATION -> item.optJSONArray("examples")?.let { examples ->
                val index = step.exampleIndex
                if (examples.length() == 0) null else examples.optJSONObject(index)?.optString("chinese")
            }
            StepKind.RECALL, StepKind.BREATH -> null // silent media is selected by duration in the playback bridge
        }
        return relative?.takeIf { it.isNotBlank() && it != "null" && uriFor(it) != null }
    }

    fun missingCoreAssets(): Int {
        var missing = 0
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            listOf("us", "uk").forEach { accent ->
                val voice = item.optJSONObject(accent) ?: return@forEach
                listOf("word", "spelling").forEach { key -> if (!assetExists(voice.optString(key))) missing++ }
            }
            val zh = item.optJSONObject("zh")
            if (zh == null || !assetExists(zh.optString("definitions"))) missing++
        }
        return missing
    }

    private fun assetExists(path: String): Boolean = try {
        context.assets.open(path).use { true }
    } catch (_: Exception) { false }
}
