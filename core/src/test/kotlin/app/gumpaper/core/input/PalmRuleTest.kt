package app.gumpaper.core.input

// Spec: CTRL-04, AC-37

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PalmRuleTest {
    @Test fun aFingertipWithThePenAwayCounts() {
        assertFalse(PalmRule.isPalm(nowMs = 10_000, lastPenMs = 0, penHovering = false, contactMm = 8.0))
    }

    @Test fun contactsWhileThePenHoversOrJustLiftedArePalms() {
        assertTrue(PalmRule.isPalm(10_000, 0, penHovering = true, contactMm = 8.0))
        assertTrue(PalmRule.isPalm(10_000, 9_900, penHovering = false, contactMm = 8.0))
        assertFalse(PalmRule.isPalm(10_000, 10_000 - PalmRule.RECENT_PEN_MS, penHovering = false, contactMm = 8.0))
    }

    @Test fun aWideContactIsAPalmEvenWithThePenAway() {
        // AC-37: a palm resting near verse text never opens cross references.
        assertTrue(PalmRule.isPalm(10_000, 0, penHovering = false, contactMm = 30.0))
    }
}
