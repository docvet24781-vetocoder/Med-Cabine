package com.medcabine.app

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * Stores an explicit app language independently from the device language.
 * "system" removes the override and follows the device locale.
 */
internal object AppLocale {
    private const val PREFS_NAME = "app_locale"
    private const val LANGUAGE_KEY = "language"
    private val supported = setOf("ar", "fr", "en", "system")

    fun normalize(language: String?): String =
        language?.lowercase(Locale.ROOT)?.takeIf { it in supported } ?: "system"

    fun save(context: Context, language: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(LANGUAGE_KEY, normalize(language))
            .apply()
    }

    fun selected(context: Context): String =
        normalize(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(LANGUAGE_KEY, "system"))

    fun wrap(base: Context): Context {
        val language = selected(base)
        val configuration = Configuration(base.resources.configuration)
        if (language == "system") {
            Locale.setDefault(configuration.locales[0] ?: Locale.getDefault())
            return base
        }
        val locale = Locale.forLanguageTag(language)
        Locale.setDefault(locale)
        configuration.setLocale(locale)
        configuration.setLayoutDirection(locale)
        return base.createConfigurationContext(configuration)
    }
}
