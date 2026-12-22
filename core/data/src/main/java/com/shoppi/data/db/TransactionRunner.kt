package com.shoppi.data.db

import androidx.room.withTransaction
import com.shoppi.database.ShoppiDatabase

class TransactionRunner(private val dbProvider: AppDatabaseProvider) {

    internal suspend fun invalidationTracker() = dbProvider.database().invalidationTracker

    suspend fun <T> inTransaction(block: suspend (ShoppiDatabase) -> T): T {
        val db = dbProvider.database()
        return db.withTransaction { block(db) }
    }
}
