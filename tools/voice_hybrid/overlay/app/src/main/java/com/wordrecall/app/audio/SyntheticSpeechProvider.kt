package com.wordrecall.app.audio

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import java.io.File
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.json.JSONObject
import kotlin.math.max

/** Engineering candidate only: synthetic local fallback for the packaged, verified phoneme plans. */
class SyntheticSpeechProvider : ContentProvider() {
    private val lock = Any()
    private val letterCache = LinkedHashMap<Pair<Int, String>, FloatArray>()
    private val letterBanks = mutableMapOf<Int, Map<String, FloatArray>>()
    private val app get() = requireNotNull(context).applicationContext
    private val bundle by lazy {
        JSONObject(app.assets.open("offline_voice/plans.json").bufferedReader().use { it.readText() })
    }
    private val entries by lazy { bundle.getJSONObject("entries") }
    private val engine by lazy {
        OfflineTts(assetManager = app.assets, config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = "offline_voice/model.int8.onnx",
                    voices = "offline_voice/voices.bin",
                    tokens = "offline_voice/tokens.txt",
                ), numThreads = 2,
            )
        ))
    }

    override fun onCreate() = true
    override fun getType(uri: Uri) = "audio/wav"

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor = synchronized(lock) {
        if (mode != "r" || !accepts(app, uri)) throw FileNotFoundException("Unsupported synthetic audio path")
        val assetPath = uri.pathSegments.joinToString("/")
        val isEssay = uri.pathSegments.firstOrNull() == "essay"
        val plan = (if (isEssay) EssaySpeechCatalog.planFor(uri.pathSegments) else entries.optJSONObject(assetPath))
            ?: throw FileNotFoundException("No local speech plan")
        val salt = if (isEssay) "essay-model-int8-v1" else bundle.getString("source_sha256")
        val digest = MessageDigest.getInstance("SHA-256").digest(
            ("$salt/$assetPath").toByteArray(Charsets.UTF_8)
        ).joinToString("") { "%02x".format(it.toInt() and 255) }
        val dir = File(app.cacheDir, "synthetic_speech_v1").apply { mkdirs() }
        val clip = File(dir, "$digest.wav")
        if (clip.length() < 44L) {
            val phones = plan.getJSONArray("phones")
            val sid = plan.getInt("sid")
            val file = File.createTempFile("utterance", ".wav", dir)
            val debug = app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
            val startNs = System.nanoTime()
            // Report only speech type and timing, never an imported essay's text.
            val kind = when {
                isEssay -> "essay"
                plan.optBoolean("spelling") -> "spelling"
                else -> uri.lastPathSegment?.substringBeforeLast('.') ?: "unknown"
            }
            if (debug) android.util.Log.d("WordRecallSpeech", "Rendering $kind")
            try {
                if (plan.optBoolean("spelling")) {
                    val bank = letterBanks.getOrPut(sid) {
                        runCatching {
                            LetterSpeechBank.read(app.assets.open("offline_voice/letters-$sid.wrlb"))
                        }.getOrElse { failure ->
                            android.util.Log.w("WordRecallLetters", "Unable to read packaged letter bank for speaker $sid", failure)
                            emptyMap()
                        }
                    }
                    if (bank.size == 26 && (0 until phones.length()).all { bank.containsKey(phones.getString(it)) }) android.util.Log.d("WordRecallLetters", "Using packaged 26-letter bank for speaker $sid")
                    val sampleRate = if (bank.isNotEmpty()) 24_000 else engine.sampleRate()
                    val chunks = (0 until phones.length()).map { i ->
                        val phrase = phones.getString(i)
                        val key = sid to phrase
                        bank[phrase] ?: letterCache[key] ?: run {
                            val output = render(sid, arrayOf(phrase.codePoints().toArray()))
                            check(output.sampleRate == sampleRate && output.samples.isNotEmpty())
                            if (letterCache.size >= 80) letterCache.remove(letterCache.keys.first())
                            output.samples.also { letterCache[key] = it }
                        }
                    }
                    val spacing = max(1, (sampleRate * .14).toInt())
                    val grouped = FloatArray(chunks.sumOf { it.size + spacing })
                    var cursor = 0
                    chunks.forEach { chunk ->
                        chunk.copyInto(grouped, cursor)
                        cursor += chunk.size + spacing
                    }
                    writeWave(file, grouped, sampleRate)
                } else {
                    val lines = Array(phones.length()) { i -> phones.getString(i).codePoints().toArray() }
                    val clipAudio = render(sid, lines)
                    writeWave(file, clipAudio.samples, clipAudio.sampleRate)
                }
                if (!file.renameTo(clip)) throw FileNotFoundException("Unable to save synthesized clip")
                if (debug) android.util.Log.d("WordRecallSpeech", "Completed $kind after ${(System.nanoTime() - startNs) / 1_000_000} ms")
            } catch (error: Exception) {
                if (debug) android.util.Log.e("WordRecallSpeech", "Rendering failed for $kind", error)
                throw error
            } finally {
                file.delete()
            }
        }
        clip.setLastModified(System.currentTimeMillis())
        val fd = ParcelFileDescriptor.open(clip, ParcelFileDescriptor.MODE_READ_ONLY)
        val size = clip.length()
        prune(dir, clip)
        AssetFileDescriptor(fd, 0, size)
    }

    private fun render(voice: Int, phones: Array<IntArray>) = engine.generateWithConfig(
        "", GenerationConfig(sid = voice, speed = .94f, phonemeCodepoints = phones),
    )

    private fun writeWave(file: File, samples: FloatArray, sampleRate: Int) {
        require(sampleRate > 0 && samples.size >= sampleRate / 10 && samples.all(Float::isFinite))
        val n = samples.size * 2
        val bytes = ByteBuffer.allocate(n + 44).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(n + 36).put("WAVEfmt ".toByteArray())
        bytes.putInt(16).putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2)
        bytes.putShort(2).putShort(16).put("data".toByteArray()).putInt(n)
        samples.forEach { bytes.putShort((it.coerceIn(-1f, 1f) * 32767).toInt().toShort()) }
        file.writeBytes(bytes.array())
    }

    private fun prune(dir: File, current: File) {
        val clips = dir.listFiles { path -> path.name.endsWith(".wav") }.orEmpty()
        var size = clips.sumOf { it.length() }
        if (size <= 160L * 1024 * 1024) return
        for (clip in clips.filter { it != current }.sortedBy { it.lastModified() }) {
            val n = clip.length()
            if (clip.delete()) size -= n
            if (size <= 120L * 1024 * 1024) break
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private val PATH = Regex("audio/(en-us|en-uk|zh)/[a-z0-9-]+/[a-z0-9_]+[.]mp3")
        fun accepts(context: Context, uri: Uri): Boolean = uri.scheme == "content" &&
            uri.authority == "${context.packageName}.synthetic" && uri.query == null && uri.fragment == null &&
            (PATH.matches(uri.pathSegments.joinToString("/")) || EssaySpeechCatalog.planFor(uri.pathSegments) != null)
        fun uriFor(context: Context, path: String): Uri? {
            if (!PATH.matches(path)) return null
            val b = Uri.Builder().scheme("content").authority("${context.packageName}.synthetic")
            path.split('/').forEach { b.appendPath(it) }
            return b.build()
        }
    }
}
