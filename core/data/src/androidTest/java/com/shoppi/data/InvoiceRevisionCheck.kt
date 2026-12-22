package com.shoppi.data

import androidx.room.withTransaction
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.invoiceRevision
import org.junit.Assert.assertEquals

/** Capture both companies before exercising a production writer. */
internal suspend fun invoiceCheck(db: ShoppiDatabase, company: String): suspend (Boolean) -> Unit {
    suspend fun snapshot() = db.withTransaction {
        db.invoiceRevision(company) to db.invoiceRevision("untouched-company")
    }
    val before = snapshot()
    return { changed ->
        val after = snapshot()
        assertEquals("unrelated company", before.second, after.second)
        assertEquals("invoice revision changed", changed, before.first != after.first)
    }
}
