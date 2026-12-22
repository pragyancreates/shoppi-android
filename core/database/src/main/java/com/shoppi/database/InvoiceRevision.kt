package com.shoppi.database

data class InvoiceRevision(val epoch: String, val writes: Long, val externalVersion: Long)

/**
 * Read inside the same writer transaction as COUNT and LIMIT. TEMP triggers catch
 * equal-count writes synchronously on Room's writer. Reopening changes the epoch;
 * data_version conservatively rejects commits from other connections.
 */
fun ShoppiDatabase.invoiceRevision(): InvoiceRevision {
    val sql = openHelper.writableDatabase
    check(sql.inTransaction())
    val installed = sql.query(
        "SELECT 1 FROM sqlite_temp_master WHERE name='invoice_page_revision'",
    ).use { it.moveToFirst() }
    if (!installed) {
        sql.execSQL("CREATE TEMP TABLE invoice_page_revision(epoch TEXT, revision INTEGER)")
        sql.execSQL("INSERT INTO invoice_page_revision VALUES(hex(randomblob(16)), 0)")
        for (table in listOf("invoices", "invoice_lines")) {
            for (action in listOf("INSERT", "UPDATE", "DELETE")) {
                sql.execSQL(
                    "CREATE TEMP TRIGGER page_${table}_$action AFTER $action ON main.$table " +
                        "BEGIN UPDATE invoice_page_revision SET revision = revision + 1; END",
                )
            }
        }
    }
    val external = sql.query("PRAGMA main.data_version").use {
        check(it.moveToFirst())
        it.getLong(0)
    }
    return sql.query("SELECT epoch, revision FROM invoice_page_revision").use {
        check(it.moveToFirst())
        InvoiceRevision(it.getString(0), it.getLong(1), external)
    }
}
