package com.wordrecall.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Offline essay library. Sentence segmentation is conservative and preserves original text. */
class EssayStore(context: Context) {
    private val prefs = context.getSharedPreferences("essay_library_v1", Context.MODE_PRIVATE)

    data class Essay(val id: String, val title: String, val text: String, val sentences: List<String>, val translations: List<String> = emptyList())

    fun all(): List<Essay> {
        val array = runCatching { JSONArray(prefs.getString(KEY, "[]")) }.getOrDefault(JSONArray())
        return (0 until array.length()).mapNotNull { i ->
            runCatching {
                val item = array.getJSONObject(i)
                val text = item.optString("text")
                Essay(item.optString("id"), item.optString("title"), text, splitSentences(text), translations(item))
            }.getOrNull()
        }
    }

    fun add(title: String, text: String, notes: List<String> = emptyList()): Essay? {
        val normalized = text.trim().replace(Regex("\\s+"), " ")
        if (normalized.isBlank()) return null
        val essay = Essay(UUID.randomUUID().toString(), title.trim().ifBlank { "未命名作文" }, normalized, splitSentences(normalized), notes.map { it.trim() })
        val next = all().toMutableList().apply { add(0, essay) }
        save(next)
        return essay
    }

    fun remove(id: String) = save(all().filterNot { it.id == id })

    fun exportJson(): JSONArray = JSONArray().also { out ->
        all().forEach { out.put(JSONObject().put("id", it.id).put("title", it.title).put("text", it.text).put("translations", JSONArray(it.translations))) }
    }

    fun importJson(array: JSONArray) {
        val imported = (0 until array.length()).mapNotNull { i ->
            runCatching {
                val item = array.getJSONObject(i)
                val text = item.getString("text").trim()
                if (text.isBlank()) return@runCatching null
                Essay(item.optString("id").ifBlank { UUID.randomUUID().toString() }, item.optString("title", "未命名作文"), text, splitSentences(text), translations(item))
            }.getOrNull()
        }
        val merged = (imported + all()).distinctBy { it.id }
        save(merged)
    }

    private fun save(essays: List<Essay>) {
        val array = JSONArray()
        essays.forEach { array.put(JSONObject().put("id", it.id).put("title", it.title).put("text", it.text).put("translations", JSONArray(it.translations))) }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    private fun translations(item: JSONObject): List<String> {
        val array = item.optJSONArray("translations") ?: return emptyList()
        return List(array.length()) { array.optString(it) }
    }

    fun preview(text: String): List<String> = splitSentences(text.trim().replace(Regex("\\s+"), " "))

    private fun splitSentences(text: String): List<String> =
        text.trim().split(Regex("(?<=[.!?])\\s+(?=[A-Z\\\"'])|(?<=。|！|？)\\s*"))
            .map { it.trim() }.filter { it.isNotBlank() }

    private companion object { const val KEY = "essays" }
}
