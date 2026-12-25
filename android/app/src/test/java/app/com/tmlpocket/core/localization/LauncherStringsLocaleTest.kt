package app.com.tmlpocket.core.localization

import app.com.tmlpocket.feature.launcher.PE_TEXTURES_UNAVAILABLE
import java.io.BufferedInputStream
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.json.JSONObject
import org.w3c.dom.Element
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.tukaani.xz.XZInputStream

class LauncherStringsLocaleTest {
    private val sourceRoot = listOf(File("src/main"), File("app/src/main"), File("android/app/src/main"))
        .first { it.resolve("assets/launcher-strings.xz").isFile }

    private val catalog by lazy {
        val asset = sourceRoot.resolve("assets/launcher-strings.xz")
        XZInputStream(BufferedInputStream(asset.inputStream())).bufferedReader(Charsets.UTF_8).use {
            JSONObject(it.readText())
        }
    }

    @Test
    fun everyLauncherStringHasCompleteTranslationsAndMatchingPlaceholders() {
        val source = catalog.getJSONArray("k")
        val keys = (0 until source.length()).map(source::getString)
        assertTrue(keys.isNotEmpty() && keys.none(String::isBlank))
        assertEquals(keys, (0 until keys.size).map(catalog.getJSONArray("en")::getString))
        assertEquals("Duplicate launcher keys", keys.size, keys.toSet().size)
        val fields = Regex("""\{[A-Za-z0-9_]+\}""")
        fun placeholders(text: String) = fields.findAll(text).map { it.value }.sorted().toList()
        for (locale in listOf("en", "zh", "ru", "es", "pt")) {
            val translations = catalog.getJSONArray(locale)
            assertEquals(locale, keys.size, translations.length())
            keys.forEachIndexed { i, key ->
                val value = translations.getString(i)
                assertTrue("Empty $locale translation for $key", value.isNotBlank())
                assertEquals("$locale placeholders for $key", placeholders(key), placeholders(value))
            }
        }
    }

    @Test
    fun englishFallbackAndLegacyMessagesPreserveArgumentOrder() {
        val strings = LauncherCatalog(catalog)
        val settings = localeFixture("settings").trim('"')
        assertEquals(settings, strings.translate("zh-CN", "Settings"))
        assertEquals("Settings", strings.translate("xx", settings))
        assertEquals("Settings", strings.translate("en", "Settings"))
        assertEquals("Custom file 123", strings.translate("zh", "Custom file 123"))
        val message = "Downloading v1.0 from Example…"
        assertEquals(localeFixture("progress"), strings.translate("zh", message))
        assertEquals(message, strings.translate("en", localeFixture("progress")))
        for (locale in listOf("zh", "ru", "es", "pt")) {
            val translated = strings.translate(locale, message)
            assertTrue(translated.contains("v1.0") && translated.contains("Example"))
        }
    }

    @Test
    fun sharedStorageNoticesAreTranslated() {
        val strings = LauncherCatalog(catalog)
        for (notice in listOf(
            "Grant access to use shared storage. After a reinstall or clearing app data, only characters, worlds and mod files are kept. Settings and backups are deleted.",
            "Export backups outside the launcher folder before reinstalling or clearing app data. Shared storage keeps only characters, worlds and mod files.",
        )) {
            for (locale in listOf("zh-CN", "ru", "es", "pt")) assertTrue(locale, strings.translate(locale, notice) != notice)
        }
    }

    @Test
    fun missingPeTexturesHintIsLocalizedForEveryLauncherLanguage() {
        val strings = LauncherCatalog(catalog)
        for (locale in listOf("zh-CN", "ru", "es", "pt")) {
            val hint = strings.translate(locale, PE_TEXTURES_UNAVAILABLE)
            assertTrue(locale, hint != PE_TEXTURES_UNAVAILABLE && "Terraria Mobile" in hint)
        }
    }

    @Test
    fun androidStringsHaveMatchingKeysAndFormatArguments() {
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        fun strings(directory: String): Map<String, String> {
            val nodes = parser.parse(sourceRoot.resolve("res/$directory/strings.xml")).getElementsByTagName("string")
            return buildMap {
                for (i in 0 until nodes.length) {
                    val node = nodes.item(i) as Element
                    if (node.getAttribute("translatable") == "false") continue
                    val key = node.getAttribute("name")
                    assertTrue("$directory empty $key", node.textContent.isNotBlank())
                    assertTrue("$directory duplicate $key", put(key, node.textContent) == null)
                }
            }
        }
        val args = Regex("""%(?:\d+\$)?[a-zA-Z]""")
        fun formats(text: String) = args.findAll(text.replace("%%", "")).map { it.value }.sorted().toList()
        val defaults = strings("values")
        for (locale in listOf("zh-rCN", "ru", "es", "pt")) {
            val local = strings("values-$locale")
            assertEquals(locale, defaults.keys, local.keys)
            for ((key, value) in local) {
                assertEquals("$locale $key", formats(defaults.getValue(key)), formats(value))
            }
        }
    }

    @Test
    fun systemPointerSettingIsLocalized() {
        val strings = LauncherCatalog(catalog)
        for (source in listOf(
            "Hide system mouse pointer",
            "Hide the Android pointer when using a physical mouse or trackpad in-game, keeping Terraria's own pointer. Applies on the next game launch.",
        )) {
            for (locale in listOf("zh", "ru", "es", "pt")) {
                assertTrue(locale, strings.translate(locale, source) != source)
            }
        }
    }

    @Test
    fun performanceSettingsHaveTranslationsInAllSupportedLocales() {
        val root = catalog
        val keys = root.getJSONArray("k")
        val locales = listOf("en", "zh", "ru", "es", "pt")
        val indexByKey = buildMap {
            for (i in 0 until keys.length()) put(keys.getString(i), i)
        }
        for (locale in locales) {
            assertEquals(keys.length(), root.getJSONArray(locale).length())
        }
        for (source in REQUIRED_PERFORMANCE_STRINGS) {
            val index = indexByKey[source]
            assertTrue("Missing translation key: $source", index != null)
            for (locale in locales) {
                assertTrue(
                    "Missing $locale translation: $source",
                    root.getJSONArray(locale).optString(index!!).isNotBlank(),
                )
            }
        }
    }

    private companion object {
        val REQUIRED_PERFORMANCE_STRINGS = listOf(
            "Performance Profile",
            "High performance",
            "Max",
            "Extreme performance",
            "Custom performance",
            "Recommended profile: Balanced",
            "CPU scheduling",
            "ADPF Frame Target",
            "Thermal Policy",
            ".NET GC Budget",
            "System default",
            "Performance-core affinity",
            "Performance cores + boost",
            "Extreme priority boost",
            "115% relaxed",
            "100% standard",
            "92% active",
            "85% aggressive",
            "78% extreme",
            "Close",
            "Earlier load reduction",
            "Standard steps",
            "Delayed load reduction",
            "System protection only",
            "Extreme protection",
            "Gentle compaction",
            "Low latency",
            "Large Gen0",
            "Maximum Gen0",
            "Extreme Gen0",
            "Controls game-main-thread core affinity and scheduling priority.",
            "Frame-time budget reported to the system power manager. Lower values are more aggressive.",
            "Controls the launcher threshold for reducing load as the device heats up.",
            "Adjusts CoreCLR managed-heap compaction and Gen0 memory budget.",
            "Extreme performance maximizes CPU priority, ADPF frame targets, GPU clocks, and GC headroom. A cooling fan is recommended.",
            "This custom profile includes aggressive max/ultra settings. The device may heat up faster and use more power.",
            "Performance-core affinity + main-thread priority boost (nice=-4)",
            "Performance-core affinity + extreme main-thread priority (nice=-6)",
            "Extreme target (78% frame budget)",
            "Extreme Gen0 headroom + 99% high-memory threshold",
        )
    }
}
