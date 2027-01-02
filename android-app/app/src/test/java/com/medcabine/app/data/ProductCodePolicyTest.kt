package com.medcabine.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ProductCodePolicyTest {
    @Test fun trimsSurroundingWhitespaceAndPreservesCodeContents() {
        assertEquals("0012345678905", ProductCodePolicy.normalizeValue("  0012345678905  "))
        assertEquals("AbC-qr", ProductCodePolicy.normalizeValue(" AbC-qr "))
    }

    @Test fun rejectsBlankValues() {
        assertThrows(IllegalArgumentException::class.java) {
            ProductCodePolicy.normalizeValue("   ")
        }
    }

    @Test fun rejectsValuesLongerThanMaximum() {
        assertThrows(IllegalArgumentException::class.java) {
            ProductCodePolicy.normalizeValue("x".repeat(ProductCodePolicy.MAX_CODE_LENGTH + 1))
        }
    }

    @Test fun normalizesSupportedFormatsCaseInsensitively() {
        assertEquals("QR_CODE", ProductCodePolicy.normalizeFormat(" qr_code "))
        assertEquals("EAN_13", ProductCodePolicy.normalizeFormat("ean_13"))
    }

    @Test fun rejectsUnknownFormatIdentifiers() {
        assertThrows(IllegalArgumentException::class.java) {
            ProductCodePolicy.normalizeFormat("NOT_A_FORMAT")
        }
    }
}
