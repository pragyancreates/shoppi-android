package com.shoppi.data.db

import androidx.room.withTransaction
import com.shoppi.database.ShoppiDatabase

class TransactionRunner(private val database: suspend () -> ShoppiDatabase) {
    constructor(dbProvider: AppDatabaseProvider) : this(dbProvider::database)

    internal suspend fun invalidationTracker() = database().invalidationTracker

    suspend fun <T> inTransaction(block: suspend (ShoppiDatabase) -> T): T {
        val db = database()
        return db.withTransaction { block(db) }
    }
}
