package com.shoppi.data.auth

import com.shoppi.database.dao.AppSettingDao
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.model.auth.Role

object DeviceIdentity {
    const val LAST_USER = "last_user_id"

    fun activeRole(account: LocalUserEntity?): Role? {
        if (account == null || !account.isActive || account.deletedAt != null) return null
        return try {
            Role.fromStorage(account.role)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    suspend fun quickUnlockId(remembered: String?, resolveRole: suspend (String) -> Role?): String? =
        remembered?.takeIf { it.isNotBlank() && resolveRole(it) != null }

    suspend fun clearForRestore(settings: AppSettingDao) {
        settings.deleteByKey(LAST_USER)
    }
}
