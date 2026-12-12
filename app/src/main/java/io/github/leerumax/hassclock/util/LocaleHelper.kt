package io.github.leerumax.hassclock.util

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.widget.ClockWidgets
import java.util.Locale

data class AppLanguageOption(
    val tag: String, // "" = system default, otherwise ISO 639-1 ("en", "nl", "de", "fr", "es")
    val nativeLabel: String, // empty for system default (resolved via R.string.lang_system_default)
)

/**
 * Cross-version per-app language manager:
 * - Android 13+ (API 33+): delegates to platform [LocaleManager.setApplicationLocales] (synced with
 *   System Settings -> App Languages and triggers live activity & resource recreation).
 * - Android 5.1-12 (API 22-32, API 22-25 via the backport): persists chosen tag in fast SharedPreferences + [AppSettings.appLanguage]
 *   and wraps Activity / Service / Widget contexts via [Context.createConfigurationContext].
 */
object LocaleHelper {

    private const val PREFS_NAME = "hass_clock_locale"
    private const val KEY_LANG = "lang"

    val SUPPORTED_TAGS: Set<String> = setOf("en", "nl", "de", "fr", "es")

    val LANGUAGE_OPTIONS: List<AppLanguageOption> = listOf(
        AppLanguageOption("", ""),
        AppLanguageOption("en", "English"),
        AppLanguageOption("nl", "Nederlands"),
        AppLanguageOption("de", "Deutsch"),
        AppLanguageOption("fr", "Français"),
        AppLanguageOption("es", "Español"),
    )

    fun normalizeTag(raw: String?): String {
        val clean = raw?.trim()?.lowercase()?.substringBefore('-')?.substringBefore('_').orEmpty()
        return if (clean in SUPPORTED_TAGS) clean else ""
    }

    fun nativeNameForTag(tag: String): String =
        LANGUAGE_OPTIONS.firstOrNull { it.tag == normalizeTag(tag) }?.nativeLabel.orEmpty()

    /**
     * Reads the active per-app language override tag ("" = system default).
     */
    fun getSelectedLanguageTag(context: Context): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val locales = runCatching {
                context.getSystemService(LocaleManager::class.java)?.applicationLocales
            }.getOrNull()
            if (locales != null && !locales.isEmpty) {
                return normalizeTag(locales.get(0)?.language)
            }
            return ""
        }
        val saved = runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_LANG, "")
        }.getOrNull()
        return normalizeTag(saved)
    }

    /**
     * Applies a new per-app language tag ("" = system default, or one of en/nl/de/fr/es).
     * Persists in both SharedPreferences and [ClockStore] settings, updates platform LocaleManager
     * on API 33+, recreates the Activity on API 26-32, and refreshes widgets.
     */
    fun applyLanguage(context: Context, rawTag: String, recreateIfLegacy: Boolean = true) {
        val tag = normalizeTag(rawTag)
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LANG, tag)
                .commit()
        }
        runCatching {
            ClockStore.get(context).updateSettings { it.copy(appLanguage = tag) }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                val lm = context.getSystemService(LocaleManager::class.java)
                lm?.applicationLocales = if (tag.isEmpty()) {
                    LocaleList.getEmptyLocaleList()
                } else {
                    LocaleList.forLanguageTags(tag)
                }
            }
        } else if (recreateIfLegacy) {
            (context as? Activity)?.recreate()
        }

        runCatching { ClockWidgets.updateAll(context) }
    }

    /**
     * Called from Activity.attachBaseContext().
     * On API 33+, platform LocaleManager already configures the base context.
     * On API 26-32, wraps base with the configured override locale if set.
     */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return base
        }
        val tag = runCatching {
            normalizeTag(base.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_LANG, ""))
        }.getOrDefault("")
        if (tag.isEmpty()) return base
        return createLocalizedContext(base, tag)
    }

    /**
     * Returns a Context whose resources match the active per-app language, safe for Services,
     * BroadcastReceivers, Notifications, and AppWidgets across API 26-36.
     */
    fun localizedContext(context: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val tag = getSelectedLanguageTag(context)
            return if (tag.isEmpty()) context else createLocalizedContext(context, tag)
        }
        return wrap(context)
    }

    /**
     * Returns the effective Locale for date/time formatting (matching the active app language).
     */
    fun activeLocale(context: Context): Locale {
        val tag = getSelectedLanguageTag(context)
        if (tag.isNotEmpty()) return Locale.forLanguageTag(tag)
        // Configuration.getLocales() is API 24 (backport API 22): use the legacy single locale below that.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            @Suppress("DEPRECATION")
            return context.resources.configuration.locale ?: Locale.getDefault()
        }
        val locales = context.resources.configuration.locales
        return if (!locales.isEmpty) locales.get(0) else Locale.getDefault()
    }

    private fun createLocalizedContext(base: Context, languageTag: String): Context {
        val locale = Locale.forLanguageTag(languageTag)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        // Configuration.setLocales() is API 24 (backport API 22); setLocale() (API 17) is enough below.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) config.setLocales(LocaleList(locale))
        return base.createConfigurationContext(config)
    }
}
