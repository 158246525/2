package com.wordrecall.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Local, offline progress store keyed only by stable word IDs. */
class LearningProgressStore(context: Context) {
    private val prefs = context.getSharedPreferences("learning_progress_v1", Context.MODE_PRIVATE)

    fun masteredIds(): Set<String> = prefs.getStringSet(KEY_MASTERED, emptySet())?.toSet() ?: emptySet()
    fun favoriteIds(): Set<String> = prefs.getStringSet(KEY_FAVORITES, emptySet())?.toSet() ?: emptySet()

    fun dailyFavoriteIds(): Set<String> = prefs.getStringSet(KEY_DAILY_FAVORITES, emptySet())?.toSet() ?: emptySet()

    fun toggleDailyFavorite(cardId: String): Set<String> {
        val current = dailyFavoriteIds()
        val next = if (cardId in current) current - cardId else current + cardId
        prefs.edit().putStringSet(KEY_DAILY_FAVORITES, next).apply()
        return next
    }

    fun setMastered(wordId: String, mastered: Boolean) {
        val ids = masteredIds().toMutableSet()
        if (mastered) ids.add(wordId) else ids.remove(wordId)
        prefs.edit().putStringSet(KEY_MASTERED, ids).apply()
        record(wordId, if (mastered) "mastered" else "unmastered")
    }

    fun toggleFavorite(wordId: String): Boolean {
        val ids = favoriteIds().toMutableSet()
        val nowFavorite = if (ids.contains(wordId)) { ids.remove(wordId); false } else { ids.add(wordId); true }
        prefs.edit().putStringSet(KEY_FAVORITES, ids).apply()
        record(wordId, if (nowFavorite) "favorite_added" else "favorite_removed")
        return nowFavorite
    }

    fun exposedIds(): Set<String> {
        val all = runCatching { JSONObject(prefs.getString(KEY_STATS, "{}") ?: "{}") }.getOrDefault(JSONObject())
        return all.keys().asSequence().filter { (all.optJSONObject(it)?.optInt("exposures", 0) ?: 0) > 0 }.toSet()
    }

    fun recordExposure(wordId: String) = record(wordId, "exposures")
    fun recordReview(wordId: String, correct: Boolean) = record(wordId, if (correct) "correct_reviews" else "failed_reviews")

    fun weakWordIds(): Set<String> {
        val all = runCatching { JSONObject(prefs.getString(KEY_STATS, "{}") ?: "{}") }.getOrDefault(JSONObject())
        return buildSet {
            val keys = all.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val item = all.optJSONObject(id) ?: continue
                if (item.optInt("failed_reviews") > item.optInt("correct_reviews")) add(id)
            }
        }
    }

    fun stats(wordId: String): WordStats {
        val all = JSONObject(prefs.getString(KEY_STATS, "{}") ?: "{}")
        val o = all.optJSONObject(wordId) ?: JSONObject()
        return WordStats(
            exposures = o.optInt("exposures"),
            correctReviews = o.optInt("correct_reviews"),
            failedReviews = o.optInt("failed_reviews"),
            lastSeenEpochMs = o.optLong("last_seen")
        )
    }

    fun saveCursor(wordId: String?, cycle: Int, stepIndex: Int, queueIndex: Int) {
        val editor = prefs.edit()
        if (wordId == null) editor.remove(KEY_CURSOR) else editor.putString(KEY_CURSOR,
            JSONObject().put("word_id", wordId).put("cycle", cycle).put("step_index", stepIndex).put("queue_index", queueIndex).toString())
        editor.apply()
    }

    fun cursorJson(): JSONObject? = prefs.getString(KEY_CURSOR, null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun exportSnapshot(): JSONObject {
        val stats = runCatching { JSONObject(prefs.getString(KEY_STATS, "{}") ?: "{}") }.getOrDefault(JSONObject())
        val cursor = cursorJson()
        return JSONObject()
            .put("mastered_ids", JSONArray(masteredIds().sorted()))
            .put("favorite_ids", JSONArray(favoriteIds().sorted()))
            .put("daily_favorite_ids", JSONArray(dailyFavoriteIds().sorted()))
            .put("word_stats", stats)
            .put("playback_cursor", cursor ?: JSONObject.NULL)
    }

    fun importSnapshot(snapshot: JSONObject) {
        fun readIds(key: String): Set<String> {
            val array = snapshot.optJSONArray(key) ?: JSONArray()
            return buildSet { for (i in 0 until array.length()) array.optString(i).takeIf { it.isNotBlank() }?.let(::add) }
        }
        val editor = prefs.edit()
            .putStringSet(KEY_MASTERED, readIds("mastered_ids"))
            .putStringSet(KEY_FAVORITES, readIds("favorite_ids"))
            .putStringSet(KEY_DAILY_FAVORITES, readIds("daily_favorite_ids"))
            .putString(KEY_STATS, (snapshot.optJSONObject("word_stats") ?: JSONObject()).toString())
        val cursor = snapshot.optJSONObject("playback_cursor")
        if (cursor == null) editor.remove(KEY_CURSOR) else editor.putString(KEY_CURSOR, cursor.toString())
        editor.apply()
    }

    private fun record(wordId: String, field: String) {
        val all = runCatching { JSONObject(prefs.getString(KEY_STATS, "{}") ?: "{}") }.getOrDefault(JSONObject())
        val item = all.optJSONObject(wordId) ?: JSONObject()
        if (field == "last_seen") item.put(field, System.currentTimeMillis())
        else item.put(field, item.optInt(field) + 1)
        item.put("last_seen", System.currentTimeMillis())
        all.put(wordId, item)
        prefs.edit().putString(KEY_STATS, all.toString()).apply()
    }

    data class WordStats(val exposures: Int, val correctReviews: Int, val failedReviews: Int, val lastSeenEpochMs: Long)

    private companion object {
        const val KEY_MASTERED = "mastered_ids"
        const val KEY_FAVORITES = "favorite_ids"
        const val KEY_DAILY_FAVORITES = "daily_favorite_ids"
        const val KEY_STATS = "word_stats"
        const val KEY_CURSOR = "playback_cursor"
    }
}
