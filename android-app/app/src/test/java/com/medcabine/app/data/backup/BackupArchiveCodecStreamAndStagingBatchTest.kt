package com.medcabine.app.data.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Additional archive codec contract and I/O-failure cases.
 * These tests focus on stream ownership, partial-I/O cleanup and staging isolation.
 */
class BackupArchiveCodecStreamAndStagingBatchTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun archive(
        database: ByteArray,
        formatVersion: Int = 1,
        schemaVersion: Int = 7,
        createdAtEpochMillis: Long = 1_800_000_000_000L
    ): ByteArray {
        val manifest = listOf(
            "formatVersion=$formatVersion",
            "schemaVersion=$schemaVersion",
            "appVersion=0.1.0",
            "createdAtEpochMillis=$createdAtEpochMillis",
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

    private fun archiveWithDatabaseFirst(database: ByteArray): ByteArray {
        val manifest = listOf(
            "formatVersion=1",
            "schemaVersion=7",
            "appVersion=0.1.0",
            "createdAtEpochMillis=1800000000000",
            "databaseSha256=${digest(database)}"
        ).joinToString("\n", postfix = "\n")
        return ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(ZipEntry("database.sqlite"))
                zip.write(database)
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("manifest.properties"))
                zip.write(manifest.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }.toByteArray()
    }

    private class TrackingInputStream(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var closed = false
            private set

        override fun close() {
            closed = true
            super.close()
        }
    }

    private class FailingInputStream(
        bytes: ByteArray,
        private val failAfterBytes: Int
    ) : InputStream() {
        private val delegate = ByteArrayInputStream(bytes)
        private var consumed = 0
        var closed = false
            private set

        override fun read(): Int {
            if (consumed >= failAfterBytes) throw IOException("Injected source read failure")
            val value = delegate.read()
            if (value >= 0) consumed++
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (consumed >= failAfterBytes) throw IOException("Injected source read failure")
            val allowed = minOf(length, failAfterBytes - consumed)
            val count = delegate.read(buffer, offset, allowed)
            if (count > 0) consumed += count
            return count
        }

        override fun close() {
            closed = true
            delegate.close()
        }
    }

    private class FailingOutputStream(
        private val failAfterBytes: Int
    ) : OutputStream() {
        private var written = 0
        var closed = false
            private set

        override fun write(value: Int) {
            if (written >= failAfterBytes) throw IOException("Injected destination write failure")
            written++
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            val accepted = minOf(length, failAfterBytes - written)
            if (accepted > 0) written += accepted
            if (accepted < length) throw IOException("Injected destination write failure")
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun validateRejectsNegativeSchemaVersion() {
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive("db".toByteArray(), schemaVersion = -1)),
                temporaryFolder.newFolder("negative-schema"),
                7
            )
        }
    }

    @Test
    fun validateRejectsNegativeCreationTimestamp() {
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive("db".toByteArray(), createdAtEpochMillis = -1)),
                temporaryFolder.newFolder("negative-timestamp"),
                7
            )
        }
    }

    @Test
    fun validateRejectsZeroFormatVersion() {
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive("db".toByteArray(), formatVersion = 0)),
                temporaryFolder.newFolder("zero-format"),
                7
            )
        }
    }

    @Test
    fun validateRejectsNegativeFormatVersion() {
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive("db".toByteArray(), formatVersion = -1)),
                temporaryFolder.newFolder("negative-format"),
                7
            )
        }
    }

    @Test
    fun validateRejectsRegularFileAsStagingDirectory() {
        val stagingFile = temporaryFolder.newFile("staging-is-file")
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive("db".toByteArray())),
                stagingFile,
                7
            )
        }
        assertTrue(stagingFile.isFile)
    }

    @Test
    fun validateCreatesMissingStagingDirectoryOnSuccessfulExtraction() {
        val staging = File(temporaryFolder.root, "created/nested/staging")
        val payload = "database payload".toByteArray()
        val validated = BackupArchiveCodec.validateAndExtract(
            ByteArrayInputStream(archive(payload)),
            staging,
            7
        )
        assertTrue(staging.isDirectory)
        assertEquals(payload.toList(), validated.databaseFile.readBytes().toList())
    }

    @Test
    fun validateAcceptsDatabaseEntryBeforeManifest() {
        val payload = "database-first payload".toByteArray()
        val validated = BackupArchiveCodec.validateAndExtract(
            ByteArrayInputStream(archiveWithDatabaseFirst(payload)),
            temporaryFolder.newFolder("database-first"),
            7
        )
        assertEquals(payload.toList(), validated.databaseFile.readBytes().toList())
    }

    @Test
    fun validationFailurePreservesUnrelatedStagingFiles() {
        val staging = temporaryFolder.newFolder("preserve-existing")
        val sentinel = File(staging, "keep-me.txt").apply { writeText("do not remove") }
        val invalid = archive("tampered".toByteArray(), formatVersion = 99)
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(ByteArrayInputStream(invalid), staging, 7)
        }
        assertTrue(sentinel.isFile)
        assertEquals("do not remove", sentinel.readText())
        assertEquals(listOf(sentinel.name), staging.listFiles().orEmpty().map { it.name })
    }

    @Test
    fun validationFailureDoesNotCloseCallerOwnedInputStream() {
        val input = TrackingInputStream(archive("db".toByteArray(), formatVersion = 99))
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                input,
                temporaryFolder.newFolder("caller-stream-failure"),
                7
            )
        }
        assertFalse(input.closed)
    }

    @Test
    fun sourceReadFailureRemovesPartialDatabaseAndDoesNotCloseCallerStream() {
        val payload = ByteArray(64 * 1024).also { Random(42).nextBytes(it) }
        val input = FailingInputStream(archive(payload), failAfterBytes = 512)
        val staging = temporaryFolder.newFolder("partial-read-failure")
        assertThrows(IOException::class.java) {
            BackupArchiveCodec.validateAndExtract(input, staging, 7)
        }
        assertFalse(input.closed)
        assertTrue(staging.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun createPropagatesDestinationWriteFailureWithoutClosingCallerStream() {
        val snapshot = temporaryFolder.newFile("destination-failure.sqlite").apply {
            writeBytes(ByteArray(64 * 1024).also { Random(7).nextBytes(it) })
        }
        val destination = FailingOutputStream(failAfterBytes = 128)
        assertThrows(IOException::class.java) {
            BackupArchiveCodec.create(snapshot, destination, 7, "0.1.0", 1_800_000_000_000L)
        }
        assertFalse(destination.closed)
    }

    @Test
    fun createAcceptsApplicationVersionAtMaximumSupportedLength() {
        val snapshot = temporaryFolder.newFile("max-version.sqlite").apply { writeText("db") }
        val version = "v" + "1".repeat(63)
        val metadata = BackupArchiveCodec.create(
            snapshot,
            ByteArrayOutputStream(),
            7,
            version,
            1_800_000_000_000L
        )
        assertEquals(64, metadata.appVersion.length)
        assertEquals(version, metadata.appVersion)
    }
}
