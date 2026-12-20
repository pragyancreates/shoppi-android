package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey

/**
 * Local auto-invoice-number counter (spec sections 7.5, 8):
 * composite PK (company_id, prefix, date_yyyymmdd) where the date
 * segment comes from the saved invoice_date. Incremented inside
 * the save transaction; collision with manual numbers skips
 * forward. No sync columns and no outbox (CompanyPresetEntity
 * precedent): allocation conflicts on sync are an M23 tripwire.
 */
@Entity(
    tableName = "number_sequences",
    primaryKeys = ["company_id", "prefix", "date_yyyymmdd"],
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["id"],
            childColumns = ["company_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class NumberSequenceEntity(
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "prefix")
    val prefix: String,
    @ColumnInfo(name = "date_yyyymmdd")
    val dateYyyymmdd: String,
    @ColumnInfo(name = "last_sequence")
    val lastSequence: Int,
)
