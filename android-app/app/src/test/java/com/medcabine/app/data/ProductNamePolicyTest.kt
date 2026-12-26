package com.medcabine.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProductNamePolicyTest {
    @Test
    fun trimsAndCollapsesWhitespaceWithoutChangingProductIdentity() {
        assertEquals("Adecon 100 ml", ProductNamePolicy.normalize("  Adecon   100 ml "))
    }

    @Test
    fun normalizesOptionalInternalCode() {
        assertEquals("ADE-001", ProductNamePolicy.normalizeCode(" ade-001 "))
        assertNull(ProductNamePolicy.normalizeCode("  "))
    }
}
