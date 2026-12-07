package io.github.leerumax.hassclock

import io.github.leerumax.hassclock.model.AppSettings
import io.github.leerumax.hassclock.util.LocaleHelper
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocaleHelperTest {

    @Test
    fun appSettingsAppLanguageDefaultsEmptyAndRoundTrips() {
        assertEquals("", AppSettings().appLanguage)

        for (tag in listOf("", "en", "nl", "de", "fr", "es")) {
            val json = AppSettings(appLanguage = tag).toJson()
            assertEquals(tag, AppSettings.fromJson(json).appLanguage)
        }

        // Backwards compatibility: missing key from older stored state defaults to "" (system default)
        assertEquals("", AppSettings.fromJson(JSONObject()).appLanguage)
    }

    @Test
    fun normalizeTagAcceptsSupportedLanguagesAndBcp47Subtags() {
        assertEquals("en", LocaleHelper.normalizeTag("en"))
        assertEquals("en", LocaleHelper.normalizeTag("en-US"))
        assertEquals("nl", LocaleHelper.normalizeTag("nl-NL"))
        assertEquals("de", LocaleHelper.normalizeTag("de_DE"))
        assertEquals("fr", LocaleHelper.normalizeTag("  FR-CA  "))
        assertEquals("es", LocaleHelper.normalizeTag("es-419"))
    }

    @Test
    fun normalizeTagFallsBackToSystemDefaultForEmptyOrUnsupported() {
        assertEquals("", LocaleHelper.normalizeTag(null))
        assertEquals("", LocaleHelper.normalizeTag(""))
        assertEquals("", LocaleHelper.normalizeTag("   "))
        assertEquals("", LocaleHelper.normalizeTag("it"))
        assertEquals("", LocaleHelper.normalizeTag("ja-JP"))
    }

    @Test
    fun languageOptionsAndNativeNamesCoverAllFiveLanguages() {
        val tags = LocaleHelper.LANGUAGE_OPTIONS.map { it.tag }
        assertEquals(listOf("", "en", "nl", "de", "fr", "es"), tags)
        assertTrue(LocaleHelper.SUPPORTED_TAGS == setOf("en", "nl", "de", "fr", "es"))

        assertEquals("", LocaleHelper.nativeNameForTag(""))
        assertEquals("English", LocaleHelper.nativeNameForTag("en"))
        assertEquals("Nederlands", LocaleHelper.nativeNameForTag("nl-NL"))
        assertEquals("Deutsch", LocaleHelper.nativeNameForTag("de"))
        assertEquals("Français", LocaleHelper.nativeNameForTag("fr"))
        assertEquals("Español", LocaleHelper.nativeNameForTag("es"))
        assertEquals("", LocaleHelper.nativeNameForTag("pt"))
    }
}
