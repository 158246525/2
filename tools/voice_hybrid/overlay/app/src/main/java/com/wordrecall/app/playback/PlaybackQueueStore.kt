package com.wordrecall.app.playback

import android.content.Context
import com.wordrecall.app.data.WordEntry
import org.json.JSONArray
import org.json.JSONObject

/** Persists the ordered queue and exact step cursor using stable word IDs. */
class PlaybackQueueStore(context: Context) {
    private val prefs = context.getSharedPreferences("playback_checkpoint_v1", Context.MODE_PRIVATE)

    data class SavedPlayback(
        val queue: List<ScheduledWord>,
        val queueIndex: Int,
        val stepIndex: Int,
        val accent: Accent,
        val mode: String,
        val stageOrder: List<PlaybackStage>,
    )

    fun save(queue: List<ScheduledWord>, queueIndex: Int, stepIndex: Int, accent: Accent, mode: String, stageOrder: List<PlaybackStage>) {
        if (queue.isEmpty()) {
            prefs.edit().remove(KEY).apply()
            return
        }
        val entries = JSONArray()
        queue.forEach { scheduled ->
            entries.put(JSONObject()
                .put("id", scheduled.word.id)
                .put("cycle", scheduled.dueCycle)
                .put("priority", scheduled.priority)
                .put("review", scheduled.isReview)
                .put("example_index", scheduled.exampleIndex))
        }
        val root = JSONObject()
            .put("queue", entries)
            .put("queue_index", queueIndex.coerceIn(0, queue.lastIndex))
            .put("step_index", stepIndex.coerceAtLeast(0))
            .put("accent", accent.name)
            .put("mode", mode)
            .put("stage_order", stageOrder.joinToString(",") { it.name })
        prefs.edit().putString(KEY, root.toString()).apply()
    }

    fun restore(words: List<WordEntry>): SavedPlayback? {
        val raw = prefs.getString(KEY, null) ?: return null
        return runCatching {
            val root = JSONObject(raw)
            val wordMap = words.associateBy { it.id }
            val source = root.getJSONArray("queue")
            val restored = mutableListOf<ScheduledWord>()
            for (i in 0 until source.length()) {
                val item = source.getJSONObject(i)
                val word = wordMap[item.getString("id")] ?: throw IllegalStateException("词库中不存在 ${item.optString("id")}")
                restored.add(ScheduledWord(word, item.optInt("cycle"), item.optInt("priority"), item.optBoolean("review"), item.optInt("example_index")))
            }
            if (restored.isEmpty()) return null
            val queueIndex = root.optInt("queue_index").coerceIn(0, restored.lastIndex)
            val stepIndex = root.optInt("step_index").coerceAtLeast(0)
            val accent = if (root.optString("accent") == Accent.UK.name) Accent.UK else Accent.US
            val mode = root.optString("mode", "高频记忆").takeIf { it in (PLAYBACK_MODES + LEGACY_RECALL_MODE) } ?: "高频记忆"
            SavedPlayback(restored, queueIndex, stepIndex, accent, mode, PlaybackStage.decode(root.optString("stage_order")))
        }.getOrNull()
    }

    fun exportSnapshot(): JSONObject? = prefs.getString(KEY, null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun importSnapshot(snapshot: JSONObject?) {
        if (snapshot == null) clear() else prefs.edit().putString(KEY, snapshot.toString()).apply()
    }

    fun clear() { prefs.edit().remove(KEY).apply() }

    private companion object { const val KEY = "active_learning_queue" }
}
