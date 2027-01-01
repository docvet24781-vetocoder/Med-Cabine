package com.medcabine.app

import android.content.Context
import android.content.res.Configuration
import android.view.View
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppLocaleInstrumentedTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("app_locale", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        context.getSharedPreferences("app_locale", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun defaultsToDeviceLanguageWhenNoOverrideWasSaved() {
        assertEquals("system", AppLocale.selected(context))
        assertSame(context, AppLocale.wrap(context))
    }

    @Test
    fun persistsEachSupportedLanguageLocally() {
        listOf("ar", "fr", "en", "system").forEach { language ->
            AppLocale.save(context, language)
            assertEquals(language, AppLocale.selected(context))
        }
    }

    @Test
    fun unsupportedLanguageFallsBackToDeviceLanguage() {
        AppLocale.save(context, "de")
        assertEquals("system", AppLocale.selected(context))
    }

    @Test
    fun arabicContextUsesRightToLeftLayout() {
        AppLocale.save(context, "ar")
        assertEquals(View.LAYOUT_DIRECTION_RTL,
            AppLocale.wrap(context).resources.configuration.layoutDirection)
    }

    @Test
    fun frenchAndEnglishContextsUseLeftToRightLayout() {
        listOf("fr", "en").forEach { language ->
            AppLocale.save(context, language)
            assertEquals(View.LAYOUT_DIRECTION_LTR,
                AppLocale.wrap(context).resources.configuration.layoutDirection)
        }
    }

    @Test
    fun deviceLanguageSelectionRemovesTheExplicitOverride() {
        AppLocale.save(context, "ar")
        AppLocale.save(context, "system")
        assertSame(context, AppLocale.wrap(context))
    }

    @Test
    fun localizedLanguageLabelsResolveFromTheSelectedResources() {
        val expected = mapOf(
            "ar" to "اللغة",
            "fr" to "Langue",
            "en" to "Language"
        )
        expected.forEach { (language, label) ->
            AppLocale.save(context, language)
            val localized = AppLocale.wrap(context)
            assertEquals(label, localized.getString(R.string.language))
        }
    }

    @Test
    fun persistedLanguageIsAppliedToANewActivityBaseContext() {
        AppLocale.save(context, "fr")
        val firstActivityBase = AppLocale.wrap(context)
        assertEquals("fr", firstActivityBase.resources.configuration.locales[0].language)

        // A newly created Activity receives a fresh base Context after process/activity recreation.
        val recreatedActivityBase = AppLocale.wrap(context)
        assertEquals("fr", recreatedActivityBase.resources.configuration.locales[0].language)
        assertEquals("Langue", recreatedActivityBase.getString(R.string.language))
    }

    @Test
    fun switchingFromArabicToEnglishUpdatesBothTextAndLayoutDirection() {
        AppLocale.save(context, "ar")
        val arabic = AppLocale.wrap(context)
        assertEquals("اللغة", arabic.getString(R.string.language))
        assertEquals(View.LAYOUT_DIRECTION_RTL, arabic.resources.configuration.layoutDirection)

        AppLocale.save(context, "en")
        val english = AppLocale.wrap(context)
        assertEquals("Language", english.getString(R.string.language))
        assertEquals(View.LAYOUT_DIRECTION_LTR, english.resources.configuration.layoutDirection)
    }

}
