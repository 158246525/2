package com.wordrecall.app.audio

import com.wordrecall.app.playback.Accent

/** Each URI describes a fixed voice and a fixed spelling rhythm, including cached audio. */
data class VoiceProfile(val lowerEnglish: Boolean = false, val alternateMandarin: Boolean = false, val gapMs: Int = 340) {
    val key get() = "${if (lowerEnglish) 1 else 0}${if (alternateMandarin) 1 else 0}-$gapMs"
    /** One approved voice per accent: American natural and British natural. */
    fun english(accent: Accent) = if (accent == Accent.UK) 26 else 16
    val mandarin get() = if (alternateMandarin) 82 else 9
    fun speaker(path: String): Int = when {
        path.startsWith("audio/zh/") -> mandarin
        path.startsWith("audio/en-uk/") -> english(Accent.UK)
        else -> english(Accent.US)
    }
    fun useBank(path: String) = if (path.startsWith("audio/zh/")) !alternateMandarin else true
    fun mark(path: String): String {
        val gap = if (path.endsWith("/spelling.mp3")) gapMs.coerceIn(100, 800) else 0
        return path.removeSuffix(".mp3") + "_v${speaker(path)}_g$gap.mp3"
    }
    companion object {
        val rhythm = listOf(650, 480, 340, 220, 120)
        private val suffix = Regex("""_v([0-9]+)_g([0-9]+)[.]mp3$""")
        fun parse(path: String): Triple<String, Int, Int>? {
            val m = suffix.find(path) ?: return null
            val clean = path.substring(0, m.range.first) + ".mp3"
            val sid = m.groupValues[1].toIntOrNull() ?: return null
            val gap = m.groupValues[2].toIntOrNull() ?: return null
            if (sid != VoiceProfile().speaker(clean) && sid != VoiceProfile(true,true).speaker(clean)) return null
            if (if (clean.endsWith("/spelling.mp3")) gap !in 100..800 else gap != 0) return null
            return Triple(clean, sid, gap)
        }
    }
}
