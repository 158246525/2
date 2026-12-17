package com.wordrecall.app.audio

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

/** The 26 audible letter names for one voice, encoded as 24 kHz signed PCM. */
internal object LetterSpeechBank {
    fun read(stream: InputStream): Map<String, FloatArray> = stream.use {
        val data = GZIPInputStream(it).use { zipped ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16_384)
            while (true) {
                val n = zipped.read(buffer)
                if (n < 0) break
                check(out.size() + n <= 5 * 1024 * 1024)
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val magic = ByteArray(4).also { b.get(it) }.toString(Charsets.US_ASCII)
        check(magic == "WRLB" && b.int == 1 && b.int == 24_000 && b.int == 26)
        buildMap {
            repeat(26) {
                val n = b.int
                val size = b.int
                check(n in 1..96 && size in 2_400..96_000 && b.remaining() >= n + size * 2)
                val phonemes = ByteArray(n).also { b.get(it) }.toString(Charsets.UTF_8)
                val sample = FloatArray(size) { b.short / 32767f }
                check(sample.any { kotlin.math.abs(it) > .015f })
                check(put(phonemes, sample) == null)
            }
            check(!b.hasRemaining())
        }
    }
}
