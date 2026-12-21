package com.wordrecall.app

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class StudyOptions(
    val wordRepeats: Int = 2,
    val exampleRepeats: Int = 1,
    val spelling: Boolean = true,
    val meanings: Boolean = true,
    val examples: Boolean = true,
    val spellWhole: Boolean = true,
    val autoPlay: Boolean = true,
    val recall: Boolean = false,
    val meaningLimit: Int = 3,
    val posGap: Int = 240,
    val meaningGap: Int = 160,
    val groupGap: Int = 300,
    val wordGap: Int = 500,
    val spellingRate: Int = 100,
    val chineseRate: Int = 100,
    val classroomLetters: Boolean = true,
    val fontSize: Int = 20,
    val lineSpacing: Int = 8,
    val showPhonetic: Boolean = true,
    val showMeaning: Boolean = true,
    val showSentence: Boolean = true,
    val stacked: Boolean = false,
    val color: String = "紫藤",
) {
    fun save(p: SharedPreferences) { p.edit()
        .putInt("diy_repeats", wordRepeats).putInt("diy_example_repeats", exampleRepeats)
        .putBoolean("diy_spelling", spelling).putBoolean("diy_meanings", meanings)
        .putBoolean("diy_examples", examples).putBoolean("diy_spell_whole", spellWhole)
        .putBoolean("diy_auto", autoPlay).putBoolean("diy_recall", recall)
        .putInt("diy_limit", meaningLimit).putInt("diy_pos_gap", posGap)
        .putInt("diy_meaning_gap", meaningGap).putInt("diy_group_gap", groupGap)
        .putInt("diy_word_gap", wordGap).putInt("spelling_rate", spellingRate)
        .putInt("chinese_rate", chineseRate).putBoolean("diy_classroom", classroomLetters)
        .putInt("diy_font", fontSize).putInt("diy_spacing", lineSpacing)
        .putBoolean("diy_phonetic", showPhonetic).putBoolean("diy_show_meaning", showMeaning)
        .putBoolean("diy_sentence", showSentence).putBoolean("diy_stacked", stacked)
        .putString("diy_color", color).apply()
    }
    companion object {
        fun read(p: SharedPreferences) = StudyOptions(
            wordRepeats = p.getInt("diy_repeats", 2).coerceIn(1,5),
            exampleRepeats = p.getInt("diy_example_repeats", 1).coerceIn(1,3),
            spelling = p.getBoolean("diy_spelling", true), meanings = p.getBoolean("diy_meanings", true),
            examples = p.getBoolean("diy_examples", true), spellWhole = p.getBoolean("diy_spell_whole", true),
            autoPlay = p.getBoolean("diy_auto", true), recall = p.getBoolean("diy_recall", false),
            meaningLimit = p.getInt("diy_limit", 3).takeIf { it in listOf(0,2,3) } ?: 3,
            posGap = p.getInt("diy_pos_gap", 240).coerceIn(0,1500),
            meaningGap = p.getInt("diy_meaning_gap", 160).coerceIn(0,1000),
            groupGap = p.getInt("diy_group_gap", 300).coerceIn(0,1500),
            wordGap = p.getInt("diy_word_gap", 500).coerceIn(0,3000),
            spellingRate = p.getInt("spelling_rate", 100).coerceIn(70,130),
            chineseRate = p.getInt("chinese_rate", 100).coerceIn(70,130),
            classroomLetters = p.getBoolean("diy_classroom", true),
            fontSize = p.getInt("diy_font", 20).coerceIn(18,28),
            lineSpacing = p.getInt("diy_spacing", 8).coerceIn(4,20),
            showPhonetic = p.getBoolean("diy_phonetic", true), showMeaning = p.getBoolean("diy_show_meaning", true),
            showSentence = p.getBoolean("diy_sentence", true), stacked = p.getBoolean("diy_stacked", false),
            color = p.getString("diy_color", "紫藤") ?: "紫藤",
        )
    }
}

@Composable internal fun StudyOptionsDialog(value: StudyOptions, change: (StudyOptions) -> Unit, close: () -> Unit) {
    var section by remember { mutableStateOf("播放") }
    AlertDialog(onDismissRequest = close, title = { Text("我的学习方式") }, text = {
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Choices(listOf("播放","节奏","卡片"), section) { section = it }
            Text("调整立即生效，并自动保存在本机。", fontSize = 16.sp)
            when (section) {
                "播放" -> {
                    OptionNumber("单词重复", value.wordRepeats, 1..5) { change(value.copy(wordRepeats = it)) }
                    OptionNumber("句子重复", value.exampleRepeats, 1..3) { change(value.copy(exampleRepeats = it)) }
                    OptionSwitch("逐字母拼写", value.spelling) { change(value.copy(spelling = it)) }
                    OptionSwitch("拼完再读整词", value.spellWhole) { change(value.copy(spellWhole = it)) }
                    OptionSwitch("朗读中文释义", value.meanings) { change(value.copy(meanings = it)) }
                    OptionSwitch("朗读例句和翻译", value.examples) { change(value.copy(examples = it)) }
                    OptionSwitch("自动播放下一个词", value.autoPlay) { change(value.copy(autoPlay = it)) }
                    OptionSwitch("词末回忆停顿", value.recall) { change(value.copy(recall = it)) }
                    Text("每个词性的释义数量", fontSize = 18.sp)
                    val labels = mapOf("两个" to 2, "三个" to 3, "全部" to 0)
                    Choices(labels.keys.toList(), labels.entries.first { it.value == value.meaningLimit }.key) {
                        change(value.copy(meaningLimit = labels.getValue(it)))
                    }
                    Text("字母名称读法", fontSize = 18.sp)
                    Choices(listOf("课堂字母名", "跟随口音"), if (value.classroomLetters) "课堂字母名" else "跟随口音") {
                        change(value.copy(classroomLetters = it == "课堂字母名"))
                    }
                    Text("课堂读法逐个读清字母名称；R 和 Z 使用英式字母名。", fontSize = 16.sp)
                }
                "节奏" -> {
                    OptionSlider("词性后的停顿", value.posGap, 0..1500, "毫秒") { change(value.copy(posGap = it)) }
                    OptionSlider("释义之间停顿", value.meaningGap, 0..1000, "毫秒") { change(value.copy(meaningGap = it)) }
                    OptionSlider("不同词性间停顿", value.groupGap, 0..1500, "毫秒") { change(value.copy(groupGap = it)) }
                    OptionSlider("单词之间停顿", value.wordGap, 0..3000, "毫秒") { change(value.copy(wordGap = it)) }
                    OptionSlider("字母发音速度", value.spellingRate, 70..130, "%") { change(value.copy(spellingRate = it)) }
                    OptionSlider("中文发音速度", value.chineseRate, 70..130, "%") { change(value.copy(chineseRate = it)) }
                }
                else -> {
                    OptionSlider("释义字号", value.fontSize, 18..28, "") { change(value.copy(fontSize = it)) }
                    OptionSlider("行间留白", value.lineSpacing, 4..20, "") { change(value.copy(lineSpacing = it)) }
                    OptionSwitch("显示音标", value.showPhonetic) { change(value.copy(showPhonetic = it)) }
                    OptionSwitch("显示中文释义", value.showMeaning) { change(value.copy(showMeaning = it)) }
                    OptionSwitch("显示每日一句", value.showSentence) { change(value.copy(showSentence = it)) }
                    OptionSwitch("词性与释义上下排列", value.stacked) { change(value.copy(stacked = it)) }
                    Choices(listOf("紫藤","薄荷","暖杏","纯白"), value.color) { change(value.copy(color = it)) }
                    Text("点击单词、音标、拼写或某一组释义即可单独播放。", fontSize = 16.sp)
                }
            }
            TextButton(onClick = { change(StudyOptions()) }) { Text("恢复默认学习方式") }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("完成") } })
}
@Composable private fun OptionSwitch(label: String, value: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 18.sp)
        Switch(value, onCheckedChange = change)
    }
}
@Composable private fun OptionNumber(label: String, value: Int, range: IntRange, change: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text("$label：$value 遍", Modifier.weight(1f), fontSize = 18.sp)
        TextButton(onClick = { change(value - 1) }, enabled = value > range.first) { Text("−") }
        TextButton(onClick = { change(value + 1) }, enabled = value < range.last) { Text("+") }
    }
}
@Composable private fun OptionSlider(label: String, value: Int, range: IntRange, unit: String, change: (Int) -> Unit) {
    Text("$label：$value $unit", fontSize = 18.sp)
    Slider(value.toFloat(), onValueChange = { change(it.toInt()) }, valueRange = range.first.toFloat()..range.last.toFloat())
}
