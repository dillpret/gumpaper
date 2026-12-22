package app.gumpaper.core.model

// Spec: ACC-01

import kotlin.test.Test
import kotlin.test.assertEquals

class ColourNameTest {
    @Test fun coloursAreCalledWhatPeopleCallThem() {
        for ((argb, name) in listOf(
            0xFF000000 to "black", 0xFFFFFFFF to "white", 0xFF808080 to "grey", 0xFFE03030 to "red", 0xFF1F3A8A to "dark blue", 0xFF3B6FE0 to "blue",
            0xFFFFE94D to "yellow", 0xFF2E9E4F to "green", 0xFF7A4A24 to "brown", 0xFFF08A24 to "orange", 0xFFFF9EC4 to "pink", 0xFF7B3FC4 to "purple", 0xFFFBF3E0 to "cream", 0xFF1E9E9E to "teal",
        )) assertEquals(name, ColourName.of(argb.toInt()), "%08x".format(argb))
    }
}
