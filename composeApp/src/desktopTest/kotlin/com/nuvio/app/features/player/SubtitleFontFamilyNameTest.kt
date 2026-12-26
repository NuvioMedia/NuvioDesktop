package com.nuvio.app.features.player

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals

class SubtitleFontFamilyNameTest {
    @Test
    fun legacyFamilyWinsOverTypographicFamily() {
        val font = fontWithNames(1 to "thmanyah serif display Med", 16 to "thmanyah serif display")
        assertEquals("thmanyah serif display Med", subtitleFontFamilyName(font))
    }

    private fun fontWithNames(vararg names: Pair<Int, String>): ByteArray {
        val strings = names.map { it.second.toByteArray(Charsets.UTF_16BE) }
        val output = ByteArrayOutputStream()
        DataOutputStream(output).apply {
            writeBytes("OTTO")
            writeShort(1)
            repeat(3) { writeShort(0) }
            writeBytes("name")
            writeInt(0)
            writeInt(28)
            writeInt(6 + names.size * 12 + strings.sumOf { it.size })
            writeShort(0)
            writeShort(names.size)
            writeShort(6 + names.size * 12)
            var offset = 0
            names.forEachIndexed { index, (id, _) ->
                listOf(3, 1, 0x409, id, strings[index].size, offset).forEach(::writeShort)
                offset += strings[index].size
            }
            strings.forEach(::write)
        }
        return output.toByteArray()
    }
}
