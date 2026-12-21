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
    private val letterBanks = mutableMapOf<Int, Map<String, FloatArray>>()
    private val app get() = requireNotNull(context).applicationContext
    private val bundle by lazy {
        JSONObject(app.assets.open("offline_voice/plans.json").bufferedReader().use { it.readText() })
    }
    private val entries by lazy { bundle.getJSONObject("entries").also { all ->
        val extra = app.assets.open("offline_voice/grouped_plans.json").bufferedReader().use { JSONObject(it.readText()) }
        extra.keys().forEach { key -> all.put(key, extra.getJSONObject(key)) }
    } }
    private val english by lazy { createEngine("english_voice") }
    private val chinese by lazy { createEngine("offline_voice") }
    private fun createEngine(dir: String): OfflineTts =
        OfflineTts(assetManager = app.assets, config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = "$dir/model.int8.onnx",
                    voices = "$dir/voices.bin",
                    tokens = "$dir/tokens.txt",
                ), numThreads = 2,
            )
        ))

    override fun onCreate() = true
    override fun getType(uri: Uri) = "audio/wav"

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor = synchronized(lock) {
        if (mode != "r" || !accepts(app, uri)) throw FileNotFoundException("Unsupported synthetic audio path")
        if (uri.pathSegments.firstOrNull() == "pause") {
            val ms = uri.lastPathSegment!!.removeSuffix(".wav").toInt()
            val dir = File(app.cacheDir, "speech_pauses").apply { mkdirs() }
            val clip = File(dir, "$ms.wav")
            if (!clip.isFile) writeWave(clip, FloatArray((ms * 24).coerceAtLeast(1)), 24000)
            return@synchronized AssetFileDescriptor(ParcelFileDescriptor.open(clip, ParcelFileDescriptor.MODE_READ_ONLY), 0, clip.length())
        }
        val assetPath = uri.pathSegments.joinToString("/")
        val isEssay = uri.pathSegments.firstOrNull() == "essay"
        val route = VoiceProfile.parse(assetPath)
        val plan = (if (isEssay) EssaySpeechCatalog.planFor(uri.pathSegments) else route?.let { entries.optJSONObject(it.first) })
            ?: throw FileNotFoundException("No local speech plan")
        val salt = if (isEssay) "essay-clear-v2" else "clear-v2-" + bundle.optString("source_sha256", "complete-cet")
        val digest = MessageDigest.getInstance("SHA-256").digest(
            ("$salt/$assetPath").toByteArray(Charsets.UTF_8)
        ).joinToString("") { "%02x".format(it.toInt() and 255) }
        val dir = File(app.cacheDir, "synthetic_speech_v1").apply { mkdirs() }
        val clip = File(dir, "$digest.wav")
        if (clip.length() < 44L) {
            val phones = plan.getJSONArray("phones")
            val sid = route?.second ?: plan.getInt("sid")
            val mandarin = assetPath.startsWith("audio/zh/")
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
                        LetterSpeechBank.read(app.assets.open("offline_voice/letters-$sid.wrlb"))
                            .mapValues { cleanLetter(it.value) }
                    }
                    val chunks = List(phones.length()) { bank.getValue(phones.getString(it)) }
                    check(chunks.isNotEmpty())
                    val sampleRate = 24_000
                    val gap = requireNotNull(route).third
                    val spacing = sampleRate * gap / 1000
                    // The letter waves are unmodified. A break every three letters aids long words.
                    val extra = if (chunks.size >= 7) sampleRate * gap / 2000 else 0
                    var cursor = 1200
                    val grouped = FloatArray(cursor + chunks.sumOf { it.size } + spacing * (chunks.size-1) +
                        extra * ((chunks.size-1) / 3) + 3840)
                    chunks.forEachIndexed { index, chunk ->
                        if (index > 0) cursor += spacing + if (index % 3 == 0) extra else 0
                        chunk.copyInto(grouped, cursor)
                        cursor += chunk.size
                    }
                    check(cursor + 3840 == grouped.size)
                    if (debug) android.util.Log.d("WordRecallLetters", "Using packaged 26-letter bank for speaker $sid count=${chunks.size} gap=$gap")
                    writeWave(file, grouped, sampleRate)
                } else {
                    val word = route?.first?.endsWith("/word.mp3") == true
                    val lines = Array(phones.length()) { i ->
                        val text = phones.getString(i)
                        (if (word) text.trimEnd('.') + "." else text).codePoints().toArray()
                    }
                    val engine = if (mandarin) chinese else english
                    val speed = if (word) .89f else if (mandarin) .94f else .92f
                    val output = engine.generateWithConfig("", GenerationConfig(sid = sid, speed = speed, phonemeCodepoints = lines))
                    val samples = output.samples
                    val peak = samples.maxOf { kotlin.math.abs(it) }
                    check(peak > .01f && peak.isFinite())
                    val rms = kotlin.math.sqrt(samples.fold(0.0) { sum, v -> sum + v * v } / samples.size).toFloat()
                    val gain = minOf(.86f / peak, .115f / rms.coerceAtLeast(.0001f))
                    val padded = FloatArray(samples.size + 4080)
                    samples.forEachIndexed { i, v -> padded[i + 1200] = v * gain }
                    writeWave(file, padded, output.sampleRate)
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

    private fun writeWave(file: File, samples: FloatArray, sampleRate: Int) {
        require(sampleRate > 0 && samples.isNotEmpty() && samples.all(Float::isFinite))
        val n = samples.size * 2
        val bytes = ByteBuffer.allocate(n + 44).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(n + 36).put("WAVEfmt ".toByteArray())
        bytes.putInt(16).putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2)
        bytes.putShort(2).putShort(16).put("data".toByteArray()).putInt(n)
        samples.forEach { bytes.putShort((it.coerceIn(-1f, 1f) * 32767).toInt().toShort()) }
        file.writeBytes(bytes.array())
    }

    /**
     * Cleans every packaged letter once before it is used in spelling.  The bank remains lossless
     * PCM; this removes DC rumble and synthesis tails, then applies short fades and consistent
     * loudness so adjacent letters never click, smear, or mask final consonants.
     */
    private fun cleanLetter(input: FloatArray): FloatArray {
        require(input.isNotEmpty() && input.all(Float::isFinite))
        val mean = input.fold(0.0) { sum, value -> sum + value }.div(input.size).toFloat()
        val filtered = FloatArray(input.size)
        var previousInput = input.first() - mean
        var previousOutput = 0f
        input.forEachIndexed { index, value ->
            val sample = value - mean
            val output = .98f * (previousOutput + sample - previousInput)
            filtered[index] = output
            previousInput = sample
            previousOutput = output
        }
        val peak = filtered.maxOf { kotlin.math.abs(it) }.coerceAtLeast(.0001f)
        val threshold = peak * .0025f
        val first = filtered.indexOfFirst { kotlin.math.abs(it) >= threshold }.coerceAtLeast(0)
        val last = filtered.indexOfLast { kotlin.math.abs(it) >= threshold }.coerceAtLeast(first)
        val start = (first - 240).coerceAtLeast(0)
        val end = (last + 1200).coerceAtMost(filtered.lastIndex) + 1
        val active = filtered.copyOfRange(start, end)
        val activePeak = active.maxOf { kotlin.math.abs(it) }.coerceAtLeast(.0001f)
        val rms = kotlin.math.sqrt(active.fold(0.0) { sum, value -> sum + value * value } / active.size).toFloat()
        val gain = minOf(.86f / activePeak, .112f / rms.coerceAtLeast(.0001f))
        val size = active.size.coerceAtLeast(2400)
        val clean = FloatArray(size)
        active.forEachIndexed { index, value -> clean[index] = value * gain }
        val fadeIn = minOf(120, active.size)
        val fadeOut = minOf(360, active.size)
        for (i in 0 until fadeIn) clean[i] *= i.toFloat() / fadeIn.coerceAtLeast(1)
        for (i in 0 until fadeOut) {
            val at = active.size - 1 - i
            clean[at] *= i.toFloat() / fadeOut.coerceAtLeast(1)
        }
        return clean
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
        private val warmWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
        private val warmVersion = java.util.concurrent.atomic.AtomicLong()
        fun prefetch(context: Context, uris: List<Uri>) {
            val version = warmVersion.incrementAndGet()
            val selected = uris.filter { it.authority == "${context.packageName}.synthetic" }.take(4)
            warmWorker.execute {
                for (uri in selected) {
                    if (version != warmVersion.get()) break
                    runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { } }
                }
            }
        }
        private val PATH = Regex("audio/(en-us|en-uk|zh)/[a-z0-9-]+/[a-z0-9_]+[.]mp3")
        fun accepts(context: Context, uri: Uri): Boolean = uri.scheme == "content" &&
            uri.authority == "${context.packageName}.synthetic" && uri.query == null && uri.fragment == null &&
            (PATH.matches(uri.pathSegments.joinToString("/")) || EssaySpeechCatalog.planFor(uri.pathSegments) != null ||
                (uri.pathSegments.size == 2 && uri.pathSegments[0] == "pause" &&
                 uri.pathSegments[1].matches(Regex("[0-9]{1,5}[.]wav")) &&
                 uri.pathSegments[1].removeSuffix(".wav").toIntOrNull() in 0..10000))
        fun uriFor(context: Context, path: String): Uri? {
            if (!PATH.matches(path)) return null
            val b = Uri.Builder().scheme("content").authority("${context.packageName}.synthetic")
            path.split('/').forEach { b.appendPath(it) }
            return b.build()
        }
    }
}
