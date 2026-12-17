package com.wordrecall.app.playback

import com.wordrecall.app.data.WordEntry
import kotlin.random.Random

/** Playback is represented as immutable, addressable steps so pause/resume never restarts a word. */
enum class Accent { US, UK }
enum class StepKind { WORD, SPELLING, MEANING, CORE_GLOSS, EXAMPLE, TRANSLATION, BREATH, RECALL }
enum class PlaybackStage(val label: String) {
    WORD("单词"), SPELLING("拼写"), MEANING("释义"), EXAMPLES("例句与翻译");
    companion object {
        fun decode(raw: String): List<PlaybackStage> {
            val decoded = raw.split(",").mapNotNull { token -> entries.firstOrNull { it.name == token } }
            return decoded.takeIf { it.size == entries.size && it.toSet().size == entries.size } ?: entries
        }
    }
}

internal fun eligibleVocabulary(
    words: List<WordEntry>, category: String, mastered: Set<String>, exposed: Set<String>, newOnly: Boolean,
): List<WordEntry> = words.filter { it.category == category && it.id !in mastered && (!newOnly || it.id !in exposed) }

internal fun chooseVocabulary(
    available: List<WordEntry>, count: Int, shuffle: Boolean, random: Random = Random.Default,
): List<WordEntry> = (if (shuffle) available.shuffled(random) else available).take(count.coerceAtLeast(0))

data class PlaybackStep(val kind: StepKind, val ordinal: Int = 1, val exampleIndex: Int = 0)
data class PlaybackCursor(val wordId: String, val stepIndex: Int, val cycle: Int)
data class RecallSettings(
    val accent: Accent = Accent.US,
    val wordRepeats: Int = 2,
    val spellingEnabled: Boolean = true,
    val meaningEnabled: Boolean = true,
    val examplesEnabled: Boolean = true,
    val exampleRepeats: Int = 2,
    val recallPauseMillis: Long = 2500,
    val stageOrder: List<PlaybackStage> = PlaybackStage.entries,
    val followAlong: Boolean = false
)
data class ScheduledWord(val word: WordEntry, val dueCycle: Int, val priority: Int = 0, val isReview: Boolean = false, val exampleIndex: Int = 0)
data class RecallGrade(val correct: Boolean, val confidence: Int)
data class ReviewState(val intervalCycles: Int = 2, val failures: Int = 0, val successes: Int = 0)

class RecallEngine(private val settings: RecallSettings) {
    fun stepsFor(scheduled: ScheduledWord): List<PlaybackStep> =
        if (settings.followAlong) followAlongSteps(scheduled.word, scheduled.isReview)
        else stepsFor(scheduled.word, scheduled.exampleIndex)

    private fun followAlongSteps(word: WordEntry, review: Boolean): List<PlaybackStep> = buildList {
        fun pair(ordinal: Int) {
            add(PlaybackStep(StepKind.WORD, ordinal))
            if (word.definitions.isNotEmpty()) add(PlaybackStep(StepKind.CORE_GLOSS, ordinal))
        }
        pair(1)
        add(PlaybackStep(StepKind.BREATH))
        pair(2)
        if (!review) {
            // Keep the immediate bilingual pair intact; teach spelling and the full gloss separately.
            settings.stageOrder.forEach { stage -> when (stage) {
                PlaybackStage.SPELLING -> if (settings.spellingEnabled) add(PlaybackStep(StepKind.SPELLING))
                PlaybackStage.MEANING -> if (settings.meaningEnabled && word.definitions.isNotEmpty()) add(PlaybackStep(StepKind.MEANING))
                else -> Unit
            } }
        }
        // Avoid switching meanings mid-rhythm. Only play an anchor example whose translation
        // contains the same core gloss (or its stem with a trailing adjective particle removed).
        val gloss = word.definitions.firstOrNull()?.meaning.orEmpty().trim()
        val stem = gloss.removeSuffix("的").takeIf { it.length >= 2 } ?: gloss
        val anchor = if (stem.isBlank()) -1 else word.examples.indexOfFirst { stem in it.chinese }
        if (settings.examplesEnabled && anchor >= 0) {
            add(PlaybackStep(StepKind.EXAMPLE, exampleIndex = anchor))
            add(PlaybackStep(StepKind.TRANSLATION, exampleIndex = anchor))
        }
        pair(3)
        add(PlaybackStep(StepKind.BREATH))
    }

    fun followAlongQueue(words: List<WordEntry>): List<ScheduledWord> = buildList {
        words.chunked(5).forEach { group ->
            repeat(3) { pass ->
                group.forEach { word -> add(ScheduledWord(word, size, isReview = pass > 0)) }
            }
        }
    }

    fun stepsFor(word: WordEntry, exampleIndex: Int = 0): List<PlaybackStep> =
        if (settings.followAlong) followAlongSteps(word, review = false) else buildList {
        val repeats = settings.wordRepeats.coerceIn(1, 5)
        for (stage in settings.stageOrder) when (stage) {
            PlaybackStage.WORD -> repeat(repeats) { add(PlaybackStep(StepKind.WORD, it + 1)) }
            PlaybackStage.SPELLING -> if (settings.spellingEnabled) {
                add(PlaybackStep(StepKind.SPELLING))
                add(PlaybackStep(StepKind.WORD, repeats + 1))
            }
            PlaybackStage.MEANING -> if (settings.meaningEnabled) add(PlaybackStep(StepKind.MEANING))
            PlaybackStage.EXAMPLES -> if (settings.examplesEnabled && word.examples.isNotEmpty()) {
                val selected = exampleIndex.mod(word.examples.size)
                add(PlaybackStep(StepKind.EXAMPLE, exampleIndex = selected))
                add(PlaybackStep(StepKind.TRANSLATION, exampleIndex = selected))
                repeat(settings.exampleRepeats.coerceIn(1, 3) - 1) {
                    add(PlaybackStep(StepKind.EXAMPLE, ordinal = it + 2, exampleIndex = selected))
                }
            }
        }
        add(PlaybackStep(StepKind.RECALL))
    }

    /** First exposure pass, followed by spaced reviews. Weak words are scheduled earlier. */
    fun interleave(words: List<WordEntry>, weakIds: Set<String> = emptySet()): List<ScheduledWord> {
        if (words.isEmpty()) return emptyList()
        val result = mutableListOf<ScheduledWord>()
        words.forEachIndexed { index, word ->
            result += ScheduledWord(word, index, isReview = false)
            val weak = word.id in weakIds
            // Two spaced retrievals per word: weak words return sooner and receive higher priority.
            val firstInterval = if (weak) 1 else 3
            val secondInterval = if (weak) 3 else 7
            result += ScheduledWord(word, index + firstInterval, if (weak) 4 else 2, isReview = true, exampleIndex = 1)
            result += ScheduledWord(word, index + secondInterval, if (weak) 3 else 1, isReview = true, exampleIndex = 2)
        }
        return result.sortedWith(compareBy<ScheduledWord> { it.dueCycle }.thenByDescending { it.priority }.thenBy { item -> words.indexOfFirst { w -> w.id == item.word.id } })
    }

    /** Simple adaptive cycle interval. Low confidence or a miss shortens the next interval. */
    fun updateReviewState(state: ReviewState, grade: RecallGrade): ReviewState = if (!grade.correct || grade.confidence <= 1) {
        state.copy(intervalCycles = 1, failures = state.failures + 1)
    } else {
        val next = when (grade.confidence) { 2 -> (state.intervalCycles + 1).coerceAtMost(5); else -> (state.intervalCycles * 2).coerceAtMost(12) }
        state.copy(intervalCycles = next, successes = state.successes + 1)
    }

    fun next(cursor: PlaybackCursor, word: WordEntry): PlaybackCursor? {
        val steps = stepsFor(word)
        return if (cursor.stepIndex !in steps.indices || cursor.stepIndex == steps.lastIndex) null
        else cursor.copy(stepIndex = cursor.stepIndex + 1)
    }
}
