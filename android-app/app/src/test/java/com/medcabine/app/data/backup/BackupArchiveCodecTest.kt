package com.medcabine.app.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Properties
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

    private fun archiveWithManifest(
        digest: String,
        databaseText: String,
        schemaVersion: Int = 7
    ): ByteArray {
        val properties = Properties().apply {
            setProperty("formatVersion", "1")
            setProperty("schemaVersion", schemaVersion.toString())
            setProperty("appVersion", "0.1.0")
            setProperty("createdAtEpochMillis", "1800000000000")
            setProperty("databaseSha256", digest)
        }
        val manifest = ByteArrayOutputStream().also { properties.store(it, null) }.toByteArray()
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
}
