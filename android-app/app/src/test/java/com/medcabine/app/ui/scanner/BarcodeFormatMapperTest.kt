package com.medcabine.app.ui.scanner

import com.google.mlkit.vision.barcode.common.Barcode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BarcodeFormatMapperTest {
    @Test
    fun mapsEveryPersistedScannerFormat() {
        val expected = mapOf(
            Barcode.FORMAT_EAN_8 to "EAN_8",
            Barcode.FORMAT_EAN_13 to "EAN_13",
            Barcode.FORMAT_UPC_A to "UPC_A",
            Barcode.FORMAT_UPC_E to "UPC_E",
            Barcode.FORMAT_CODE_128 to "CODE_128",
            Barcode.FORMAT_CODE_39 to "CODE_39",
            Barcode.FORMAT_ITF to "ITF",
            Barcode.FORMAT_CODABAR to "CODABAR",
            Barcode.FORMAT_QR_CODE to "QR_CODE",
            Barcode.FORMAT_DATA_MATRIX to "DATA_MATRIX",
            Barcode.FORMAT_PDF417 to "PDF_417",
            Barcode.FORMAT_AZTEC to "AZTEC"
        )

        expected.forEach { (mlKitFormat, productCodeFormat) ->
            assertEquals(productCodeFormat, BarcodeFormatMapper.toProductCodeFormat(mlKitFormat))
        }
    }

    @Test
    fun mapsUnsupportedAndUnknownFormatsToUnknown() {
        assertEquals("UNKNOWN", BarcodeFormatMapper.toProductCodeFormat(Barcode.FORMAT_UNKNOWN))
        assertEquals("UNKNOWN", BarcodeFormatMapper.toProductCodeFormat(Int.MAX_VALUE))
    }

    @Test
    fun scannedValueRetainsLeadingZerosAndExactCharacters() {
        val result = ScannedProductCode(
            value = "0012345678905",
            format = BarcodeFormatMapper.toProductCodeFormat(Barcode.FORMAT_EAN_13)
        )

        assertEquals("0012345678905", result.value)
        assertEquals("EAN_13", result.format)
    }
    @Test
    fun liveScannerConfigurationIncludesEverySupportedPersistedFormat() {
        val configured = BarcodeFormatMapper.supportedMlKitFormats().toSet()
        val persisted = setOf(
            Barcode.FORMAT_EAN_8, Barcode.FORMAT_EAN_13,
            Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E,
            Barcode.FORMAT_CODE_128, Barcode.FORMAT_CODE_39,
            Barcode.FORMAT_ITF, Barcode.FORMAT_CODABAR,
            Barcode.FORMAT_QR_CODE, Barcode.FORMAT_DATA_MATRIX,
            Barcode.FORMAT_PDF417, Barcode.FORMAT_AZTEC
        )

        assertEquals(persisted, configured)
    }

    @Test
    fun liveScannerConfigurationContainsNoDuplicateFormats() {
        val formats = BarcodeFormatMapper.supportedMlKitFormats()

        assertEquals(formats.size, formats.toSet().size)
    }

    @Test
    fun liveScannerConfigurationIncludesBothRetailAndQrFamilies() {
        val configured = BarcodeFormatMapper.supportedMlKitFormats().toSet()

        assertTrue(configured.contains(Barcode.FORMAT_EAN_13))
        assertTrue(configured.contains(Barcode.FORMAT_UPC_A))
        assertTrue(configured.contains(Barcode.FORMAT_QR_CODE))
        assertTrue(configured.contains(Barcode.FORMAT_DATA_MATRIX))
    }

    @Test
    fun everyConfiguredFormatHasAStableNonUnknownIdentifier() {
        BarcodeFormatMapper.supportedMlKitFormats().forEach { format ->
            assertFalse(
                "Configured format $format must map to a persisted identifier",
                BarcodeFormatMapper.toProductCodeFormat(format) == "UNKNOWN"
            )
        }
    }
}
