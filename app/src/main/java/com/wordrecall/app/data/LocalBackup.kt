package com.wordrecall.app.data

import android.content.Context
import org.json.JSONObject
import com.wordrecall.app.playback.PlaybackQueueStore

/** Versioned portable backup for learning progress and imported essays. */
class LocalBackup(context: Context) {
    private val progress = LearningProgressStore(context)
    private val essays = EssayStore(context)
    private val queue = PlaybackQueueStore(context)

    fun exportString(): String = JSONObject()
        .put("format", "word-recall-backup")
        .put("version", 1)
        .put("created_at", System.currentTimeMillis())
        .put("progress", progress.exportSnapshot())
        .put("active_queue", queue.exportSnapshot() ?: JSONObject.NULL)
        .put("essays", essays.exportJson())
        .toString(2)

    fun importString(raw: String) {
        val root = JSONObject(raw)
        require(root.optString("format") == "word-recall-backup") { "文件格式不正确" }
        require(root.optInt("version") == 1) { "暂不支持此备份版本" }
        progress.importSnapshot(root.optJSONObject("progress") ?: JSONObject())
        queue.importSnapshot(root.optJSONObject("active_queue"))
        root.optJSONArray("essays")?.let(essays::importJson)
    }
}
