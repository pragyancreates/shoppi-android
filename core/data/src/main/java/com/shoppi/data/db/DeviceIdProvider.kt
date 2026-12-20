package com.shoppi.data.db

import com.shoppi.data.clock.Clock
import com.shoppi.database.dao.AppSettingDao
import com.shoppi.database.entity.AppSettingEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

class DeviceIdProvider(
    private val settings: AppSettingDao,
    private val clock: Clock,
) {

    private val mutex = Mutex()

    suspend fun getOrCreate(): String = mutex.withLock {
        settings.getByKey(KEY_DEVICE_ID)?.let { return@withLock it.value }

        val deviceId = UUID.randomUUID().toString()
        settings.put(
            AppSettingEntity(
                key = KEY_DEVICE_ID,
                value = deviceId,
                updatedAt = clock.nowMillis(),
            ),
        )
        deviceId
    }

    private companion object {
        const val KEY_DEVICE_ID = "device_id"
    }
}
