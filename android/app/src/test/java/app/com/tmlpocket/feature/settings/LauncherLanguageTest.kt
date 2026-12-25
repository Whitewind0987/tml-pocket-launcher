package app.com.tmlpocket.feature.settings

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class LauncherLanguageTest {
    @Test
    fun systemPointerHidingDefaultsOnAndPreservesAnExplicitOptOut() {
        assertEquals(true, JSONObject().hideSystemMousePointer)
        assertEquals(true, JSONObject().put("hideSystemMousePointer", true).hideSystemMousePointer)
        val preferences = JSONObject().put("hideSystemMousePointer", false)
        assertEquals(false, JSONObject(preferences.toString()).hideSystemMousePointer)
    }

    @Test
    fun systemLocaleIsTheDefault() {
        val prefs = JSONObject()
        assertEquals("system", prefs.launcherLanguage)
        assertEquals("zh", prefs.resolvedLanguage("zh-CN"))
        assertEquals("ru", prefs.resolvedLanguage("ru-RU"))
        assertEquals("es", prefs.resolvedLanguage("es-MX"))
        assertEquals("pt", prefs.resolvedLanguage("pt-BR"))
        assertEquals("en", prefs.resolvedLanguage("de-DE"))
        assertEquals("zh", prefs.resolvedLanguage("ZH_cn"))
        for (choice in listOf("", "unknown")) {
            assertEquals("system", prefs.put("language", choice).launcherLanguage)
            assertEquals("zh", prefs.resolvedLanguage("zh-CN"))
        }
    }

    @Test
    fun explicitEnglishChoiceOverridesSystemLocale() {
        val prefs = JSONObject().put("language", "en")
        assertEquals("en", prefs.launcherLanguage)
        assertEquals("en", prefs.resolvedLanguage("zh-CN"))
    }

    @Test
    fun explicitLanguageAndSystemChoicesArePreserved() {
        val prefs = JSONObject().put("language", "system")
        assertEquals("system", prefs.launcherLanguage)
        assertEquals("zh", prefs.resolvedLanguage("zh-CN"))
        assertEquals("en", prefs.resolvedLanguage("de"))
        for (choice in listOf("zh-CN", "ru", "es", "pt")) {
            assertEquals(choice.substringBefore('-'), prefs.put("language", choice).resolvedLanguage("en"))
        }
    }
}
