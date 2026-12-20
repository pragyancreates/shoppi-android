package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One company-scoped party: a customer or a supplier (web party_type
 * also carries bank|cash|tax, created by later voucher flows; M10
 * writes only customer|supplier). Money in paise, quantities in
 * milli-units. Sync columns follow CategoryEntity.
 *
 * nameKey is the writer-computed normalized name (trim + lowercase,
 * web lower(btrim(name)), computed by partyNameKey in :core:model);
 * phoneNormalized is the writer-computed last-10-digits-or-null
 * (web generated column equivalent, phoneNormalized). Internal
 * whitespace is preserved in both keys' inputs.
 *
 * The unique (company_id, party_type, name_key) index backs the
 * repository's live-row duplicate check. Tombstoning rewrites
 * nameKey to a unique deleted-row key (spec B7), so the index never
 * blocks reusing a deleted supplier's display name.
 *
 * currentBalancePaise is a schema-parity column (web current_balance):
 * written 0 at create and never read for debt; debt is always derived
 * (spec D3/Dv7). stock_items.supplier_id deliberately has no FK to
 * this table (spec D4); tenant safety is repository-enforced.
 */
@Entity(
    tableName = "parties",
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["id"],
            childColumns = ["company_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["company_id", "party_type", "name_key"], unique = true),
        Index(value = ["company_id", "party_type", "is_active"]),
        Index(value = ["company_id", "phone_normalized"]),
        Index(value = ["company_id", "tally_guid"]),
        Index(value = ["company_id", "name"]),
    ],
)
data class PartyEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "name_key")
    val nameKey: String,
    @ColumnInfo(name = "party_type")
    val partyType: String,
    @ColumnInfo(name = "parent_group")
    val parentGroup: String,
    @ColumnInfo(name = "balance_type")
    val balanceType: String,
    @ColumnInfo(name = "phone")
    val phone: String?,
    @ColumnInfo(name = "phone_normalized")
    val phoneNormalized: String?,
    @ColumnInfo(name = "email")
    val email: String?,
    @ColumnInfo(name = "address")
    val address: String?,
    @ColumnInfo(name = "city")
    val city: String?,
    @ColumnInfo(name = "state")
    val state: String?,
    @ColumnInfo(name = "state_code")
    val stateCode: String?,
    @ColumnInfo(name = "gstin")
    val gstin: String?,
    @ColumnInfo(name = "opening_balance_paise", defaultValue = "0")
    val openingBalancePaise: Long,
    @ColumnInfo(name = "opening_balance_date")
    val openingBalanceDate: String?,
    @ColumnInfo(name = "opening_balance_note")
    val openingBalanceNote: String?,
    @ColumnInfo(name = "current_balance_paise", defaultValue = "0")
    val currentBalancePaise: Long,
    @ColumnInfo(name = "contact_person")
    val contactPerson: String?,
    @ColumnInfo(name = "notes")
    val notes: String?,
    @ColumnInfo(name = "lead_time_days")
    val leadTimeDays: Int?,
    @ColumnInfo(name = "payment_terms")
    val paymentTerms: String?,
    @ColumnInfo(name = "min_order_qty_milli")
    val minOrderQtyMilli: Long?,
    @ColumnInfo(name = "is_active", defaultValue = "1")
    val isActive: Boolean,
    @ColumnInfo(name = "tally_guid")
    val tallyGuid: String?,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long?,
)
