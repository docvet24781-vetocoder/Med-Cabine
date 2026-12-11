package com.medcabine.app.data.backup

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Properties
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class BackupMetadata(
    val formatVersion: Int,
    val schemaVersion: Int,
    val appVersion: String,
    val createdAtEpochMillis: Long,
    val databaseSha256: String
)

data class ValidatedBackup(
    val metadata: BackupMetadata,
    val databaseFile: File
)

/**
 * Strict archive codec only. It does not copy the live Room database or replace it.
 * Callers must provide a consistent SQLite snapshot and must stage/rollback restore.
 */
object BackupArchiveCodec {
    const val CURRENT_FORMAT_VERSION = 1
    private const val MANIFEST_ENTRY = "manifest.properties"
    private const val DATABASE_ENTRY = "database.sqlite"
    private const val MAX_MANIFEST_BYTES = 16 * 1024
    private const val MAX_DATABASE_BYTES = 512L * 1024L * 1024L
    private val SHA256_PATTERN = Regex("^[a-f0-9]{64}$")

    fun create(
        databaseSnapshot: File,
        destination: OutputStream,
        schemaVersion: Int,
        appVersion: String,
        createdAtEpochMillis: Long
    ): BackupMetadata {
        require(databaseSnapshot.isFile && databaseSnapshot.length() in 1..MAX_DATABASE_BYTES) {
            "Database snapshot is missing, empty, or exceeds the supported size."
        }
        require(schemaVersion > 0) { "Schema version must be positive." }
        require(appVersion.isNotBlank() && appVersion.length <= 64) { "App version is invalid." }
        require(createdAtEpochMillis > 0) { "Creation timestamp is invalid." }

        val digest = sha256(databaseSnapshot)
        val metadata = BackupMetadata(
            CURRENT_FORMAT_VERSION, schemaVersion, appVersion,
            createdAtEpochMillis, digest
        )
        val manifest = Properties().apply {
            setProperty("formatVersion", metadata.formatVersion.toString())
            setProperty("schemaVersion", metadata.schemaVersion.toString())
            setProperty("appVersion", metadata.appVersion)
            setProperty("createdAtEpochMillis", metadata.createdAtEpochMillis.toString())
            setProperty("databaseSha256", metadata.databaseSha256)
        }
        val manifestBytes = ByteArrayOutputStream().also { manifest.store(it, null) }.toByteArray()
        ZipOutputStream(BufferedOutputStream(destination)).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST_ENTRY))
            zip.write(manifestBytes)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry(DATABASE_ENTRY))
            FileInputStream(databaseSnapshot).buffered().use { input -> input.copyTo(zip) }
            zip.closeEntry()
            zip.finish()
        }
        return metadata
    }

    fun validateAndExtract(
        source: InputStream,
        stagingDirectory: File,
        supportedSchemaVersion: Int
    ): ValidatedBackup {
        require(supportedSchemaVersion > 0) { "Supported schema version must be positive." }
        require(stagingDirectory.exists() || stagingDirectory.mkdirs()) {
            "Unable to create backup staging directory."
        }
        require(stagingDirectory.isDirectory) { "Backup staging path is not a directory." }

        val canonicalDirectory = stagingDirectory.canonicalFile
        val temporaryDatabase = File(canonicalDirectory, ".restore-${UUID.randomUUID()}.tmp")
        var manifestBytes: ByteArray? = null
        val seen = mutableSetOf<String>()
        var databaseBytes = 0L
        var databaseFound = false

        try {
            ZipInputStream(BufferedInputStream(source)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory || entry.name !in setOf(MANIFEST_ENTRY, DATABASE_ENTRY)) {
                        throw IllegalArgumentException("Backup contains an unexpected archive entry.")
                    }
                    if (!seen.add(entry.name)) {
                        throw IllegalArgumentException("Backup contains duplicate archive entries.")
                    }
                    when (entry.name) {
                        MANIFEST_ENTRY -> {
                            val output = ByteArrayOutputStream()
                            val buffer = ByteArray(4096)
                            while (true) {
                                val count = zip.read(buffer)
                                if (count < 0) break
                                if (output.size() + count > MAX_MANIFEST_BYTES) {
                                    throw IllegalArgumentException("Backup manifest is too large.")
                                }
                                output.write(buffer, 0, count)
                            }
                            manifestBytes = output.toByteArray()
                        }
                        DATABASE_ENTRY -> {
                            FileOutputStream(temporaryDatabase).buffered().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    val count = zip.read(buffer)
                                    if (count < 0) break
                                    databaseBytes += count
                                    if (databaseBytes > MAX_DATABASE_BYTES) {
                                        throw IllegalArgumentException("Backup database exceeds the supported size.")
                                    }
                                    output.write(buffer, 0, count)
                                }
                            }
                            databaseFound = true
                        }
                    }
                    zip.closeEntry()
                }
            }

            if (seen != setOf(MANIFEST_ENTRY, DATABASE_ENTRY) || !databaseFound || databaseBytes == 0L) {
                throw IllegalArgumentException("Backup archive is incomplete.")
            }

            val properties = Properties().apply {
                load(manifestBytes?.inputStream()
                    ?: throw IllegalArgumentException("Backup manifest is missing."))
            }
            val metadata = BackupMetadata(
                formatVersion = properties.requiredInt("formatVersion"),
                schemaVersion = properties.requiredInt("schemaVersion"),
                appVersion = properties.requiredString("appVersion"),
                createdAtEpochMillis = properties.requiredLong("createdAtEpochMillis"),
                databaseSha256 = properties.requiredString("databaseSha256")
            )
            if (metadata.formatVersion != CURRENT_FORMAT_VERSION) {
                throw IllegalArgumentException("Unsupported backup format version.")
            }
            if (metadata.schemaVersion !in 1..supportedSchemaVersion) {
                throw IllegalArgumentException("Backup database schema is not supported by this app.")
            }
            if (metadata.appVersion.length > 64 || metadata.createdAtEpochMillis <= 0 ||
                !SHA256_PATTERN.matches(metadata.databaseSha256)) {
                throw IllegalArgumentException("Backup manifest contains invalid metadata.")
            }
            if (!sha256(temporaryDatabase).equals(metadata.databaseSha256, ignoreCase = false)) {
                throw IllegalArgumentException("Backup database integrity check failed.")
            }

            val validatedDatabase = File(canonicalDirectory, "validated-database.sqlite")
            if (validatedDatabase.exists() && !validatedDatabase.delete()) {
                throw IllegalStateException("Unable to replace previous staged database.")
            }
            if (!temporaryDatabase.renameTo(validatedDatabase)) {
                throw IllegalStateException("Unable to finalize staged database.")
            }
            return ValidatedBackup(metadata, validatedDatabase)
        } catch (failure: Throwable) {
            temporaryDatabase.delete()
            throw failure
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun Properties.requiredString(key: String): String =
        getProperty(key)?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Backup manifest is missing $key.")

    private fun Properties.requiredInt(key: String): Int =
        requiredString(key).toIntOrNull()
            ?: throw IllegalArgumentException("Backup manifest has an invalid $key.")

    private fun Properties.requiredLong(key: String): Long =
        requiredString(key).toLongOrNull()
            ?: throw IllegalArgumentException("Backup manifest has an invalid $key.")
}
