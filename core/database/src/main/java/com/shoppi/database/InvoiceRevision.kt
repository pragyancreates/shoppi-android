package com.shoppi.database

data class InvoiceRevision(val epoch: String, val writes: Long)

/**
 * Read inside the same writer transaction as COUNT and LIMIT. Main-schema triggers
 * cover all connections and roll back with the mutation. Only companies that have
 * opened a list need counters. The TEMP marker avoids repeating DDL on every page.
 */
fun ShoppiDatabase.invoiceRevision(companyId: String): InvoiceRevision {
    val sql = openHelper.writableDatabase
    check(sql.inTransaction())
    val installed = sql.query(
        "SELECT 1 FROM sqlite_temp_master WHERE name='invoice_revision_ready'",
    ).use { it.moveToFirst() }
    if (!installed) {
        sql.execSQL(
            "CREATE TABLE IF NOT EXISTS invoice_page_revision(" +
                "company_id TEXT PRIMARY KEY NOT NULL, revision INTEGER NOT NULL)",
        )
        for (table in listOf("invoices", "invoice_lines")) {
            for ((action, owners) in mapOf(
                "INSERT" to "NEW.company_id",
                "UPDATE" to "OLD.company_id, NEW.company_id",
                "DELETE" to "OLD.company_id",
            )) {
                sql.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS page_${table}_$action AFTER $action ON $table " +
                        "BEGIN UPDATE invoice_page_revision SET revision = revision + 1 " +
                        "WHERE company_id IN ($owners); END",
                )
            }
        }
        sql.execSQL("CREATE TEMP TABLE invoice_revision_ready(epoch TEXT NOT NULL)")
        sql.execSQL("INSERT INTO invoice_revision_ready VALUES(hex(randomblob(16)))")
    }
    fun read() = sql.query(
        "SELECT epoch, revision FROM invoice_revision_ready CROSS JOIN invoice_page_revision " +
            "WHERE company_id = ?", arrayOf(companyId),
    ).use {
        if (it.moveToFirst()) InvoiceRevision(it.getString(0), it.getLong(1)) else null
    }
    read()?.let { return it }
    sql.execSQL("INSERT INTO invoice_page_revision VALUES(?, 0)", arrayOf(companyId))
    return checkNotNull(read())
}
