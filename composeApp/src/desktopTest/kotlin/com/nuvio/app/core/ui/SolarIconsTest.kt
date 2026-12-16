package com.nuvio.app.core.ui

import androidx.compose.ui.graphics.vector.ImageVector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SolarIconsTest {
    @Test
    fun everySolarPathParsesIntoANonEmptyVector() {
        val icons = SolarIcons::class.java.declaredMethods.filter { it.returnType == ImageVector::class.java && it.parameterCount == 0 }
        assertTrue(icons.isNotEmpty())
        for (getter in icons) {
            val icon = getter.invoke(SolarIcons) as ImageVector
            assertEquals(24f, icon.viewportWidth, icon.name)
            assertEquals(24f, icon.viewportHeight, icon.name)
            assertTrue(icon.root.size > 0, icon.name)
        }
    }
}
