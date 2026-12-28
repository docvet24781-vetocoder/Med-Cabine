package com.medcabine.app.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupArchiveCodecTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun validArchivePreservesDatabaseBytesAndMetadata() {
        val database = temporaryFolder.newFile("snapshot.sqlite").apply {
            writeBytes("SQLite fixture bytes".toByteArray())
        }
        val archive = ByteArrayOutputStream()
        val created = BackupArchiveCodec.create(database, archive, 7, "0.1.0", 1_800_000_000_000L)

        val restored = BackupArchiveCodec.validateAndExtract(
            ByteArrayInputStream(archive.toByteArray()),
            temporaryFolder.newFolder("staging"),
            7
        )

        assertEquals(created, restored.metadata)
        assertEquals(database.readBytes().toList(), restored.databaseFile.readBytes().toList())
    }

    @Test
    fun rejectsDatabaseTamperingBeforeReturningStagedFile() {
        val archive = archiveWithManifest("0".repeat(64), "database payload")
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive),
                temporaryFolder.newFolder("tampered"),
                7
            )
        }
    }

    @Test
    fun rejectsUnsupportedFutureSchema() {
        val database = "database payload".toByteArray()
        val archive = archiveWithManifest(sha256(database), "database payload", schemaVersion = 8)
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive),
                temporaryFolder.newFolder("future"),
                7
            )
        }
    }

    @Test
    fun rejectsTruncatedArchive() {
        val archive = archiveWithManifest(sha256("database payload".toByteArray()), "database payload")
        val truncated = archive.copyOf(archive.size / 2)
        assertThrows(Exception::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(truncated),
                temporaryFolder.newFolder("truncated"),
                7
            )
        }
    }

    @Test
    fun rejectsUnexpectedArchiveEntry() {
        val archive = ByteArrayOutputStream()
        ZipOutputStream(archive).use { zip ->
            zip.putNextEntry(ZipEntry("../outside.txt"))
            zip.write("not allowed".toByteArray())
            zip.closeEntry()
        }
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive.toByteArray()),
                temporaryFolder.newFolder("unexpected"),
                7
            )
        }
    }

    @Test
    fun rejectsUnknownManifestProperty() {
        val database = "database payload".toByteArray()
        val archive = archiveWithManifest(
            sha256(database),
            "database payload",
            extraManifestLines = listOf("unexpectedProperty=value")
        )
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive),
                temporaryFolder.newFolder("unknown-property"),
                7
            )
        }
    }

    @Test
    fun rejectsDuplicateManifestProperty() {
        val database = "database payload".toByteArray()
        val archive = archiveWithManifest(
            sha256(database),
            "database payload",
            extraManifestLines = listOf("schemaVersion=7")
        )
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive),
                temporaryFolder.newFolder("duplicate-property"),
                7
            )
        }
    }

    @Test
    fun callerRetainsOwnershipOfArchiveStreams() {
        val database = temporaryFolder.newFile("stream-snapshot.sqlite").apply {
            writeBytes("SQLite fixture bytes".toByteArray())
        }
        val output = TrackingOutputStream()
        BackupArchiveCodec.create(database, output, 7, "0.1.0", 1_800_000_000_000L)
        assertFalse(output.closed)

        val input = TrackingInputStream(output.toByteArray())
        BackupArchiveCodec.validateAndExtract(
            input,
            temporaryFolder.newFolder("stream-staging"),
            7
        )
        assertFalse(input.closed)
    }


    @Test
    fun rejectsArchiveWithoutManifest() {
        val archive = zipWithEntries("database.sqlite" to "database payload".toByteArray())
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive),
                temporaryFolder.newFolder("missing-manifest"),
                7
            )
        }
    }

    @Test
    fun rejectsArchiveWithoutDatabaseEntry() {
        val archive = zipWithEntries(
            "manifest.properties" to validManifest(sha256("database payload".toByteArray()))
        )
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive),
                temporaryFolder.newFolder("missing-database"),
                7
            )
        }
    }

    @Test
    fun rejectsDuplicateDatabaseEntries() {
        val database = "database payload".toByteArray()
        val archive = zipWithEntries(
            "manifest.properties" to validManifest(sha256(database)),
            "database.sqlite" to database,
            "database.sqlite" to database
        )
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive),
                temporaryFolder.newFolder("duplicate-entry"),
                7
            )
        }
    }

    @Test
    fun rejectsDirectoryEntriesEvenWhenRequiredFilesArePresent() {
        val database = "database payload".toByteArray()
        val archive = zipWithEntries(
            "manifest.properties" to validManifest(sha256(database)),
            "database.sqlite" to database,
            "nested/" to ByteArray(0)
        )
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive),
                temporaryFolder.newFolder("directory-entry"),
                7
            )
        }
    }

    @Test
    fun rejectsMalformedManifestPropertyLine() {
        val database = "database payload".toByteArray()
        val archive = archiveWithManifest(
            sha256(database),
            "database payload",
            extraManifestLines = listOf("malformed-property-line")
        )
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive),
                temporaryFolder.newFolder("malformed-manifest"),
                7
            )
        }
    }

    @Test
    fun rejectsManifestMissingRequiredProperty() {
        val database = "database payload".toByteArray()
        val manifest = validManifest(sha256(database))
            .toString(Charsets.UTF_8)
            .lineSequence()
            .filterNot { it.startsWith("createdAtEpochMillis=") }
            .joinToString("\n", postfix = "\n")
            .toByteArray()
        val archive = zipWithEntries(
            "manifest.properties" to manifest,
            "database.sqlite" to database
        )
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive),
                temporaryFolder.newFolder("missing-manifest-key"),
                7
            )
        }
    }

    @Test
    fun rejectsBlankManifestValues() {
        val database = "database payload".toByteArray()
        val archive = archiveWithManifest(
            sha256(database),
            "database payload",
            appVersion = ""
        )
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive),
                temporaryFolder.newFolder("blank-manifest-value"),
                7
            )
        }
    }

    @Test
    fun rejectsUnsupportedArchiveFormatVersion() {
        val database = "database payload".toByteArray()
        val archive = archiveWithManifest(
            sha256(database),
            "database payload",
            formatVersion = 2
        )
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive),
                temporaryFolder.newFolder("unsupported-format"),
                7
            )
        }
    }

    @Test
    fun rejectsNonPositiveArchiveSchemaVersion() {
        val database = "database payload".toByteArray()
        val archive = archiveWithManifest(
            sha256(database),
            "database payload",
            schemaVersion = 0
        )
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive),
                temporaryFolder.newFolder("invalid-schema"),
                7
            )
        }
    }

    @Test
    fun rejectsInvalidApplicationVersionMetadata() {
        val database = "database payload".toByteArray()
        val archive = archiveWithManifest(
            sha256(database),
            "database payload",
            appVersion = "../invalid"
        )
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive),
                temporaryFolder.newFolder("invalid-app-version"),
                7
            )
        }
    }

    @Test
    fun rejectsNonPositiveArchiveCreationTimestamp() {
        val database = "database payload".toByteArray()
        val archive = archiveWithManifest(
            sha256(database),
            "database payload",
            createdAtEpochMillis = 0L
        )
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive),
                temporaryFolder.newFolder("invalid-timestamp"),
                7
            )
        }
    }

    @Test
    fun rejectsMalformedSha256MetadataBeforeExtractionCompletes() {
        val archive = archiveWithManifest(
            "not-a-sha256-digest",
            "database payload"
        )
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive),
                temporaryFolder.newFolder("malformed-digest"),
                7
            )
        }
    }

    @Test
    fun rejectsNonPositiveSupportedSchemaVersion() {
        val archive = byteArrayOf(1, 2, 3)
        assertThrows(IllegalArgumentException::class.java) {
            BackupArchiveCodec.validateAndExtract(
                ByteArrayInputStream(archive),
                temporaryFolder.newFolder("invalid-supported-schema"),
                0
            )
        }
    }

    private fun validManifest(
        digest: String,
        formatVersion: Int = 1,
        schemaVersion: Int = 7,
        appVersion: String = "0.1.0",
        createdAtEpochMillis: Long = 1_800_000_000_000L
    ): ByteArray = listOf(
        "formatVersion=$formatVersion",
        "schemaVersion=$schemaVersion",
        "appVersion=$appVersion",
        "createdAtEpochMillis=$createdAtEpochMillis",
        "databaseSha256=$digest"
    ).joinToString("\n", postfix = "\n").toByteArray()

    private fun zipWithEntries(vararg entries: Pair<String, ByteArray>): ByteArray {
        // Build ZIP records directly: ZipOutputStream rejects duplicate names before
        // the archive reaches BackupArchiveCodec, preventing duplicate-entry coverage.
        val localRecords = ByteArrayOutputStream()
        val centralRecords = ByteArrayOutputStream()
        val localOffsets = mutableListOf<Int>()

        entries.forEach { (name, bytes) ->
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            val crc = java.util.zip.CRC32().apply { update(bytes) }.value.toInt()
            localOffsets += localRecords.size()
            localRecords.writeZipInt(0x04034b50)
            localRecords.writeZipShort(20)
            localRecords.writeZipShort(0)
            localRecords.writeZipShort(0)
            localRecords.writeZipShort(0)
            localRecords.writeZipShort(0)
            localRecords.writeZipInt(crc)
            localRecords.writeZipInt(bytes.size)
            localRecords.writeZipInt(bytes.size)
            localRecords.writeZipShort(nameBytes.size)
            localRecords.writeZipShort(0)
            localRecords.write(nameBytes)
            localRecords.write(bytes)

            centralRecords.writeZipInt(0x02014b50)
            centralRecords.writeZipShort(20)
            centralRecords.writeZipShort(20)
            centralRecords.writeZipShort(0)
            centralRecords.writeZipShort(0)
            centralRecords.writeZipShort(0)
            centralRecords.writeZipShort(0)
            centralRecords.writeZipInt(crc)
            centralRecords.writeZipInt(bytes.size)
            centralRecords.writeZipInt(bytes.size)
            centralRecords.writeZipShort(nameBytes.size)
            centralRecords.writeZipShort(0)
            centralRecords.writeZipShort(0)
            centralRecords.writeZipShort(0)
            centralRecords.writeZipShort(0)
            centralRecords.writeZipInt(0)
            centralRecords.writeZipInt(localOffsets.last())
            centralRecords.write(nameBytes)
        }

        return ByteArrayOutputStream().also { output ->
            val localBytes = localRecords.toByteArray()
            val centralBytes = centralRecords.toByteArray()
            output.write(localBytes)
            val centralOffset = localBytes.size
            output.write(centralBytes)
            output.writeZipInt(0x06054b50)
            output.writeZipShort(0)
            output.writeZipShort(0)
            output.writeZipShort(entries.size)
            output.writeZipShort(entries.size)
            output.writeZipInt(centralBytes.size)
            output.writeZipInt(centralOffset)
            output.writeZipShort(0)
        }.toByteArray()
    }

    private fun ByteArrayOutputStream.writeZipShort(value: Int) {
        write(value and 0xff)
        write((value ushr 8) and 0xff)
    }

    private fun ByteArrayOutputStream.writeZipInt(value: Int) {
        writeZipShort(value and 0xffff)
        writeZipShort((value ushr 16) and 0xffff)
    }

    private fun archiveWithManifest(
        digest: String,
        databaseText: String,
        schemaVersion: Int = 7,
        appVersion: String = "0.1.0",
        createdAtEpochMillis: Long = 1_800_000_000_000L,
        formatVersion: Int = 1,
        extraManifestLines: List<String> = emptyList()
    ): ByteArray {
        val manifest = buildList {
            add("formatVersion=$formatVersion")
            add("schemaVersion=$schemaVersion")
            add("appVersion=$appVersion")
            add("createdAtEpochMillis=$createdAtEpochMillis")
            add("databaseSha256=$digest")
            addAll(extraManifestLines)
        }.joinToString("\n", postfix = "\n").toByteArray()

        return ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.properties"))
                zip.write(manifest)
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("database.sqlite"))
                zip.write(databaseText.toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()
    }

    private fun sha256(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private class TrackingInputStream(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var closed = false
            private set

        override fun close() {
            closed = true
            super.close()
        }
    }

    private class TrackingOutputStream : ByteArrayOutputStream() {
        var closed = false
            private set

        override fun close() {
            closed = true
            super.close()
        }
    }
}
