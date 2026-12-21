package com.shoppi.data.auth

import com.google.common.truth.Truth.assertThat
import com.shoppi.database.dao.AppSettingDao
import com.shoppi.database.entity.AppSettingEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.model.auth.Role
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Test

class DeviceIdentityTest {
    private val settings = object : AppSettingDao {
        val rows = mutableMapOf<String, AppSettingEntity>()
        override suspend fun getByKey(key: String) = rows[key]
        override fun observeByKey(key: String) = flowOf(rows[key])
        override suspend fun put(setting: AppSettingEntity) { rows[setting.key] = setting }
        override suspend fun deleteByKey(key: String) { rows.remove(key) }
    }

    @Test
    fun `shell and quick unlock require a live active account with a known role`() = runBlocking {
        val alice = LocalUserEntity(
            id = "alice", companyId = "company", username = "alice",
            email = "alice@example.com", displayName = "Alice", role = "admin",
            passwordHash = "hash", passwordSalt = "", passwordParams = "",
            isActive = true, failedAttempts = 0, lockedUntil = null, lastLoginAt = null,
            createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
        )
        for (account in listOf(null, alice.copy(isActive = false), alice.copy(deletedAt = 2L),
            alice.copy(role = "unknown"))) {
            assertThat(DeviceIdentity.activeRole(account)).isNull()
            assertThat(DeviceIdentity.quickUnlockId("alice") { DeviceIdentity.activeRole(account) }).isNull()
        }
        assertThat(DeviceIdentity.activeRole(alice)).isEqualTo(Role.ADMIN)
        assertThat(DeviceIdentity.quickUnlockId(null) { Role.ADMIN }).isNull()
        assertThat(DeviceIdentity.quickUnlockId("alice") { Role.ADMIN }).isEqualTo("alice")
    }

    @Test
    fun `restore forgets source account but retains unrelated preferences`() = runBlocking {
        settings.put(AppSettingEntity(key = "last_user_id", value = "alice", updatedAt = 1L))
        settings.put(AppSettingEntity(key = "theme", value = "dark", updatedAt = 1L))
        DeviceIdentity.clearForRestore(settings)
        assertThat(settings.getByKey("last_user_id")).isNull()
        assertThat(settings.getByKey("theme")?.value).isEqualTo("dark")
    }
}
