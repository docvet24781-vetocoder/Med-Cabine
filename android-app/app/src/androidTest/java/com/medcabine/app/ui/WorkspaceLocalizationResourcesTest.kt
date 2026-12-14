package com.medcabine.app.ui

import android.content.res.Configuration
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.medcabine.app.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class WorkspaceLocalizationResourcesTest {

    @Test
    fun workspaceShellProvidesFrenchEnglishAndArabicResourcesWithExpectedDirection() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext

        val frenchConfiguration = Configuration(base.resources.configuration).apply {
            setLocale(Locale.FRENCH)
        }
        val frenchContext = base.createConfigurationContext(frenchConfiguration)
        assertEquals("Bonjour 👋", frenchContext.getString(R.string.greeting))
        assertEquals("Nom de l'espace", frenchContext.getString(R.string.workspace_name))
        assertEquals(View.LAYOUT_DIRECTION_LTR, frenchContext.resources.configuration.layoutDirection)

        val englishConfiguration = Configuration(base.resources.configuration).apply {
            setLocale(Locale.ENGLISH)
        }
        val englishContext = base.createConfigurationContext(englishConfiguration)
        assertEquals("Hello 👋", englishContext.getString(R.string.greeting))
        assertEquals("Workspace name", englishContext.getString(R.string.workspace_name))
        assertEquals(
            "Expenses, income, and transfers",
            englishContext.getString(R.string.expenses_income_transfers)
        )
        assertEquals(View.LAYOUT_DIRECTION_LTR, englishContext.resources.configuration.layoutDirection)

        val arabicConfiguration = Configuration(base.resources.configuration).apply {
            setLocale(Locale("ar"))
        }
        val arabicContext = base.createConfigurationContext(arabicConfiguration)
        assertEquals("مرحباً 👋", arabicContext.getString(R.string.greeting))
        assertEquals(View.LAYOUT_DIRECTION_RTL, arabicContext.resources.configuration.layoutDirection)
        assertEquals(
            "المصاريف والإيرادات والتحويلات",
            arabicContext.getString(R.string.expenses_income_transfers)
        )

        val unsupportedConfiguration = Configuration(base.resources.configuration).apply {
            setLocale(Locale("es"))
        }
        val unsupportedContext = base.createConfigurationContext(unsupportedConfiguration)
        assertEquals("Hello 👋", unsupportedContext.getString(R.string.greeting))
        assertEquals("Workspace name", unsupportedContext.getString(R.string.workspace_name))
    }

    @Test
    fun coreCataloguePurchaseAndPaymentLabelsAreLocalizedAcrossSupportedLanguages() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        fun localized(language: String, key: Int, vararg args: Any): String {
            val configuration = Configuration(base.resources.configuration).apply { setLocale(Locale(language)) }
            return base.createConfigurationContext(configuration).resources.getString(key, *args)
        }
        assertEquals("Catalogue", localized("en", R.string.catalogue_title))
        assertEquals("Catalogue", localized("fr", R.string.catalogue_title))
        assertEquals("الكتالوج", localized("ar", R.string.catalogue_title))
        assertEquals("Add product", localized("en", R.string.add_product))
        assertEquals("Ajouter un produit", localized("fr", R.string.add_product))
        assertEquals("إضافة منتج", localized("ar", R.string.add_product))
        assertEquals("New purchase", localized("en", R.string.new_purchase))
        assertEquals("Nouvel achat", localized("fr", R.string.new_purchase))
        assertEquals("عملية شراء جديدة", localized("ar", R.string.new_purchase))
        assertEquals("Payments", localized("en", R.string.payments))
        assertEquals("Versements", localized("fr", R.string.payments))
        assertEquals("الدفعات", localized("ar", R.string.payments))
        assertEquals("Cancel", localized("en", R.string.cancel))
        assertEquals("Annuler", localized("fr", R.string.cancel))
        assertEquals("إلغاء", localized("ar", R.string.cancel))
        assertEquals("2 line(s)", localized("en", R.string.line_count, 2))
        assertEquals(View.LAYOUT_DIRECTION_RTL, Configuration(base.resources.configuration).apply { setLocale(Locale("ar")) }.layoutDirection)
    }
}
