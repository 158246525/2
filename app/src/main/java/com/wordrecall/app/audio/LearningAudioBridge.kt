package com.wordrecall.app.audio

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executor
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.wordrecall.app.data.WordEntry
import com.wordrecall.app.playback.Accent
import com.wordrecall.app.playback.PlaybackStep
import com.wordrecall.app.playback.StepKind
import com.wordrecall.app.service.LearningPlaybackService

/**
 * Activity-side adapter for the MediaSessionService. It plays packaged assets only.
 * Missing audio is surfaced to the UI; there is deliberately no Android TTS fallback.
 */
class LearningAudioBridge(
    private val context: Context,
    private val catalog: AudioAssetCatalog,
    private val onMissingAsset: (String) -> Unit,
    private val onPlayerError: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private var controller: MediaController? = null
    private var pending: (() -> Unit)? = null
    private var endedCallback: (() -> Unit)? = null
    private var released = false
    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                val callback = endedCallback
                endedCallback = null
                callback?.invoke()
            }
        }
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            this@LearningAudioBridge.onPlayerError(error.errorCodeName)
        }
    }

    init { connect() }

    private fun connect() {
        val token = SessionToken(context, ComponentName(context, LearningPlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            runCatching { future.get() }.onSuccess { mediaController ->
                if (released) {
                    mediaController.release()
                    return@onSuccess
                }
                controller = mediaController
                mediaController.addListener(listener)
                pending?.also { pending = null; it.invoke() }
            }.onFailure { onPlayerError(it.message ?: "无法连接后台播放服务") }
        }, Executor { command -> main.post(command) })
    }

    fun play(word: WordEntry, step: PlaybackStep, accent: Accent, recallMillis: Long = 2500, onStepEnded: () -> Unit = {}): Boolean {
        val path = if (step.kind == StepKind.RECALL) {
            when (recallMillis) {
                1000L -> "pauses/recall-1000.mp3"
                3500L -> "pauses/recall-3500.mp3"
                else -> "pauses/recall-2500.mp3"
            }
        } else catalog.pathFor(word, step, accent)
        if (path == null) {
            onMissingAsset("${word.word} · ${step.kind.name}")
            return false
        }
        val action = {
            val player = controller
            if (player == null) {
                pending = { play(word, step, accent, recallMillis, onStepEnded) }
            } else {
                endedCallback = null
                player.stop()
                player.clearMediaItems()
                val mediaItem = MediaItem.Builder()
                    .setUri(Uri.parse("asset:///$path"))
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(word.word).setArtist("高频英语记忆").build())
                    .build()
                player.setMediaItem(mediaItem)
                endedCallback = onStepEnded
                player.prepare()
                player.play()
            }
        }
        if (controller == null) { pending = action; return true }
        action()
        return true
    }

    fun pause() { controller?.pause() }

    fun resume() {
        controller?.let { player ->
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.play()
        }
    }

    /** True only when a concrete media item is attached to the session. */
    fun hasCurrentMedia(): Boolean = controller?.currentMediaItem != null

    fun stop() {
        pending = null
        endedCallback = null
        controller?.stop()
        controller?.clearMediaItems()
    }

    fun release() {
        released = true
        stop()
        controller?.removeListener(listener)
        controller?.release()
        controller = null
    }
}
