package com.wordrecall.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordrecall.app.data.*
import com.wordrecall.app.audio.VoiceProfile
import com.wordrecall.app.playback.*

internal val Paper = Color(0xFFF9F7FE)
internal val Ink = Color(0xFF29243E)
internal val MutedText = Color(0xFF605D77)
internal val Violet = Color(0xFF6049B7)
internal val Tint = Color(0xFFEDE8FF)
internal val Teal = Color(0xFF176857)
internal val White = Color.White
internal val Sunset = Brush.linearGradient(listOf(Color(0xFFFCE4EE), Color(0xFFEFE7FF), Color(0xFFE1EEFF)))
internal val Cloud = RoundedCornerShape(22.dp)
internal val clearTheme = lightColorScheme(primary = Violet, onPrimary = White, primaryContainer = Tint,
    onPrimaryContainer = Violet, secondary = Teal, secondaryContainer = Tint, onSecondaryContainer = Violet,
    background = Paper, onBackground = Ink, surface = White, onSurface = Ink, onSurfaceVariant = MutedText,
    surfaceVariant = Tint, outline = Color(0xFF9B91BD), outlineVariant = Color(0xFFDDD8EC))
private val posZh = mapOf("n" to "名词", "v" to "动词", "adj" to "形容词", "adv" to "副词",
    "prep" to "介词", "conj" to "连词", "pron" to "代词", "num" to "数词", "int" to "感叹词",
    "abbr" to "缩写", "art" to "冠词", "det" to "限定词", "vt" to "及物动词", "vi" to "不及物动词")
internal val Definition.chinesePos get() = chinesePartOfSpeech(partOfSpeech)
internal val MarkedLine.full get() = before + focus + after
internal val DailyCard.displayType get() = when (category) {
    "哲学" -> "名言警句"
    "台词" -> "电影台词"
    else -> category
}
internal val DailyCard.attribution get() = when {
    id.startsWith("html-") -> source
    source.startsWith("Open English") -> if (secondaryUrl != null) "英汉开放词网 · 根据词义改写" else "英语开放词网 · 自编例句"
    source.startsWith("Cambridge") -> "剑桥词典与语法指南 · 自编例句"
    source.startsWith("Tatoeba") -> "多语例句库 · " + source.substringAfter("·").trim()
    source.startsWith("NASA") -> "美国国家航空航天局 · 科普资料"
    source.startsWith("USGS") -> "美国地质调查局 · 科普资料"
    source.firstOrNull()?.let { it in '一'..'龥' } == true -> source
    else -> source.substringBefore("·").replace(Regex("[a-zA-Z]+"), "").trim().takeIf { it.any { c -> c in '一'..'龥' } } ?: "原文资料"
}

@Composable
internal fun Section(title: String, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, color = Ink)
        trailing()
    }
}

@Composable
internal fun SheetBox(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(Cloud).background(White).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
internal fun Choices(labels: List<String>, selected: String, pick: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().background(Tint.copy(alpha = .70f), RoundedCornerShape(16.dp)).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        labels.forEach { value ->
            val active = value == selected
            Box(Modifier.weight(if (labels.size >= 4 && value.length > 2) 1.65f else 1f)
                .clip(RoundedCornerShape(12.dp)).background(if (active) White else Color.Transparent)
                .clickable { pick(value) }.heightIn(min = 40.dp).padding(vertical = 6.dp),
                contentAlignment = Alignment.Center) {
                Text(value, color = if (active) Violet else MutedText, fontSize = 16.sp, lineHeight = 21.sp,
                    textAlign = TextAlign.Center, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
            }
        }
    }
}

@Composable
internal fun RoundAction(icon: ImageVector, label: String, active: Boolean = false,
    enabled: Boolean = true, action: () -> Unit) {
    IconButton(onClick = action, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Box(Modifier.size(39.dp).background(if (active) Violet else Tint, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, label, tint = if (!enabled) Color(0xFFB8B0C6) else if (active) White else Violet, modifier = Modifier.size(25.dp))
        }
    }
}

@Composable
internal fun Label(text: String) {
    Text(text, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp, color = Ink)
}

@Composable
internal fun Note(text: String) {
    Text(text, fontSize = 16.sp, lineHeight = 23.sp, color = MutedText)
}

@Composable
internal fun LargeButton(title: String, modifier: Modifier = Modifier, enabled: Boolean = true, action: () -> Unit) {
    Button(onClick = action, enabled = enabled, modifier = modifier.fillMaxWidth().heightIn(min = 54.dp),
        shape = RoundedCornerShape(18.dp), contentPadding = PaddingValues(10.dp)) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun Highlight(line: MarkedLine, english: Boolean, size: Int = 20, onTap: (() -> Unit)? = null) {
    Text(buildAnnotatedString {
        append(line.before)
        withStyle(SpanStyle(color = Color(0xFF5432A0), background = Color(0xFFE5DBFF), fontWeight = FontWeight.Bold)) {
            append(line.focus)
        }
        append(line.after)
    }, color = if (english) Ink else Color(0xFF494561),
        modifier = if (onTap == null) Modifier else Modifier.fillMaxWidth().clickable(onClick = onTap).padding(vertical = 4.dp),
        fontSize = size.sp, lineHeight = (size + 9).sp)
}

@Composable
internal fun SentenceCard(card: DailyCard, saved: Boolean, speaking: Boolean, onStar: () -> Unit,
    onPlay: () -> Unit, onSource: () -> Unit, onNext: (() -> Unit)? = null, onOpen: (() -> Unit)? = null,
    tint: Color = White, options: StudyOptions = StudyOptions(), onLanguage: (String) -> Unit = {}) {
    Column(Modifier.fillMaxWidth().clip(Cloud).background(tint)
        .then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier)
        .padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("每日一句", Modifier.weight(1f),
                color = Violet, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            if (onNext != null) TextButton(onClick = onNext, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text("换一句", fontSize = 16.sp)
            }
            RoundAction(if (speaking) Icons.Rounded.Stop else Icons.Rounded.VolumeUp,
                if (speaking) "停止朗读" else "朗读本句", speaking, action = onPlay)
            IconButton(onClick = onStar) {
                Icon(if (saved) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    if (saved) "取消收藏" else "收藏本句", tint = if (saved) Color(0xFFAD6408) else Violet, modifier = Modifier.size(30.dp))
            }
        }
        Highlight(card.english, true, options.fontSize) { onLanguage("英文") }
        Spacer(Modifier.height((options.lineSpacing - 4).coerceAtLeast(0).dp))
        Highlight(card.chinese, false, options.fontSize) { onLanguage("中文") }
        if (onOpen == null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (onNext != null) card.displayType else "句子详情", Modifier.weight(1f), color = MutedText, fontSize = 16.sp)
            TextButton(onClick = onSource, contentPadding = PaddingValues(4.dp)) { Text("查看出处", fontSize = 16.sp) }
        }
    }
}

@Composable
internal fun WordFace(word: WordEntry, onSpeak: () -> Unit, onSpell: () -> Unit, onMeaning: () -> Unit,
    options: StudyOptions = StudyOptions(), onGroup: (Int) -> Unit = { onMeaning() }, onCustomize: (() -> Unit)? = null) {
    val background = when (options.color) {
        "薄荷" -> Color(0xFFF0FAF5)
        "暖杏" -> Color(0xFFFFF5E9)
        "纯白" -> White
        else -> Color(0xFFF8F5FF)
    }
    Column(Modifier.fillMaxWidth().clip(Cloud).background(background).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(options.lineSpacing.dp)) {
        Text(word.word, color = Ink, fontWeight = FontWeight.Bold,
            fontSize = (options.fontSize + if (word.word.length > 12) 12 else 20).sp,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().clickable(onClick = onSpeak)
                .semantics { contentDescription = "点读单词" }.padding(vertical = 8.dp))
        if (options.showPhonetic) Text(word.phonetic, color = MutedText, fontSize = options.fontSize.sp,
            modifier = Modifier.fillMaxWidth().clickable(onClick = onSpeak).padding(4.dp),
            textAlign = TextAlign.Center)
        if (options.showMeaning) word.definitionGroups(options.meaningLimit).forEachIndexed { index, group ->
            val rowModifier = Modifier.fillMaxWidth().clickable { onGroup(index) }
                .semantics { contentDescription = "点读" + group.partOfSpeech + "释义" }.padding(vertical = 6.dp)
            if (options.stacked) Column(rowModifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(group.partOfSpeech, color = Violet, fontWeight = FontWeight.Bold, fontSize = options.fontSize.sp)
                Text(group.meanings.joinToString("；"), color = Ink, fontSize = options.fontSize.sp,
                    lineHeight = (options.fontSize + options.lineSpacing).sp)
            } else Row(rowModifier, verticalAlignment = Alignment.Top) {
                Text(group.partOfSpeech, Modifier.widthIn(min = 60.dp).background(Tint, RoundedCornerShape(8.dp)).padding(6.dp),
                    color = Violet, fontSize = (options.fontSize - 2).sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(10.dp))
                Text(group.meanings.joinToString("；"), Modifier.weight(1f), fontSize = options.fontSize.sp,
                    lineHeight = (options.fontSize + options.lineSpacing).sp, color = Ink)
            }
            if (index < word.definitionGroups(options.meaningLimit).lastIndex) HorizontalDivider(color = Tint)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(onClick = onSpeak) { Text("发音", fontSize = 17.sp) }
            TextButton(onClick = onSpell) { Text("拼写", fontSize = 17.sp) }
            TextButton(onClick = onMeaning) { Text("释义", fontSize = 17.sp) }
            if (onCustomize != null) TextButton(onClick = onCustomize) { Text("自定义", fontSize = 17.sp) }
        }
    }
}

@Composable
internal fun WordList(entries: List<WordEntry>, mastered: Set<String>, empty: String, recent: String,
    onOpen: (WordEntry) -> Unit, onSpeak: (WordEntry) -> Unit) {
    if (entries.isEmpty()) { SheetBox { Note(empty) }; return }
    val scroll = rememberLazyListState(initialFirstVisibleItemIndex = entries.indexOfFirst { it.id == recent }.coerceAtLeast(0))
    LazyColumn(state = scroll, verticalArrangement = Arrangement.spacedBy(9.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        items(entries, key = { it.id }) { word ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp)).background(White).clickable { onOpen(word) }
                .padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(5.dp).height(48.dp).clip(CircleShape).background(
                    if (word.id in mastered) Color(0xFFD79632) else Color(0xFF65C4AF)))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(word.word, color = Ink, fontSize = 22.sp, lineHeight = 27.sp, fontWeight = FontWeight.SemiBold)
                    Note(word.phonetic + if (word.id in mastered) "  ·  已掌握" else "")
                    word.definitions.firstOrNull()?.let { Text("${it.chinesePos}  ${it.meaning}", fontSize = 17.sp, color = Ink) }
                }
                RoundAction(Icons.Rounded.VolumeUp, "朗读${word.word}") { onSpeak(word) }
                Icon(Icons.Rounded.ChevronRight, "单词详情", tint = MutedText)
            }
        }
    }
}

@Composable
internal fun SpeedChoices(gap: Int, change: (Int) -> Unit) {
    val labels = listOf("慢速", "稍慢", "标准", "稍快", "快速")
    val speeds = VoiceProfile.rhythm
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("拼写速度", Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Note("间隔 ${gap} 毫秒")
    }
    Choices(labels, labels[speeds.indexOf(gap).coerceAtLeast(0)]) { change(speeds[labels.indexOf(it)]) }
}
