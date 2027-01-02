package com.medcabine.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WorkspaceNamePolicyBoundaryBatchTest {
    @Test
    fun acceptsNameAtExactMaximumLength() {
        val name = "x".repeat(WorkspaceNamePolicy.MAX_LENGTH)
        assertEquals(name, WorkspaceNamePolicy.normalize(name))
    }

    @Test
    fun rejectsNameOneCharacterBeyondMaximumLength() {
        val name = "x".repeat(WorkspaceNamePolicy.MAX_LENGTH + 1)
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceNamePolicy.normalize(name)
        }
    }

    @Test
    fun rejectsEmptyName() {
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceNamePolicy.normalize("")
        }
    }

    @Test
    fun rejectsWhitespaceOnlyNamesAcrossSpacesTabsAndNewlines() {
        listOf("   ", "\t\t", "\n\r", " \t\n ").forEach { input ->
            assertThrows(IllegalArgumentException::class.java) {
                WorkspaceNamePolicy.normalize(input)
            }
        }
    }

    @Test
    fun trimsSpacesTabsAndLineBreaksAtBothEdges() {
        assertEquals("Personal", WorkspaceNamePolicy.normalize(" \t\nPersonal\r\t "))
    }

    @Test
    fun preservesMeaningfulInternalWhitespaceWithoutCollapsingIt() {
        assertEquals("My  Store\tNorth", WorkspaceNamePolicy.normalize("My  Store\tNorth"))
    }

    @Test
    fun preservesArabicAndOtherUnicodeLetters() {
        val name = "عيادتي Médicale"
        assertEquals(name, WorkspaceNamePolicy.normalize(name))
    }

    @Test
    fun preservesPunctuationAndDigits() {
        val name = "Store-01 (Main) / A&B"
        assertEquals(name, WorkspaceNamePolicy.normalize(name))
    }

    @Test
    fun validatesLengthAfterTrimmingOuterWhitespace() {
        val name = " ".repeat(8) + "x".repeat(WorkspaceNamePolicy.MAX_LENGTH) + "\t"
        assertEquals("x".repeat(WorkspaceNamePolicy.MAX_LENGTH), WorkspaceNamePolicy.normalize(name))
    }

    @Test
    fun countsSupplementaryUnicodeCharactersUsingJvmStringLength() {
        val thirtyEmoji = "😀".repeat(30)
        val thirtyOneEmoji = "😀".repeat(31)

        assertEquals(thirtyEmoji, WorkspaceNamePolicy.normalize(thirtyEmoji))
        assertThrows(IllegalArgumentException::class.java) {
            WorkspaceNamePolicy.normalize(thirtyOneEmoji)
        }
    }
}
