package com.wordrecall.app.playback

import com.wordrecall.app.data.*
import com.wordrecall.app.audio.LatestPlaybackRequest
import org.junit.Assert.*
import org.junit.Test

class HtmlPlaybackRulesTest {
    private fun word() = WordEntry("record", "record", "/rɪˈkɔːd/", "cet4", listOf(
        Definition("vt.", "记录；记载"),
        Definition("动词", "录音；记录"),
        Definition("n.", "记录（文字，声音）；唱片"),
        Definition("adj.", "创纪录的"),
    ), emptyList())
    @Test fun groupsChineseAndEnglishPosWithoutLosingOtherPartsOfSpeech() {
        val g = word().definitionGroups(3)
        assertEquals(listOf("动词","名词","形容词"), g.map { it.partOfSpeech })
        assertEquals(listOf("记录","记载","录音"), g[0].meanings)
        assertEquals(listOf("记录（文字，声音）","唱片"), g[1].meanings)
        assertEquals(listOf("创纪录的"), g[2].meanings)
    }
    @Test fun twoSensesLimitAppliesPerGroupNotPerWord() {
        assertEquals(listOf(2,2,1), word().definitionGroups(2).map { it.meanings.size })
        assertEquals(3, word().definitionGroups(0)[0].meanings.size)
    }
    @Test fun originalOrderAndSpellingWholeWordSwitchAreHonoured() {
        val noWhole = RecallEngine(RecallSettings(wordRepeats=2, spellWhole=false,
            recallEnabled=false, examplesEnabled=false)).stepsFor(word())
        assertEquals(listOf(StepKind.WORD,StepKind.WORD,StepKind.SPELLING,StepKind.MEANING), noWhole.map { it.kind })
        val reordered = RecallEngine(RecallSettings(wordRepeats=1, spellingEnabled=false,
            recallEnabled=false, stageOrder=listOf(PlaybackStage.MEANING,PlaybackStage.WORD))).stepsFor(word())
        assertEquals(listOf(StepKind.MEANING,StepKind.WORD), reordered.map { it.kind })
    }
    @Test fun onlyLatestAsynchronousPlaybackRequestMayComplete() {
        val gate = LatestPlaybackRequest()
        val spelling = gate.begin()
        val meaning = gate.begin()
        val sentence = gate.begin()
        assertFalse(gate.isCurrent(spelling))
        assertFalse(gate.isCurrent(meaning))
        assertTrue(gate.isCurrent(sentence))
        gate.begin() // Stop or changing voice invalidates pending preparation as well.
        assertFalse(gate.isCurrent(sentence))
    }
}
