package com.shoppi.database.migration

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.ShoppiDatabaseFactory
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Schema v8 -> v9 (M18): additive only. Creates the notifications
 * table plus its two indices; pre-existing v8 rows are untouched.
 * Mirrors the v7 -> v8 fixture pattern in MigrationTest.
 */
@RunWith(AndroidJUnit4::class)
class Migration8To9Test {

    @get:Rule
    val migrationHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        ShoppiDatabase::class.java,
    )

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        deleteTestDatabase()
    }

    @After
    fun tearDown() {
        if (::context.isInitialized) {
            deleteTestDatabase()
        }
    }

    private fun deleteTestDatabase() {
        context.deleteDatabase(TEST_DB)
        val path = context.getDatabasePath(TEST_DB).path
        File(path + "-journal").delete()
        File(path + "-wal").delete()
        File(path + "-shm").delete()
    }

    @Test
    fun migrate8To9PreservesRowsAndCreatesEmptyNotifications() {
        val v8 = migrationHelper.createDatabase(TEST_DB, 8)
        try {
            v8.execSQL(
                """
                INSERT INTO companies(id, name, invoice_prefix, shop_type, created_at, updated_at, row_version)
                VALUES('company-1', 'Acme Traders', 'ACME', 'electronics', 1, 1, 1)
                """.trimIndent(),
            )
            v8.execSQL(
                """
                INSERT INTO categories(id, company_id, name, slug, created_at, updated_at, row_version, deleted_at)
                VALUES('cat-1', 'company-1', 'Televisions', 'televisions', 1, 1, 1, NULL)
                """.trimIndent(),
            )
            v8.execSQL(
                """
                INSERT INTO stock_items(
                  id, company_id, sku, barcode, barcode_key, name, brand, model_no,
                  category_id, source_name, hsn_sac, gst_rate_bp, unit,
                  current_stock_milli, reorder_point_milli, cost_price_paise,
                  selling_price_paise, supplier_id, status, is_stock_tracked,
                  attributes_json, preset_key, model_no_not_applicable, needs_review,
                  tally_guid, created_at, updated_at, row_version, deleted_at
                ) VALUES(
                  'item-1', 'company-1', 'STK-100', 'ABC123', 'abc123', 'Widget Alpha',
                  'Acme', 'M100', 'cat-1', 'Widget Alpha', '8528', 1800, 'Nos',
                  5000, 10000, 12345, 20000, NULL, 'active', 1,
                  '{}', NULL, 0, 0, NULL, 1, 1, 1, NULL
                )
                """.trimIndent(),
            )
        } finally {
            v8.close()
        }

        val migrated = migrationHelper.runMigrationsAndValidate(
            TEST_DB,
            9,
            true,
            ShoppiDatabaseFactory.MIGRATION_8_9,
        )
        try {
            fun tableColumns(table: String): Map<String, Triple<String, Boolean, String?>> {
                val columns = mutableMapOf<String, Triple<String, Boolean, String?>>()
                migrated.query("PRAGMA table_info(" + table + ")", arrayOf<Any?>()).use { cursor ->
                    while (cursor.moveToNext()) {
                        columns[cursor.getString(1)] = Triple(
                            cursor.getString(2),
                            cursor.getInt(3) == 1,
                            if (cursor.isNull(4)) null else cursor.getString(4),
                        )
                    }
                }
                return columns
            }

            fun foreignKeys(table: String): Set<String> {
                val keys = mutableSetOf<String>()
                migrated.query("PRAGMA foreign_key_list(" + table + ")", arrayOf<Any?>()).use { cursor ->
                    while (cursor.moveToNext()) {
                        keys.add(cursor.getString(2) + "." + cursor.getString(3) + ":" + cursor.getString(6))
                    }
                }
                return keys
            }

            fun indices(table: String): Set<String> {
                val names = mutableSetOf<String>()
                migrated.query("PRAGMA index_list(" + table + ")", arrayOf<Any?>()).use { cursor ->
                    while (cursor.moveToNext()) {
                        val indexName = cursor.getString(1)
                        if (!indexName.startsWith("sqlite_autoindex_")) {
                            names.add(indexName)
                        }
                    }
                }
                return names
            }

            // Column order is the entity declaration order (and the
            // 9.json createSql order); (declared type, NOT NULL, default).
            assertThat(tableColumns("notifications")).containsExactlyEntriesIn(
                mapOf<String, Triple<String, Boolean, String?>>(
                    "id" to Triple("TEXT", true, null),
                    "company_id" to Triple("TEXT", true, null),
                    "user_id" to Triple("TEXT", true, null),
                    "type" to Triple("TEXT", true, null),
                    "title" to Triple("TEXT", true, null),
                    "message" to Triple("TEXT", true, null),
                    "is_read" to Triple("INTEGER", true, null),
                    "reference_type" to Triple("TEXT", true, null),
                    "reference_id" to Triple("TEXT", false, null),
                    "created_at" to Triple("INTEGER", true, null),
                ),
            )
            assertThat(foreignKeys("notifications")).containsExactly(
                "companies.company_id:CASCADE",
            )
            assertThat(indices("notifications")).containsExactly(
                "index_notifications_company_id_is_read",
                "index_notifications_company_id_type_reference_id",
            )
            migrated.query("SELECT COUNT(*) FROM notifications", arrayOf<Any?>()).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getInt(0)).isEqualTo(0)
            }

            // Pre-existing v8 rows are unchanged.
            migrated.query(
                "SELECT name, invoice_prefix FROM companies WHERE id = 'company-1'",
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("Acme Traders")
                assertThat(cursor.getString(1)).isEqualTo("ACME")
            }
            migrated.query(
                """
                SELECT sku, name, current_stock_milli, category_id
                FROM stock_items WHERE id = 'item-1'
                """.trimIndent(),
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("STK-100")
                assertThat(cursor.getString(1)).isEqualTo("Widget Alpha")
                assertThat(cursor.getLong(2)).isEqualTo(5000L)
                assertThat(cursor.getString(3)).isEqualTo("cat-1")
            }
        } finally {
            migrated.close()
        }
    }

    private companion object {
        const val TEST_DB = "shoppi_migration_8_9_test.db"
    }
}
