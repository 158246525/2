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
import com.wordrecall.app.StudyOptions
import com.wordrecall.app.playback.*
import com.wordrecall.app.service.LearningPlaybackService
import java.util.concurrent.Executor

/** One owner for learning, previews, sentences and essays. A new request invalidates all old work. */
class LearningAudioBridge(
    context: Context,
    private val catalog: AudioAssetCatalog,
    private val onMissingAsset: (String) -> Unit,
    private val onPlayerError: (String) -> Unit,
    private val onPosition: (Int, Int) -> Unit,
    private val onPaused: (Boolean) -> Unit,
    private val onFinished: () -> Unit,
) {
    private val app = context.applicationContext
    private var controller: MediaController? = null
    private var pending: ((MediaController) -> Unit)? = null
    private var signature: String? = null
    private var essayPosition: ((Int) -> Unit)? = null
    private var clipFinished: (() -> Unit)? = null
    private val requests = LatestPlaybackRequest()
    private var released = false
    private var preview = false
    private var nextWordAfterPause: Int? = null
    private val main = Handler(Looper.getMainLooper())
    private val future = MediaController.Builder(app, SessionToken(app,
        ComponentName(app, LearningPlaybackService::class.java))).buildAsync()
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (signature == null || player.currentMediaItem?.mediaId?.startsWith("$signature/") != true) return
            if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_ENDED) {
                val done = clipFinished
                stop()
                if (done != null) done() else onFinished()
                return
            }
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) || events.contains(Player.EVENT_POSITION_DISCONTINUITY)) position(player)
            if (events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)) onPaused(!player.playWhenReady)
        }
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            if (signature == null) return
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
        }, Executor { main.post(it) })
    }

    /** Call before asynchronous preparation, so the current sound stops at the tap. */
    fun beginRequest(): Long {
        val token = requests.begin()
        pending = null
        signature = null
        essayPosition = null
        clipFinished = null
        preview = false
        nextWordAfterPause = null
        controller?.let { it.pause(); it.stop(); it.clearMediaItems() }
        return token
    }
    fun isCurrent(token: Long) = !released && requests.isCurrent(token)

    private fun submit(token: Long, action: (MediaController) -> Unit) {
        if (!isCurrent(token)) return
        val guarded: (MediaController) -> Unit = { if (isCurrent(token)) action(it) }
        controller?.let(guarded) ?: run { pending = guarded }
    }
    private fun item(id: String, uri: Uri, title: String, kind: StepKind? = null, wordId: String? = null): MediaItem =
        MediaItem.Builder().setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaId(id).setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist("高频英语学习")
                .setExtras(Bundle().apply {
                    kind?.let { putString(LearningPlaybackService.STEP_KIND_KEY, it.name) }
                    wordId?.let { putString(LearningPlaybackService.WORD_ID_KEY, it) }
                    putBoolean("silent", uri.pathSegments.firstOrNull() == "pause" || uri.pathSegments.firstOrNull() == "pauses")
                }).build()).build()

    fun load(queue: List<ScheduledWord>, engine: RecallEngine, accent: Accent, recallMillis: Long,
        queueIndex: Int, stepIndex: Int, play: Boolean, restore: Boolean = false, profile: VoiceProfile = VoiceProfile()) {
        if (queueIndex !in queue.indices) return
        if (restore) {
            val restoreAction: (MediaController) -> Unit = { player ->
                val cursor = player.currentMediaItem?.mediaId?.split('/').orEmpty()
                val q = cursor.getOrNull(1)?.toIntOrNull()
                val valid = cursor.firstOrNull()?.startsWith("queue-") == true &&
                    q != null && q in queue.indices &&
                    player.currentMediaItem?.mediaMetadata?.extras?.getString(LearningPlaybackService.WORD_ID_KEY) == queue[q].word.id &&
                    player.playbackState != Player.STATE_ENDED
                if (valid) {
                    signature = cursor[0]; preview = false
                    position(player); onPaused(!player.playWhenReady)
                } else load(queue, engine, accent, recallMillis, queueIndex, stepIndex, play, false, profile)
            }
            controller?.let(restoreAction) ?: run { pending = restoreAction }
            return
        }
        val token = beginRequest()
        val id = "queue-$token"
        val options = StudyOptions.read(app.getSharedPreferences("playback_options", 0))
        val items = ArrayList<MediaItem>()
        var start = -1
        try {
            for ((q, scheduled) in queue.withIndex()) {
                if (!options.autoPlay && q != queueIndex) continue
                val steps = engine.stepsFor(scheduled)
                for ((s, step) in steps.withIndex()) {
                    if (q == queueIndex && s == stepIndex.coerceIn(0, steps.lastIndex)) start = items.size
                    val uris = if (step.kind in setOf(StepKind.RECALL, StepKind.BREATH))
                        listOf(catalog.silence(if (step.kind == StepKind.BREATH) 1000 else recallMillis.toInt()))
                    else catalog.partsFor(scheduled.word, step, accent, profile, options)
                    uris.forEachIndexed { part, uri ->
                        items += item("$id/$q/$s/$part", uri, scheduled.word.word, step.kind, scheduled.word.id)
                    }
                }
                if (options.wordGap > 0 && steps.isNotEmpty())
                    items += item("$id/$q/${steps.lastIndex}/gap", catalog.silence(options.wordGap),
                        scheduled.word.word, StepKind.BREATH)
            }
        } catch (error: Exception) {
            if (isCurrent(token)) { onPaused(true); onMissingAsset(error.message ?: queue[queueIndex].word.word) }
            return
        }
        if (start !in items.indices) return
        submit(token) { player ->
            signature = id
            preview = false
            clipFinished = if (!options.autoPlay) ({
                if (queueIndex < queue.lastIndex) { nextWordAfterPause = queueIndex + 1; onPaused(true) }
                else onFinished()
            }) else null
            player.setMediaItems(items, start, C.TIME_UNSET)
            player.prepare()
            player.playWhenReady = play
            onPaused(!play)
        }
    }

    fun playWord(word: com.wordrecall.app.data.WordEntry, kind: StepKind, accent: Accent,
        profile: VoiceProfile, group: Int? = null, finished: () -> Unit = {}) {
        val token = beginRequest()
        val options = StudyOptions.read(app.getSharedPreferences("playback_options", 0))
        runCatching {
            val step = PlaybackStep(kind)
            val uris = catalog.partsFor(word, step, accent, profile, options, group).toMutableList()
            if (kind == StepKind.SPELLING && options.spellWhole) {
                uris += catalog.silence(160)
                uris += catalog.partsFor(word, PlaybackStep(StepKind.WORD), accent, profile, options)
            }
            val id = "preview-$token"
            val items = uris.mapIndexed { index, uri ->
                val actualKind = if (kind == StepKind.SPELLING && options.spellWhole && index == uris.lastIndex) StepKind.WORD else kind
                item("$id/0/0/$index", uri, word.word, actualKind)
            }
            submit(token) { player ->
                signature = id; preview = true; clipFinished = { onPaused(true); finished() }
                player.setMediaItems(items)
                player.prepare(); player.play()
                onPaused(false)
            }
        }.onFailure { if (isCurrent(token)) { onPaused(true); onPlayerError(it.message ?: "暂时无法点读") } }
    }

    internal fun playEssay(plan: EssaySpeechCatalog.Prepared, title: String, start: Int,
        onSentence: (Int) -> Unit, onClipFinished: (() -> Unit)? = null, request: Long? = null) {
        val token = request ?: beginRequest()
        if (!isCurrent(token) || start !in plan.uris.indices) return
        val id = "essay-$token"
        val items = plan.uris.mapIndexed { i, uri -> item("$id/$i/0/0", uri, title,
            if (uri.pathSegments.getOrNull(1) == "zh") StepKind.TRANSLATION else StepKind.EXAMPLE) }
        submit(token) { player ->
            signature = id; preview = true; essayPosition = onSentence
            clipFinished = { onPaused(true); onClipFinished?.invoke() }
            player.setMediaItems(items, start, C.TIME_UNSET)
            player.prepare(); player.play()
            onPaused(false)
        }
    }
    private fun position(player: Player) {
        val cursor = player.currentMediaItem?.mediaId?.split('/') ?: return
        val q = cursor.getOrNull(1)?.toIntOrNull() ?: return
        val s = cursor.getOrNull(2)?.toIntOrNull() ?: return
        if (essayPosition != null) essayPosition?.invoke(q) else if (!preview) onPosition(q, s)
    }
    fun seek(wordIndex: Int, stepIndex: Int, play: Boolean): Boolean {
        if (preview) { stop(); return false }
        val player = controller ?: return false
        val prefix = "$signature/$wordIndex/$stepIndex/"
        for (i in 0 until player.mediaItemCount) {
            if (player.getMediaItemAt(i).mediaId.startsWith(prefix)) {
                player.seekTo(i, 0)
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.playWhenReady = play
                return true
            }
        }
        return false
    }
    fun takeNextWord(): Int? = nextWordAfterPause.also { nextWordAfterPause = null }
    fun pause() { pending = null; controller?.pause(); onPaused(true) }
    fun resume(): Boolean {
        if (preview) { stop(); return false }
        val player = controller ?: return false
        if (player.currentMediaItem == null || player.playbackState == Player.STATE_ENDED) return false
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
        return true
    }
    fun stop() { beginRequest() }
    fun release() {
        released = true; requests.begin(); pending = null
        controller?.removeListener(listener)
        MediaController.releaseFuture(future)
        controller = null
    }
}
