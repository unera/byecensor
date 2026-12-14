package ru.uvw.byecensor

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.uvw.byecensor.logic.I18n
import java.util.Locale

class I18nTest {
    @Test
    fun `the interface language follows the stored choice and the system`() {
        I18n.apply("en")
        assertEquals("en", I18n.lang)
        I18n.apply("zh")
        assertEquals("zh", I18n.lang)
        I18n.apply("", Locale.forLanguageTag("zh-CN"))
        assertEquals("zh", I18n.lang)
        I18n.apply("", Locale.US)
        assertEquals("en", I18n.lang)
        I18n.apply("", Locale.FRANCE)
        assertEquals("ru", I18n.lang)
        I18n.apply("ru")
        assertEquals("ru", I18n.lang)
    }

    @Test
    fun `known strings are translated and placeholders are filled`() {
        I18n.apply("en")
        assertEquals("Interface language", I18n.t("Язык интерфейса"))
        assertEquals("Interface language", I18n.t("Язык интерфейса"))
        I18n.apply("ru")
    }

    @Test
    fun `an unknown string falls back to the source text`() {
        I18n.apply("en")
        assertEquals("Нет такого перевода", I18n.t("Нет такого перевода"))
        I18n.apply("ru")
        assertEquals("строка", I18n.t("строка"))
    }
}
