package app.gumpaper.core.bag

// Spec: BAG-17

import kotlin.test.Test
import kotlin.test.assertEquals

class SatchelLookTest {
    @Test fun roundTripsEveryMaterial() {
        for (m in SatchelLook.Material.entries) {
            val look = SatchelLook(m, SatchelLook.COLOURS[3])
            assertEquals(look, SatchelLook.decode(look.encode()))
        }
    }

    @Test fun unreadableLooksFallBackToTheStarterLeather() {
        assertEquals(SatchelLook(), SatchelLook.decode(null))
        assertEquals(SatchelLook(), SatchelLook.decode("velvet:ff00ff00"))
        assertEquals(SatchelLook(SatchelLook.Material.FELT), SatchelLook.decode("felt:zz"))
        assertEquals(SatchelLook.STARTER_BROWN, SatchelLook().argb)
    }
}
