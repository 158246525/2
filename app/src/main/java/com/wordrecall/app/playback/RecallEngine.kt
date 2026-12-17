package com.wordrecall.app.playback

import com.wordrecall.app.data.WordEntry

/** Playback is represented as immutable, addressable steps so pause/resume never restarts a word. */
enum class Accent { US, UK }
enum class StepKind { WORD, SPELLING, MEANING, EXAMPLE, TRANSLATION, RECALL }
data class PlaybackStep(val kind: StepKind, val ordinal: Int = 1)
data class PlaybackCursor(val wordId: String, val stepIndex: Int, val cycle: Int)
data class RecallSettings(
    val accent: Accent = Accent.US,
    val wordRepeats: Int = 2,
    val spellingEnabled: Boolean = true,
    val meaningEnabled: Boolean = true,
    val examplesEnabled: Boolean = true,
    val exampleRepeats: Int = 2,
    val recallPauseMillis: Long = 2500
)
data class ScheduledWord(val word: WordEntry, val dueCycle: Int, val priority: Int = 0, val isReview: Boolean = false)
data class RecallGrade(val correct: Boolean, val confidence: Int)
data class ReviewState(val intervalCycles: Int = 2, val failures: Int = 0, val successes: Int = 0)

class RecallEngine(private val settings: RecallSettings) {
    fun stepsFor(word: WordEntry): List<PlaybackStep> = buildList {
        repeat(settings.wordRepeats.coerceIn(1, 5)) { add(PlaybackStep(StepKind.WORD, it + 1)) }
        if (settings.spellingEnabled) {
            add(PlaybackStep(StepKind.SPELLING)); add(PlaybackStep(StepKind.WORD, settings.wordRepeats.coerceIn(1, 5) + 1))
        }
        if (settings.meaningEnabled) add(PlaybackStep(StepKind.MEANING))
        if (settings.examplesEnabled && word.examples.isNotEmpty()) {
            add(PlaybackStep(StepKind.EXAMPLE, 1))
            add(PlaybackStep(StepKind.TRANSLATION, 1))
            repeat((settings.exampleRepeats.coerceIn(1, 3) - 1)) { add(PlaybackStep(StepKind.EXAMPLE, it + 2)) }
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
            result += ScheduledWord(word, index + firstInterval, if (weak) 4 else 2, isReview = true)
            result += ScheduledWord(word, index + secondInterval, if (weak) 3 else 1, isReview = true)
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
