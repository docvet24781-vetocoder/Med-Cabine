package com.medcabine.app.data.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Focused input-boundary cases not covered by the archive format/tamper suite.
 * Each test exercises a distinct public API precondition or cleanup guarantee.
 */
class BackupArchiveCodecInputBoundaryBatchTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun archive(database: ByteArray, manifestOverride: String? = null): ByteArray {
        val manifest = manifestOverride ?: listOf(
            "formatVersion=1",
            "schemaVersion=7",
            "appVersion=0.1.0",
            "createdAtEpochMillis=1800000000000",
            "databaseSha256=${digest(database)}"
        ).joinToString("\n", postfix = "\n")
        return ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.properties"))
                zip.write(manifest.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("database.sqlite"))
                zip.write(database)
                zip.closeEntry()
            }
        }.toByteArray()
    }

    private fun create(snapshot: File, schema: Int = 7, appVersion: String = "0.1.0", timestamp: Long = 1_800_000_000_000L) {
        BackupArchiveCodec.create(snapshot, ByteArrayOutputStream(), schema, appVersion, timestamp)
    }

    @Test
    fun createRejectsMissingSnapshot() {
        assertThrows(IllegalArgumentException::class.java) {
            create(File(temporaryFolder.root, "missing.sqlite"))
        }
    }

    @Test
    fun createRejectsDirectoryInsteadOfSnapshot() {
        val directory = temporaryFolder.newFolder("not-a-database")
        assertThrows(IllegalArgumentException::class.java) { create(directory) }
    }

    @Test
    fun createRejectsEmptySnapshot() {
        val empty = temporaryFolder.newFile("empty.sqlite")
        assertThrows(IllegalArgumentException::class.java) { create(empty) }
    }

    @Test
    fun createRejectsZeroSchemaVersion() {
        val snapshot = temporaryFolder.newFile("zero-schema.sqlite").apply { writeBytes(byteArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { create(snapshot, schema = 0) }
    }

    @Test
    fun createRejectsNegativeSchemaVersion() {
        val snapshot = temporaryFolder.newFile("negative-schema.sqlite").apply { writeBytes(byteArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { create(snapshot, schema = -1) }
    }

    @Test
    fun createRejectsBlankApplicationVersion() {
        val snapshot = temporaryFolder.newFile("blank-version.sqlite").apply { writeBytes(byteArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { create(snapshot, appVersion = " ") }
    }

    @Test
    fun createRejectsApplicationVersionContainingPathSeparator() {
        val snapshot = temporaryFolder.newFile("separator-version.sqlite").apply { writeBytes(byteArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { create(snapshot, appVersion = "../1.0") }
    }

    @Test
    fun createRejectsApplicationVersionLongerThan64Characters() {
        val snapshot = temporaryFolder.newFile("long-version.sqlite").apply { writeBytes(byteArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { create(snapshot, appVersion = "1".repeat(65)) }
    }

    @Test
    fun createRejectsZeroCreationTimestamp() {
        val snapshot = temporaryFolder.newFile("zero-time.sqlite").apply { writeBytes(byteArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { create(snapshot, timestamp = 0L) }
    }

    @Test
    fun createRejectsNegativeCreationTimestamp() {
        val snapshot = temporaryFolder.newFile("negative-time.sqlite").apply { writeBytes(byteArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { create(snapshot, timestamp = -1L) }
    }

    @Test
    fun validateRejectsZeroSupportedSchemaVersion() {
        val bytes = archive("database".toByteArray())
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(ByteArrayInputStream(bytes), temporaryFolder.newFolder("zero-supported-schema"), 0)
        }
    }

    @Test
    fun validateRejectsManifestLargerThanConfiguredLimitAndCleansTemporaryFile() {
        val database = "database".toByteArray()
        val manifest = "x".repeat(16 * 1024 + 1)
        val staging = temporaryFolder.newFolder("oversized-manifest")
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(ByteArrayInputStream(archive(database, manifest)), staging, 7)
        }
        assertTrue(staging.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun validateRejectsEmptyDatabaseEntry() {
        val staging = temporaryFolder.newFolder("empty-database")
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(ByteArrayInputStream(archive(byteArrayOf())), staging, 7)
        }
        assertTrue(staging.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun digestMismatchRemovesPartialDatabaseAndDoesNotPublishValidatedFile() {
        val staging = temporaryFolder.newFolder("digest-cleanup")
        val bytes = archive("tampered database".toByteArray(), manifestOverride = listOf(
            "formatVersion=1",
            "schemaVersion=7",
            "appVersion=0.1.0",
            "createdAtEpochMillis=1800000000000",
            "databaseSha256=${"0".repeat(64)}"
        ).joinToString("\n", postfix = "\n"))
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(ByteArrayInputStream(bytes), staging, 7)
        }
        assertFalse(File(staging, "validated-database.sqlite").exists())
        assertTrue(staging.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun successfulValidationPreservesPreviouslyPublishedStagedDatabase() {
        val staging = temporaryFolder.newFolder("preserve-staged")
        val previous = File(staging, "validated-database.sqlite").apply { writeText("owned by earlier restore") }
        val previousBytes = previous.readBytes()
        val payload = "new validated database".toByteArray()

        val validated = BackupArchiveCodec.validateAndExtract(
            ByteArrayInputStream(archive(payload)), staging, 7
        )

        assertTrue("A previously published staged database must remain present.", previous.isFile)
        assertEquals(previousBytes.toList(), previous.readBytes().toList())
        assertFalse("A new validation must receive a distinct owned file.",
            previous.canonicalFile == validated.databaseFile.canonicalFile)
        assertEquals(payload.toList(), validated.databaseFile.readBytes().toList())
    }

    @Test
    fun closingOneValidatedBackupDoesNotRemoveAnotherStagedDatabase() {
        val staging = temporaryFolder.newFolder("independent-staged")
        val firstPayload = "first restore database".toByteArray()
        val secondPayload = "second restore database".toByteArray()

        val first = BackupArchiveCodec.validateAndExtract(
            ByteArrayInputStream(archive(firstPayload)), staging, 7
        )
        val second = BackupArchiveCodec.validateAndExtract(
            ByteArrayInputStream(archive(secondPayload)), staging, 7
        )
        try {
            assertFalse("Concurrent restore validations must not share a staged path.",
                first.databaseFile.canonicalFile == second.databaseFile.canonicalFile)
            first.databaseFile.delete()
            assertTrue("Removing the first restore copy must not affect the second.",
                second.databaseFile.isFile)
            assertEquals(secondPayload.toList(), second.databaseFile.readBytes().toList())
        } finally {
            first.databaseFile.delete()
            second.databaseFile.delete()
        }
    }
}
