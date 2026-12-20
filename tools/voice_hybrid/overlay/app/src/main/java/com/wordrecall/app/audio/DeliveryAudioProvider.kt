package com.wordrecall.app.audio

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.ParcelFileDescriptor
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Versioned static audio packs: cloud credentials never enter the application. */
class DeliveryAudioProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "audio/mpeg"
    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
        val app = requireNotNull(context)
        require(mode == "r" && accepts(app, uri))
        val path = uri.pathSegments.joinToString("/")
        val prefs = app.getSharedPreferences("playback_options", 0)
        val selected = prefs.getString("delivery_mode", "offline")
        val fallback = Uri.parse(requireNotNull(uri.getQueryParameter("fallback")))
        val config = configuration(app)
        val cached = if (selected != "offline" && config != null) {
            val file = cacheFile(app, config, path)
            if (file.isFile && validAudio(file)) file
            else if (selected == "online" && networkAllowed(app)) synchronized(downloadLock) {
                if (validAudio(file)) file else download(app, config, path)
            } else null
        } else null
        if (cached != null) {
            cached.setLastModified(System.currentTimeMillis())
            prefs.edit().putString("delivery_status", "正在播放已缓存的在线音频").apply()
            return AssetFileDescriptor(ParcelFileDescriptor.open(cached, ParcelFileDescriptor.MODE_READ_ONLY), 0, cached.length())
        }
        prefs.edit().putString("delivery_status", if (selected == "offline") "正在播放内置离线音频" else "在线音频未就绪，使用内置离线音频").apply()
        if (fallback.scheme == "asset") return app.assets.openFd(pathFromFallback(fallback))
        return app.contentResolver.openAssetFileDescriptor(fallback, "r") ?: throw FileNotFoundException("No offline fallback")
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        private val downloadLock = Any()
        private val route = Regex("audio/(en-us|en-uk|zh)/[a-z0-9-]+/[a-z0-9_]+[.]mp3")
        private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        private val pending = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        private fun pathFromFallback(uri: Uri) = uri.path.orEmpty().removePrefix("/")
        fun configuration(context: Context): JSONObject? = runCatching {
            val config = context.assets.open("online_audio.json").bufferedReader().use { JSONObject(it.readText()) }
            val base = java.net.URI(config.getString("baseUrl"))
            require(base.scheme == "https" && !base.host.isNullOrBlank() && base.userInfo == null && base.query == null && base.fragment == null)
            require(config.getString("revision").matches(Regex("[a-zA-Z0-9_-]{1,80}")))
            config
        }.getOrNull()
        fun available(context: Context) = configuration(context) != null
        fun accepts(context: Context, uri: Uri): Boolean {
            if (uri.scheme != "content" || uri.authority != "${context.packageName}.delivery" || !route.matches(uri.pathSegments.joinToString("/"))) return false
            val fallback = uri.getQueryParameter("fallback")?.let(Uri::parse) ?: return false
            return (fallback.scheme == "asset" && fallback.authority.isNullOrEmpty() && fallback.query == null && fallback.fragment == null && route.matches(pathFromFallback(fallback))) || SyntheticSpeechProvider.accepts(context, fallback)
        }
        fun wrap(context: Context, path: String, fallback: Uri, gap: Int): Uri {
            val remote = path
            return Uri.Builder().scheme("content").authority("${context.packageName}.delivery")
                .path(remote).appendQueryParameter("fallback", fallback.toString()).build()
        }
        private fun networkAllowed(context: Context): Boolean {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                (!manager.isActiveNetworkMetered || context.getSharedPreferences("playback_options", 0).getBoolean("audio_mobile_data", false))
        }
        private fun cacheFile(context: Context, config: JSONObject, path: String): File {
            val hash = MessageDigest.getInstance("SHA-256").digest((config.getString("baseUrl") + config.getString("revision") + path).toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
            return File(File(context.cacheDir, "online_audio_v1").apply { mkdirs() }, "$hash.mp3")
        }
        private fun validAudio(file: File): Boolean = runCatching {
            val head = ByteArray(3)
            file.inputStream().use { require(it.read(head) == 3) }
            file.length() > 512 && (head.toString(Charsets.US_ASCII) == "ID3" || (head[0].toInt() and 255 == 255 && head[1].toInt() and 224 == 224))
        }.getOrDefault(false)
        private fun download(context: Context, config: JSONObject, path: String): File? {
            if (!route.matches(path)) return null
            val expected = files(context, config).optString(path)
            if (!expected.matches(Regex("[0-9a-f]{64}"))) return null
            val target = cacheFile(context, config, path)
            val temp = File(target.parentFile, target.name + ".part")
            var connection: HttpURLConnection? = null
            return try {
                connection = URL(config.getString("baseUrl").trimEnd('/') + "/" + config.getString("revision") + "/" + path).openConnection() as HttpURLConnection
                connection.connectTimeout = 3000
                connection.readTimeout = 4000
                connection.instanceFollowRedirects = false
                require(connection.responseCode == 200)
                val digest = MessageDigest.getInstance("SHA-256")
                val deadline = System.nanoTime() + 8_000_000_000L
                connection.inputStream.use { input -> temp.outputStream().use { output ->
                    val bytes = ByteArray(16_384)
                    var total = 0
                    while (true) {
                        val n = input.read(bytes)
                        if (n < 0) break
                        total += n
                        require(total <= 8 * 1024 * 1024 && System.nanoTime() < deadline)
                        digest.update(bytes, 0, n)
                        output.write(bytes, 0, n)
                    }
                } }
                require(digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == expected && validAudio(temp))
                require(temp.renameTo(target))
                val old = target.parentFile!!.listFiles { f -> f.extension == "mp3" }.orEmpty().sortedBy { it.lastModified() }
                var size = old.sumOf { it.length() }
                for (f in old) if (size > 256L * 1024 * 1024 && f != target) { val n = f.length(); if (f.delete()) size -= n }
                target
            } catch (_: Exception) { null } finally { connection?.disconnect(); temp.delete() }
        }
        private fun files(context: Context, config: JSONObject): JSONObject {
            val bundled = config.getJSONObject("files")
            if (bundled.length() > 0) return bundled
            val revision = config.getString("revision")
            val saved = File(context.filesDir, "online-audio-$revision.json")
            fun parse(file: File) = JSONObject(file.readText()).getJSONObject("files")
            runCatching { if (saved.isFile) return parse(saved) }
            var connection: HttpURLConnection? = null
            return try {
                connection = URL(config.getString("baseUrl").trimEnd('/') + "/$revision/manifest.json").openConnection() as HttpURLConnection
                connection.connectTimeout = 3000
                connection.readTimeout = 5000
                connection.instanceFollowRedirects = false
                require(connection.responseCode == 200 && connection.contentLengthLong <= 3L * 1024 * 1024)
                val bytes = connection.inputStream.use { it.readNBytes(3 * 1024 * 1024 + 1) }
                require(bytes.size <= 3 * 1024 * 1024)
                val root = JSONObject(bytes.toString(Charsets.UTF_8))
                val result = root.getJSONObject("files")
                require(result.length() > 0)
                saved.writeBytes(bytes)
                result
            } finally { connection?.disconnect() }
        }
        /** Called with only the next few items, never downloads the whole queue on launch. */
        fun prefetch(context: Context, uris: List<Uri>) {
            val app = context.applicationContext
            if (app.getSharedPreferences("playback_options", 0).getString("delivery_mode", "offline") == "offline") return
            val config = configuration(app) ?: return
            for (uri in uris.take(6)) {
                if (!accepts(app, uri)) continue
                val path = uri.pathSegments.joinToString("/")
                if (pending.size >= 12 || !pending.add(path)) continue
                worker.execute {
                    try {
                        if (app.getSharedPreferences("playback_options", 0).getString("delivery_mode", "offline") != "offline" && networkAllowed(app)) synchronized(downloadLock) {
                            if (!validAudio(cacheFile(app, config, path))) download(app, config, path)
                        }
                    } finally { pending.remove(path) }
                }
            }
        }
    }
}
