package app.gumpaper.text.layout

// Spec: CREATE-08

import kotlin.test.Test
import kotlin.test.assertEquals

class HyphenatorTest {
    private val h = Hyphenator.ENGLISH

    @Test fun classicExamples() {
        assertEquals(listOf("hy", "phen", "ation"), h.parts("hyphenation"))
        assertEquals(listOf("right", "eous", "ness"), h.parts("righteousness"))
        assertEquals(listOf("com", "puter"), h.parts("computer"), "no break leaves fewer than 3 letters at the end")
        assertEquals(listOf("al", "go", "rithm"), h.parts("algorithm"))
        assertEquals(listOf("as", "so", "ciate"), h.parts("associate"), "exception list")
    }

    @Test fun shortAndOddWordsAreLeftAlone() {
        assertEquals(listOf("the"), h.parts("the"))
        assertEquals(listOf("name’s"), h.parts("name’s"))
    }
}
