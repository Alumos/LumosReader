package xyz.alumos.lumosreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderSettingsTest {
    @Test fun builtInTemplatesReplaceAllSpacingWithStableChineseReadingDefaults() {
        val stale = ReaderSettings(
            fontSize = 40,
            lineSpacing = 2.8f,
            margin = 70,
            fontName = "body-font",
            titleFontName = "title-font",
            customSpacing = true,
            customMargins = true,
            letterSpacing = .3f,
            wordSpacing = 3f,
            paragraphSpacing = 50f,
            topMargin = 71,
            bottomMargin = 72,
            leftMargin = 73,
            rightMargin = 74,
            indent = 8,
            alignment = "right",
            animation = "fade",
            background = "black",
        )

        val templates = builtInReaderTemplates(stale, einkMode = false)
        assertEquals(listOf("舒适", "大字护眼", "紧凑"), templates.map { it.first })

        val comfortable = templates[0].second
        assertPreset(comfortable, fontSize = 19, lineSpacing = 1.60f, margin = 28, letterSpacing = 0f, paragraphSpacing = 2f, background = "white")

        val eyeCare = templates[1].second
        assertPreset(eyeCare, fontSize = 23, lineSpacing = 1.65f, margin = 32, letterSpacing = .01f, paragraphSpacing = 3f, background = "green")

        val compact = templates[2].second
        assertPreset(compact, fontSize = 17, lineSpacing = 1.42f, margin = 22, letterSpacing = 0f, paragraphSpacing = 0f, background = "white")

        templates.forEach { (_, value) ->
            assertEquals(1f, value.wordSpacing, .001f)
            assertEquals(2, value.indent)
            assertEquals("justify", value.alignment)
            assertTrue(value.customSpacing)
            assertFalse(value.customMargins)
            assertEquals("body-font", value.fontName)
            assertEquals("title-font", value.titleFontName)
            assertEquals("fade", value.animation)
        }
    }

    private fun assertPreset(
        value: ReaderSettings,
        fontSize: Int,
        lineSpacing: Float,
        margin: Int,
        letterSpacing: Float,
        paragraphSpacing: Float,
        background: String,
    ) {
        assertEquals(fontSize, value.fontSize)
        assertEquals(lineSpacing, value.lineSpacing, .001f)
        assertEquals(margin, value.margin)
        assertEquals(24, value.topMargin)
        assertEquals(28, value.bottomMargin)
        assertEquals(margin, value.leftMargin)
        assertEquals(margin, value.rightMargin)
        assertEquals(letterSpacing, value.letterSpacing, .001f)
        assertEquals(paragraphSpacing, value.paragraphSpacing, .001f)
        assertEquals(background, value.background)
    }
}
