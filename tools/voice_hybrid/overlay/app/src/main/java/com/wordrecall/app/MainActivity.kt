package com.wordrecall.app

import android.os.Bundle
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import com.wordrecall.app.data.DailyCard
import com.wordrecall.app.data.DailyCardStore
import com.wordrecall.app.data.MarkedLine
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordrecall.app.data.WordCatalog
import com.wordrecall.app.data.WordEntry
import com.wordrecall.app.data.LearningProgressStore
import com.wordrecall.app.data.EssayStore
import com.wordrecall.app.data.LocalBackup
import com.wordrecall.app.audio.AudioAssetCatalog
import com.wordrecall.app.audio.LearningAudioBridge
import com.wordrecall.app.audio.EssaySpeechCatalog
import com.wordrecall.app.audio.VoiceProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.wordrecall.app.playback.*

private val Night = Paper
private val Panel = White
private val Mint = Violet
private val Muted = MutedText
private val BodyText = Ink

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val words = assets.open("data/words.json").bufferedReader().use { WordCatalog.parse(it.readText()) }
        setContent {
            MaterialTheme(colorScheme = clearTheme) {
                LearningApp(words)
            }
        }
    }
}

@Composable
private fun LearningApp(words: List<WordEntry>) {
    var mode by remember { mutableStateOf(FOLLOW_ALONG_MODE) }
    var tab by remember { mutableStateOf("开始学习") }
    var queue by remember { mutableStateOf(emptyList<ScheduledWord>()) }
    var queueIndex by remember { mutableIntStateOf(0) }
    var stepIndex by remember { mutableIntStateOf(0) }
    var paused by remember { mutableStateOf(true) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val playbackPrefs = remember(context) { context.getSharedPreferences("playback_options", 0) }
    var accent by remember { mutableStateOf(
        if (playbackPrefs.getString("default_accent", "") == Accent.UK.name) Accent.UK else Accent.US
    ) }
    var count by remember { mutableIntStateOf(playbackPrefs.getInt("count", 8).coerceIn(1, 100)) }
    var category by remember { mutableStateOf(
        playbackPrefs.getString("category", "cet4").takeIf { it in setOf("gaokao", "cet4", "cet6") } ?: "cet4"
    ) }
    val onlineReady = remember(context) { com.wordrecall.app.audio.DeliveryAudioProvider.available(context) }
    var deliveryMode by remember { mutableStateOf(playbackPrefs.getString("delivery_mode", "offline") ?: "offline") }
    var mobileAudio by remember { mutableStateOf(playbackPrefs.getBoolean("audio_mobile_data", false)) }
    // Candidate voices stay consistent across words, spelling and sentences.
    val englishVoice = false
    var mandarinVoice by remember { mutableStateOf(playbackPrefs.getBoolean("alternate_mandarin", false)) }
    var spellingGap by remember { mutableIntStateOf(
        playbackPrefs.getInt("spelling_gap", 340).takeIf { it in VoiceProfile.rhythm } ?: 340
    ) }
    var voiceRate by remember { mutableIntStateOf(playbackPrefs.getInt("voice_rate", 100).coerceIn(80, 120)) }
    val voiceProfile = remember(englishVoice, mandarinVoice, spellingGap) {
        VoiceProfile(englishVoice, mandarinVoice, spellingGap)
    }
    val followAlongStore = remember(context) { FollowAlongGroupStore(context) }
    var groupRevision by remember { mutableIntStateOf(0) }
    var shuffleWords by remember { mutableStateOf(playbackPrefs.getBoolean("shuffle", true)) }
    var stageOrder by remember { mutableStateOf(
        PlaybackStage.decode(playbackPrefs.getString("stages", "").orEmpty())
    ) }
    var sessionStageOrder by remember { mutableStateOf(stageOrder) }
    var newWordsOnly by remember { mutableStateOf(playbackPrefs.getBoolean("new_only", true)) }
    LaunchedEffect(count, category, newWordsOnly, englishVoice, mandarinVoice, spellingGap, voiceRate) {
        playbackPrefs.edit().putInt("count", count).putString("category", category)
            .putBoolean("new_only", newWordsOnly)
            .putBoolean("alternate_mandarin", mandarinVoice)
            .putInt("spelling_gap", spellingGap)
            .putInt("voice_rate", voiceRate).apply()
    }
    var showOrderEditor by remember { mutableStateOf(false) }
    var sourceNotices by remember { mutableStateOf<String?>(null) }
    val progressStore = remember(context) { LearningProgressStore(context) }
    val queueStore = remember(context) { PlaybackQueueStore(context) }
    var restoreAttempted by remember { mutableStateOf(false) }
    var mastered by remember { mutableStateOf(progressStore.masteredIds()) }
    var exposed by remember { mutableStateOf(progressStore.exposedIds()) }
    val dailyStore = remember(context) { DailyCardStore(context) }
    val allDailyCards = remember(words, dailyStore) {
        (dailyStore.cards + words.map(::fallbackDailyCard)).distinctBy { it.id }
    }
    var favorites by remember { mutableStateOf(progressStore.dailyFavoriteIds()) }
    var daily by remember { mutableStateOf<DailyCard?>(null) }
    var dailyDetail by remember { mutableStateOf<DailyCard?>(null) }
    var dailySpeaking by remember { mutableStateOf(false) }
    var favoriteCategory by remember { mutableStateOf("新知") }
    var audioNotice by remember { mutableStateOf("就绪") }
    var restoringSession by remember { mutableStateOf(false) }
    val essayStore = remember(context) { EssayStore(context) }
    val backupStore = remember(context) { LocalBackup(context) }
    var essays by remember { mutableStateOf(essayStore.all()) }
    var essayTitle by remember { mutableStateOf("") }
    var essayText by remember { mutableStateOf("") }
    var contentTab by remember { mutableStateOf("词库") }
    var contentLevel by remember { mutableStateOf("四级全部") }
    var contentQuery by remember { mutableStateOf("") }
    var selectedEssayId by remember { mutableStateOf<String?>(null) }
    var selectedSentence by remember { mutableIntStateOf(0) }
    var essayPlayingId by remember { mutableStateOf<String?>(null) }
    var essayPreparing by remember { mutableStateOf(false) }
    var essayStatus by remember { mutableStateOf("") }
    val essayScope = rememberCoroutineScope()

    var settingsNotice by remember { mutableStateOf("学习数据仅保存在本机") }
    val exportBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runCatching {
            (context.contentResolver.openOutputStream(uri) ?: error("无法创建备份文件")).bufferedWriter().use { it.write(backupStore.exportString()) }
            settingsNotice = "备份已导出。请妥善保存 JSON 文件。"
        }.onFailure { settingsNotice = "导出失败：${it.message}" }
    }
    val importBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: error("无法读取文件")
            backupStore.importString(raw)
            mastered = progressStore.masteredIds()
            exposed = progressStore.exposedIds()
            favorites = progressStore.dailyFavoriteIds()
            essays = essayStore.all()
            settingsNotice = "备份已导入，学习记录和作文已恢复。"
        }.onFailure { settingsNotice = "导入失败：${it.message}" }
    }

    val current = queue.getOrNull(queueIndex)
    LaunchedEffect(current == null, tab) {
        if (current == null && tab == "开始学习") exposed = progressStore.exposedIds()
    }
    val available = remember(words, category, mastered, exposed, newWordsOnly) {
        eligibleVocabulary(words, category, mastered, exposed, newWordsOnly)
    }
    val followAlongKey = "$category.$count.$shuffleWords.$newWordsOnly"
    val categoryBank = remember(words, category) { words.filter { category in it.levels } }
    val localDay = java.time.LocalDate.now().toEpochDay()
    val savedGroup = remember(followAlongKey, localDay, groupRevision) { followAlongStore.read(followAlongKey) }
    val reusable = remember(savedGroup, categoryBank, mastered, localDay) {
        reusableFollowAlongWords(savedGroup, categoryBank, mastered, localDay)
    }
    val followAlong = mode == FOLLOW_ALONG_MODE
    val playableCount = if (followAlong && reusable.isNotEmpty()) reusable.size else minOf(count, available.size)
    // A repeated position for the same word belongs to the same visible card visit.
    LaunchedEffect(tab, current?.word?.id) {
        dailySpeaking = false
        daily = if (tab == "开始学习") current?.let {
            dailyStore.nextForStudy(it.word.id) ?: fallbackDailyCard(it.word)
        } else null
    }
    val settings = remember(accent, mode, sessionStageOrder) {
        when (mode) {
            FOLLOW_ALONG_MODE -> RecallSettings(accent = accent, followAlong = true, recallPauseMillis = 1000)
            "强化训练" -> RecallSettings(accent = accent, wordRepeats = 3, exampleRepeats = 2, recallPauseMillis = 3500)
            "快速浏览" -> RecallSettings(accent = accent, wordRepeats = 1, spellingEnabled = false, meaningEnabled = true, examplesEnabled = true, exampleRepeats = 1, recallPauseMillis = 1000)
            else -> RecallSettings(accent = accent)
        }.copy(stageOrder = sessionStageOrder)
    }
    val engine = remember(settings) { RecallEngine(settings) }
    val steps = remember(current, engine) { current?.let(engine::stepsFor).orEmpty() }
    val step = steps.getOrNull(stepIndex)
    LaunchedEffect(words) {
        queueStore.restore(words)?.let { saved ->
            accent = saved.accent
            mode = saved.mode
            sessionStageOrder = saved.stageOrder
            queue = saved.queue
            queueIndex = saved.queueIndex
            stepIndex = saved.stepIndex
            paused = true
            restoringSession = true
        }
        restoreAttempted = true
    }
    LaunchedEffect(queue, queueIndex, stepIndex, accent, mode, sessionStageOrder, restoreAttempted) {
        if (restoreAttempted) queueStore.save(queue, queueIndex, stepIndex, accent, mode, sessionStageOrder)
    }
    fun finishQueue() {
        queue = emptyList()
        queueIndex = 0
        stepIndex = 0
        paused = true
        queueStore.clear()
        if (essayPlayingId != null) {
            essayStatus = "作文朗读结束。"
            essayPlayingId = null
        }
        audioNotice = "本轮队列已完成。"
    }
    val audioBridge = remember(context) {
        LearningAudioBridge(
            context = context,
            catalog = AudioAssetCatalog(context),
            onMissingAsset = { missing -> audioNotice = "离线音频缺失：$missing" },
            onPlayerError = { error -> paused = true; audioNotice = "播放异常：$error" },
            onPosition = { q, s -> queueIndex = q; stepIndex = s; audioNotice = "播放队列已就绪" },
            onPaused = { paused = it },
            onFinished = { finishQueue() },
        )
    }
    DisposableEffect(audioBridge) { onDispose { audioBridge.release() } }
    LaunchedEffect(queue, engine, restoreAttempted) {
        if (restoreAttempted && queue.isNotEmpty()) {
            audioBridge.load(queue, engine, accent, settings.recallPauseMillis, queueIndex, stepIndex, !paused, restoringSession, voiceProfile)
            restoringSession = false
        }
    }
    fun moveTo(q: Int, s: Int, play: Boolean = !paused) {
        if (q !in queue.indices) { audioBridge.stop(); finishQueue(); return }
        queueIndex = q
        stepIndex = s
        paused = !play
        if (!audioBridge.seek(q, s, play)) audioBridge.load(queue, engine, accent, settings.recallPauseMillis, q, s, play, profile = voiceProfile)
    }

    sourceNotices?.let { notices ->
        AlertDialog(
            onDismissRequest = { sourceNotices = null },
            title = { Text("来源与许可") },
            text = { Text(notices, Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { sourceNotices = null }) { Text("关闭") } },
        )
    }

    if (showOrderEditor) {
        AlertDialog(
            onDismissRequest = { showOrderEditor = false },
            title = { Text("单词内播放顺序") },
            text = {
                var draft by remember { mutableStateOf(stageOrder) }
                Column {
                    draft.forEachIndexed { index, stage ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("${index + 1}. ${stage.label}", modifier = Modifier.weight(1f))
                            TextButton(enabled = index > 0, onClick = {
                                draft = draft.toMutableList().apply { add(index - 1, removeAt(index)) }
                            }) { Text("上移") }
                        }
                    }
                    Text("轻松跟读会保留紧挨的英中词对。强化训练可调整顺序，快速浏览跳过拼写。", fontSize = 15.sp)
                    TextButton(onClick = { stageOrder = draft; showOrderEditor = false
                        playbackPrefs.edit().putString("stages", draft.joinToString(",") { it.name }).apply()
                    }) { Text("保存顺序") }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showOrderEditor = false }) { Text("取消") } },
        )
    }

    dailyDetail?.let { card ->
        AlertDialog(
            onDismissRequest = { dailyDetail = null },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    DailyCardView(card, card.id in favorites) {
                        favorites = progressStore.toggleDailyFavorite(card.id)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { dailyDetail = null }) { Text("关闭每日一句") } },
        )
    }
    Surface(Modifier.fillMaxSize(), color = Night) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("高频英语学习", color = Mint, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                when (tab) {
                    "开始学习" -> Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) { if (current == null) {
                        Text("开始学习", color = BodyText, fontSize = 29.sp, fontWeight = FontWeight.Bold)
                        Text("让重复有节奏，让记忆真正留下。", color = Muted, fontSize = 14.sp)
                        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(22.dp)) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("本次学习", color = BodyText, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                                Text("四级全部 4025 词 · 六级新增 1253 词 · 当前可选 ${available.size} 词", color = Muted, fontSize = 15.sp)
                                Button(onClick = {
                                    if (essayPlayingId != null) {
                                        audioBridge.stop()
                                        essayPlayingId = null
                                    }
                                    val next = if (followAlong) {
                                        val day = java.time.LocalDate.now().toEpochDay()
                                        val liveMastered = progressStore.masteredIds()
                                        val eligible = eligibleVocabulary(words, category, liveMastered, progressStore.exposedIds(), newWordsOnly)
                                        val group = selectFollowAlongGroup(followAlongStore.read(followAlongKey),
                                            categoryBank, eligible, liveMastered, day, count, shuffleWords)
                                        followAlongStore.save(followAlongKey, group)
                                        groupRevision++
                                        val byId = categoryBank.associateBy { it.id }
                                        engine.followAlongQueue(group.ids.mapNotNull(byId::get))
                                    } else engine.interleave(chooseVocabulary(available, count, shuffleWords), progressStore.weakWordIds())
                                    if (next.isNotEmpty()) {
                                        sessionStageOrder = stageOrder
                                        queue = next
                                        queueIndex = 0; stepIndex = 0; paused = false
                                    }
                                }, enabled = playableCount > 0, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "开始本轮单词学习" }, shape = RoundedCornerShape(14.dp)) {
                                    Text(if (followAlong) "开始跟读 · $playableCount 词" else "生成学习队列 · $playableCount 词")
                                }
                                Text("词库范围", color = BodyText, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    FilterChip(selected = category == "gaokao", onClick = { category = "gaokao" }, label = { Text("高考词汇") })
                                    FilterChip(selected = category == "cet4", onClick = { category = "cet4" }, label = { Text("四级全部") })
                                    FilterChip(selected = category == "cet6", onClick = { category = "cet6" }, label = { Text("六级新增") })
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(selected = newWordsOnly, onClick = { newWordsOnly = true }, label = { Text("未学习") })
                                    FilterChip(selected = !newWordsOnly, onClick = { newWordsOnly = false }, label = { Text("全部未掌握") })
                                }
                                if (newWordsOnly && playableCount == 0) {
                                    Text("这个词库没有新词了，可切换到全部未掌握。", color = Muted, fontSize = 15.sp)
                                }
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("本次数量：$count", color = BodyText, modifier = Modifier.weight(1f), fontSize = 17.sp)
                                    TextButton(enabled = count > 1, onClick = { count-- }) { Text("−1") }
                                    TextButton(enabled = count < 100, onClick = { count++ }) { Text("+1") }
                                }
                                Slider(value = count.toFloat(), onValueChange = { count = it.toInt().coerceIn(1, 100) }, valueRange = 1f..100f)
                                Text("记忆模式", color = BodyText, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    PLAYBACK_MODES.forEach { item -> FilterChip(selected = mode == item, onClick = { mode = item }, label = { Text(item, fontSize = 14.sp) }) }
                                }
                                Text("英文发音", color = BodyText, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(selected = accent == Accent.US, onClick = { accent = Accent.US; playbackPrefs.edit().putString("default_accent", accent.name).apply() }, label = { Text("美式发音") })
                                    FilterChip(selected = accent == Accent.UK, onClick = { accent = Accent.UK; playbackPrefs.edit().putString("default_accent", accent.name).apply() }, label = { Text("英式发音") })
                                }

                                Text(if (followAlong) "英中相邻、固定顺序，最多连用三个学习日。不用答题，想跟就跟。"
                                    else "按当前模式生成复习队列。", color = Muted, fontSize = 15.sp)
                            }
                        }
                    } else {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(if (followAlong) FOLLOW_ALONG_MODE else "高频记忆训练", color = BodyText, fontSize = 25.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f))
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("队列 ${queueIndex + 1} / ${queue.size}", color = Muted, fontSize = 15.sp)
                            Text(if (followAlong) "固定顺序复播" else if (current.isReview) "间隔复现" else "首次学习", color = Mint, fontSize = 15.sp)
                        }
                        LinearProgressIndicator(progress = { (queueIndex + 1).toFloat() / queue.size.coerceAtLeast(1) }, modifier = Modifier.fillMaxWidth(), color = Mint)
                        // Keep transport targets fixed as the spoken line changes height.
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(
                                onClick = {
                                    if (stepIndex > 0) moveTo(queueIndex, stepIndex - 1)
                                    else if (queueIndex > 0) moveTo(queueIndex - 1, engine.stepsFor(queue[queueIndex - 1]).lastIndex)
                                },
                                enabled = queueIndex > 0 || stepIndex > 0,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            ) { Text("上一步") }
                            Button(onClick = {
                                if (paused) {
                                    paused = false
                                    if (!audioBridge.resume()) moveTo(queueIndex, stepIndex, true)
                                } else {
                                    audioBridge.pause()
                                    paused = true
                                }
                            }, modifier = Modifier.weight(1f).heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp)) { Text(if (paused) "继续" else "暂停") }
                            Button(onClick = {
                                if (stepIndex < steps.lastIndex) moveTo(queueIndex, stepIndex + 1)
                                else moveTo(queueIndex + 1, 0)
                            }, modifier = Modifier.weight(1f).heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp)) { Text(if (stepIndex < steps.lastIndex) "下一步" else "下一个词") }
                        }
                        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth().padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(current.word.word, color = BodyText, fontSize = 38.sp, fontWeight = FontWeight.Bold)
                                Text(current.word.phonetic, color = Muted, fontSize = 16.sp)
                                Text(current.word.definitions.joinToString("  ·  ") { "${it.chinesePos} ${it.meaning}" }, color = BodyText, fontSize = 17.sp)
                                HorizontalDivider(color = Color(0xFFDDD8EC))
                                Text(step?.let { stepLabel(it) } ?: "本词完成", color = Mint, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                                Text("步骤 ${stepIndex + 1} / ${steps.size}", color = Muted, fontSize = 15.sp)
                                when (step?.kind) {
                                    StepKind.SPELLING -> Text(current.word.word.uppercase().toCharArray().joinToString(" · "), color = BodyText, fontSize = 19.sp)
                                    StepKind.CORE_GLOSS -> Text(current.word.followAlongGloss, color = BodyText, fontSize = 17.sp)
                                    StepKind.BREATH -> Unit
                                    StepKind.MEANING -> Text(current.word.definitions.joinToString("；") { "${it.chinesePos} ${it.meaning}" }, color = BodyText, fontSize = 17.sp)
                                    StepKind.EXAMPLE, StepKind.TRANSLATION -> {
                                        val example = current.word.examples.getOrNull(step?.exampleIndex ?: 0)
                                        Text(
                                            (if (step?.kind == StepKind.EXAMPLE) example?.english else example?.chinese).orEmpty(),
                                            color = BodyText,
                                            fontSize = 15.sp,
                                        )
                                        example?.sourceUrl?.let { url ->
                                            TextButton(onClick = {
                                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                                            }, contentPadding = PaddingValues(0.dp)) {
                                                Text("查看例句出处", color = Mint, fontSize = 16.sp)
                                            }
                                            example.licenseUrl?.let { license ->
                                                TextButton(onClick = {
                                                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(license))) }
                                                }, contentPadding = PaddingValues(0.dp)) {
                                                    Text("查看例句许可", color = Mint, fontSize = 16.sp)
                                                }
                                            }
                                        }
                                    }
                                    StepKind.RECALL -> Text("试着在心里回忆词义，几秒后继续播放。", color = Muted, fontSize = 14.sp)
                                    else -> Text(current.word.word, color = BodyText, fontSize = 22.sp)
                                }
                            }
                        }
                        daily?.takeIf { it.wordId == current.word.id }?.let { card ->
                            SentenceCard(
                                card = card,
                                saved = card.id in favorites,
                                speaking = dailySpeaking,
                                onStar = { favorites = progressStore.toggleDailyFavorite(card.id) },
                                onPlay = {
                                    if (dailySpeaking) {
                                        audioBridge.stop()
                                        dailySpeaking = false
                                        paused = true
                                        audioNotice = "每日一句朗读已停止。"
                                    } else {
                                        runCatching {
                                            audioBridge.stop()
                                            val plan = EssaySpeechCatalog.prepare(
                                                context, listOf(card.english.full), accent, voiceProfile, preview = true
                                            )
                                            dailySpeaking = true
                                            audioNotice = "正在朗读每日一句。"
                                            audioBridge.playEssay(plan, "每日一句", 0, {}, onClipFinished = {
                                                dailySpeaking = false
                                                paused = true
                                                audioNotice = "每日一句朗读完成，可继续当前单词。"
                                            })
                                        }.onFailure {
                                            dailySpeaking = false
                                            paused = true
                                            audioNotice = "每日一句朗读失败：${it.message}"
                                        }
                                    }
                                },
                                onSource = { dailyDetail = card },
                                onNext = {
                                    audioBridge.stop()
                                    dailySpeaking = false
                                    paused = true
                                    daily = dailyStore.nextForStudy(current.word.id) ?: fallbackDailyCard(current.word)
                                    audioNotice = "已更换包含 ${current.word.word} 的句子。"
                                },
                                tint = Color(0xFFFFFBF1),
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { moveTo(queueIndex, stepIndex, true) }, enabled = step != null, modifier = Modifier.weight(1f)) { Text("重播当前步骤") }
                            OutlinedButton(onClick = { moveTo(queueIndex + 1, 0) }, modifier = Modifier.weight(1f)) { Text("跳至下一个词") }
                        }
                        if (step?.kind == StepKind.RECALL) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = {
                                    progressStore.recordReview(current.word.id, true)
                                    moveTo(queueIndex + 1, 0, true)
                                }, modifier = Modifier.weight(1f)) { Text("想起来了") }
                                OutlinedButton(onClick = {
                                    progressStore.recordReview(current.word.id, false)
                                    moveTo(queueIndex + 1, 0, true)
                                }, modifier = Modifier.weight(1f)) { Text("没想起来") }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                mastered = mastered + current.word.id
                                progressStore.setMastered(current.word.id, true)
                                audioNotice = "已将 ${current.word.word} 标记为掌握。可继续学习或移除本队列中的该词。"
                            }, modifier = Modifier.weight(1f)) { Text(if (current.word.id in mastered) "已掌握 ✓" else "已掌握") }
                            OutlinedButton(onClick = {
                                audioBridge.stop()
                                val nextIndex = queue.take(queueIndex).count { it.word.id != current.word.id }
                                val remaining = queue.filterNot { it.word.id == current.word.id }
                                queue = remaining
                                queueIndex = nextIndex.coerceAtMost(remaining.lastIndex.coerceAtLeast(0))
                                stepIndex = 0
                                if (remaining.isEmpty()) {
                                    queueIndex = 0
                                    paused = true
                                    queueStore.clear()
                                    audioNotice = "本轮队列已清空。"
                                } else {
                                    paused = false
                                    audioNotice = "已从本轮队列移除 ${current.word.word}。"
                                }
                            }, enabled = current.word.id in mastered, modifier = Modifier.weight(1f)) { Text("移除") }
                        }
                        Text("播放状态：$audioNotice", color = Muted, fontSize = 14.sp)
                        TextButton(onClick = { audioBridge.stop(); queue = emptyList(); queueIndex = 0; stepIndex = 0; paused = true; queueStore.clear() }) { Text("结束本次学习", color = Muted) }
                    }
                    }
                    "收藏" -> {
                        Text("收藏", color = BodyText, fontSize = 27.sp, fontWeight = FontWeight.Bold)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            DailyCardStore.categories.forEach { category ->
                                FilterChip(selected = category == favoriteCategory,
                                    onClick = { favoriteCategory = category }, label = { Text(category) })
                            }
                        }
                        val saved = allDailyCards.filter { it.id in favorites && it.category == favoriteCategory }
                        if (saved.isEmpty()) Text("还没有这个类别的收藏。可以在学习时收藏每日一句。", color = Muted)
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(saved, key = { it.id }) { card ->
                                DailyCardView(card, true) { favorites = progressStore.toggleDailyFavorite(card.id) }
                            }
                        }
                    }
                    "内容" -> {
                        Text("内容", color = BodyText, fontSize = 27.sp, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = contentTab == "词库", onClick = { contentTab = "词库" }, label = { Text("全部词汇") })
                            FilterChip(selected = contentTab == "已掌握", onClick = { contentTab = "已掌握" }, label = { Text("已掌握") })
                            FilterChip(selected = contentTab == "作文", onClick = { contentTab = "作文" }, label = { Text("作文") })
                        }
                        if (contentTab == "词库") {
                            OutlinedTextField(
                                value = contentQuery,
                                onValueChange = { contentQuery = it },
                                label = { Text("搜索单词或中文词义") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                listOf("高考词汇", "四级全部", "六级新增").forEach { label ->
                                    FilterChip(selected = contentLevel == label, onClick = { contentLevel = label }, label = { Text(label) })
                                }
                            }
                            val level = when (contentLevel) { "高考词汇" -> "gaokao"; "六级新增" -> "cet6"; else -> "cet4" }
                            val result = remember(words, level, contentQuery) {
                                val query = contentQuery.trim().lowercase()
                                words.filter { word -> level in word.levels && (query.isBlank() ||
                                    word.word.lowercase().contains(query) ||
                                    word.definitions.any { it.meaning.contains(contentQuery.trim()) }) }
                            }
                            WordListSection("$contentLevel · ${result.size} 词", result, emptyHint = "没有找到符合条件的词。")
                        } else if (contentTab == "已掌握") {
                            WordListSection("已掌握单词", words.filter { it.id in mastered }, emptyHint = "标记掌握的单词会保存在这里。")
                        } else {
                            if (selectedEssayId == null) {
                                OutlinedTextField(value = essayTitle, onValueChange = { essayTitle = it }, label = { Text("作文标题") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                                OutlinedTextField(value = essayText, onValueChange = { essayText = it }, label = { Text("粘贴英文作文，系统自动分句") }, modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp), minLines = 3)
                                Button(onClick = {
                                    val saved = essayStore.add(essayTitle, essayText)
                                    if (saved != null) {
                                        essays = essayStore.all()
                                        essayTitle = ""
                                        essayText = ""
                                        selectedEssayId = saved.id
                                        selectedSentence = 0
                                        essayStatus = ""
                                    }
                                }, enabled = essayText.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("保存作文") }
                            }
                            if (essays.isEmpty()) Text("还没有作文。粘贴英文文章即可导入。", color = Muted)
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(essays, key = { it.id }) { essay ->
                                    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) {
                                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text(essay.title, color = BodyText, fontWeight = FontWeight.SemiBold)
                                                TextButton(onClick = {
                                                    if (essayPlayingId == essay.id) {
                                                        audioBridge.stop()
                                                        essayPlayingId = null
                                                        paused = true
                                                    }
                                                    essayStore.remove(essay.id)
                                                    essays = essayStore.all()
                                                    if (selectedEssayId == essay.id) selectedEssayId = null
                                                    essayScope.launch(Dispatchers.IO) {
                                                        EssaySpeechCatalog.clearDeletedEssay(context, essay.sentences)
                                                    }
                                                }) { Text("删除") }
                                            }
                                            Text("${essay.sentences.size} 句", color = Muted, fontSize = 15.sp)
                                            TextButton(onClick = {
                                                selectedEssayId = if (selectedEssayId == essay.id) null else essay.id
                                                selectedSentence = 0
                                                essayStatus = ""
                                            }) { Text(if (selectedEssayId == essay.id) "收起逐句内容" else "逐句学习") }
                                            if (selectedEssayId == essay.id) {
                                                val sentence = essay.sentences.getOrNull(selectedSentence)
                                                Button(
                                                    enabled = queue.isEmpty() && !essayPreparing,
                                                    onClick = {
                                                        if (essayPlayingId == essay.id && !paused) {
                                                            audioBridge.pause()
                                                        } else {
                                                            val start = selectedSentence
                                                            val voice = accent
                                                            essayPreparing = true
                                                            essayStatus = "正在本机准备朗读…"
                                                            essayScope.launch {
                                                                val plan = withContext(Dispatchers.IO) {
                                                                    runCatching { EssaySpeechCatalog.prepare(context, essay.sentences, voice, voiceProfile) }
                                                                }
                                                                plan.onSuccess { prepared ->
                                                                    if (queue.isEmpty() && selectedEssayId == essay.id) {
                                                                        essayPlayingId = essay.id
                                                                        essayStatus = if (prepared.spelled.isEmpty()) "" else
                                                                            "词典未收录的词将逐字母读出：" + prepared.spelled.take(4).joinToString("、")
                                                                        audioBridge.playEssay(prepared, essay.title, start,
                                                                            onSentence = { selectedSentence = it })
                                                                    }
                                                                }.onFailure {
                                                                    essayStatus = it.message ?: "作文暂时无法朗读。"
                                                                }
                                                                essayPreparing = false
                                                            }
                                                        }
                                                    },
                                                    modifier = Modifier.fillMaxWidth().semantics {
                                                        contentDescription = if (essayPlayingId == essay.id && !paused) "暂停作文朗读" else "朗读当前作文"
                                                    },
                                                ) { Text(if (essayPlayingId == essay.id && !paused) "暂停朗读" else "从本句开始朗读") }
                                                Text("${selectedSentence + 1} / ${essay.sentences.size}", color = Mint, fontSize = 15.sp)
                                                Text(sentence.orEmpty(), color = BodyText, lineHeight = 24.sp)
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    OutlinedButton(onClick = { selectedSentence = (selectedSentence - 1).coerceAtLeast(0) }, enabled = selectedSentence > 0) { Text("上一句") }
                                                    OutlinedButton(onClick = { selectedSentence = (selectedSentence + 1).coerceAtMost(essay.sentences.lastIndex) }, enabled = selectedSentence < essay.sentences.lastIndex) { Text("下一句") }
                                                }
                                                if (queue.isNotEmpty()) Text("请先结束单词学习队列。", color = Muted, fontSize = 14.sp)
                                                if (essayStatus.isNotBlank()) Text(essayStatus, color = Muted, fontSize = 14.sp)
                                                Text("全部在本机离线朗读。", color = Muted, fontSize = 14.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text("设置", color = BodyText, fontSize = 27.sp, fontWeight = FontWeight.Bold)
                        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("学习数据", color = BodyText, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                                Text("收藏 ${favorites.size} 个 · 已掌握 ${mastered.size} 个 · 作文 ${essays.size} 篇", color = Muted, fontSize = 15.sp)
                                Button(onClick = { exportBackup.launch("word-recall-backup.json") }, modifier = Modifier.fillMaxWidth()) { Text("导出学习备份") }
                                OutlinedButton(onClick = { importBackup.launch(arrayOf("application/json", "text/json", "*/*")) }, modifier = Modifier.fillMaxWidth()) { Text("导入学习备份") }
                                Text(settingsNotice, color = Muted, fontSize = 14.sp)
                            }
                        }
                        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("发音与播放", color = BodyText, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                                Text("音频模式", color = BodyText, fontSize = 18.sp)
                                val deliveryLabels = mapOf("离线" to "offline", "在线" to "online", "自动" to "auto")
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    deliveryLabels.forEach { (label, value) ->
                                        OutlinedButton(enabled = value == "offline" || onlineReady, onClick = {
                                            deliveryMode = value
                                            playbackPrefs.edit().putString("delivery_mode", value).apply()
                                        }) { Text(if (deliveryMode == value) "✓ $label" else label) }
                                    }
                                }
                                Text(if (onlineReady) "在线：按需下载；自动：缓存优先，未缓存时使用内置音频。切换从下一轮学习生效。" else "在线音源尚未配置，目前使用内置离线音频。", color = Muted, fontSize = 16.sp)
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("允许移动网络下载音频", Modifier.weight(1f), color = BodyText, fontSize = 17.sp)
                                    Switch(checked = mobileAudio, enabled = onlineReady, onCheckedChange = {
                                        mobileAudio = it
                                        playbackPrefs.edit().putBoolean("audio_mobile_data", it).apply()
                                    })
                                }
                                Text("英文音色：美式自然音 / 英式自然音", color = BodyText, fontSize = 17.sp)
                                Text("中文音色", color = BodyText, fontSize = 17.sp)
                                Choices(listOf("自然女声", "明亮女声"), if (mandarinVoice) "明亮女声" else "自然女声") {
                                    mandarinVoice = it == "明亮女声"
                                }
                                SpeedChoices(spellingGap) { spellingGap = it }
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("单词与例句速度", Modifier.weight(1f), color = BodyText, fontSize = 17.sp)
                                    Text("${voiceRate}%", color = Muted, fontSize = 15.sp)
                                }
                                Slider(value = voiceRate.toFloat(), onValueChange = { voiceRate = it.toInt() },
                                    valueRange = 80f..120f, steps = 3)
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("打乱词汇顺序", modifier = Modifier.weight(1f), color = BodyText, fontSize = 17.sp)
                                    Switch(checked = shuffleWords, onCheckedChange = {
                                        shuffleWords = it
                                        playbackPrefs.edit().putBoolean("shuffle", it).apply()
                                    })
                                }
                                OutlinedButton(onClick = { showOrderEditor = true }) { Text("调整单词内播放顺序") }
                                OutlinedButton(onClick = {
                                    sourceNotices = runCatching {
                                        context.assets.open("notices/source-notices.txt").bufferedReader().use { it.readText() }
                                    }.getOrElse { "暂时无法打开来源与许可。" }
                                }) { Text("资料来源与许可") }
                                Text("新的发音设置从下一轮学习开始生效。", color = Muted, fontSize = 14.sp)
                                Text("当前：$audioNotice", color = Muted, fontSize = 14.sp)
                                Text("美式、英式和中文发音均可全离线使用。", color = Muted, fontSize = 14.sp)
                            }
                        }
                    }
                }
            }
            NavigationBar(containerColor = Panel) {
                listOf("开始学习", "收藏", "内容", "设置").forEach { label ->
                    NavigationBarItem(selected = tab == label, onClick = { tab = label }, icon = { }, label = { Text(label, fontSize = 15.sp) })
                }
            }
        }
    }
}

@Composable private fun WordListSection(title: String, entries: List<WordEntry>, emptyHint: String) {
    Text(title, color = BodyText, fontSize = 27.sp, fontWeight = FontWeight.Bold)
    if (entries.isEmpty()) {
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
            Text(emptyHint, Modifier.padding(18.dp), color = Muted, lineHeight = 24.sp)
        }
    } else {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
            items(entries, key = { it.id }) { word ->
                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(word.word, color = BodyText, fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
                            Text(word.definitions.take(2).joinToString("；") { "${it.chinesePos} ${it.meaning}" }, color = Muted, fontSize = 16.sp)
                        }
                        Text(word.phonetic, color = Mint, fontSize = 15.sp)
                    }
                }
            }
        }
    }
}

@Composable private fun SimpleSection(title: String, body: String) {
    Text(title, color = BodyText, fontSize = 27.sp, fontWeight = FontWeight.Bold)
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
        Text(body, Modifier.padding(18.dp), color = Muted, lineHeight = 24.sp)
    }
}

private fun stepLabel(step: PlaybackStep): String = when (step.kind) {
    StepKind.WORD -> "单词复述 · 第 ${step.ordinal} 遍"
    StepKind.SPELLING -> "逐字母拼写"
    StepKind.MEANING -> "中文释义"
    StepKind.CORE_GLOSS -> "核心中文词义"
    StepKind.BREATH -> "换气停顿"
    StepKind.EXAMPLE -> "英文例句 · 第 ${step.ordinal} 遍"
    StepKind.TRANSLATION -> "例句中文翻译"
    StepKind.RECALL -> "主动回忆"
}

private fun fallbackDailyCard(word: WordEntry): DailyCard {
    val meaning = word.definitions.firstOrNull()?.meaning.orEmpty().ifBlank { "这个词" }
    return DailyCard(
        id = "study-${word.id}",
        wordId = word.id,
        category = "例句",
        english = MarkedLine("The word ", word.word, " is in my study list today."),
        chinese = MarkedLine("我今天学习的词是“", meaning, "”。"),
        source = "本地学习例句",
        url = "",
    )
}

@Composable
private fun DailyCardView(card: DailyCard, saved: Boolean, onToggle: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var showSource by remember(card.id) { mutableStateOf(false) }
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("每日一句 · ${card.displayType}", color = Mint, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            HighlightedDailyLine(card.english)
            HighlightedDailyLine(card.chinese)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { showSource = !showSource }) {
                    Text(if (showSource) "收起出处" else "查看出处", fontSize = 16.sp)
                }
                OutlinedButton(onClick = onToggle) { Text(if (saved) "★ 已收藏" else "☆ 收藏本句", fontSize = 16.sp) }
            }
            if (showSource) {
                Text(card.attribution, color = Muted, fontSize = 16.sp, lineHeight = 23.sp)
                if (card.url.isNotBlank()) TextButton(onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(card.url))) }
                }) { Text("打开原文", fontSize = 16.sp) }
                card.secondaryUrl?.let { link -> TextButton(onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
                }) { Text(if (card.licenseUrl == null) "查看中文词义来源" else "查看中文译句来源", fontSize = 16.sp) } }
                card.licenseUrl?.let { link -> TextButton(onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
                }) { Text("查看授权许可", fontSize = 16.sp) } }
            }
        }
    }
}

@Composable
private fun HighlightedDailyLine(line: MarkedLine) {
    Text(buildAnnotatedString {
        append(line.before)
        withStyle(SpanStyle(color = Mint, fontWeight = FontWeight.Bold)) { append(line.focus) }
        append(line.after)
    }, color = BodyText, fontSize = 18.sp, lineHeight = 26.sp)
}
