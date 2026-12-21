package com.wordrecall.app.data

/** Shared grouping for the card and speech: verb senses stay together in their source order. */
data class DefinitionGroup(val partOfSpeech: String, val meanings: List<String>)

fun chinesePartOfSpeech(raw: String): String = when (raw.trim().trimEnd('.').lowercase()) {
    "v", "vt", "vi", "verb", "动词", "及物动词", "不及物动词" -> "动词"
    "n", "名词" -> "名词"
    "adj", "a", "形容词" -> "形容词"
    "adv", "ad", "副词" -> "副词"
    "prep", "介词" -> "介词"
    "conj", "连词" -> "连词"
    "pron", "代词" -> "代词"
    "num", "数词" -> "数词"
    "int", "interj", "感叹词" -> "感叹词"
    "aux", "助动词" -> "助动词"
    "art", "冠词" -> "冠词"
    "det", "限定词" -> "限定词"
    "abbr", "缩写" -> "缩写"
    else -> raw.trim().takeIf { it.any { c -> c in '一'..'龥' } } ?: "释义"
}

fun splitMeanings(text: String): List<String> {
    val result = mutableListOf<String>()
    val piece = StringBuilder()
    var depth = 0
    fun flush() { piece.toString().trim().takeIf(String::isNotBlank)?.let(result::add); piece.clear() }
    text.forEach { c ->
        when {
            c in "（([【" -> { depth++; piece.append(c) }
            c in "）)]】" -> { depth = (depth - 1).coerceAtLeast(0); piece.append(c) }
            depth == 0 && c in "，,；;、\n" -> flush()
            else -> piece.append(c)
        }
    }
    flush()
    return result.distinct()
}

fun WordEntry.definitionGroups(limit: Int = 0): List<DefinitionGroup> {
    val groups = linkedMapOf<String, MutableList<String>>()
    definitions.forEach { definition ->
        val values = groups.getOrPut(chinesePartOfSpeech(definition.partOfSpeech)) { mutableListOf() }
        splitMeanings(definition.meaning).forEach { if (it !in values) values += it }
    }
    return groups.filterValues { it.isNotEmpty() }.map { (pos, meanings) ->
        DefinitionGroup(pos, if (limit > 0) meanings.take(limit) else meanings.toList())
    }
}
