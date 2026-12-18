package com.medcabine.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WorkspaceNamePolicyTest {
    @Test
    fun trimsWhitespace() {
        assertEquals("Personal", WorkspaceNamePolicy.normalize("  Personal  "))
    }

    @Test
    fun rejectsBlankNames() {
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceNamePolicy.normalize("   ")
        }
    }

    @Test
    fun rejectsNamesLongerThanSixtyCharacters() {
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceNamePolicy.normalize("x".repeat(61))
        }
    }
}
