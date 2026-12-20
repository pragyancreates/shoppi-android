package com.shoppi.database

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MigrationTest {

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
        File("$path-journal").delete()
        File("$path-wal").delete()
        File("$path-shm").delete()
    }

    @Test
    fun v1SchemaAssetCreatesDatabaseThatRoomCanReopen() {
        migrationHelper.createDatabase(TEST_DB, 1).close()

        val db = Room.databaseBuilder(context, ShoppiDatabase::class.java, TEST_DB)
            .allowMainThreadQueries()
            .addMigrations(ShoppiDatabaseFactory.MIGRATION_1_2, ShoppiDatabaseFactory.MIGRATION_2_3, ShoppiDatabaseFactory.MIGRATION_3_4, ShoppiDatabaseFactory.MIGRATION_4_5, ShoppiDatabaseFactory.MIGRATION_5_6, ShoppiDatabaseFactory.MIGRATION_6_7, ShoppiDatabaseFactory.MIGRATION_7_8, ShoppiDatabaseFactory.MIGRATION_8_9, ShoppiDatabaseFactory.MIGRATION_9_10, ShoppiDatabaseFactory.MIGRATION_10_11)
            .build()
        try {
            val tables = mutableListOf<String>()
            db.query(
                """
                SELECT name FROM sqlite_master
                WHERE type = 'table'
                  AND name NOT LIKE 'sqlite_%'
                  AND name <> 'room_master_table'
                  AND name <> 'android_metadata'
                ORDER BY name
                """.trimIndent(),
                arrayOf<Any?>(),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    tables.add(cursor.getString(0))
                }
            }

            assertThat(tables).containsExactlyElementsIn(EXPECTED_TABLES_V9)
        } finally {
            db.close()
        }
    }

    @Test
    fun migrate1To2PreservesExistingRowsAndCreatesEmptyCategories() {
        val v1 = migrationHelper.createDatabase(TEST_DB, 1)
        try {
            v1.execSQL(
                """
                INSERT INTO companies(id, name, invoice_prefix, shop_type, created_at, updated_at, row_version)
                VALUES('company-1', 'Acme Traders', 'ACME', 'grocery', 1, 1, 1)
                """.trimIndent(),
            )
            v1.execSQL(
                """
                INSERT INTO local_users(
                  id, company_id, username, email, display_name, role,
                  password_hash, password_salt, password_params,
                  is_active, failed_attempts, created_at, updated_at, row_version
                ) VALUES(
                  'user-1', 'company-1', 'alice', 'alice@example.com', 'Alice', 'admin',
                  'hash', 'salt', 'params', 1, 0, 1, 1, 1
                )
                """.trimIndent(),
            )
            v1.execSQL(
                "INSERT INTO app_settings(key, value, updated_at) VALUES('last_user_id', 'user-1', 1)",
            )
        } finally {
            v1.close()
        }

        val migrated = migrationHelper.runMigrationsAndValidate(
            TEST_DB,
            2,
            true,
            ShoppiDatabaseFactory.MIGRATION_1_2,
        )
        try {
            migrated.query("SELECT name, shop_type FROM companies WHERE id = 'company-1'", arrayOf<Any?>()).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("Acme Traders")
                assertThat(cursor.getString(1)).isEqualTo("grocery")
            }
            migrated.query(
                "SELECT username, email FROM local_users WHERE id = 'user-1'",
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("alice")
                assertThat(cursor.getString(1)).isEqualTo("alice@example.com")
            }
            migrated.query(
                "SELECT value FROM app_settings WHERE key = 'last_user_id'",
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("user-1")
            }
            migrated.query("SELECT COUNT(*) FROM categories", arrayOf<Any?>()).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getInt(0)).isEqualTo(0)
            }
        } finally {
            migrated.close()
        }
    }

    @Test
    fun migrate2To3PreservesRowsBackfillsCategorySlugsAndCreatesCatalogTables() {
        val v2 = migrationHelper.createDatabase(TEST_DB, 2)
        try {
            v2.execSQL(
                """
                INSERT INTO companies(id, name, invoice_prefix, shop_type, created_at, updated_at, row_version)
                VALUES('company-1', 'Acme Traders', 'ACME', 'electronics', 1, 1, 1)
                """.trimIndent(),
            )
            v2.execSQL(
                """
                INSERT INTO local_users(
                  id, company_id, username, email, display_name, role,
                  password_hash, password_salt, password_params,
                  is_active, failed_attempts, created_at, updated_at, row_version
                ) VALUES(
                  'user-1', 'company-1', 'alice', 'alice@example.com', 'Alice', 'admin',
                  'hash', 'salt', 'params', 1, 0, 1, 1, 1
                )
                """.trimIndent(),
            )
            v2.execSQL(
                "INSERT INTO app_settings(key, value, updated_at) VALUES('last_user_id', 'user-1', 1)",
            )
            v2.execSQL(
                """
                INSERT INTO categories(id, company_id, name, created_at, updated_at, row_version, deleted_at)
                VALUES('cat-tv', 'company-1', 'TV & Audio', 1, 1, 1, NULL)
                """.trimIndent(),
            )
            v2.execSQL(
                """
                INSERT INTO categories(id, company_id, name, created_at, updated_at, row_version, deleted_at)
                VALUES('cat-televisions', 'company-1', 'Televisions', 1, 1, 1, NULL)
                """.trimIndent(),
            )
            // Punctuation-colliding distinct name: slugifies to the same
            // slug as cat-tv. There is deliberately no unique index on
            // (company_id, slug), so both rows must survive with the
            // same slug (tombstones retain slugs too).
            v2.execSQL(
                """
                INSERT INTO categories(id, company_id, name, created_at, updated_at, row_version, deleted_at)
                VALUES('cat-tv-collision', 'company-1', 'TV and Audio', 1, 1, 1, NULL)
                """.trimIndent(),
            )
            v2.execSQL(
                """
                INSERT INTO categories(id, company_id, name, created_at, updated_at, row_version, deleted_at)
                VALUES('cat-old', 'company-1', 'Old Fans', 1, 1, 1, 99)
                """.trimIndent(),
            )
        } finally {
            v2.close()
        }

        val migrated = migrationHelper.runMigrationsAndValidate(
            TEST_DB,
            3,
            true,
            ShoppiDatabaseFactory.MIGRATION_2_3,
        )
        try {
            migrated.query("SELECT name, shop_type FROM companies WHERE id = 'company-1'", arrayOf<Any?>()).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("Acme Traders")
                assertThat(cursor.getString(1)).isEqualTo("electronics")
            }
            migrated.query(
                "SELECT username FROM local_users WHERE id = 'user-1'",
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("alice")
            }
            migrated.query(
                "SELECT value FROM app_settings WHERE key = 'last_user_id'",
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("user-1")
            }

            val slugs = mutableMapOf<String, String?>()
            migrated.query("SELECT id, slug FROM categories", arrayOf<Any?>()).use { cursor ->
                while (cursor.moveToNext()) {
                    slugs[cursor.getString(0)] = cursor.getString(1)
                }
            }
            assertThat(slugs).containsExactlyEntriesIn(
                mapOf(
                    "cat-tv" to "tv-and-audio",
                    "cat-televisions" to "televisions",
                    "cat-tv-collision" to "tv-and-audio",
                    "cat-old" to "old-fans",
                ),
            )

            for (table in listOf("stock_items", "stock_movements", "company_presets", "company_custom_presets")) {
                migrated.query("SELECT COUNT(*) FROM $table", arrayOf<Any?>()).use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                    assertThat(cursor.getInt(0)).isEqualTo(0)
                }
            }
        } finally {
            migrated.close()
        }
    }

    @Test
    fun migrate3To4PreservesItemRowsCreatesEmptyPartiesAndRejectsDuplicateNameKey() {
        val v3 = migrationHelper.createDatabase(TEST_DB, 3)
        try {
            v3.execSQL(
                """
                INSERT INTO companies(id, name, invoice_prefix, shop_type, created_at, updated_at, row_version)
                VALUES('company-1', 'Acme Traders', 'ACME', 'electronics', 1, 1, 1)
                """.trimIndent(),
            )
            v3.execSQL(
                """
                INSERT INTO categories(id, company_id, name, slug, created_at, updated_at, row_version, deleted_at)
                VALUES('cat-1', 'company-1', 'Televisions', 'televisions', 1, 1, 1, NULL)
                """.trimIndent(),
            )
            v3.execSQL(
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
            v3.close()
        }

        val migrated = migrationHelper.runMigrationsAndValidate(
            TEST_DB,
            4,
            true,
            ShoppiDatabaseFactory.MIGRATION_3_4,
        )
        try {
            migrated.query(
                """
                SELECT id, company_id, sku, barcode, barcode_key, name, brand, model_no,
                       category_id, source_name, hsn_sac, gst_rate_bp, unit,
                       current_stock_milli, reorder_point_milli, cost_price_paise,
                       selling_price_paise, supplier_id, status, is_stock_tracked,
                       attributes_json, preset_key, model_no_not_applicable, needs_review,
                       tally_guid, created_at, updated_at, row_version, deleted_at
                FROM stock_items WHERE id = 'item-1'
                """.trimIndent(),
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("item-1")
                assertThat(cursor.getString(1)).isEqualTo("company-1")
                assertThat(cursor.getString(2)).isEqualTo("STK-100")
                assertThat(cursor.getString(3)).isEqualTo("ABC123")
                assertThat(cursor.getString(4)).isEqualTo("abc123")
                assertThat(cursor.getString(5)).isEqualTo("Widget Alpha")
                assertThat(cursor.getString(6)).isEqualTo("Acme")
                assertThat(cursor.getString(7)).isEqualTo("M100")
                assertThat(cursor.getString(8)).isEqualTo("cat-1")
                assertThat(cursor.getString(9)).isEqualTo("Widget Alpha")
                assertThat(cursor.getString(10)).isEqualTo("8528")
                assertThat(cursor.getLong(11)).isEqualTo(1800L)
                assertThat(cursor.getString(12)).isEqualTo("Nos")
                assertThat(cursor.getLong(13)).isEqualTo(5000L)
                assertThat(cursor.getLong(14)).isEqualTo(10000L)
                assertThat(cursor.getLong(15)).isEqualTo(12345L)
                assertThat(cursor.getLong(16)).isEqualTo(20000L)
                assertThat(cursor.isNull(17)).isTrue()
                assertThat(cursor.getString(18)).isEqualTo("active")
                assertThat(cursor.getInt(19)).isEqualTo(1)
                assertThat(cursor.getString(20)).isEqualTo("{}")
                assertThat(cursor.isNull(21)).isTrue()
                assertThat(cursor.getInt(22)).isEqualTo(0)
                assertThat(cursor.getInt(23)).isEqualTo(0)
                assertThat(cursor.isNull(24)).isTrue()
                assertThat(cursor.getLong(25)).isEqualTo(1L)
                assertThat(cursor.getLong(26)).isEqualTo(1L)
                assertThat(cursor.getLong(27)).isEqualTo(1L)
                assertThat(cursor.isNull(28)).isTrue()
            }
            migrated.query("SELECT COUNT(*) FROM parties", arrayOf<Any?>()).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getInt(0)).isEqualTo(0)
            }

            fun insertParty(id: String) {
                migrated.execSQL(
                    """
                    INSERT INTO parties(
                      id, company_id, name, name_key, party_type, parent_group, balance_type,
                      phone, phone_normalized, email, address, city, state, state_code, gstin,
                      opening_balance_paise, opening_balance_date, opening_balance_note,
                      current_balance_paise, contact_person, notes, lead_time_days, payment_terms,
                      min_order_qty_milli, is_active, tally_guid,
                      created_at, updated_at, row_version, deleted_at
                    ) VALUES(
                      '$id', 'company-1', 'Acme Stores', 'acme stores', 'customer',
                      'Sundry Debtors', 'Dr', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL,
                      0, NULL, NULL, 0, NULL, NULL, NULL, NULL, NULL, 1, NULL, 1, 1, 1, NULL
                    )
                    """.trimIndent(),
                )
            }
            insertParty("party-1")
            assertThrows(SQLiteConstraintException::class.java) {
                insertParty("party-2")
            }
            migrated.query("SELECT COUNT(*) FROM parties", arrayOf<Any?>()).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getInt(0)).isEqualTo(1)
            }
        } finally {
            migrated.close()
        }
    }

    @Test
    fun migrate4To5PreservesRowsAndCreatesEmptyInvoiceTables() {
        val v4 = migrationHelper.createDatabase(TEST_DB, 4)
        try {
            v4.execSQL(
                """
                INSERT INTO companies(id, name, invoice_prefix, shop_type, created_at, updated_at, row_version)
                VALUES('company-1', 'Acme Traders', 'ACME', 'electronics', 1, 1, 1)
                """.trimIndent(),
            )
            v4.execSQL(
                """
                INSERT INTO categories(id, company_id, name, slug, created_at, updated_at, row_version, deleted_at)
                VALUES('cat-1', 'company-1', 'Televisions', 'televisions', 1, 1, 1, NULL)
                """.trimIndent(),
            )
            v4.execSQL(
                """
                INSERT INTO parties(
                  id, company_id, name, name_key, party_type, parent_group, balance_type,
                  phone, phone_normalized, email, address, city, state, state_code, gstin,
                  opening_balance_paise, opening_balance_date, opening_balance_note,
                  current_balance_paise, contact_person, notes, lead_time_days, payment_terms,
                  min_order_qty_milli, is_active, tally_guid,
                  created_at, updated_at, row_version, deleted_at
                ) VALUES(
                  'party-1', 'company-1', 'Acme Stores', 'acme stores', 'customer',
                  'Sundry Debtors', 'Dr', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL,
                  0, NULL, NULL, 0, NULL, NULL, NULL, NULL, NULL, 1, NULL, 1, 1, 1, NULL
                )
                """.trimIndent(),
            )
            v4.execSQL(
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
            v4.close()
        }

        val migrated = migrationHelper.runMigrationsAndValidate(
            TEST_DB,
            5,
            true,
            ShoppiDatabaseFactory.MIGRATION_4_5,
        )
        try {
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
                SELECT name, name_key, party_type, parent_group
                FROM parties WHERE id = 'party-1'
                """.trimIndent(),
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("Acme Stores")
                assertThat(cursor.getString(1)).isEqualTo("acme stores")
                assertThat(cursor.getString(2)).isEqualTo("customer")
                assertThat(cursor.getString(3)).isEqualTo("Sundry Debtors")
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

            val tables = mutableListOf<String>()
            migrated.query(
                """
                SELECT name FROM sqlite_master
                WHERE type = 'table'
                  AND name NOT LIKE 'sqlite_%'
                  AND name <> 'room_master_table'
                  AND name <> 'android_metadata'
                ORDER BY name
                """.trimIndent(),
                arrayOf<Any?>(),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    tables.add(cursor.getString(0))
                }
            }
            assertThat(tables).containsExactlyElementsIn(EXPECTED_TABLES)

            for (table in listOf("invoices", "invoice_lines", "invoice_serials", "invoice_drafts", "number_sequences")) {
                migrated.query("SELECT COUNT(*) FROM $table", arrayOf<Any?>()).use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                    assertThat(cursor.getInt(0)).isEqualTo(0)
                }
            }
        } finally {
            migrated.close()
        }
    }

    @Test
    fun migrate5To6PreservesPartyAndInvoiceRowsAndCreatesEmptyReceiptTables() {
        val v5 = migrationHelper.createDatabase(TEST_DB, 5)
        try {
            v5.execSQL(
                """
                INSERT INTO companies(id, name, invoice_prefix, shop_type, created_at, updated_at, row_version)
                VALUES('company-1', 'Acme Traders', 'ACME', 'electronics', 1, 1, 1)
                """.trimIndent(),
            )
            v5.execSQL(
                """
                INSERT INTO parties(
                  id, company_id, name, name_key, party_type, parent_group, balance_type,
                  phone, phone_normalized, email, address, city, state, state_code, gstin,
                  opening_balance_paise, opening_balance_date, opening_balance_note,
                  current_balance_paise, contact_person, notes, lead_time_days, payment_terms,
                  min_order_qty_milli, is_active, tally_guid,
                  created_at, updated_at, row_version, deleted_at
                ) VALUES(
                  'party-1', 'company-1', 'Acme Stores', 'acme stores', 'customer',
                  'Sundry Debtors', 'Dr', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL,
                  500000, '2026-04-01', NULL, 0, NULL, NULL, NULL, NULL, NULL, 1, NULL, 1, 1, 1, NULL
                )
                """.trimIndent(),
            )
            v5.execSQL(
                """
                INSERT INTO invoices(
                  id, company_id, invoice_no, invoice_date, buyer_name, buyer_name_key,
                  buyer_contact, buyer_address, buyer_gstin, buyer_state, buyer_state_code,
                  place_of_supply, place_of_supply_code, payment_terms,
                  taxable_subtotal_paise, cgst_total_paise, sgst_total_paise, igst_total_paise,
                  grand_total_paise, round_off_paise, amount_paid_paise, party_id,
                  seller_name, seller_gstin, seller_address_line1, seller_address_line2,
                  seller_city, seller_state, seller_state_code, seller_pincode, seller_phone,
                  seller_email, seller_bank_name, seller_bank_account_holder,
                  seller_bank_account_number, seller_bank_branch, seller_bank_ifsc,
                  voucher_id, idempotency_key, payload_fingerprint, source,
                  created_at, updated_at, row_version, deleted_at
                ) VALUES(
                  'invoice-1', 'company-1', 'ACME/0001', '2026-04-02', 'Acme Stores',
                  'acme stores', NULL, NULL, NULL, NULL, NULL, NULL, NULL, 'Cash / UPI',
                  100000, 9000, 9000, 0, 118000, 0, 18000, 'party-1',
                  'Acme Traders', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL,
                  NULL, NULL, NULL, NULL, NULL, NULL,
                  NULL, 'idem-invoice-1', 'fingerprint-1', 'app', 1, 1, 1, NULL
                )
                """.trimIndent(),
            )
        } finally {
            v5.close()
        }

        val migrated = migrationHelper.runMigrationsAndValidate(
            TEST_DB,
            6,
            true,
            ShoppiDatabaseFactory.MIGRATION_5_6,
        )
        try {
            migrated.query(
                """
                SELECT name, name_key, opening_balance_paise
                FROM parties WHERE id = 'party-1'
                """.trimIndent(),
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("Acme Stores")
                assertThat(cursor.getString(1)).isEqualTo("acme stores")
                assertThat(cursor.getLong(2)).isEqualTo(500000L)
            }
            migrated.query(
                """
                SELECT invoice_no, grand_total_paise, amount_paid_paise, party_id
                FROM invoices WHERE id = 'invoice-1'
                """.trimIndent(),
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("ACME/0001")
                assertThat(cursor.getLong(1)).isEqualTo(118000L)
                assertThat(cursor.getLong(2)).isEqualTo(18000L)
                assertThat(cursor.getString(3)).isEqualTo("party-1")
            }

            for (table in listOf("receipts", "receipt_allocations")) {
                migrated.query("SELECT COUNT(*) FROM $table", arrayOf<Any?>()).use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                    assertThat(cursor.getInt(0)).isEqualTo(0)
                }
            }
        } finally {
            migrated.close()
        }
    }

    @Test
    fun migrate6To7CreatesVoucherTableAddsReceiptBacklinkAndFabricatesNoRows() {
        val v6 = migrationHelper.createDatabase(TEST_DB, 6)
        try {
            v6.execSQL(
                """
                INSERT INTO companies(id, name, invoice_prefix, shop_type, created_at, updated_at, row_version)
                VALUES('company-1', 'Acme Traders', 'ACME', 'electronics', 1, 1, 1)
                """.trimIndent(),
            )
            v6.execSQL(
                """
                INSERT INTO parties(
                  id, company_id, name, name_key, party_type, parent_group, balance_type,
                  phone, phone_normalized, email, address, city, state, state_code, gstin,
                  opening_balance_paise, opening_balance_date, opening_balance_note,
                  current_balance_paise, contact_person, notes, lead_time_days, payment_terms,
                  min_order_qty_milli, is_active, tally_guid,
                  created_at, updated_at, row_version, deleted_at
                ) VALUES(
                  'party-1', 'company-1', 'Acme Stores', 'acme stores', 'customer',
                  'Sundry Debtors', 'Dr', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL,
                  500000, '2026-04-01', NULL, 0, NULL, NULL, NULL, NULL, NULL, 1, NULL, 1, 1, 1, NULL
                )
                """.trimIndent(),
            )
            v6.execSQL(
                """
                INSERT INTO invoices(
                  id, company_id, invoice_no, invoice_date, buyer_name, buyer_name_key,
                  buyer_contact, buyer_address, buyer_gstin, buyer_state, buyer_state_code,
                  place_of_supply, place_of_supply_code, payment_terms,
                  taxable_subtotal_paise, cgst_total_paise, sgst_total_paise, igst_total_paise,
                  grand_total_paise, round_off_paise, amount_paid_paise, party_id,
                  seller_name, seller_gstin, seller_address_line1, seller_address_line2,
                  seller_city, seller_state, seller_state_code, seller_pincode, seller_phone,
                  seller_email, seller_bank_name, seller_bank_account_holder,
                  seller_bank_account_number, seller_bank_branch, seller_bank_ifsc,
                  voucher_id, idempotency_key, payload_fingerprint, source,
                  created_at, updated_at, row_version, deleted_at
                ) VALUES(
                  'invoice-1', 'company-1', 'ACME/0001', '2026-04-02', 'Acme Stores',
                  'acme stores', NULL, NULL, NULL, NULL, NULL, NULL, NULL, 'Cash / UPI',
                  100000, 9000, 9000, 0, 118000, 0, 18000, 'party-1',
                  'Acme Traders', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL,
                  NULL, NULL, NULL, NULL, NULL, NULL,
                  NULL, 'idem-invoice-1', 'fingerprint-1', 'app', 1, 1, 1, NULL
                )
                """.trimIndent(),
            )
            v6.execSQL(
                """
                INSERT INTO receipts(
                  id, company_id, receipt_no, receipt_date, party_id, party_name,
                  party_phone, amount_paise, payment_mode, note, idempotency_key,
                  created_at, updated_at, row_version, deleted_at
                ) VALUES(
                  'receipt-1', 'company-1', 'RCPT/20260105/001', '2026-01-05', 'party-1',
                  'Acme Stores', NULL, 80000, 'Cash', NULL, 'idem-receipt-1', 1, 1, 1, NULL
                )
                """.trimIndent(),
            )
        } finally {
            v6.close()
        }

        val migrated = migrationHelper.runMigrationsAndValidate(
            TEST_DB,
            7,
            true,
            ShoppiDatabaseFactory.MIGRATION_6_7,
        )
        try {
            val voucherColumns = mutableMapOf<String, Triple<String, Boolean, String?>>()
            migrated.query("PRAGMA table_info(vouchers)", arrayOf<Any?>()).use { cursor ->
                while (cursor.moveToNext()) {
                    voucherColumns[cursor.getString(1)] = Triple(
                        cursor.getString(2),
                        cursor.getInt(3) == 1,
                        if (cursor.isNull(4)) null else cursor.getString(4),
                    )
                }
            }
            assertThat(voucherColumns).containsExactlyEntriesIn(
                mapOf<String, Triple<String, Boolean, String?>>(
                    "id" to Triple("TEXT", true, null),
                    "company_id" to Triple("TEXT", true, null),
                    "voucher_number" to Triple("TEXT", true, null),
                    "voucher_type" to Triple("TEXT", true, null),
                    "voucher_date" to Triple("TEXT", true, null),
                    "party_id" to Triple("TEXT", false, null),
                    "party_name" to Triple("TEXT", true, null),
                    "total_amount_paise" to Triple("INTEGER", true, null),
                    "narration" to Triple("TEXT", true, null),
                    "state_name" to Triple("TEXT", false, null),
                    "payment_mode" to Triple("TEXT", false, null),
                    "source" to Triple("TEXT", true, "'app'"),
                    "tally_guid" to Triple("TEXT", false, null),
                    "created_at" to Triple("INTEGER", true, null),
                    "updated_at" to Triple("INTEGER", true, null),
                    "row_version" to Triple("INTEGER", true, null),
                    "deleted_at" to Triple("INTEGER", false, null),
                ),
            )

            val voucherForeignKeys = mutableSetOf<String>()
            migrated.query("PRAGMA foreign_key_list(vouchers)", arrayOf<Any?>()).use { cursor ->
                while (cursor.moveToNext()) {
                    voucherForeignKeys.add("${cursor.getString(2)}.${cursor.getString(3)}:${cursor.getString(6)}")
                }
            }
            assertThat(voucherForeignKeys).containsExactly(
                "companies.company_id:CASCADE",
                "parties.party_id:SET NULL",
            )

            val voucherIndices = mutableSetOf<String>()
            migrated.query("PRAGMA index_list(vouchers)", arrayOf<Any?>()).use { cursor ->
                while (cursor.moveToNext()) {
                    val indexName = cursor.getString(1)
                    // Skip SQLite's implicit PRIMARY KEY auto-index.
                    if (!indexName.startsWith("sqlite_autoindex_")) {
                        voucherIndices.add(indexName)
                    }
                }
            }
            assertThat(voucherIndices).containsExactly(
                "index_vouchers_company_id_voucher_date",
                "index_vouchers_company_id_party_id",
                "index_vouchers_company_id_voucher_type_voucher_number",
            )

            migrated.query("SELECT COUNT(*) FROM vouchers", arrayOf<Any?>()).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getInt(0)).isEqualTo(0)
            }

            val receiptColumns = mutableMapOf<String, Triple<String, Boolean, String?>>()
            migrated.query("PRAGMA table_info(receipts)", arrayOf<Any?>()).use { cursor ->
                while (cursor.moveToNext()) {
                    receiptColumns[cursor.getString(1)] = Triple(
                        cursor.getString(2),
                        cursor.getInt(3) == 1,
                        if (cursor.isNull(4)) null else cursor.getString(4),
                    )
                }
            }
            assertThat(receiptColumns).containsEntry("voucher_id", Triple("TEXT", false, null))
            migrated.query("SELECT voucher_id FROM receipts WHERE id = 'receipt-1'", arrayOf<Any?>()).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.isNull(0)).isTrue()
            }

            migrated.query(
                """
                SELECT invoice_no, grand_total_paise, amount_paid_paise, voucher_id
                FROM invoices WHERE id = 'invoice-1'
                """.trimIndent(),
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("ACME/0001")
                assertThat(cursor.getLong(1)).isEqualTo(118000L)
                assertThat(cursor.getLong(2)).isEqualTo(18000L)
                assertThat(cursor.isNull(3)).isTrue()
            }
            migrated.query(
                """
                SELECT receipt_no, party_name, amount_paise
                FROM receipts WHERE id = 'receipt-1'
                """.trimIndent(),
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("RCPT/20260105/001")
                assertThat(cursor.getString(1)).isEqualTo("Acme Stores")
                assertThat(cursor.getLong(2)).isEqualTo(80000L)
            }
        } finally {
            migrated.close()
        }
    }

    @Test
    fun migrate7To8CreatesPurchaseOrderTablesAndFabricatesNoRows() {
        val v7 = migrationHelper.createDatabase(TEST_DB, 7)
        try {
            v7.execSQL(
                """
                INSERT INTO companies(id, name, invoice_prefix, shop_type, created_at, updated_at, row_version)
                VALUES('company-1', 'Acme Traders', 'ACME', 'electronics', 1, 1, 1)
                """.trimIndent(),
            )
            v7.execSQL(
                """
                INSERT INTO categories(id, company_id, name, slug, created_at, updated_at, row_version, deleted_at)
                VALUES('cat-1', 'company-1', 'Televisions', 'televisions', 1, 1, 1, NULL)
                """.trimIndent(),
            )
            v7.execSQL(
                """
                INSERT INTO parties(
                  id, company_id, name, name_key, party_type, parent_group, balance_type,
                  phone, phone_normalized, email, address, city, state, state_code, gstin,
                  opening_balance_paise, opening_balance_date, opening_balance_note,
                  current_balance_paise, contact_person, notes, lead_time_days, payment_terms,
                  min_order_qty_milli, is_active, tally_guid,
                  created_at, updated_at, row_version, deleted_at
                ) VALUES(
                  'party-1', 'company-1', 'Acme Supplies', 'acme supplies', 'supplier',
                  'Sundry Creditors', 'Cr', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL,
                  0, NULL, NULL, 0, NULL, NULL, NULL, NULL, NULL, 1, NULL, 1, 1, 1, NULL
                )
                """.trimIndent(),
            )
            v7.execSQL(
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
                  5000, 10000, 12345, 20000, 'party-1', 'active', 1,
                  '{}', NULL, 0, 0, NULL, 1, 1, 1, NULL
                )
                """.trimIndent(),
            )
        } finally {
            v7.close()
        }

        val migrated = migrationHelper.runMigrationsAndValidate(
            TEST_DB,
            8,
            true,
            ShoppiDatabaseFactory.MIGRATION_7_8,
        )
        try {
            fun tableColumns(table: String): Map<String, Triple<String, Boolean, String?>> {
                val columns = mutableMapOf<String, Triple<String, Boolean, String?>>()
                migrated.query("PRAGMA table_info($table)", arrayOf<Any?>()).use { cursor ->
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
                migrated.query("PRAGMA foreign_key_list($table)", arrayOf<Any?>()).use { cursor ->
                    while (cursor.moveToNext()) {
                        keys.add("${cursor.getString(2)}.${cursor.getString(3)}:${cursor.getString(6)}")
                    }
                }
                return keys
            }

            fun indices(table: String): Set<String> {
                val names = mutableSetOf<String>()
                migrated.query("PRAGMA index_list($table)", arrayOf<Any?>()).use { cursor ->
                    while (cursor.moveToNext()) {
                        val indexName = cursor.getString(1)
                        // Skip SQLite's implicit auto-indexes.
                        if (!indexName.startsWith("sqlite_autoindex_")) {
                            names.add(indexName)
                        }
                    }
                }
                return names
            }

            // Column order here is the entity declaration order (and the
            // `8.json` createSql order); values are (declared type,
            // NOT NULL, default).
            assertThat(tableColumns("purchase_orders")).containsExactlyEntriesIn(
                mapOf<String, Triple<String, Boolean, String?>>(
                    "id" to Triple("TEXT", true, null),
                    "company_id" to Triple("TEXT", true, null),
                    "po_number" to Triple("TEXT", true, null),
                    "idempotency_key" to Triple("TEXT", false, null),
                    "supplier_id" to Triple("TEXT", true, null),
                    "supplier_name" to Triple("TEXT", true, null),
                    "status" to Triple("TEXT", true, null),
                    "expected_delivery_date" to Triple("TEXT", false, null),
                    "notes" to Triple("TEXT", false, null),
                    "total_cost_paise" to Triple("INTEGER", true, null),
                    "received_at" to Triple("INTEGER", false, null),
                    "cancelled_at" to Triple("INTEGER", false, null),
                    "created_at" to Triple("INTEGER", true, null),
                    "updated_at" to Triple("INTEGER", true, null),
                    "row_version" to Triple("INTEGER", true, null),
                    "deleted_at" to Triple("INTEGER", false, null),
                ),
            )
            assertThat(tableColumns("purchase_order_items")).containsExactlyEntriesIn(
                mapOf<String, Triple<String, Boolean, String?>>(
                    "id" to Triple("TEXT", true, null),
                    "company_id" to Triple("TEXT", true, null),
                    "purchase_order_id" to Triple("TEXT", true, null),
                    "item_id" to Triple("TEXT", false, null),
                    "item_name" to Triple("TEXT", true, null),
                    "sku" to Triple("TEXT", false, null),
                    "model_no" to Triple("TEXT", false, null),
                    "quantity_ordered_milli" to Triple("INTEGER", true, null),
                    "quantity_received_milli" to Triple("INTEGER", true, null),
                    "unit_cost_paise" to Triple("INTEGER", true, null),
                    "line_total_paise" to Triple("INTEGER", true, null),
                    "removed_at" to Triple("INTEGER", false, null),
                    "created_at" to Triple("INTEGER", true, null),
                    "updated_at" to Triple("INTEGER", true, null),
                    "row_version" to Triple("INTEGER", true, null),
                    "deleted_at" to Triple("INTEGER", false, null),
                ),
            )
            assertThat(tableColumns("purchase_order_receipts")).containsExactlyEntriesIn(
                mapOf<String, Triple<String, Boolean, String?>>(
                    "id" to Triple("TEXT", true, null),
                    "company_id" to Triple("TEXT", true, null),
                    "purchase_order_id" to Triple("TEXT", true, null),
                    "receipt_number" to Triple("INTEGER", true, null),
                    "voucher_id" to Triple("TEXT", false, null),
                    "idempotency_key" to Triple("TEXT", false, null),
                    "total_amount_paise" to Triple("INTEGER", true, null),
                    "notes" to Triple("TEXT", false, null),
                    "created_at" to Triple("INTEGER", true, null),
                    "updated_at" to Triple("INTEGER", true, null),
                    "row_version" to Triple("INTEGER", true, null),
                    "deleted_at" to Triple("INTEGER", false, null),
                ),
            )
            assertThat(tableColumns("purchase_order_receipt_items")).containsExactlyEntriesIn(
                mapOf<String, Triple<String, Boolean, String?>>(
                    "id" to Triple("TEXT", true, null),
                    "company_id" to Triple("TEXT", true, null),
                    "receipt_id" to Triple("TEXT", true, null),
                    "purchase_order_item_id" to Triple("TEXT", true, null),
                    "quantity_milli" to Triple("INTEGER", true, null),
                    "unit_cost_paise" to Triple("INTEGER", true, null),
                    "line_total_paise" to Triple("INTEGER", true, null),
                    "created_at" to Triple("INTEGER", true, null),
                    "updated_at" to Triple("INTEGER", true, null),
                    "row_version" to Triple("INTEGER", true, null),
                    "deleted_at" to Triple("INTEGER", false, null),
                ),
            )

            // company_id FK CASCADE on every table; supplier_id, PO-line
            // item_id and receipt-line purchase_order_item_id are plain
            // TEXT with no FK (spec Dv1).
            assertThat(foreignKeys("purchase_orders")).containsExactly(
                "companies.company_id:CASCADE",
            )
            assertThat(foreignKeys("purchase_order_items")).containsExactly(
                "companies.company_id:CASCADE",
                "purchase_orders.purchase_order_id:CASCADE",
            )
            assertThat(foreignKeys("purchase_order_receipts")).containsExactly(
                "companies.company_id:CASCADE",
                "purchase_orders.purchase_order_id:CASCADE",
                "vouchers.voucher_id:SET NULL",
            )
            assertThat(foreignKeys("purchase_order_receipt_items")).containsExactly(
                "companies.company_id:CASCADE",
                "purchase_order_receipts.receipt_id:CASCADE",
            )

            assertThat(indices("purchase_orders")).containsExactly(
                "index_purchase_orders_company_id_po_number",
                "index_purchase_orders_company_id_idempotency_key",
                "index_purchase_orders_company_id_created_at",
                "index_purchase_orders_company_id_status",
                "index_purchase_orders_company_id_supplier_id",
            )
            assertThat(indices("purchase_order_items")).containsExactly(
                "index_purchase_order_items_purchase_order_id",
            )
            assertThat(indices("purchase_order_receipts")).containsExactly(
                "index_purchase_order_receipts_purchase_order_id_receipt_number",
                "index_purchase_order_receipts_company_id_idempotency_key",
                "index_purchase_order_receipts_company_id_purchase_order_id",
            )
            assertThat(indices("purchase_order_receipt_items")).containsExactly(
                "index_purchase_order_receipt_items_receipt_id",
            )

            // Additive only: no rows fabricated in any new table.
            for (table in listOf(
                "purchase_orders",
                "purchase_order_items",
                "purchase_order_receipts",
                "purchase_order_receipt_items",
            )) {
                migrated.query("SELECT COUNT(*) FROM $table", arrayOf<Any?>()).use { cursor ->
                    assertThat(cursor.moveToFirst()).isTrue()
                    assertThat(cursor.getInt(0)).isEqualTo(0)
                }
            }

            // Pre-existing v7 rows are unchanged.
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
                SELECT name, name_key, party_type
                FROM parties WHERE id = 'party-1'
                """.trimIndent(),
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("Acme Supplies")
                assertThat(cursor.getString(1)).isEqualTo("acme supplies")
                assertThat(cursor.getString(2)).isEqualTo("supplier")
            }
            migrated.query(
                """
                SELECT sku, name, current_stock_milli, category_id, supplier_id
                FROM stock_items WHERE id = 'item-1'
                """.trimIndent(),
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("STK-100")
                assertThat(cursor.getString(1)).isEqualTo("Widget Alpha")
                assertThat(cursor.getLong(2)).isEqualTo(5000L)
                assertThat(cursor.getString(3)).isEqualTo("cat-1")
                assertThat(cursor.getString(4)).isEqualTo("party-1")
            }
        } finally {
            migrated.close()
        }
    }

    @Test
    fun migrate9To10AddsNullableCloudUserIdWithUniqueIndexAndNoBackfill() {
        val v9 = migrationHelper.createDatabase(TEST_DB, 9)
        try {
            v9.execSQL(
                """
                INSERT INTO companies(id, name, invoice_prefix, shop_type, created_at, updated_at, row_version)
                VALUES('company-1', 'Acme Traders', 'ACME', 'grocery', 1, 1, 1)
                """.trimIndent(),
            )
            v9.execSQL(LOCAL_USER_9_INSERT.format("user-1", "alice", "alice@example.com"))
            v9.execSQL(LOCAL_USER_9_INSERT.format("user-2", "bob", "bob@example.com"))
        } finally {
            v9.close()
        }

        val migrated = migrationHelper.runMigrationsAndValidate(
            TEST_DB,
            10,
            true,
            ShoppiDatabaseFactory.MIGRATION_9_10,
        )
        try {
            // Additive only: the new column exists, is nullable, and no
            // existing row is backfilled (spec §6.7).
            val columns = mutableMapOf<String, Triple<String, Boolean, String?>>()
            migrated.query("PRAGMA table_info(local_users)", arrayOf<Any?>()).use { cursor ->
                while (cursor.moveToNext()) {
                    columns[cursor.getString(1)] = Triple(
                        cursor.getString(2),
                        cursor.getInt(3) == 1,
                        if (cursor.isNull(4)) null else cursor.getString(4),
                    )
                }
            }
            assertThat(columns).containsEntry("cloud_user_id", Triple("TEXT", false, null))
            migrated.query("SELECT id FROM local_users ORDER BY id", arrayOf<Any?>()).use { cursor ->
                val ids = mutableListOf<String>()
                while (cursor.moveToNext()) ids += cursor.getString(0)
                assertThat(ids).containsExactly("user-1", "user-2")
            }
            migrated.query("SELECT cloud_user_id FROM local_users", arrayOf<Any?>()).use { cursor ->
                while (cursor.moveToNext()) assertThat(cursor.isNull(0)).isTrue()
            }

            val uniqueIndices = mutableSetOf<String>()
            migrated.query("PRAGMA index_list(local_users)", arrayOf<Any?>()).use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getInt(2) == 1) uniqueIndices.add(cursor.getString(1))
                }
            }
            assertThat(uniqueIndices).contains("index_local_users_cloud_user_id")

            // SQLite permits multiple NULLs in a UNIQUE index: purely-local
            // users coexist (spec §6.7).
            migrated.execSQL(LOCAL_USER_10_INSERT.format("user-3", "carol", "carol@example.com", "NULL"))
            migrated.execSQL(LOCAL_USER_10_INSERT.format("user-4", "dave", "dave@example.com", "NULL"))
            migrated.query("SELECT COUNT(*) FROM local_users WHERE cloud_user_id IS NULL", arrayOf<Any?>()).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getInt(0)).isEqualTo(4)
            }

            // Two distinct cloud ids are fine; a duplicate non-null is not.
            migrated.execSQL("UPDATE local_users SET cloud_user_id = 'cloud-1' WHERE id = 'user-1'")
            migrated.execSQL("UPDATE local_users SET cloud_user_id = 'cloud-2' WHERE id = 'user-2'")
            assertThrows(SQLiteConstraintException::class.java) {
                migrated.execSQL(LOCAL_USER_10_INSERT.format("user-5", "erin", "erin@example.com", "'cloud-1'"))
            }
            migrated.query("SELECT COUNT(*) FROM local_users", arrayOf<Any?>()).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getInt(0)).isEqualTo(4)
            }
        } finally {
            migrated.close()
        }
    }

    @Test
    fun migration9To10BackfillsPresetMarkerForCompletedCompaniesAndSkipsIncomplete() {
        val v9 = migrationHelper.createDatabase(TEST_DB, 9)
        try {
            v9.execSQL(
                """
                INSERT INTO companies(id, name, invoice_prefix, shop_type,
                  onboarding_completed_at, created_at, updated_at, row_version)
                VALUES('completed', 'Acme', 'ACME', 'grocery', 555, 1, 1, 1)
                """.trimIndent(),
            )
            v9.execSQL(
                """
                INSERT INTO companies(id, name, invoice_prefix, shop_type,
                  onboarding_completed_at, created_at, updated_at, row_version)
                VALUES('completed-too', 'Beta', 'BETA', 'electronics', 900, 1, 1, 1)
                """.trimIndent(),
            )
            v9.execSQL(
                """
                INSERT INTO companies(id, name, invoice_prefix, shop_type,
                  onboarding_completed_at, created_at, updated_at, row_version)
                VALUES('incomplete', 'Pending', 'PEND', 'grocery', NULL, 1, 1, 1)
                """.trimIndent(),
            )
            // A marker that already exists is never overwritten (INSERT OR IGNORE).
            v9.execSQL(
                "INSERT INTO app_settings(key, value, updated_at) VALUES('presets_seeded:completed', '1', 7)",
            )
        } finally {
            v9.close()
        }

        val migrated = migrationHelper.runMigrationsAndValidate(
            TEST_DB,
            10,
            true,
            ShoppiDatabaseFactory.MIGRATION_9_10,
        )
        try {
            migrated.query(
                "SELECT value, updated_at FROM app_settings WHERE key = 'presets_seeded:completed'",
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("1")
                // Existing marker kept verbatim, including its timestamp.
                assertThat(cursor.getLong(1)).isEqualTo(7L)
                assertThat(cursor.moveToNext()).isFalse()
            }
            migrated.query(
                "SELECT value, updated_at FROM app_settings WHERE key = 'presets_seeded:completed-too'",
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("1")
                assertThat(cursor.getLong(1)).isGreaterThan(0L)
                assertThat(cursor.moveToNext()).isFalse()
            }
            migrated.query(
                "SELECT COUNT(*) FROM app_settings WHERE key = 'presets_seeded:incomplete'",
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getInt(0)).isEqualTo(0)
            }
        } finally {
            migrated.close()
        }
    }

    @Test
    fun migrate10To11AddsOutboxProtocolColumnsAndIndexPreservingRows() {
        val v10 = migrationHelper.createDatabase(TEST_DB, 10)
        try {
            v10.execSQL(
                """
                INSERT INTO sync_outbox(
                  op_id, entity_type, entity_id, op_type, payload_json,
                  base_row_version, created_at, status, error
                ) VALUES('op-1', 'party', 'party-1', 'UPSERT', '{"id":"party-1"}', 7, 100, 'PENDING', NULL)
                """.trimIndent(),
            )
            v10.execSQL(
                """
                INSERT INTO sync_outbox(
                  op_id, entity_type, entity_id, op_type, payload_json,
                  base_row_version, created_at, status, error
                ) VALUES('op-2', 'invoice', 'invoice-1', 'DELETE', '{}', NULL, 200, 'CONFLICT', 'server refused')
                """.trimIndent(),
            )
        } finally {
            v10.close()
        }

        val migrated = migrationHelper.runMigrationsAndValidate(
            TEST_DB,
            11,
            true,
            ShoppiDatabaseFactory.MIGRATION_10_11,
        )
        try {
            val columns = mutableMapOf<String, Triple<String, Boolean, String?>>()
            migrated.query("PRAGMA table_info(sync_outbox)", arrayOf<Any?>()).use { cursor ->
                while (cursor.moveToNext()) {
                    columns[cursor.getString(1)] = Triple(
                        cursor.getString(2),
                        cursor.getInt(3) == 1,
                        if (cursor.isNull(4)) null else cursor.getString(4),
                    )
                }
            }
            assertThat(columns).containsEntry("company_id", Triple("TEXT", false, null))
            assertThat(columns).containsEntry("attempt_count", Triple("INTEGER", true, "0"))
            assertThat(columns).containsEntry("next_attempt_at", Triple("INTEGER", true, "0"))

            val indexNames = mutableSetOf<String>()
            migrated.query("PRAGMA index_list(sync_outbox)", arrayOf<Any?>()).use { cursor ->
                while (cursor.moveToNext()) indexNames += cursor.getString(1)
            }
            assertThat(indexNames).contains("index_sync_outbox_status_created_at")
            assertThat(indexNames).contains("index_sync_outbox_status_next_attempt_at")

            // Existing rows survive verbatim; new protocol fields are backfilled.
            migrated.query(
                """
                SELECT op_id, entity_type, entity_id, op_type, payload_json,
                       base_row_version, created_at, status, error,
                       company_id, attempt_count, next_attempt_at
                FROM sync_outbox ORDER BY rowid
                """.trimIndent(),
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("op-1")
                assertThat(cursor.getString(1)).isEqualTo("party")
                assertThat(cursor.getString(2)).isEqualTo("party-1")
                assertThat(cursor.getString(3)).isEqualTo("UPSERT")
                assertThat(cursor.getString(4)).isEqualTo("""{"id":"party-1"}""")
                assertThat(cursor.getLong(5)).isEqualTo(7L)
                assertThat(cursor.getLong(6)).isEqualTo(100L)
                assertThat(cursor.getString(7)).isEqualTo("PENDING")
                assertThat(cursor.isNull(8)).isTrue()
                assertThat(cursor.isNull(9)).isTrue()
                assertThat(cursor.getInt(10)).isEqualTo(0)
                assertThat(cursor.getLong(11)).isEqualTo(0L)

                assertThat(cursor.moveToNext()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("op-2")
                assertThat(cursor.getString(7)).isEqualTo("CONFLICT")
                assertThat(cursor.getString(8)).isEqualTo("server refused")
                assertThat(cursor.isNull(9)).isTrue()
                assertThat(cursor.getInt(10)).isEqualTo(0)
                assertThat(cursor.getLong(11)).isEqualTo(0L)
                assertThat(cursor.moveToNext()).isFalse()
            }
        } finally {
            migrated.close()
        }
    }

    /**
     * Merged-chain integration: a seeded v9 store migrates 9 -> 10 -> 11 in
     * one pass, preserving every row and carrying BOTH change sets: the M22
     * cloud_user_id column/index, the C5 preset-seed marker backfill, and the
     * M23 outbox protocol columns/index.
     */
    @Test
    fun migrate9To11PreservesRowsAndCarriesBothChangeSets() {
        val v9 = migrationHelper.createDatabase(TEST_DB, 9)
        try {
            v9.execSQL(
                """
                INSERT INTO companies(id, name, invoice_prefix, shop_type,
                  onboarding_completed_at, created_at, updated_at, row_version)
                VALUES('company-1', 'Acme', 'ACME', 'grocery', 555, 1, 1, 1)
                """.trimIndent(),
            )
            v9.execSQL(
                """
                INSERT INTO companies(id, name, invoice_prefix, shop_type,
                  onboarding_completed_at, created_at, updated_at, row_version)
                VALUES('company-2', 'Pending', 'PEND', 'grocery', NULL, 1, 1, 1)
                """.trimIndent(),
            )
            v9.execSQL(LOCAL_USER_9_INSERT.format("user-1", "alice", "alice@example.com"))
            v9.execSQL(
                """
                INSERT INTO sync_outbox(
                  op_id, entity_type, entity_id, op_type, payload_json,
                  base_row_version, created_at, status, error
                ) VALUES('op-1', 'party', 'party-1', 'UPSERT', '{"id":"party-1"}', 7, 100, 'PENDING', NULL)
                """.trimIndent(),
            )
        } finally {
            v9.close()
        }

        val migrated = migrationHelper.runMigrationsAndValidate(
            TEST_DB,
            11,
            true,
            ShoppiDatabaseFactory.MIGRATION_9_10,
            ShoppiDatabaseFactory.MIGRATION_10_11,
        )
        try {
            // Row preservation across both migrations.
            migrated.query(
                "SELECT id, name FROM companies ORDER BY id",
                arrayOf<Any?>(),
            ).use { cursor ->
                val rows = mutableListOf<Pair<String, String>>()
                while (cursor.moveToNext()) rows += cursor.getString(0) to cursor.getString(1)
                assertThat(rows).containsExactly("company-1" to "Acme", "company-2" to "Pending").inOrder()
            }
            migrated.query(
                "SELECT id FROM local_users",
                arrayOf<Any?>(),
            ).use { cursor ->
                val ids = mutableListOf<String>()
                while (cursor.moveToNext()) ids += cursor.getString(0)
                assertThat(ids).containsExactly("user-1")
            }

            // M22 change set: cloud_user_id column exists and is NULL for old rows.
            val userColumns = mutableMapOf<String, Triple<String, Boolean, String?>>()
            migrated.query("PRAGMA table_info(local_users)", arrayOf<Any?>()).use { cursor ->
                while (cursor.moveToNext()) {
                    userColumns[cursor.getString(1)] = Triple(
                        cursor.getString(2),
                        cursor.getInt(3) == 1,
                        if (cursor.isNull(4)) null else cursor.getString(4),
                    )
                }
            }
            assertThat(userColumns).containsEntry("cloud_user_id", Triple("TEXT", false, null))
            migrated.query("SELECT cloud_user_id FROM local_users", arrayOf<Any?>()).use { cursor ->
                while (cursor.moveToNext()) assertThat(cursor.isNull(0)).isTrue()
            }
            val userIndices = mutableSetOf<String>()
            migrated.query("PRAGMA index_list(local_users)", arrayOf<Any?>()).use { cursor ->
                while (cursor.moveToNext()) userIndices += cursor.getString(1)
            }
            assertThat(userIndices).contains("index_local_users_cloud_user_id")

            // C5 change set: marker only for the completed company, existing
            // markers preserved.
            migrated.query(
                "SELECT key FROM app_settings WHERE key LIKE 'presets_seeded:%' ORDER BY key",
                arrayOf<Any?>(),
            ).use { cursor ->
                val keys = mutableListOf<String>()
                while (cursor.moveToNext()) keys += cursor.getString(0)
                assertThat(keys).containsExactly("presets_seeded:company-1")
            }

            // M23 change set: outbox protocol columns/index + preserved row.
            val outboxColumns = mutableMapOf<String, Triple<String, Boolean, String?>>()
            migrated.query("PRAGMA table_info(sync_outbox)", arrayOf<Any?>()).use { cursor ->
                while (cursor.moveToNext()) {
                    outboxColumns[cursor.getString(1)] = Triple(
                        cursor.getString(2),
                        cursor.getInt(3) == 1,
                        if (cursor.isNull(4)) null else cursor.getString(4),
                    )
                }
            }
            assertThat(outboxColumns).containsEntry("company_id", Triple("TEXT", false, null))
            assertThat(outboxColumns).containsEntry("attempt_count", Triple("INTEGER", true, "0"))
            assertThat(outboxColumns).containsEntry("next_attempt_at", Triple("INTEGER", true, "0"))
            migrated.query(
                """
                SELECT op_id, status, error, company_id, attempt_count, next_attempt_at
                FROM sync_outbox
                """.trimIndent(),
                arrayOf<Any?>(),
            ).use { cursor ->
                assertThat(cursor.moveToFirst()).isTrue()
                assertThat(cursor.getString(0)).isEqualTo("op-1")
                assertThat(cursor.getString(1)).isEqualTo("PENDING")
                assertThat(cursor.isNull(2)).isTrue()
                assertThat(cursor.isNull(3)).isTrue()
                assertThat(cursor.getInt(4)).isEqualTo(0)
                assertThat(cursor.getLong(5)).isEqualTo(0L)
                assertThat(cursor.moveToNext()).isFalse()
            }
            val outboxIndices = mutableSetOf<String>()
            migrated.query("PRAGMA index_list(sync_outbox)", arrayOf<Any?>()).use { cursor ->
                while (cursor.moveToNext()) outboxIndices += cursor.getString(1)
            }
            assertThat(outboxIndices).contains("index_sync_outbox_status_created_at")
            assertThat(outboxIndices).contains("index_sync_outbox_status_next_attempt_at")
        } finally {
            migrated.close()
        }
    }

    private companion object {
        const val TEST_DB = "shoppi_migration_test.db"

        const val LOCAL_USER_9_INSERT = """
            INSERT INTO local_users(
              id, company_id, username, email, display_name, role,
              password_hash, password_salt, password_params,
              is_active, failed_attempts, created_at, updated_at, row_version
            ) VALUES('%s', 'company-1', '%s', '%s', 'User', 'admin',
              'hash', 'salt', 'params', 1, 0, 1, 1, 1)
        """

        const val LOCAL_USER_10_INSERT = """
            INSERT INTO local_users(
              id, company_id, username, email, display_name, role,
              password_hash, password_salt, password_params,
              is_active, failed_attempts, created_at, updated_at, row_version, cloud_user_id
            ) VALUES('%s', 'company-1', '%s', '%s', 'User', 'admin',
              'hash', 'salt', 'params', 1, 0, 1, 1, 1, %s)
        """

        val EXPECTED_TABLES = listOf(
            "app_settings",
            "categories",
            "companies",
            "company_custom_presets",
            "company_presets",
            "invoice_drafts",
            "invoice_lines",
            "invoice_serials",
            "invoices",
            "local_users",
            "number_sequences",
            "parties",
            "stock_items",
            "stock_movements",
            "sync_outbox",
            "sync_state",
        )

        val EXPECTED_TABLES_V9 = listOf(
            "app_settings",
            "categories",
            "companies",
            "company_custom_presets",
            "company_presets",
            "invoice_drafts",
            "invoice_lines",
            "invoice_serials",
            "invoices",
            "local_users",
            "notifications",
            "number_sequences",
            "parties",
            "purchase_order_items",
            "purchase_order_receipt_items",
            "purchase_order_receipts",
            "purchase_orders",
            "receipt_allocations",
            "receipts",
            "stock_items",
            "stock_movements",
            "sync_outbox",
            "sync_state",
            "vouchers",
        )
    }
}
