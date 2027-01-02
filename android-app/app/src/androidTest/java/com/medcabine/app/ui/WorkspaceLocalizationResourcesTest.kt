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
    fun productValidationErrorsAreLocalizedAcrossSupportedLanguages() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        fun localized(language: String, key: Int): String {
            val configuration = Configuration(base.resources.configuration).apply {
                setLocale(Locale(language))
            }
            return base.createConfigurationContext(configuration).resources.getString(key)
        }

        assertEquals("Enter a valid product name.", localized("en", R.string.invalid_product_name))
        assertEquals("Saisissez un nom de produit valide.", localized("fr", R.string.invalid_product_name))
        assertEquals("أدخل اسمًا صالحًا للمنتج.", localized("ar", R.string.invalid_product_name))
        assertEquals("Enter a valid product code.", localized("en", R.string.invalid_product_code))
        assertEquals("Saisissez un code produit valide.", localized("fr", R.string.invalid_product_code))
        assertEquals("أدخل رمز منتج صالحًا.", localized("ar", R.string.invalid_product_code))
    }

    @Test
    fun scannerMessagesAreLocalizedAcrossSupportedLanguages() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        fun localized(language: String, key: Int): String {
            val configuration = Configuration(base.resources.configuration).apply {
                setLocale(Locale(language))
            }
            return base.createConfigurationContext(configuration).resources.getString(key)
        }

        assertEquals("Barcode and QR scanner", localized("en", R.string.scanner_title))
        assertEquals("Scanner de codes-barres et QR", localized("fr", R.string.scanner_title))
        assertEquals("ماسح الباركود ورموز QR", localized("ar", R.string.scanner_title))
        assertEquals("Enter code manually", localized("en", R.string.scanner_manual_entry))
        assertEquals("Saisir le code manuellement", localized("fr", R.string.scanner_manual_entry))
        assertEquals("إدخال الرمز يدوياً", localized("ar", R.string.scanner_manual_entry))
        assertEquals(
            "Camera access is not allowed. You can enter the code manually.",
            localized("en", R.string.scanner_permission_denied)
        )
        assertEquals(
            "L’accès à la caméra n’est pas autorisé. Vous pouvez saisir le code manuellement.",
            localized("fr", R.string.scanner_permission_denied)
        )
        assertEquals(
            "لم يُسمح بالوصول إلى الكاميرا. يمكنك إدخال الرمز يدوياً.",
            localized("ar", R.string.scanner_permission_denied)
        )
        assertEquals(
            "The camera could not be started. You can enter the code manually.",
            localized("en", R.string.scanner_camera_error)
        )
        assertEquals(
            "La caméra n’a pas pu démarrer. Vous pouvez saisir le code manuellement.",
            localized("fr", R.string.scanner_camera_error)
        )
        assertEquals(
            "تعذر تشغيل الكاميرا. يمكنك إدخال الرمز يدوياً.",
            localized("ar", R.string.scanner_camera_error)
        )
        assertEquals("Retry camera", localized("en", R.string.scanner_retry_camera))
        assertEquals("Réessayer la caméra", localized("fr", R.string.scanner_retry_camera))
        assertEquals("إعادة تشغيل الكاميرا", localized("ar", R.string.scanner_retry_camera))
        assertEquals("Try camera permission again", localized("en", R.string.scanner_retry_permission))
        assertEquals("Réessayer l’autorisation de la caméra", localized("fr", R.string.scanner_retry_permission))
        assertEquals("إعادة طلب إذن الكاميرا", localized("ar", R.string.scanner_retry_permission))
    }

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

    @Test
    fun catalogueAndPurchaseScreensAreLocalizedAcrossSupportedLanguages() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        fun localized(language: String, key: Int, vararg args: Any): String {
            val configuration = Configuration(base.resources.configuration).apply { setLocale(Locale(language)) }
            return base.createConfigurationContext(configuration).resources.getString(key, *args)
        }
        assertEquals("Show archived products", localized("en", R.string.show_archived))
        assertEquals("Afficher les produits archivés", localized("fr", R.string.show_archived))
        assertEquals("إظهار المنتجات المؤرشفة", localized("ar", R.string.show_archived))
        assertEquals("unit", localized("en", R.string.default_unit))
        assertEquals("unité", localized("fr", R.string.default_unit))
        assertEquals("وحدة", localized("ar", R.string.default_unit))
        assertEquals("Unit: kg", localized("en", R.string.unit_value, "kg"))
        assertEquals("Unité : kg", localized("fr", R.string.unit_value, "kg"))
        assertEquals("الوحدة: kg", localized("ar", R.string.unit_value, "kg"))
        assertEquals("Product “Vaccine” added to the catalogue.", localized("en", R.string.product_added_to_catalogue, "Vaccine"))
        assertEquals("Le produit « Vaccine » a été ajouté au catalogue.", localized("fr", R.string.product_added_to_catalogue, "Vaccine"))
        assertEquals("تمت إضافة المنتج «Vaccine» إلى الكتالوج.", localized("ar", R.string.product_added_to_catalogue, "Vaccine"))
        assertEquals("Add a line", localized("en", R.string.add_purchase_line))
        assertEquals("Ajouter une ligne", localized("fr", R.string.add_purchase_line))
        assertEquals("إضافة سطر", localized("ar", R.string.add_purchase_line))
        assertEquals("Last price: 12.50 DZD", localized("en", R.string.last_purchase_price_value, "12.50", "DZD"))
        assertEquals("Dernier prix : 12.50 DZD", localized("fr", R.string.last_purchase_price_value, "12.50", "DZD"))
        assertEquals("Last recorded price: 12.50 DZD — editable.", localized("en", R.string.latest_price_recorded_value, "12.50", "DZD"))
        assertEquals("Dernier prix enregistré : 12.50 DZD — modifiable.", localized("fr", R.string.latest_price_recorded_value, "12.50", "DZD"))
        assertEquals("آخر سعر مسجل: 12.50 DZD — قابل للتعديل.", localized("ar", R.string.latest_price_recorded_value, "12.50", "DZD"))
        assertEquals("آخر سعر: 12.50 DZD", localized("ar", R.string.last_purchase_price_value, "12.50", "DZD"))
        assertEquals("Line total: 25.00 DZD", localized("en", R.string.line_total_value, "25.00", "DZD"))
        assertEquals("Total de la ligne : 25.00 DZD", localized("fr", R.string.line_total_value, "25.00", "DZD"))
        assertEquals("إجمالي السطر: 25.00 DZD", localized("ar", R.string.line_total_value, "25.00", "DZD"))
        assertEquals("Purchase saved: 25.00 DZD.", localized("en", R.string.purchase_saved_value, "25.00", "DZD"))
        assertEquals("Achat enregistré : 25.00 DZD.", localized("fr", R.string.purchase_saved_value, "25.00", "DZD"))
        assertEquals("تم تسجيل الشراء: 25.00 DZD.", localized("ar", R.string.purchase_saved_value, "25.00", "DZD"))
        assertEquals("Save purchase", localized("en", R.string.save_purchase))
        assertEquals("Enregistrer l’achat", localized("fr", R.string.save_purchase))
        assertEquals("حفظ الشراء", localized("ar", R.string.save_purchase))
        assertEquals(View.LAYOUT_DIRECTION_RTL, base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocale(Locale("ar")) }).resources.configuration.layoutDirection)
    }

    @Test
    fun dashboardHistoryAndProductDetailsAreLocalizedAcrossSupportedLanguages() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        fun localized(language: String, key: Int, vararg args: Any): String {
            val configuration = Configuration(base.resources.configuration).apply {
                setLocale(Locale(language))
            }
            return base.createConfigurationContext(configuration).resources.getString(key, *args)
        }

        assertEquals("Dashboard", localized("en", R.string.dashboard_title))
        assertEquals("Tableau de bord", localized("fr", R.string.dashboard_title))
        assertEquals("لوحة القيادة", localized("ar", R.string.dashboard_title))

        assertEquals("Operation history", localized("en", R.string.operation_history_title))
        assertEquals("Historique des opérations", localized("fr", R.string.operation_history_title))
        assertEquals("سجل العمليات", localized("ar", R.string.operation_history_title))

        assertEquals("Product information", localized("en", R.string.product_information))
        assertEquals("Informations du produit", localized("fr", R.string.product_information))
        assertEquals("معلومات المنتج", localized("ar", R.string.product_information))

        assertEquals("Page 3", localized("en", R.string.page_number, 3))
        assertEquals("Page 3", localized("fr", R.string.page_number, 3))
        assertEquals("الصفحة ٣", localized("ar", R.string.page_number, 3))

        assertEquals(
            "Code “12345” will be unlinked from the product. The product and its history will remain intact.",
            localized("en", R.string.remove_identifier_message, "12345")
        )
        assertEquals(
            "Le code « 12345 » sera dissocié du produit. Le produit et son historique resteront intacts.",
            localized("fr", R.string.remove_identifier_message, "12345")
        )
        assertEquals(
            "سيتم إلغاء ربط الرمز «12345» بهذا المنتج. سيبقى المنتج وسجله دون تغيير.",
            localized("ar", R.string.remove_identifier_message, "12345")
        )

        val arabicConfiguration = Configuration(base.resources.configuration).apply {
            setLocale(Locale("ar"))
        }
        assertEquals(
            View.LAYOUT_DIRECTION_RTL,
            base.createConfigurationContext(arabicConfiguration).resources.configuration.layoutDirection
        )
    }


    @Test
    fun operationEntryAndPaymentScreensAreLocalizedAcrossSupportedLanguages() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        fun localized(language: String, key: Int, vararg args: Any): String {
            val configuration = Configuration(base.resources.configuration).apply {
                setLocale(Locale(language))
            }
            return base.createConfigurationContext(configuration).resources.getString(key, *args)
        }
        assertEquals("New operation", localized("en", R.string.new_operation))
        assertEquals("Nouvelle opération", localized("fr", R.string.new_operation))
        assertEquals("عملية جديدة", localized("ar", R.string.new_operation))
        assertEquals("Expense", localized("en", R.string.expense))
        assertEquals("Dépense", localized("fr", R.string.expense))
        assertEquals("مصروف", localized("ar", R.string.expense))
        assertEquals("Choose destination workspace", localized("en", R.string.choose_destination))
        assertEquals("Choisir l’espace destinataire", localized("fr", R.string.choose_destination))
        assertEquals("اختر مساحة العمل المستقبِلة", localized("ar", R.string.choose_destination))
        assertEquals("Amount (DZD)", localized("en", R.string.amount_currency, "DZD"))
        assertEquals("Montant (DZD)", localized("fr", R.string.amount_currency, "DZD"))
        assertEquals("المبلغ (DZD)", localized("ar", R.string.amount_currency, "DZD"))
        assertEquals("Purchase without supplier", localized("en", R.string.purchase_without_supplier))
        assertEquals("Achat sans fournisseur", localized("fr", R.string.purchase_without_supplier))
        assertEquals("شراء دون مورد", localized("ar", R.string.purchase_without_supplier))
        assertEquals("Balance: 125.00 DZD", localized("en", R.string.balance_value, "125.00 DZD"))
        assertEquals("Solde : 125.00 DZD", localized("fr", R.string.balance_value, "125.00 DZD"))
        assertEquals("الرصيد: 125.00 DZD", localized("ar", R.string.balance_value, "125.00 DZD"))
        assertEquals("Payment recorded: 25.00 DZD", localized("en", R.string.payment_saved_value, "25.00 DZD"))
        assertEquals("Versement enregistré : 25.00 DZD", localized("fr", R.string.payment_saved_value, "25.00 DZD"))
        assertEquals("تم تسجيل دفعة: 25.00 DZD", localized("ar", R.string.payment_saved_value, "25.00 DZD"))
        assertEquals(View.LAYOUT_DIRECTION_RTL, Configuration(base.resources.configuration).apply { setLocale(Locale("ar")) }.layoutDirection)
    }
}
