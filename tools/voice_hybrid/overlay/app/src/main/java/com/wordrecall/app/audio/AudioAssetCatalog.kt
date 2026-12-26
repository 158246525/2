package com.wordrecall.app.audio

import android.content.Context
import com.wordrecall.app.data.WordEntry
import com.wordrecall.app.playback.Accent
import com.wordrecall.app.playback.PlaybackStep
import com.wordrecall.app.playback.StepKind
import org.json.JSONObject
import com.wordrecall.app.StudyOptions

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
        context.assets.open("offline_voice/plans.json").bufferedReader().use { JSONObject(it.readText()).getJSONObject("entries") }.also { all ->
            val extra = context.assets.open("offline_voice/grouped_plans.json").bufferedReader().use { JSONObject(it.readText()) }
            extra.keys().forEach { key -> all.put(key, extra.getJSONObject(key)) }
        }
    }

    fun uriFor(path: String, profile: VoiceProfile = VoiceProfile()): android.net.Uri? {
        if (path.startsWith("silence/")) return silence(path.removePrefix("silence/").toInt())
        val fallback = localUriFor(path, profile) ?: return null
        val mode = context.getSharedPreferences("playback_options", 0).getString("delivery_mode", "offline")
        return if (mode != "offline" && profile.useBank(path) && !path.startsWith("pauses/") && !path.endsWith("/spelling.mp3") && !path.contains("/sense_") && !path.contains("/pos-") && DeliveryAudioProvider.available(context))
            DeliveryAudioProvider.wrap(context, path, fallback, profile.gapMs) else fallback
    }

    private fun localUriFor(path: String, profile: VoiceProfile): android.net.Uri? =
        if (path.startsWith("pauses/")) android.net.Uri.parse("asset:///$path")
        else if (profile.useBank(path) && assetExists(path)) android.net.Uri.parse("asset:///$path")
        else if (plans.has(path)) SyntheticSpeechProvider.uriFor(context, profile.mark(path))
        else null

    private fun exists(path: String): Boolean = assetExists(path) || plans.has(path)

    fun pathFor(word: WordEntry, step: PlaybackStep, accent: Accent): String? {
        val item = byId[word.id] ?: return null
        val english = item.optJSONObject(if (accent == Accent.US) "us" else "uk")
        val relative = when (step.kind) {
            StepKind.WORD -> english?.optString("word")
            StepKind.SPELLING -> english?.optString("spelling")
            StepKind.MEANING -> item.optJSONObject("zh")?.optString("definitions")
            StepKind.CORE_GLOSS -> item.optJSONObject("zh")?.optString("definitions")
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
        return relative?.takeIf { it.isNotBlank() && it != "null" && exists(it) }
    }

    private val cardRoutes by lazy {
        context.assets.open("data/card_routes.json").bufferedReader().use { JSONObject(it.readText()) }
    }

    internal fun sentence(id: String, accent: Accent, profile: VoiceProfile, language: String): EssaySpeechCatalog.Prepared {
        val row = cardRoutes.getJSONObject(id)
        val uris = buildList {
            if (language != "中文") add(requireNotNull(uriFor(row.getString(if (accent == Accent.UK) "englishUk" else "english"), profile)))
            if (language == "双语") add(silence(350))
            if (language != "英文") add(requireNotNull(uriFor(row.getString("chinese"), profile)))
        }
        return EssaySpeechCatalog.Prepared(id, uris, emptyList())
    }

    private val grouped by lazy {
        context.assets.open("data/grouped_meanings.json").bufferedReader().use { JSONObject(it.readText()) }
    }

    fun silence(milliseconds: Int): android.net.Uri = android.net.Uri.Builder().scheme("content")
        .authority("${context.packageName}.synthetic").appendPath("pause")
        .appendPath("${milliseconds.coerceIn(0,10000)}.wav").build()

    fun partsFor(word: WordEntry, step: PlaybackStep, accent: Accent, profile: VoiceProfile,
        options: StudyOptions, groupIndex: Int? = null): List<android.net.Uri> {
        if (step.kind in setOf(StepKind.MEANING, StepKind.CORE_GLOSS)) {
            val groups = grouped.optJSONArray(word.id) ?: error("此词缺少分组朗读数据")
            return buildList {
                for (i in 0 until groups.length()) {
                    if (groupIndex != null && groupIndex != i) continue
                    val group = groups.getJSONObject(i)
                    add(requireNotNull(uriFor(group.getString("label"), profile)))
                    if (options.posGap > 0) add(silence(options.posGap))
                    val senses = group.getJSONArray("senses")
                    val count = if (options.meaningLimit == 0) senses.length() else minOf(options.meaningLimit, senses.length())
                    for (n in 0 until count) {
                        add(requireNotNull(uriFor(senses.getString(n), profile)))
                        if (n < count - 1 && options.meaningGap > 0) add(silence(options.meaningGap))
                    }
                    if (i < groups.length() - 1 && options.groupGap > 0) add(silence(options.groupGap))
                }
            }
        }
        val playbackProfile = if (step.kind == StepKind.SPELLING && options.classroomLetters)
            profile.copy(gapMs = (profile.gapMs + 90).coerceAtMost(800)) else profile
        val path = pathFor(word, step, accent) ?: error("此词缺少发音数据")
        return listOf(requireNotNull(uriFor(path, playbackProfile)))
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
