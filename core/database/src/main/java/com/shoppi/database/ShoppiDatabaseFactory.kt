package com.shoppi.database

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.shoppi.model.preset.PRESET_SEED_MARKER_PREFIX
import com.shoppi.model.preset.PRESET_SEED_MARKER_VALUE
import com.shoppi.model.preset.slugifyCategory
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

object ShoppiDatabaseFactory {

    /**
     * v1 -> v2 (M7 Plan 06): additive only. Creates the categories table
     * (plus its company_id index) exactly as Room generates it from
     * CategoryEntity; every v1 table and row is untouched. The create
     * statements below are copied verbatim from the committed v2 schema
     * asset (schemas/com.shoppi.database.ShoppiDatabase/2.json).
     * There is no destructive fallback anywhere: this explicit migration
     * is the only upgrade path.
     */
    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `categories` (`id` TEXT NOT NULL, `company_id` TEXT NOT NULL, `name` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `row_version` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_categories_company_id` ON `categories` (`company_id`)",
            )
        }
    }

    /**
     * v2 -> v3 (M8 Plan 07): additive only. Creates the four catalog
     * tables (stock_items, stock_movements, company_presets,
     * company_custom_presets) plus their indices exactly as Room
     * generates them from the v3 entities (create statements copied
     * verbatim from the committed v3 schema asset
     * schemas/com.shoppi.database.ShoppiDatabase/3.json, with the table
     * name substituted for ${TABLE_NAME}), adds the nullable
     * categories.slug column, and backfills it with slugifyCategory
     * (web useInventoryMutations.ts:299) for every existing category
     * row, tombstones included. There is deliberately no unique index
     * on (company_id, slug): punctuation-colliding names slugify
     * alike and tombstones retain slugs. No destructive fallback.
     */
    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `stock_items` (`id` TEXT NOT NULL, `company_id` TEXT NOT NULL, `sku` TEXT NOT NULL, `barcode` TEXT, `barcode_key` TEXT, `name` TEXT NOT NULL, `brand` TEXT, `model_no` TEXT, `category_id` TEXT NOT NULL, `source_name` TEXT NOT NULL, `hsn_sac` TEXT, `gst_rate_bp` INTEGER NOT NULL, `unit` TEXT NOT NULL, `current_stock_milli` INTEGER NOT NULL, `reorder_point_milli` INTEGER NOT NULL, `cost_price_paise` INTEGER NOT NULL, `selling_price_paise` INTEGER NOT NULL, `supplier_id` TEXT, `status` TEXT NOT NULL, `is_stock_tracked` INTEGER NOT NULL, `attributes_json` TEXT NOT NULL, `preset_key` TEXT, `model_no_not_applicable` INTEGER NOT NULL, `needs_review` INTEGER NOT NULL, `tally_guid` TEXT, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `row_version` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`category_id`) REFERENCES `categories`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_stock_items_company_id_sku` ON `stock_items` (`company_id`, `sku`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_stock_items_company_id_barcode_key` ON `stock_items` (`company_id`, `barcode_key`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_stock_items_company_id_category_id` ON `stock_items` (`company_id`, `category_id`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_stock_items_company_id_status` ON `stock_items` (`company_id`, `status`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_stock_items_company_id_tally_guid` ON `stock_items` (`company_id`, `tally_guid`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `stock_movements` (`id` TEXT NOT NULL, `company_id` TEXT NOT NULL, `item_id` TEXT, `movement_type` TEXT NOT NULL, `quantity_delta_milli` INTEGER NOT NULL, `reference_type` TEXT, `reference_id` TEXT, `reference_no` TEXT, `notes` TEXT, `performed_by` TEXT, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `row_version` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`item_id`) REFERENCES `stock_items`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_stock_movements_company_id_item_id_created_at` ON `stock_movements` (`company_id`, `item_id`, `created_at`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_stock_movements_company_id_reference_id` ON `stock_movements` (`company_id`, `reference_id`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `company_presets` (`company_id` TEXT NOT NULL, `preset_key` TEXT NOT NULL, `source` TEXT NOT NULL, `created_at` INTEGER NOT NULL, PRIMARY KEY(`company_id`, `preset_key`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `company_custom_presets` (`id` TEXT NOT NULL, `company_id` TEXT NOT NULL, `key` TEXT NOT NULL, `label` TEXT NOT NULL, `base_preset_key` TEXT, `fields_json` TEXT NOT NULL, `default_hsn` TEXT, `default_gst_percent` INTEGER NOT NULL, `default_unit` TEXT NOT NULL, `default_is_stock_tracked` INTEGER NOT NULL, `has_model_no` INTEGER NOT NULL, `category_id` TEXT NOT NULL, `is_active` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `row_version` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`category_id`) REFERENCES `categories`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_company_custom_presets_company_id_key` ON `company_custom_presets` (`company_id`, `key`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_company_custom_presets_company_id_is_active` ON `company_custom_presets` (`company_id`, `is_active`)",
            )
            db.execSQL("ALTER TABLE `categories` ADD COLUMN `slug` TEXT")

            // Backfill slugs for existing rows (all rows, tombstones
            // included). Rows are read fully before any UPDATE runs so
            // the cursor never iterates a table being written.
            val categoryNames = mutableListOf<Pair<String, String>>()
            db.query("SELECT `id`, `name` FROM `categories`").use { cursor ->
                while (cursor.moveToNext()) {
                    categoryNames.add(cursor.getString(0) to cursor.getString(1))
                }
            }
            val updateSlug = db.compileStatement(
                "UPDATE `categories` SET `slug` = ? WHERE `id` = ?",
            )
            for ((id, name) in categoryNames) {
                updateSlug.bindString(1, slugifyCategory(name))
                updateSlug.bindString(2, id)
                updateSlug.executeUpdateDelete()
                updateSlug.clearBindings()
            }
        }
    }

    /**
     * v3 -> v4 (M10): additive only. Creates the parties table plus
     * its indices exactly as Room generates them from PartyEntity
     * (create statements copied verbatim from the committed v4 schema
     * asset schemas/com.shoppi.database.ShoppiDatabase/4.json, with the
     * table name substituted for ${TABLE_NAME}). No stock_items rebuild:
     * supplier_id stays plain TEXT with no FK (spec D4). No destructive
     * fallback.
     */
    val MIGRATION_3_4: Migration = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `parties` (`id` TEXT NOT NULL, `company_id` TEXT NOT NULL, `name` TEXT NOT NULL, `name_key` TEXT NOT NULL, `party_type` TEXT NOT NULL, `parent_group` TEXT NOT NULL, `balance_type` TEXT NOT NULL, `phone` TEXT, `phone_normalized` TEXT, `email` TEXT, `address` TEXT, `city` TEXT, `state` TEXT, `state_code` TEXT, `gstin` TEXT, `opening_balance_paise` INTEGER NOT NULL DEFAULT 0, `opening_balance_date` TEXT, `opening_balance_note` TEXT, `current_balance_paise` INTEGER NOT NULL DEFAULT 0, `contact_person` TEXT, `notes` TEXT, `lead_time_days` INTEGER, `payment_terms` TEXT, `min_order_qty_milli` INTEGER, `is_active` INTEGER NOT NULL DEFAULT 1, `tally_guid` TEXT, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `row_version` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_parties_company_id_party_type_name_key` ON `parties` (`company_id`, `party_type`, `name_key`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_parties_company_id_party_type_is_active` ON `parties` (`company_id`, `party_type`, `is_active`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_parties_company_id_phone_normalized` ON `parties` (`company_id`, `phone_normalized`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_parties_company_id_tally_guid` ON `parties` (`company_id`, `tally_guid`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_parties_company_id_name` ON `parties` (`company_id`, `name`)",
            )
        }
    }

    /**
     * v4 -> v5 (M11): additive only. Creates the five invoice tables
     * (invoices, invoice_lines, invoice_serials, invoice_drafts,
     * number_sequences) plus their indices exactly as Room generates
     * them from the v5 entities (create statements copied verbatim
     * from the committed v5 schema asset
     * schemas/com.shoppi.database.ShoppiDatabase/5.json, with the
     * table name substituted for ${TABLE_NAME}). No CHECK
     * constraints (StockMovementEntity precedent): enum/range rules
     * are repository-owned so fresh-install and upgrade DDL match.
     * No destructive fallback.
     */
    val MIGRATION_4_5: Migration = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `invoices` (`id` TEXT NOT NULL, `company_id` TEXT NOT NULL, `invoice_no` TEXT NOT NULL, `invoice_date` TEXT NOT NULL, `buyer_name` TEXT NOT NULL, `buyer_name_key` TEXT NOT NULL, `buyer_contact` TEXT, `buyer_address` TEXT, `buyer_gstin` TEXT, `buyer_state` TEXT, `buyer_state_code` TEXT, `place_of_supply` TEXT, `place_of_supply_code` TEXT, `payment_terms` TEXT NOT NULL DEFAULT 'Cash / UPI', `taxable_subtotal_paise` INTEGER NOT NULL, `cgst_total_paise` INTEGER NOT NULL, `sgst_total_paise` INTEGER NOT NULL, `igst_total_paise` INTEGER NOT NULL, `grand_total_paise` INTEGER NOT NULL, `round_off_paise` INTEGER NOT NULL, `amount_paid_paise` INTEGER NOT NULL, `party_id` TEXT, `seller_name` TEXT NOT NULL, `seller_gstin` TEXT, `seller_address_line1` TEXT, `seller_address_line2` TEXT, `seller_city` TEXT, `seller_state` TEXT, `seller_state_code` TEXT, `seller_pincode` TEXT, `seller_phone` TEXT, `seller_email` TEXT, `seller_bank_name` TEXT, `seller_bank_account_holder` TEXT, `seller_bank_account_number` TEXT, `seller_bank_branch` TEXT, `seller_bank_ifsc` TEXT, `voucher_id` TEXT, `idempotency_key` TEXT NOT NULL, `payload_fingerprint` TEXT NOT NULL, `source` TEXT NOT NULL DEFAULT 'app', `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `row_version` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`party_id`) REFERENCES `parties`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_invoices_company_id_invoice_no` ON `invoices` (`company_id`, `invoice_no`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_invoices_company_id_idempotency_key` ON `invoices` (`company_id`, `idempotency_key`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_invoices_company_id_invoice_date_invoice_no` ON `invoices` (`company_id`, `invoice_date`, `invoice_no`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_invoices_company_id_party_id` ON `invoices` (`company_id`, `party_id`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_invoices_company_id_buyer_name_key_invoice_date` ON `invoices` (`company_id`, `buyer_name_key`, `invoice_date`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `invoice_lines` (`id` TEXT NOT NULL, `company_id` TEXT NOT NULL, `invoice_id` TEXT NOT NULL, `item_id` TEXT, `position` INTEGER NOT NULL, `description` TEXT NOT NULL, `model_no` TEXT, `hsn_sac` TEXT, `quantity_milli` INTEGER NOT NULL, `unit` TEXT NOT NULL DEFAULT 'Nos', `rate_inclusive_paise` INTEGER NOT NULL, `gst_rate_percent` INTEGER NOT NULL, `discount_bps` INTEGER NOT NULL, `taxable_amount_paise` INTEGER NOT NULL, `cgst_amount_paise` INTEGER NOT NULL, `sgst_amount_paise` INTEGER NOT NULL, `igst_amount_paise` INTEGER NOT NULL, `line_total_paise` INTEGER NOT NULL, `serial_no` TEXT NOT NULL DEFAULT '', `is_stock_tracked` INTEGER NOT NULL DEFAULT 0, `service_note` TEXT, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `row_version` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`invoice_id`) REFERENCES `invoices`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`item_id`) REFERENCES `stock_items`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_invoice_lines_invoice_id_position` ON `invoice_lines` (`invoice_id`, `position`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_invoice_lines_company_id_item_id` ON `invoice_lines` (`company_id`, `item_id`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `invoice_serials` (`id` TEXT NOT NULL, `company_id` TEXT NOT NULL, `invoice_id` TEXT NOT NULL, `invoice_line_id` TEXT NOT NULL, `serial_number` TEXT NOT NULL, `serial_normalized` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `row_version` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`invoice_id`) REFERENCES `invoices`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`invoice_line_id`) REFERENCES `invoice_lines`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_invoice_serials_invoice_line_id_serial_normalized` ON `invoice_serials` (`invoice_line_id`, `serial_normalized`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_invoice_serials_invoice_id` ON `invoice_serials` (`invoice_id`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_invoice_serials_company_id_serial_normalized` ON `invoice_serials` (`company_id`, `serial_normalized`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `invoice_drafts` (`id` TEXT NOT NULL, `company_id` TEXT NOT NULL, `payload_json` TEXT NOT NULL, `idempotency_key` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `row_version` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_invoice_drafts_company_id` ON `invoice_drafts` (`company_id`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `number_sequences` (`company_id` TEXT NOT NULL, `prefix` TEXT NOT NULL, `date_yyyymmdd` TEXT NOT NULL, `last_sequence` INTEGER NOT NULL, PRIMARY KEY(`company_id`, `prefix`, `date_yyyymmdd`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
        }
    }

    /**
     * v5 -> v6 (M13): additive only. Creates the two receipt tables
     * (receipts, receipt_allocations) plus their indices exactly as
     * Room generates them from the v6 entities (create statements
     * copied verbatim from the committed v6 schema asset
     * schemas/com.shoppi.database.ShoppiDatabase/6.json, with the
     * table name substituted for ${TABLE_NAME}). No CHECK
     * constraints (StockMovementEntity precedent): enum/range rules
     * are repository-owned so fresh-install and upgrade DDL match.
     * No destructive fallback.
     */
    val MIGRATION_5_6: Migration = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `receipts` (`id` TEXT NOT NULL, `company_id` TEXT NOT NULL, `receipt_no` TEXT NOT NULL, `receipt_date` TEXT NOT NULL, `party_id` TEXT NOT NULL, `party_name` TEXT NOT NULL, `party_phone` TEXT, `amount_paise` INTEGER NOT NULL, `payment_mode` TEXT NOT NULL, `note` TEXT, `idempotency_key` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `row_version` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`party_id`) REFERENCES `parties`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_receipts_company_id_receipt_no` ON `receipts` (`company_id`, `receipt_no`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_receipts_company_id_idempotency_key` ON `receipts` (`company_id`, `idempotency_key`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_receipts_company_id_party_id_receipt_date` ON `receipts` (`company_id`, `party_id`, `receipt_date`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `receipt_allocations` (`id` TEXT NOT NULL, `company_id` TEXT NOT NULL, `receipt_id` TEXT NOT NULL, `invoice_id` TEXT, `allocation_type` TEXT NOT NULL, `invoice_no` TEXT, `amount_paise` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `row_version` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`receipt_id`) REFERENCES `receipts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`invoice_id`) REFERENCES `invoices`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_receipt_allocations_company_id_receipt_id` ON `receipt_allocations` (`company_id`, `receipt_id`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_receipt_allocations_company_id_invoice_id` ON `receipt_allocations` (`company_id`, `invoice_id`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_receipt_allocations_company_id_allocation_type` ON `receipt_allocations` (`company_id`, `allocation_type`)",
            )
        }
    }

    /**
     * v6 -> v7 (M15): additive and data-free (spec Dv2). Creates the
     * vouchers table plus its three indices exactly as Room generates
     * them from VoucherEntity, and adds the nullable receipts.voucher_id
     * backlink. No rows are moved: the one-time startup backfill in
     * :core:data owns historical voucher creation and backlinks, so this
     * migration cannot fabricate or duplicate register rows. DDL copied
     * verbatim from the committed v7 schema asset
     * schemas/com.shoppi.database.ShoppiDatabase/7.json (table name
     * substituted). No destructive fallback.
     */
    val MIGRATION_6_7: Migration = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `vouchers` (`id` TEXT NOT NULL, `company_id` TEXT NOT NULL, `voucher_number` TEXT NOT NULL, `voucher_type` TEXT NOT NULL, `voucher_date` TEXT NOT NULL, `party_id` TEXT, `party_name` TEXT NOT NULL, `total_amount_paise` INTEGER NOT NULL, `narration` TEXT NOT NULL, `state_name` TEXT, `payment_mode` TEXT, `source` TEXT NOT NULL DEFAULT 'app', `tally_guid` TEXT, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `row_version` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`party_id`) REFERENCES `parties`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_vouchers_company_id_voucher_date` ON `vouchers` (`company_id`, `voucher_date`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_vouchers_company_id_party_id` ON `vouchers` (`company_id`, `party_id`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_vouchers_company_id_voucher_type_voucher_number` ON `vouchers` (`company_id`, `voucher_type`, `voucher_number`)",
            )
            db.execSQL("ALTER TABLE `receipts` ADD COLUMN `voucher_id` TEXT")
        }
    }

    /**
     * v7 -> v8 (M16): additive and data-free (spec Dv1). Creates the
     * four purchase-order tables (purchase_orders,
     * purchase_order_items, purchase_order_receipts,
     * purchase_order_receipt_items) plus their indices exactly as
     * Room generates them from the v8 entities (create statements
     * copied verbatim from the committed v8 schema asset
     * schemas/com.shoppi.database.ShoppiDatabase/8.json, with the
     * table name substituted for ${TABLE_NAME}). No rows are moved
     * or fabricated: there are no PO rows to move. `supplier_id`,
     * PO-line `item_id` and receipt-line `purchase_order_item_id`
     * stay plain TEXT with no FK (spec Dv1 composite-FK reason). No
     * CHECK constraints (StockMovementEntity precedent). No
     * destructive fallback.
     */
    val MIGRATION_7_8: Migration = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `purchase_orders` (`id` TEXT NOT NULL, `company_id` TEXT NOT NULL, `po_number` TEXT NOT NULL, `idempotency_key` TEXT, `supplier_id` TEXT NOT NULL, `supplier_name` TEXT NOT NULL, `status` TEXT NOT NULL, `expected_delivery_date` TEXT, `notes` TEXT, `total_cost_paise` INTEGER NOT NULL, `received_at` INTEGER, `cancelled_at` INTEGER, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `row_version` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_purchase_orders_company_id_po_number` ON `purchase_orders` (`company_id`, `po_number`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_purchase_orders_company_id_idempotency_key` ON `purchase_orders` (`company_id`, `idempotency_key`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_purchase_orders_company_id_created_at` ON `purchase_orders` (`company_id`, `created_at`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_purchase_orders_company_id_status` ON `purchase_orders` (`company_id`, `status`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_purchase_orders_company_id_supplier_id` ON `purchase_orders` (`company_id`, `supplier_id`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `purchase_order_items` (`id` TEXT NOT NULL, `company_id` TEXT NOT NULL, `purchase_order_id` TEXT NOT NULL, `item_id` TEXT, `item_name` TEXT NOT NULL, `sku` TEXT, `model_no` TEXT, `quantity_ordered_milli` INTEGER NOT NULL, `quantity_received_milli` INTEGER NOT NULL, `unit_cost_paise` INTEGER NOT NULL, `line_total_paise` INTEGER NOT NULL, `removed_at` INTEGER, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `row_version` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`purchase_order_id`) REFERENCES `purchase_orders`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_purchase_order_items_purchase_order_id` ON `purchase_order_items` (`purchase_order_id`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `purchase_order_receipts` (`id` TEXT NOT NULL, `company_id` TEXT NOT NULL, `purchase_order_id` TEXT NOT NULL, `receipt_number` INTEGER NOT NULL, `voucher_id` TEXT, `idempotency_key` TEXT, `total_amount_paise` INTEGER NOT NULL, `notes` TEXT, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `row_version` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`purchase_order_id`) REFERENCES `purchase_orders`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`voucher_id`) REFERENCES `vouchers`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL )",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_purchase_order_receipts_purchase_order_id_receipt_number` ON `purchase_order_receipts` (`purchase_order_id`, `receipt_number`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_purchase_order_receipts_company_id_idempotency_key` ON `purchase_order_receipts` (`company_id`, `idempotency_key`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_purchase_order_receipts_company_id_purchase_order_id` ON `purchase_order_receipts` (`company_id`, `purchase_order_id`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `purchase_order_receipt_items` (`id` TEXT NOT NULL, `company_id` TEXT NOT NULL, `receipt_id` TEXT NOT NULL, `purchase_order_item_id` TEXT NOT NULL, `quantity_milli` INTEGER NOT NULL, `unit_cost_paise` INTEGER NOT NULL, `line_total_paise` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `row_version` INTEGER NOT NULL, `deleted_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , FOREIGN KEY(`receipt_id`) REFERENCES `purchase_order_receipts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_purchase_order_receipt_items_receipt_id` ON `purchase_order_receipt_items` (`receipt_id`)",
            )
        }
    }

    /**
     * v8 -> v9 (M18): additive only. Creates the notifications table
     * plus its two indices exactly as Room generates them from
     * NotificationEntity (create statements copied from the committed
     * v9 schema asset schemas/com.shoppi.database.ShoppiDatabase/9.json,
     * with the table name substituted for the placeholder). No rows
     * are fabricated: the first generator run on dashboard load seeds
     * alerts. user_id stays plain TEXT with no FK (provenance only).
     * No destructive fallback.
     */
    val MIGRATION_8_9: Migration = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `notifications` (`id` TEXT NOT NULL, `company_id` TEXT NOT NULL, `user_id` TEXT NOT NULL, `type` TEXT NOT NULL, `title` TEXT NOT NULL, `message` TEXT NOT NULL, `is_read` INTEGER NOT NULL, `reference_type` TEXT NOT NULL, `reference_id` TEXT, `created_at` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`company_id`) REFERENCES `companies`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_notifications_company_id_is_read` ON `notifications` (`company_id`, `is_read`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_notifications_company_id_type_reference_id` ON `notifications` (`company_id`, `type`, `reference_id`)",
            )
        }
    }

    /**
     * v9 -> v10 (merged: M22 spec §6.7 + audit C5): additive/data-only, no
     * row rewrites beyond the preset-seeding marker backfill.
     *
     * Schema DDL (M22): adds the nullable `local_users.cloud_user_id` column
     * and its UNIQUE index. No backfill: every pre-existing local user stays
     * NULL, and SQLite permits multiple NULLs in a UNIQUE index so
     * locally-created users coexist with imported cloud-mapped users. DDL
     * matches the merged v10 schema asset
     * (`schemas/com.shoppi.database.ShoppiDatabase/10.json`).
     *
     * Data (C5): backfills the one-time preset seeding marker for every
     * company that already completed onboarding, so those companies keep
     * their current enabled-preset set (including "all disabled") instead of
     * being re-seeded on the next dashboard, catalog or settings entry.
     * Companies still in onboarding get no marker: their finish path seeds
     * Uncategorized + defaults and writes it. INSERT OR IGNORE makes this
     * safe to retry and preserves any marker a newer build already wrote.
     * The key prefix and value come from :core:model's shared contract.
     *
     * No destructive fallback.
     */
    val MIGRATION_9_10: Migration = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `local_users` ADD COLUMN `cloud_user_id` TEXT")
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_local_users_cloud_user_id` ON `local_users` (`cloud_user_id`)",
            )
            db.execSQL(
                "INSERT OR IGNORE INTO `app_settings` (`key`, `value`, `updated_at`) " +
                    "SELECT '${PRESET_SEED_MARKER_PREFIX}' || `id`, " +
                    "'${PRESET_SEED_MARKER_VALUE}', strftime('%s','now')*1000 " +
                    "FROM `companies` WHERE `onboarding_completed_at` IS NOT NULL",
            )
        }
    }

    /**
     * v10 -> v11 (M23, spec §6.2): additive and data-free. Adds the outbox
     * protocol columns - nullable company_id (NULL pre-link), attempt_count
     * and next_attempt_at (both default 0 so pre-existing PENDING rows are
     * immediately due), plus the (status, next_attempt_at) index. Existing
     * rows are untouched. DDL matches the committed v11 schema asset
     * (schemas/com.shoppi.database.ShoppiDatabase/11.json); the merged
     * 10.json is the M22 v10 shape (master's C5 v10 was data-only and the
     * sync_outbox shape is unchanged across both v10s). No destructive
     * fallback.
     */
    val MIGRATION_10_11: Migration = object : Migration(10, 11) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE sync_outbox ADD COLUMN company_id TEXT")
            db.execSQL("ALTER TABLE sync_outbox ADD COLUMN attempt_count INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE sync_outbox ADD COLUMN next_attempt_at INTEGER NOT NULL DEFAULT 0")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS index_sync_outbox_status_next_attempt_at " +
                    "ON sync_outbox (status, next_attempt_at)",
            )
        }
    }

    fun create(context: Context, key: ByteArray, name: String = "shoppi.db"): ShoppiDatabase {
        System.loadLibrary("sqlcipher")
        return Room.databaseBuilder(context.applicationContext, ShoppiDatabase::class.java, name)
            .openHelperFactory(SupportOpenHelperFactory(key))
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
    }
}
