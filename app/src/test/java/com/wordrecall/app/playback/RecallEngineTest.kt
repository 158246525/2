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
        val state = controller.start(queue).copy(queueIndex = 1, stepIndex = 2)
        val restored = controller.restore(queue, controller.checkpoint(state)!!)
        assertNotNull(restored)
        assertEquals("abandon", restored!!.current!!.word.id)
        assertEquals(2, restored.stepIndex)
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
