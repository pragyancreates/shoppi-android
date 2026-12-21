package com.shoppi.data.auth

import com.google.common.truth.Truth.assertThat
import com.shoppi.database.dao.AppSettingDao
import com.shoppi.database.entity.AppSettingEntity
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
    fun `restore forgets source account but retains unrelated preferences`() = runBlocking {
        settings.put(AppSettingEntity(key = "last_user_id", value = "alice", updatedAt = 1L))
        settings.put(AppSettingEntity(key = "theme", value = "dark", updatedAt = 1L))
        DeviceIdentity.clearForRestore(settings)
        assertThat(settings.getByKey("last_user_id")).isNull()
        assertThat(settings.getByKey("theme")?.value).isEqualTo("dark")
    }
}
