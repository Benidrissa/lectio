package io.github.benidrissa.lectio.data

import io.github.benidrissa.lectio.model.AppSettings
import io.github.benidrissa.lectio.model.ReaderSettings
import io.github.benidrissa.lectio.model.TwoPages
import org.junit.Assert.assertEquals
import org.junit.Test

class TwoPagesSettingTest {
    @Test
    fun settingsStoredBeforeTheSettingExistedReadAsAuto() {
        val old = """{"theme":"DARK","reader":{"fontScale":1.2,"lineSpacing":1.5,"font":"SERIF","justify":false,"paged":true,"keepScreenOn":true}}"""
        val read = decodeSettings(old)
        assertEquals(TwoPages.AUTO, read.reader.twoPages)
        assertEquals("the rest is kept", true, read.reader.paged)
    }

    @Test
    fun aValueThisVersionDoesNotKnowReadsAsAutoAndKeepsTheRest() {
        val read = decodeSettings("""{"reader":{"paged":true,"twoPages":"SOMETHING"}}""")
        assertEquals(TwoPages.AUTO, read.reader.twoPages)
        assertEquals(true, read.reader.paged)
    }

    @Test
    fun eachChoiceSurvivesBeingWrittenAndRead() {
        for (choice in TwoPages.entries) {
            val settings = AppSettings(reader = ReaderSettings(paged = true, twoPages = choice))
            assertEquals(choice.name, choice, decodeSettings(encodeSettings(settings)).reader.twoPages)
        }
    }
}
