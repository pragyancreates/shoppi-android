package com.shoppi.model.backup

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

const val BACKUP_FORMAT_VERSION: Int = 1

const val BACKUP_MIN_PASSPHRASE_LENGTH: Int = 8

/** Mirrors `ShoppiDatabase.version` (Room); asserted against the annotation by a later device test. */
const val SHOPPI_CURRENT_SCHEMA_VERSION: Int = 11

@Serializable
data class BackupManifest(
    val formatVersion: Int = BACKUP_FORMAT_VERSION,
    val createdAtEpochMillis: Long,
    val schemaVersion: Int,
    val companyId: String?,
    val companyName: String?,
    val appVersionName: String?,
    val dbBytes: Long,
    val sha256Hex: String,
)

val BackupManifestJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

fun backupPassphraseError(passphrase: String, confirmation: String): String? = when {
    passphrase.length < BACKUP_MIN_PASSPHRASE_LENGTH -> "Passphrase must be at least 8 characters."
    passphrase != confirmation -> "Passphrases do not match."
    else -> null
}

private val backupDateFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

fun backupFileName(createdAtEpochMillis: Long, zoneId: ZoneId = ZoneId.systemDefault()): String {
    val date = Instant.ofEpochMilli(createdAtEpochMillis).atZone(zoneId).toLocalDate()
    return "shoppi-backup-${date.format(backupDateFormatter)}.shoppi-backup"
}
