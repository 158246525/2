package com.wordrecall.app.audio

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.wordrecall.app.playback.Accent
import com.wordrecall.app.playback.RecallEngine
import com.wordrecall.app.playback.ScheduledWord
import com.wordrecall.app.playback.StepKind
import com.wordrecall.app.service.LearningPlaybackService
import java.util.concurrent.Executor

/** The service owns the complete playlist; the Activity only observes it and sends controls. */
class LearningAudioBridge(
    context: Context,
    private val catalog: AudioAssetCatalog,
    private val onMissingAsset: (String) -> Unit,
    private val onPlayerError: (String) -> Unit,
    private val onPosition: (Int, Int) -> Unit,
    private val onPaused: (Boolean) -> Unit,
    private val onFinished: () -> Unit,
) {
    private var controller: MediaController? = null
    private var pending: ((MediaController) -> Unit)? = null
    private var signature: String? = null
    private var essayPosition: ((Int) -> Unit)? = null
    private var clipFinished: (() -> Unit)? = null
    private var released = false
    private val main = Handler(Looper.getMainLooper())
    private val token = SessionToken(context.applicationContext, ComponentName(context, LearningPlaybackService::class.java))
    private val future = MediaController.Builder(context.applicationContext, token).buildAsync()
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (signature == null || player.currentMediaItem?.mediaId?.startsWith("$signature/") != true) return
            if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_ENDED) {
                val clipDone = clipFinished
                stop()
                if (clipDone != null) clipDone() else onFinished()
                return
            }
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) || events.contains(Player.EVENT_POSITION_DISCONTINUITY)) position(player)
            if (events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)) onPaused(!player.playWhenReady)
        }
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            onPaused(true)
            this@LearningAudioBridge.onPlayerError(error.errorCodeName)
        }
    }

    init {
        future.addListener({
            if (!released) runCatching { future.get() }.onSuccess { player ->
                controller = player
                player.addListener(listener)
                pending?.also { pending = null; it(player) }
            }.onFailure { onPlayerError(it.message ?: "无法连接后台播放服务") }
        }, Executor { command -> main.post(command) })
    }

    fun load(queue: List<ScheduledWord>, engine: RecallEngine, accent: Accent, recallMillis: Long, queueIndex: Int, stepIndex: Int, play: Boolean, restore: Boolean = false, profile: VoiceProfile = VoiceProfile()) {
        val stepLists = queue.map(engine::stepsFor)
        val key = buildString {
            append(profile.key).append(':').append(accent.name).append(':').append(recallMillis).append(':')
            queue.forEach { append(it.word.id).append('@').append(it.dueCycle).append(';') }
            stepLists.forEach { steps ->
                append('|')
                steps.forEach { append(it.kind.name).append('@').append(it.ordinal).append('@').append(it.exampleIndex).append(';') }
            }
        }
        val id = java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(java.util.Locale.ROOT, it.toInt() and 255) }
        val paths = mutableMapOf<Triple<String, StepKind, Int>, String?>()
        var start = -1
        val items = ArrayList<MediaItem>()
        for ((q, scheduled) in queue.withIndex()) {
            val word = scheduled.word
            for ((s, step) in stepLists[q].withIndex()) {
                val path = if (step.kind == StepKind.RECALL || step.kind == StepKind.BREATH) {
                    "pauses/recall-${if (step.kind == StepKind.BREATH) 1000 else recallMillis}.mp3"
                } else {
                    val k = Triple(word.id, step.kind, if (step.kind in setOf(StepKind.EXAMPLE, StepKind.TRANSLATION)) step.exampleIndex else 0)
                    if (!paths.containsKey(k)) paths[k] = catalog.pathFor(word, step, accent)
                    paths[k]
                }
                if (path == null) {
                    stop()
                    onPaused(true)
                    onMissingAsset(word.word)
                    return
                }
                if (q == queueIndex && s == stepIndex) start = items.size
                val asset = catalog.uriFor(path, profile) ?: run { onPaused(true); onMissingAsset(word.word); return }
                items += MediaItem.Builder().setUri(asset)
                    .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(asset).build())
                    .setMediaId("$id/$q/$s")
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(word.word).setArtist("高频英语记忆")
                        .setExtras(Bundle().apply {
                            putString(LearningPlaybackService.WORD_ID_KEY, word.id)
                            putString(LearningPlaybackService.STEP_KIND_KEY, step.kind.name)
                        }).build())
                    .build()
            }
        }
        if (start !in items.indices) return
        val action: (MediaController) -> Unit = { player ->
            signature = id
            essayPosition = null
            clipFinished = null
            if (restore && player.currentMediaItem?.mediaId?.startsWith("$id/") == true && player.playbackState != Player.STATE_ENDED) {
                position(player)
                onPaused(!player.playWhenReady)
            } else {
                player.playWhenReady = play
                player.setMediaItems(items, start, C.TIME_UNSET)
                player.prepare()
                onPaused(!play)
            }
        }
        controller?.let(action) ?: run { pending = action }
    }

    internal fun playEssay(plan: EssaySpeechCatalog.Prepared, title: String, start: Int,
        onSentence: (Int) -> Unit, onClipFinished: (() -> Unit)? = null) {
        if (start !in plan.uris.indices) return
        val id = "essay-" + plan.key
        val items = plan.uris.mapIndexed { i, uri ->
            MediaItem.Builder().setUri(uri)
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
                .setMediaId("$id/$i/0")
                .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist("作文离线朗读").build())
                .build()
        }
        val action: (MediaController) -> Unit = { player ->
            signature = id
            essayPosition = onSentence
            clipFinished = onClipFinished
            player.playWhenReady = true
            player.setMediaItems(items, start, C.TIME_UNSET)
            player.prepare()
            onPaused(false)
        }
        controller?.let(action) ?: run { pending = action }
    }

    private fun position(player: Player) {
        val id = player.currentMediaItem?.mediaId?.split('/') ?: return
        val q = id.getOrNull(1)?.toIntOrNull() ?: return
        val s = id.getOrNull(2)?.toIntOrNull() ?: return
        essayPosition?.let { it(q) } ?: onPosition(q, s)
    }

    fun seek(wordIndex: Int, stepIndex: Int, play: Boolean): Boolean {
        val player = controller ?: return false
        for (i in 0 until player.mediaItemCount) {
            if (player.getMediaItemAt(i).mediaId == "$signature/$wordIndex/$stepIndex") {
                player.seekTo(i, 0)
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.playWhenReady = play
                return true
            }
        }
        return false
    }

    fun pause() { controller?.pause() }
    fun resume(): Boolean {
        val player = controller ?: return false
        if (player.currentMediaItem == null) return false
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
        return true
    }

    fun stop() {
        pending = null
        signature = null
        essayPosition = null
        clipFinished = null
        controller?.let { it.pause(); it.stop(); it.clearMediaItems() }
    }

    fun release() {
        released = true
        pending = null
        controller?.removeListener(listener)
        MediaController.releaseFuture(future)
        controller = null
    }
}
