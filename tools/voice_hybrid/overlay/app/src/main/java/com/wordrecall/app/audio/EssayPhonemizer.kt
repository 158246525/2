package com.wordrecall.app.audio

import com.wordrecall.app.playback.Accent
import java.io.Reader
import java.text.Normalizer
import java.util.Locale

/** Offline English front end for the experimental Kokoro essay reader. */
internal class EssayPhonemizer(
    private val accent: Accent,
    private val lookup: (String) -> String?,
) {
    data class Plan(val phones: List<String>, val spelledTokens: List<String>)
    private val tokens = Regex("[a-zA-Z]+(?:'[a-zA-Z]+)*|[+-]?[0-9]+(?:,[0-9]{3})*(?:\\.[0-9]+)?|[.!?,;:]+|[%&@/]|[\\p{L}\\p{N}]+")
    private val digits = "zero one two three four five six seven eight nine".split(" ")
    private val small = digits + "ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(" ")
    private val tens = "zero ten twenty thirty forty fifty sixty seventy eighty ninety".split(" ")
    private val spokenSymbols = mapOf("%" to "percent", "&" to "and", "@" to "at", "/" to "slash")
    private val alphabet = "A|bi|si|di|i|ɛf|ʤi|Aʧ|I|ʤA|kA|ɛl|ɛm|ɛn|O|pi|kju|ɑɹ|ɛs|ti|ju|vi|dˈʌbəl ju|ɛks|wI|zi".split("|")

    fun code(sentence: String): Plan {
        val s = Normalizer.normalize(sentence.replace('ł','l').replace('Ł','L').replace('’','\'').replace('−','-'), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
        val spelled = mutableListOf<String>()
        val result = ArrayList<String>()
        val rest = tokens.replace(s, "")
        require(rest.all { it.isWhitespace() || it in "'\"“”‘’()[]{}_-–—…" }) {
            "作文含有当前朗读器未支持的符号。"
        }
        for (item in tokens.findAll(s)) {
            val word = item.value.lowercase(Locale.ROOT)
            when {
                word.any(Char::isDigit) && word.all { it.isDigit() || it in "+-,." } -> {
                    if (word.startsWith("-")) result += known("minus")
                    if (word.startsWith("+")) result += known("plus")
                    val parts = word.trimStart('+','-').replace(",", "").split('.')
                    result += numberWords(parts.first()).map(::known)
                    parts.getOrNull(1)?.let { fractional ->
                        result += known("point")
                        result += fractional.map { known(digits[it.digitToInt()]) }
                    }
                }
                word[0] in 'a'..'z' -> {
                    val lex = lookup(word)
                    if (lex != null) result += lex
                    else {
                        spelled += item.value
                        result += word.filter { it in 'a'..'z' }.map { c ->
                            if (accent == Accent.UK && c == 'z') "zɛd"
                            else if (accent == Accent.UK && c == 'r') "ɑː"
                            else alphabet[c - 'a']
                        }
                    }
                }
                word in spokenSymbols -> result += known(spokenSymbols.getValue(word))
                word[0].isLetterOrDigit() -> error("只支持英文作文朗读。")
                else -> result += word.last().toString()
            }
        }
        require(result.any { it.any(Char::isLetter) }) { "没有可朗读的英文文字。" }
        val phonemes = result.joinToString(" ")
        // Avoid exceeding the model's sequence length; split at token boundaries.
        val lines = buildList {
            var current = ""
            for (term in phonemes.split(' ')) {
                if (current.length + term.length > 230 && current.isNotEmpty()) {
                    add(current)
                    current = ""
                }
                current = if (current.isEmpty()) term else "$current $term"
            }
            if (current.isNotBlank()) add(current)
        }
        return Plan(lines, spelled.distinct())
    }

    private fun known(word: String) = requireNotNull(lookup(word)) { "Pronunciation dictionary is missing $word." }

    private fun numberWords(text: String): List<String> {
        if (text.length > 6 || text.startsWith("0") && text.length > 1) return text.map { digits[it.digitToInt()] }
        val n = text.toInt()
        fun spell(value: Int): List<String> = when {
            value < 20 -> listOf(small[value])
            value < 100 -> listOf(tens[value / 10]) + if (value % 10 == 0) emptyList() else spell(value % 10)
            value < 1000 -> listOf(small[value / 100], "hundred") + if (value % 100 == 0) emptyList() else spell(value % 100)
            else -> spell(value / 1000) + listOf("thousand") + if (value % 1000 == 0) emptyList() else spell(value % 1000)
        }
        return spell(n)
    }

    companion object {
        fun fromLexicon(accent: Accent, reader: Reader): EssayPhonemizer {
            val data = HashMap<String, String>()
            reader.buffered().useLines { lines ->
                lines.forEach { line ->
                    val space = line.indexOf(' ')
                    if (space > 0) {
                        val key = line.substring(0, space).lowercase(Locale.ROOT)
                        val phones = line.substring(space+1).replace(" ", "").trim()
                        if (phones.isNotEmpty()) data.putIfAbsent(key, phones)
                    }
                }
            }
            return EssayPhonemizer(accent, data::get)
        }
    }
}
