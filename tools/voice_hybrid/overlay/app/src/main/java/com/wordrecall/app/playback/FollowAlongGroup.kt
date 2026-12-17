package com.wordrecall.app.playback

import android.content.Context
import com.wordrecall.app.data.WordEntry
import org.json.JSONArray
import org.json.JSONObject

internal const val FOLLOW_ALONG_MODE = "轻松跟读"
internal const val LEGACY_RECALL_MODE = "高频记忆"
internal val PLAYBACK_MODES = listOf(FOLLOW_ALONG_MODE, "强化训练", "快速浏览")

/** Random once, then retain the same order on three distinct local learning days. */
internal data class FollowAlongGroup(val ids: List<String>, val days: Set<Long>) {
    fun reusableOn(day: Long) = day in days || days.size < 3
}

internal fun reusableFollowAlongWords(
    previous: FollowAlongGroup?, bank: List<WordEntry>, mastered: Set<String>, day: Long,
): List<WordEntry> {
    if (previous == null || !previous.reusableOn(day)) return emptyList()
    val byId = bank.filterNot { it.id in mastered }.associateBy { it.id }
    return previous.ids.distinct().mapNotNull(byId::get)
}

internal fun selectFollowAlongGroup(
    previous: FollowAlongGroup?, bank: List<WordEntry>, available: List<WordEntry>,
    mastered: Set<String>, day: Long, count: Int, shuffle: Boolean,
): FollowAlongGroup {
    val saved = reusableFollowAlongWords(previous, bank, mastered, day)
    if (saved.isNotEmpty()) return FollowAlongGroup(saved.map { it.id }, previous!!.days + day)
    return FollowAlongGroup(chooseVocabulary(available, count, shuffle).map { it.id }, setOf(day))
}

internal class FollowAlongGroupStore(context: Context) {
    private val prefs = context.getSharedPreferences("follow_along_group_v1", Context.MODE_PRIVATE)

    fun read(key: String): FollowAlongGroup? =
        prefs.getString(key, null)?.let { raw -> runCatching {
            val root = JSONObject(raw)
            val ids = root.getJSONArray("ids")
            val days = root.getJSONArray("days")
            FollowAlongGroup((0 until ids.length()).map(ids::getString), (0 until days.length()).map(days::getLong).toSet())
        }.getOrNull() }

    fun save(key: String, group: FollowAlongGroup) {
        if (group.ids.isEmpty()) return
        val root = JSONObject().put("ids", JSONArray(group.ids)).put("days", JSONArray(group.days.sorted()))
        prefs.edit().putString(key, root.toString()).apply()
    }
}
