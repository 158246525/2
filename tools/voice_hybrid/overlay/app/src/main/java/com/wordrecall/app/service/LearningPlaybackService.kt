package com.wordrecall.app.service

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import android.os.Process
import android.content.pm.ApplicationInfo
import android.util.Log
import com.wordrecall.app.data.LearningProgressStore
import com.wordrecall.app.audio.SyntheticSpeechProvider
import com.wordrecall.app.audio.DeliveryAudioProvider
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** MediaSessionService keeps playback alive with a system media notification while the screen is off. */
class LearningPlaybackService : MediaSessionService() {
    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null

    private val preferences by lazy { getSharedPreferences("playback_options", 0) }
    private val preferenceListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in setOf("voice_rate", "spelling_rate", "chinese_rate")) {
            android.os.Handler(android.os.Looper.getMainLooper()).post { updateSpeed() }
        }
    }
    private fun updateSpeed() {
        val current = player ?: return
        val extras = current.currentMediaItem?.mediaMetadata?.extras
        val kind = extras?.getString(STEP_KIND_KEY)
        val key = when (kind) {
            "SPELLING" -> "spelling_rate"
            "MEANING", "CORE_GLOSS", "TRANSLATION" -> "chinese_rate"
            else -> "voice_rate"
        }
        val rate = if (extras?.getBoolean("silent") == true || kind in setOf("BREATH","RECALL")) 1f
            else preferences.getInt(key,100).coerceIn(70,150) / 100f
        current.setPlaybackSpeed(rate)
    }
    override fun onCreate() {
        super.onCreate()
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        val audioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build()
        player = ExoPlayer.Builder(this).build().apply {
            setAudioAttributes(audioAttributes, true)
            setHandleAudioBecomingNoisy(true)
            setWakeMode(C.WAKE_MODE_LOCAL)
            repeatMode = Player.REPEAT_MODE_OFF
            val progress = LearningProgressStore(this@LearningPlaybackService)
            val debug = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
            addListener(object : Player.Listener {
                private var lastExposure: String? = null

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    this@LearningPlaybackService.player?.let { active ->
                        val next = (active.currentMediaItemIndex + 1 until minOf(active.mediaItemCount, active.currentMediaItemIndex + 7))
                            .mapNotNull { active.getMediaItemAt(it).requestMetadata.mediaUri }
                        DeliveryAudioProvider.prefetch(this@LearningPlaybackService, next)
                        SyntheticSpeechProvider.prefetch(this@LearningPlaybackService, next)
                    }
                    updateSpeed()
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (debug) Log.e("WordRecallPlayback", "Local audio playback failed: ${error.errorCodeName}", error)
                }

                override fun onEvents(player: Player, events: Player.Events) {
                    if (player.mediaItemCount == 0) lastExposure = null
                    if (debug && (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) ||
                            events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) ||
                            events.contains(Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED))) {
                        Log.d("WordRecallPlayback", "state=${player.playbackState} playing=${player.isPlaying} ready=${player.playWhenReady} suppression=${player.playbackSuppressionReason}")
                    }
                    if (!player.isPlaying || (!events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) && !events.contains(Player.EVENT_IS_PLAYING_CHANGED))) return
                    val item = player.currentMediaItem ?: return
                    val cursor = item.mediaId.split('/')
                    if (cursor.size < 3) return
                    val wordId = item.mediaMetadata.extras?.getString(WORD_ID_KEY)
                    val exposureKey = "${cursor[0]}/${cursor[1]}"
                    if (wordId != null && exposureKey != lastExposure && item.requestMetadata.mediaUri?.path?.startsWith("/audio/") == true) {
                        progress.recordExposure(wordId)
                        lastExposure = exposureKey
                    }
                    if (debug) {
                        val kind = item.mediaMetadata.extras?.getString(STEP_KIND_KEY).orEmpty()
                        val uri = item.requestMetadata.mediaUri
                        val medium = uri?.scheme.orEmpty()
                        val voice = uri?.pathSegments?.takeIf { it.firstOrNull() == "audio" }
                            ?.getOrNull(1)?.takeIf { it in setOf("en-us", "en-uk", "zh") }.orEmpty()
                        Log.d("WordRecallPlayback", "playing queue=${cursor[1]} step=${cursor[2]} kind=$kind media=$medium voice=$voice")
                    }
                }
            })
        }
        mediaSession = MediaSession.Builder(this, player!!).setCallback(object : MediaSession.Callback {
            override fun onAddMediaItems(
                mediaSession: MediaSession,
                controller: MediaSession.ControllerInfo,
                mediaItems: List<MediaItem>,
            ): ListenableFuture<List<MediaItem>> {
                if (controller.uid != Process.myUid()) {
                    return Futures.immediateFailedFuture(SecurityException("Only the learning app may supply audio"))
                }
                val resolved = ArrayList<MediaItem>(mediaItems.size)
                for (item in mediaItems) {
                    val asset = item.requestMetadata.mediaUri
                    if (asset == null || (!LOCAL_AUDIO.matches(asset.toString()) && !SyntheticSpeechProvider.accepts(this@LearningPlaybackService, asset) && !DeliveryAudioProvider.accepts(this@LearningPlaybackService, asset))) {
                        return Futures.immediateFailedFuture(IllegalArgumentException("Expected a bundled MP3"))
                    }
                    resolved += item.buildUpon().setUri(asset).build()
                }
                return Futures.immediateFuture(resolved)
            }
        }).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession.takeIf { controllerInfo.uid == Process.myUid() || controllerInfo.isTrusted }

    companion object {
        internal const val STEP_KIND_KEY = "step_kind"
        const val WORD_ID_KEY = "wordrecall_word_id"
        private val LOCAL_AUDIO = Regex("asset:///((audio/(en-us|en-uk|zh)/[a-z0-9-]+/[a-z0-9_]+)|(pauses/recall-(1000|2500|3500)))[.]mp3")
    }

    override fun onDestroy() {
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        mediaSession?.release()
        mediaSession = null
        player?.release()
        player = null
        super.onDestroy()
    }
}
