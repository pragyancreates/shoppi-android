package com.shoppi.model.backup

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class BackupManifestTest {

    private val manifest = BackupManifest(
        formatVersion = BACKUP_FORMAT_VERSION,
        createdAtEpochMillis = 1_700_000_000_000L,
        schemaVersion = SHOPPI_CURRENT_SCHEMA_VERSION,
        companyId = null,
        companyName = null,
        appVersionName = "1.0",
        dbBytes = 123_456L,
        sha256Hex = "abc123",
    )

    @Test fun `constants are pinned`() {
        assertThat(BACKUP_FORMAT_VERSION).isEqualTo(1)
        assertThat(BACKUP_MIN_PASSPHRASE_LENGTH).isEqualTo(8)
        assertThat(SHOPPI_CURRENT_SCHEMA_VERSION).isEqualTo(11)
        assertThat(
            BackupManifest(
                createdAtEpochMillis = 0L,
                schemaVersion = SHOPPI_CURRENT_SCHEMA_VERSION,
                companyId = "c1",
                companyName = "Shop",
                appVersionName = null,
                dbBytes = 1L,
                sha256Hex = "x",
            ).formatVersion,
        ).isEqualTo(BACKUP_FORMAT_VERSION)
    }

    @Test fun `round trip preserves manifest including null company fields`() {
        val encoded = BackupManifestJson.encodeToString(manifest)

        assertThat(BackupManifestJson.decodeFromString<BackupManifest>(encoded)).isEqualTo(manifest)
        // encodeDefaults = true: defaults and nulls are present in the JSON.
        assertThat(encoded).contains("\"formatVersion\":1")
        assertThat(encoded).contains("\"companyId\":null")
        assertThat(encoded).contains("\"companyName\":null")
    }

    @Test fun `decode ignores unknown keys`() {
        val json = """
            {"formatVersion":1,"createdAtEpochMillis":1700000000000,"schemaVersion":11,
             "companyId":null,"companyName":null,"appVersionName":"1.0","dbBytes":123456,
             "sha256Hex":"abc123","futureField":123}
        """.trimIndent()

        assertThat(BackupManifestJson.decodeFromString<BackupManifest>(json)).isEqualTo(manifest)
    }

    @Test fun `decode of truncated json throws`() {
        val encoded = BackupManifestJson.encodeToString(manifest)
        val truncated = encoded.dropLast(10)

        assertThrows(SerializationException::class.java) {
            BackupManifestJson.decodeFromString<BackupManifest>(truncated)
        }
    }

    @Test fun `passphrase shorter than 8 characters is rejected`() {
        assertThat(backupPassphraseError("1234567", "1234567"))
            .isEqualTo("Passphrase must be at least 8 characters.")
    }

    @Test fun `passphrase of 8 matching characters is accepted`() {
        assertThat(backupPassphraseError("12345678", "12345678")).isNull()
    }

    @Test fun `mismatched passphrase is rejected`() {
        assertThat(backupPassphraseError("12345678", "12345679"))
            .isEqualTo("Passphrases do not match.")
    }

    @Test fun `passphrase spaces are preserved not trimmed`() {
        // 8 characters including spaces: valid when identical.
        assertThat(backupPassphraseError("  ab cd ", "  ab cd ")).isNull()
        // A differing trailing space is a mismatch, not a trim match.
        assertThat(backupPassphraseError("abcdefgh", "abcdefg "))
            .isEqualTo("Passphrases do not match.")
    }

    @Test fun `filename uses the date in the given zone`() {
        // 2026-12-16T18:30:00Z is exactly midnight at the start of 2026-12-17 in Asia/Kolkata.
        val millis = Instant.parse("2026-12-16T18:30:00Z").toEpochMilli()

        assertThat(backupFileName(millis, ZoneId.of("UTC")))
            .isEqualTo("shoppi-backup-2026-12-16.shoppi-backup")
        assertThat(backupFileName(millis, ZoneId.of("Asia/Kolkata")))
            .isEqualTo("shoppi-backup-2026-12-17.shoppi-backup")
        assertThat(backupFileName(millis - 1, ZoneId.of("Asia/Kolkata")))
            .isEqualTo("shoppi-backup-2026-12-16.shoppi-backup")
    }
}
