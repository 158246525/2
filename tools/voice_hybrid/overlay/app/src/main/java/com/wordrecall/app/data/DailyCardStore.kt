package com.wordrecall.app.data

import android.content.Context
import org.json.JSONArray
import java.net.URI

/** Daily cards are deliberately independent of the spoken exercise examples. */
data class MarkedLine(val before: String, val focus: String, val after: String) {
    internal fun normalizedText(): String = (before + focus + after).trim().lowercase().replace(Regex("\\s+"), " ")

    companion object {
        fun parse(marked: String): MarkedLine? {
            val parts = marked.split("**")
            return if (parts.size == 3 && parts[1].isNotBlank()) MarkedLine(parts[0], parts[1], parts[2]) else null
        }
    }
}

data class DailyCard(
    val id: String,
    val wordId: String,
    val category: String,
    val english: MarkedLine,
    val chinese: MarkedLine,
    val source: String,
    val url: String,
    val secondaryUrl: String? = null,
    val licenseUrl: String? = null,
)

internal fun nextDailyCard(cards: List<DailyCard>, lastId: String?): DailyCard? {
    if (cards.isEmpty()) return null
    return cards[(cards.indexOfFirst { it.id == lastId } + 1) % cards.size]
}

class DailyCardStore(context: Context) {
    private val prefs = context.getSharedPreferences("daily_card_rotation_v1", Context.MODE_PRIVATE)
    val cards: List<DailyCard> = context.assets.open("data/daily_cards_verified.json").bufferedReader().use { input ->
        val rows = JSONArray(input.readText())
        buildList {
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val id = row.optString("id")
                val wordId = row.optString("wordId")
                val source = row.optString("source")
                val url = row.optString("url")
                val category = row.optString("category")
                val en = MarkedLine.parse(row.optString("english")) ?: continue
                val zh = MarkedLine.parse(row.optString("chinese")) ?: continue
                if (id.isBlank() || wordId.isBlank() || source.isBlank() || category !in categories) continue
                if (en.focus.lowercase().replace(Regex("[^a-z0-9]+"), "-") != wordId) continue
                if (en.before.lastOrNull()?.isLetterOrDigit() == true || en.after.firstOrNull()?.isLetterOrDigit() == true) continue
                if (!runCatching { URI(url).run { scheme == "https" && !host.isNullOrBlank() && userInfo == null } }.getOrDefault(false)) continue
                val isTatoeba = source.startsWith("Tatoeba · ")
                val mandarinUrl = row.optString("mandarinUrl")
                val secondary = if (isTatoeba) {
                    if (!tatoebaSentence.matches(url) || !tatoebaSentence.matches(mandarinUrl)) continue
                    mandarinUrl
                } else mandarinUrl.takeIf { it == "https://bond-lab.github.io/cow/" }
                val license = if (isTatoeba && row.optString("englishLicense") == "CC BY 2.0 FR" &&
                        row.optString("mandarinLicense") == "CC BY 2.0 FR") {
                    "https://creativecommons.org/licenses/by/2.0/fr/"
                } else null
                add(DailyCard(id, wordId, category, en, zh, source, url, secondary, license))
            }
        }.distinctBy { it.id }.distinctBy { it.wordId to it.english.normalizedText() }
    }
    private val byWord = cards.groupBy { it.wordId }

    fun next(wordId: String): DailyCard? = nextDailyCard(byWord[wordId].orEmpty(), prefs.getString(wordId, null))?.also {
        prefs.edit().putString(wordId, it.id).apply()
    }

    companion object {
        val categories = listOf("台词", "歌词", "哲学", "新知")
        private val tatoebaSentence = Regex("""https://tatoeba[.]org/en/sentences/show/[0-9]+""")
    }
}
