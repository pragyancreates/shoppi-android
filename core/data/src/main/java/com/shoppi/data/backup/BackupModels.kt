package com.shoppi.data.backup

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File

/** A backup candidate verified by inspect (Task 3); [candidateFile] is the
 *  extracted, still passphrase-keyed database owned by the caller. */
data class VerifiedBackup(
    val candidateFile: File,
    val schemaVersion: Int,
    val companyId: String,
    val companyName: String,
    val createdAtEpochMillis: Long,
)

const val INVALID_BACKUP_MESSAGE = "This file is not a valid Shoppi backup."

const val TOO_NEW_MESSAGE = "This backup was created by a newer version of Shoppi. Update Shoppi and try again."

const val WRONG_PASSPHRASE_MESSAGE = "Incorrect passphrase — this backup could not be opened."

const val LOW_STORAGE_MESSAGE = "Not enough storage space to restore this backup."

const val NO_COMPANY_MESSAGE = "No shop data to back up."

enum class InstallOutcome { INSTALLED_RESTARTING }

const val RESTORE_FAILED_NOTICE = "Restore did not complete. Your previous data is unchanged."

sealed class BackupException(message: String) : Exception(message) {

    class InvalidBackup(message: String = INVALID_BACKUP_MESSAGE) : BackupException(message)

    object WrongPassphrase : BackupException(WRONG_PASSPHRASE_MESSAGE)

    object FormatTooNew : BackupException(TOO_NEW_MESSAGE)

    object SchemaTooNew : BackupException(TOO_NEW_MESSAGE)

    object LowStorage : BackupException(LOW_STORAGE_MESSAGE)

    object NoLiveCompany : BackupException(NO_COMPANY_MESSAGE)
}

/**
 * One-shot persistence for the post-restart restore-failure notice
 * (spec §5.3 step 5 / §5.7): written before relaunch on a failed swap,
 * consumed (read + cleared) once by the next Settings/onboarding VM.
 */
interface BackupNoticeStore {
    suspend fun save(message: String)
    suspend fun consume(): String?
}

class DataStoreBackupNoticeStore(
    private val store: DataStore<Preferences>,
) : BackupNoticeStore {

    override suspend fun save(message: String) {
        store.edit { preferences -> preferences[KEY] = message }
    }

    override suspend fun consume(): String? {
        var consumed: String? = null
        store.edit { preferences ->
            consumed = preferences[KEY]
            preferences.remove(KEY)
        }
        return consumed
    }

    private companion object {
        val KEY = stringPreferencesKey("restore_failure_notice")
    }
}
