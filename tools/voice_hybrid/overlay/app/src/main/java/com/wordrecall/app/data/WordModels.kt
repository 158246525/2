package com.wordrecall.app.data

import org.json.JSONArray
import org.json.JSONObject

/** Stable IDs are derived from normalized spelling, never from list position. */
data class WordEntry(
    val id: String,
    val word: String,
    val phonetic: String,
    val category: String,
    val definitions: List<Definition>,
    val examples: List<Example>
)
data class Definition(val partOfSpeech: String, val meaning: String)
data class Example(
    val english: String,
    val chinese: String,
    val source: String,
    val sourceUrl: String? = null,
    val licenseUrl: String? = null,
)

object WordCatalog {
    fun parse(json: String): List<WordEntry> {
        val arr = JSONArray(json)
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val spelling = o.optString("word")
                val defs = o.optJSONArray("definitions") ?: JSONArray()
                val examples = o.optJSONArray("quotes") ?: JSONArray()
                add(WordEntry(
                    id = spelling.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-"),
                    word = spelling,
                    phonetic = o.optString("phonetic"),
                    category = o.optString("category"),
                    definitions = (0 until defs.length()).map { n -> defs.getJSONObject(n).let { Definition(it.optString("pos"), it.optString("meaning")) } },
                    examples = (0 until examples.length()).mapNotNull { n ->
                        val e = examples.getJSONObject(n)
                        val en = e.optJSONArray("quoteEn")
                        val english = if (en != null) (0 until en.length()).joinToString("") { en.optString(it) } else e.optString("quoteEn")
                        val cnParts = e.optJSONArray("quoteCnParts")
                        val chinese = if (cnParts != null) (0 until cnParts.length()).joinToString("") { cnParts.getJSONObject(it).optString("txt") } else e.optString("quoteCn")
                        if (english.isBlank()) null else Example(
                            english, chinese, e.optString("quoteSource"),
                            e.optString("quoteSourceUrl").takeIf { it.matches(Regex("https://tatoeba[.]org/en/sentences/show/[0-9]+")) },
                            e.optString("quoteLicenseUrl").takeIf { it == "https://creativecommons.org/licenses/by/2.0/fr/" },
                        )
                    }
                ))
            }
        }
    }
}
