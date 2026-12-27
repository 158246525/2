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

class DailyCardStore(context: Context, words: List<WordEntry>) {
    private val spelling = words.associate { it.id to it.word }
    private val prefs = context.getSharedPreferences("daily_card_rotation_v1", Context.MODE_PRIVATE)
    private val original: List<DailyCard> = java.util.zip.GZIPInputStream(
        context.assets.open("data/original_daily.dat")
    ).bufferedReader().use { input ->
        val rows = JSONArray(input.readText())
        buildList {
            for (i in 0 until rows.length()) {
                val row = rows.getJSONArray(i)
                val word = row.getString(0)
                val n = row.getInt(1)
                val en = MarkedLine.parse(row.getString(2)) ?: continue
                val zh = MarkedLine.parse(row.getString(3)) ?: continue
                if (!en.focus.equals(word, ignoreCase = true)) continue
                add(DailyCard("html-$word-$n", word, row.optString(4, "例句"), en, zh,
                    if (n < 3) "《单词播放》原版学习例句" else "《单词播放》原版每日短句", ""))
            }
        }
    }
    private val extended: List<DailyCard> = context.assets.open("data/daily_cards_verified.json").bufferedReader().use { input ->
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
                if (!en.focus.equals(spelling[wordId], ignoreCase = true)) continue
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
    val cards = original + extended
    private val primary = original.groupBy { it.wordId }
    private val secondary = extended.groupBy { it.wordId }

    fun next(wordId: String, extra: Boolean = false): DailyCard? {
        val source = if (extra) secondary else primary
        val key = if (extra) wordId else "original_$wordId"
        return nextDailyCard(source[wordId].orEmpty(), prefs.getString(key, null))?.also {
            prefs.edit().putString(key, it.id).apply()
        }
    }

    /**
     * The learning card keeps the original HTML sentences first, then continues through the
     * verified extended sentence bank.  A separate cursor makes "换一句" deterministic without
     * changing the rotation used by the collection pages.
     */
    private val study = cards.groupBy { it.wordId }.mapValues { (_, values) -> values.distinctBy { it.english.normalizedText() } }
    fun canRotate(wordId: String) = study[wordId].orEmpty().size > 1

    fun nextForStudy(wordId: String): DailyCard? {
        val source = study[wordId].orEmpty()
        val key = "study_$wordId"
        return nextDailyCard(source, prefs.getString(key, null))?.also {
            prefs.edit().putString(key, it.id).apply()
        }
    }

    companion object {
        val categories = listOf("新知", "哲学", "台词", "歌词", "例句")
        private val tatoebaSentence = Regex("""https://tatoeba[.]org/en/sentences/show/[0-9]+""")
    }
}
