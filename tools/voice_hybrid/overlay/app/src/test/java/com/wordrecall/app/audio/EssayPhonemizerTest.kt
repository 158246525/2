package com.wordrecall.app.audio

import com.wordrecall.app.playback.Accent
import org.junit.Assert.*
import org.junit.Test

class EssayPhonemizerTest {
    private val words = listOf("don't", "skip", "one", "two", "twelve", "point", "dogs", "cafe", "minus", "hundred", "percent").associateWith { it }
    @Test fun keepsKnownWordsNumbersAndUnknownNames() {
        val p = EssayPhonemizer(Accent.UK,words::get).code("Don’t skip 12.2 dogs, Zyz.")
        assertEquals(listOf("Zyz"), p.spelledTokens)
        assertTrue(p.phones.joinToString(" ").contains("don't skip twelve point two dogs"))
        assertTrue(p.phones.joinToString(" ").contains("zɛd wI zɛd"))
    }
    @Test fun handlesAccentsAndRegionalLetterNames() {
        val p = EssayPhonemizer(Accent.US,words::get).code("Café Zyz")
        assertTrue(p.phones.joinToString(" ").startsWith("cafe zi"))
    }
    @Test fun keepsMeaningfulNumberSymbols() {
        val p = EssayPhonemizer(Accent.US,words::get).code("-100.2%")
        assertEquals("minus one hundred point two percent", p.phones.single())
    }
    @Test fun refusesUnsupportedScriptRatherThanDroppingIt() {
        assertThrows(IllegalStateException::class.java) {
            EssayPhonemizer(Accent.UK,words::get).code("dogs 中文")
        }
    }
}
