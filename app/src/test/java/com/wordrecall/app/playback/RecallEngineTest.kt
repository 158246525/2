package com.wordrecall.app.playback

import com.wordrecall.app.data.*
import org.junit.Assert.*
import org.junit.Test

class RecallEngineTest {
    private val sample = WordEntry("abandon", "abandon", "/əˈbændən/", "gaokao", listOf(Definition("v.", "放弃")), listOf(Example("We abandon it.", "我们放弃它。", "source")))

    @Test fun defaultModeHasTwoWordPlaysSpellingMeaningExampleTranslationAndRecall() {
        val steps = RecallEngine(RecallSettings()).stepsFor(sample)
        assertEquals(3, steps.count { it.kind == StepKind.WORD }) // two initial repetitions + spelling reinforcement
        assertEquals(1, steps.count { it.kind == StepKind.SPELLING })
        assertEquals(1, steps.count { it.kind == StepKind.MEANING })
        assertEquals(2, steps.count { it.kind == StepKind.EXAMPLE })
        assertTrue(steps.any { it.kind == StepKind.TRANSLATION })
        assertEquals(StepKind.RECALL, steps.last().kind)
    }

    @Test fun vocabularyAndStageOrderAreIndependent() {
        val words = (0..11).map { sample.copy(id = "w$it", word = "word$it") }
        val sourceOrder = chooseVocabulary(words, 6, false)
        assertEquals(words.take(6), sourceOrder)
        val shuffled = chooseVocabulary(words, 6, true, kotlin.random.Random(18))
        assertEquals(6, shuffled.distinctBy { it.id }.size)
        assertTrue(shuffled.all { it in words })
        assertNotEquals(sourceOrder, shuffled)
        val reordered = RecallEngine(RecallSettings(stageOrder = PlaybackStage.decode("MEANING,WORD,SPELLING,EXAMPLES")))
        assertEquals(sourceOrder, reordered.interleave(sourceOrder).filterNot { it.isReview }.map { it.word })
        val steps = reordered.stepsFor(sample)
        assertEquals(StepKind.MEANING, steps.first().kind)
        assertEquals(StepKind.RECALL, steps.last().kind)
        assertEquals(PlaybackStage.entries, PlaybackStage.decode("WORD,WORD,SPELLING,EXAMPLES"))
    }

    @Test fun newQueueNeverSelectsSeenMasteredOrOtherBankWords() {
        val bank = listOf(sample, sample.copy(id = "seen"), sample.copy(id = "done"), sample.copy(id = "other", category = "cet4"))
        val learned = setOf("seen")
        val mastered = setOf("done")
        assertEquals(listOf(sample), eligibleVocabulary(bank, "gaokao", mastered, learned, true))
        assertEquals(listOf(sample, bank[1]), eligibleVocabulary(bank, "gaokao", mastered, learned, false))
    }

    @Test fun repeatsOneExampleAndItsTranslationBeforeRotatingAtReview() {
        val entry = sample.copy(examples = List(3) { Example("Example $it.", "例句$it", "source") })
        val engine = RecallEngine(RecallSettings())
        val queue = engine.interleave(listOf(entry))
        assertEquals(listOf(0, 1, 2), queue.map { it.exampleIndex })
        queue.forEachIndexed { index, scheduled ->
            val selected = engine.stepsFor(scheduled).filter { it.kind == StepKind.EXAMPLE || it.kind == StepKind.TRANSLATION }
            assertEquals(listOf(StepKind.EXAMPLE, StepKind.TRANSLATION, StepKind.EXAMPLE), selected.map { it.kind })
            assertEquals(listOf(index, index, index), selected.map { it.exampleIndex })
        }
    }

    @Test fun interleavingRevisitsEarlierWords() {
        val words = listOf(sample, sample.copy(id="ability", word="ability"), sample.copy(id="able", word="able"), sample.copy(id="about", word="about"))
        val queue = RecallEngine(RecallSettings()).interleave(words)
        assertEquals(3, queue.count { it.word.id == "abandon" })
    }

    @Test fun weakWordsReturnEarlierThanStrongWords() {
        val words = (0..5).map { sample.copy(id="w$it", word="word$it") }
        val strong = RecallEngine(RecallSettings()).interleave(words).filter { it.isReview && it.word.id == "w0" }.first()
        val weak = RecallEngine(RecallSettings()).interleave(words, setOf("w0")).filter { it.isReview && it.word.id == "w0" }.first()
        assertTrue(weak.dueCycle < strong.dueCycle)
    }

    @Test fun pauseAndResumePreserveExactStep() {
        val engine = RecallEngine(RecallSettings())
        val controller = LearningSessionController(engine)
        val queue = engine.interleave(listOf(sample, sample.copy(id = "ability", word = "ability")))
        val started = controller.start(queue).copy(stepIndex = 3)
        val paused = controller.pause(started)
        val resumed = controller.resume(paused)
        assertEquals(3, resumed.stepIndex)
        assertEquals(SessionStatus.PLAYING, resumed.status)
    }

    @Test fun checkpointRestoresStableWordAndCycle() {
        val engine = RecallEngine(RecallSettings())
        val controller = LearningSessionController(engine)
        val queue = engine.interleave(listOf(sample, sample.copy(id = "ability", word = "ability")))
        val reviewIndex = queue.indexOfFirst { it.word.id == sample.id && it.isReview }
        assertTrue(reviewIndex > 0)
        val state = controller.start(queue).copy(queueIndex = reviewIndex, stepIndex = 2)
        val checkpoint = controller.checkpoint(state)!!
        val restored = controller.restore(queue, checkpoint)
        assertNotNull(restored)
        assertEquals(sample.id, restored!!.current!!.word.id)
        assertEquals(reviewIndex, restored.queueIndex)
        assertEquals(queue[reviewIndex].dueCycle, restored.current!!.dueCycle)
        assertEquals(2, restored.stepIndex)
        assertEquals(SessionStatus.PAUSED, restored.status)
        assertNull(controller.restore(queue, checkpoint.copy(cycle = -1)))
    }

    @Test fun lastStepMovesToNextQueueEntryWithoutRestartingEarlierStep() {
        val engine = RecallEngine(RecallSettings())
        val controller = LearningSessionController(engine)
        val queue = listOf(ScheduledWord(sample, 0), ScheduledWord(sample.copy(id = "ability", word = "ability"), 1))
        val state = controller.start(queue).copy(stepIndex = engine.stepsFor(sample).lastIndex)
        val next = controller.nextStep(state)
        assertEquals(1, next.queueIndex)
        assertEquals(0, next.stepIndex)
    }

    @Test fun lowConfidenceShortensReviewInterval() {
        val engine = RecallEngine(RecallSettings())
        val updated = engine.updateReviewState(ReviewState(intervalCycles = 6), RecallGrade(correct = false, confidence = 0))
        assertEquals(1, updated.intervalCycles)
        assertEquals(1, updated.failures)
    }
}
