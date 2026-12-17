package com.wordrecall.app.playback

import com.wordrecall.app.data.Definition
import com.wordrecall.app.data.Example
import com.wordrecall.app.data.WordEntry
import org.junit.Assert.*
import org.junit.Test

class FollowAlongTest {
    private val sample = WordEntry("glimpse", "glimpse", "", "gaokao",
        listOf(Definition("n.", "一瞥"), Definition("v.", "瞥见")),
        listOf(Example("She glimpsed the sea.", "她瞥见了海。", "source"),
            Example("A glimpse of the sea.", "海景的一瞥。", "source")), followAlongExampleIndex = 1)
    private val engine = RecallEngine(RecallSettings(followAlong = true))

    @Test fun tightWordAndChinesePairsSurroundSpellingAndAnchorWithoutAQuiz() {
        val queue = engine.followAlongQueue(listOf(sample))
        val first = engine.stepsFor(queue.first())
        assertEquals(listOf(StepKind.WORD, StepKind.CORE_GLOSS, StepKind.BREATH, StepKind.WORD, StepKind.CORE_GLOSS,
            StepKind.SPELLING, StepKind.MEANING, StepKind.EXAMPLE, StepKind.TRANSLATION,
            StepKind.WORD, StepKind.CORE_GLOSS, StepKind.BREATH), first.map { it.kind })
        queue.forEach { entry ->
            val plan = engine.stepsFor(entry)
            assertFalse(plan.any { it.kind == StepKind.RECALL })
            assertEquals(listOf(1, 1), plan.filter { it.kind in setOf(StepKind.EXAMPLE, StepKind.TRANSLATION) }.map { it.exampleIndex })
            assertEquals(listOf(1, 2, 3), plan.filter { it.kind == StepKind.CORE_GLOSS }.map { it.ordinal })
        }
        assertFalse(engine.stepsFor(queue.last()).any { it.kind == StepKind.SPELLING })
    }

    @Test fun unreviewedOrMissingAnchorIsNotRepeatedButWordAndGlossAlwaysAre() {
        listOf(sample.copy(followAlongExampleIndex = null), sample.copy(examples = sample.examples.take(1))).forEach { word ->
            val steps = engine.stepsFor(word)
            assertTrue(steps.none { it.kind in setOf(StepKind.EXAMPLE, StepKind.TRANSLATION) })
            assertEquals(3, steps.count { it.kind == StepKind.CORE_GLOSS })
        }
    }

    @Test fun smallGroupsRepeatInExactlyTheSameOrder() {
        val words = (1..7).map { sample.copy(id = "w$it") }
        val queue = engine.followAlongQueue(words)
        assertEquals(List(3) { words.take(5) }.flatten() + List(3) { words.drop(5) }.flatten(), queue.map { it.word })
        assertEquals(queue.indices.toList(), queue.map { it.dueCycle })
    }

    @Test fun losingNewWordEligibilityDoesNotBreakAGroupBeforeThreeDistinctDays() {
        val words = (1..3).map { sample.copy(id = "w$it") }
        val first = selectFollowAlongGroup(null, words, words, emptySet(), 100, 2, false)
        val laterSameDay = selectFollowAlongGroup(first, words, emptyList(), emptySet(), 100, 2, false)
        assertEquals(first, laterSameDay)
        val dayTwo = selectFollowAlongGroup(first, words, words.takeLast(1), setOf("w2"), 105, 2, false)
        assertEquals(listOf("w1"), dayTwo.ids)
        val dayThree = selectFollowAlongGroup(dayTwo, words, words.takeLast(1), emptySet(), 106, 2, false)
        assertEquals(listOf("w1"), dayThree.ids)
        val dayFour = selectFollowAlongGroup(dayThree, words, words.takeLast(1), emptySet(), 107, 2, false)
        assertEquals(listOf("w3"), dayFour.ids)
        assertEquals(setOf(107L), dayFour.days)
    }
}
