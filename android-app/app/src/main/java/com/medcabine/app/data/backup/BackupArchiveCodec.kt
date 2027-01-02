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
 *
 * The caller retains ownership of supplied streams; the codec flushes the archive
 * but does not close either caller-owned stream.
 */
object BackupArchiveCodec {
    const val CURRENT_FORMAT_VERSION = 1
    private const val MANIFEST_ENTRY = "manifest.properties"
    private const val DATABASE_ENTRY = "database.sqlite"
    private const val MAX_MANIFEST_BYTES = 16 * 1024
    private const val MAX_DATABASE_BYTES = 512L * 1024L * 1024L
    private val SHA256_PATTERN = Regex("^[a-f0-9]{64}$")
    private val APP_VERSION_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._+-]{0,63}$")
    private val REQUIRED_MANIFEST_KEYS = setOf(
        "formatVersion",
        "schemaVersion",
        "appVersion",
        "createdAtEpochMillis",
        "databaseSha256"
    )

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
        require(APP_VERSION_PATTERN.matches(appVersion)) { "App version is invalid." }
        require(createdAtEpochMillis > 0) { "Creation timestamp is invalid." }

        val digest = sha256(databaseSnapshot)
        val metadata = BackupMetadata(
            CURRENT_FORMAT_VERSION, schemaVersion, appVersion,
            createdAtEpochMillis, digest
        )
        val manifestBytes = listOf(
            "formatVersion=${metadata.formatVersion}",
            "schemaVersion=${metadata.schemaVersion}",
            "appVersion=${metadata.appVersion}",
            "createdAtEpochMillis=${metadata.createdAtEpochMillis}",
            "databaseSha256=${metadata.databaseSha256}"
        ).joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8)

        val zip = ZipOutputStream(BufferedOutputStream(destination))
        zip.putNextEntry(ZipEntry(MANIFEST_ENTRY))
        zip.write(manifestBytes)
        zip.closeEntry()
        zip.putNextEntry(ZipEntry(DATABASE_ENTRY))
        FileInputStream(databaseSnapshot).buffered().use { input -> input.copyTo(zip) }
        zip.closeEntry()
        zip.finish()
        zip.flush()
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
            val zip = ZipInputStream(BufferedInputStream(source))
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

            if (seen != setOf(MANIFEST_ENTRY, DATABASE_ENTRY) || !databaseFound || databaseBytes == 0L) {
                throw IllegalArgumentException("Backup archive is incomplete.")
            }

            val manifest = parseManifest(
                manifestBytes ?: throw IllegalArgumentException("Backup manifest is missing.")
            )
            val metadata = BackupMetadata(
                formatVersion = manifest.getValue("formatVersion").toIntOrNull()
                    ?: throw IllegalArgumentException("Backup manifest has an invalid formatVersion."),
                schemaVersion = manifest.getValue("schemaVersion").toIntOrNull()
                    ?: throw IllegalArgumentException("Backup manifest has an invalid schemaVersion."),
                appVersion = manifest.getValue("appVersion"),
                createdAtEpochMillis = manifest.getValue("createdAtEpochMillis").toLongOrNull()
                    ?: throw IllegalArgumentException("Backup manifest has an invalid createdAtEpochMillis."),
                databaseSha256 = manifest.getValue("databaseSha256")
            )
            if (metadata.formatVersion != CURRENT_FORMAT_VERSION) {
                throw IllegalArgumentException("Unsupported backup format version.")
            }
            if (metadata.schemaVersion !in 1..supportedSchemaVersion) {
                throw IllegalArgumentException("Backup database schema is not supported by this app.")
            }
            if (!APP_VERSION_PATTERN.matches(metadata.appVersion) ||
                metadata.createdAtEpochMillis <= 0 ||
                !SHA256_PATTERN.matches(metadata.databaseSha256)) {
                throw IllegalArgumentException("Backup manifest contains invalid metadata.")
            }
            if (!sha256(temporaryDatabase).equals(metadata.databaseSha256, ignoreCase = false)) {
                throw IllegalArgumentException("Backup database integrity check failed.")
            }

            // Every successful extraction owns a distinct file. Never replace a
            // previously returned ValidatedBackup: another restore flow may still
            // be validating or consuming that staged database.
            val validatedDatabase = File(
                canonicalDirectory,
                ".validated-${UUID.randomUUID()}.sqlite"
            )
            try {
                java.nio.file.Files.move(temporaryDatabase.toPath(), validatedDatabase.toPath())
            } catch (failure: Exception) {
                throw IllegalStateException("Unable to finalize staged database.", failure)
            }
            return ValidatedBackup(metadata, validatedDatabase)
        } catch (failure: Throwable) {
            temporaryDatabase.delete()
            throw failure
        }
    }

    private fun parseManifest(bytes: ByteArray): Map<String, String> {
        val values = linkedMapOf<String, String>()
        val text = bytes.toString(Charsets.UTF_8)
        for (line in text.lineSequence()) {
            if (line.isBlank() || line.startsWith("#") || line.startsWith("!")) continue
            val separator = line.indexOf('=')
            if (separator <= 0) {
                throw IllegalArgumentException("Backup manifest contains a malformed property.")
            }
            val key = line.substring(0, separator)
            val value = line.substring(separator + 1)
            if (key !in REQUIRED_MANIFEST_KEYS || values.put(key, value) != null) {
                throw IllegalArgumentException("Backup manifest contains an unknown or duplicate property.")
            }
        }
        if (values.keys != REQUIRED_MANIFEST_KEYS || values.values.any { it.isBlank() }) {
            throw IllegalArgumentException("Backup manifest is incomplete or contains blank values.")
        }
        return values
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
}
