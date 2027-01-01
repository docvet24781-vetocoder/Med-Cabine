package com.medcabine.app

import android.content.Context
import android.content.res.Configuration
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
        assertEquals(Configuration.SCREENLAYOUT_LAYOUTDIR_RTL,
            AppLocale.wrap(context).resources.configuration.layoutDirection)
    }

    @Test
    fun frenchAndEnglishContextsUseLeftToRightLayout() {
        listOf("fr", "en").forEach { language ->
            AppLocale.save(context, language)
            assertEquals(Configuration.SCREENLAYOUT_LAYOUTDIR_LTR,
                AppLocale.wrap(context).resources.configuration.layoutDirection)
        }
    }

    @Test
    fun deviceLanguageSelectionRemovesTheExplicitOverride() {
        AppLocale.save(context, "ar")
        AppLocale.save(context, "system")
        assertSame(context, AppLocale.wrap(context))
    }
}
