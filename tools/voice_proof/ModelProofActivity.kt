package com.wordrecall.app

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.widget.TextView
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import java.io.File
import kotlin.math.abs

/** Isolated synthetic speech proof, not the user's APK. */
class ModelProofActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val status = TextView(this).apply { text = "离线语音内部验证（合成语音）" }
        setContentView(status)
        Thread {
            val cfg = OfflineTtsConfig(model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = "offline_voice/model.int8.onnx",
                    voices = "offline_voice/voices.bin",
                    tokens = "offline_voice/tokens.txt",
                ), numThreads = 2,
            ))
            try {
                val engine = OfflineTts(assetManager = assets, config = cfg)
                try {
                    val samples = listOf(
                        Triple("us", 0, "ðə hˈæbəts ɑɹ dˈɪfəkəlt tə ʧˈAnʤ."),
                        Triple("uk", 2, "ðə hˈabɪts ɑː dˈɪfɪklt tə ʧˈAnʤ."),
                        Triple("zh", 3, "ㄇ应2ㄘㄭ2, ㄕ十2ㄐ言1ㄅ要3. ㄉ中4ㄘㄭ2, ㄢ1ㄆㄞ2."),
                    )
                    for ((name, voice, phones) in samples) {
                        val start = System.nanoTime()
                        val rendered = engine.generateWithConfig("", GenerationConfig(
                            sid = voice, speed = .94f, phonemeCodepoints = arrayOf(phones.codePoints().toArray()),
                        ))
                        check(rendered.sampleRate > 0 && rendered.samples.size > rendered.sampleRate / 10)
                        check(rendered.samples.all { it.isFinite() } && rendered.samples.maxOf { abs(it) } > .015f)
                        check(rendered.save(File(cacheDir, "$name.wav").absolutePath))
                        Log.i("WordRecallModelProof", "PASS voice=$name samples=${rendered.samples.size} ms=${(System.nanoTime()-start)/1_000_000}")
                    }
                } finally { engine.release() }
                runOnUiThread { status.text = "内部验证完成：模型生成了三种口音的测试片段" }
            } catch (e: Throwable) {
                Log.e("WordRecallModelProof", "FAIL", e)
                runOnUiThread { status.text = "内部验证失败" }
            }
        }.start()
    }
}
