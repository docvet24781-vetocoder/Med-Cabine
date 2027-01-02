package com.medcabine.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ProductNamePolicyBoundaryBatchTest {
    @Test
    fun acceptsNameAtExactMaximumLength() {
        val name = "A".repeat(ProductNamePolicy.MAX_LENGTH)
        assertEquals(name, ProductNamePolicy.normalize(name))
    }

    @Test
    fun rejectsNameOneCharacterBeyondMaximumLength() {
        val name = "A".repeat(ProductNamePolicy.MAX_LENGTH + 1)
        assertThrows(IllegalArgumentException::class.java) {
            ProductNamePolicy.normalize(name)
        }
    }

    @Test
    fun rejectsEmptyName() {
        assertThrows(IllegalArgumentException::class.java) {
            ProductNamePolicy.normalize("")
        }
    }

    @Test
    fun rejectsWhitespaceOnlyNameAcrossSpacesTabsAndNewlines() {
        assertThrows(IllegalArgumentException::class.java) {
            ProductNamePolicy.normalize("  \t\n  \r ")
        }
    }

    @Test
    fun trimsUnicodeWhitespaceAtBothEdges() {
        assertEquals("Vitamin C 500 mg", ProductNamePolicy.normalize("\u2003Vitamin C 500 mg\u2003"))
    }

    @Test
    fun collapsesMixedWhitespaceRunsToSingleAsciiSpaces() {
        assertEquals(
            "Vitamin C 500 mg",
            ProductNamePolicy.normalize("Vitamin\t\tC\n\n500   mg")
        )
    }

    @Test
    fun preservesUnicodeLettersAndUnits() {
        assertEquals("فيتامين ب12 100 مل", ProductNamePolicy.normalize("  فيتامين ب12   100 مل "))
    }

    @Test
    fun preservesMeaningfulPunctuationAndDecimalNotation() {
        assertEquals("B-Complex (B1/B6) 2.5%", ProductNamePolicy.normalize(" B-Complex  (B1/B6)  2.5% "))
    }

    @Test
    fun optionalCodeNullAndWhitespaceNormalizeToNull() {
        assertNull(ProductNamePolicy.normalizeCode(null))
        assertNull(ProductNamePolicy.normalizeCode(" \t\n "))
    }

    @Test
    fun optionalCodeTrimsEdgesAndUppercasesWithoutChangingInternalCharacters() {
        assertEquals("AB-12/XY 7", ProductNamePolicy.normalizeCode("  ab-12/xy 7  "))
    }
}
