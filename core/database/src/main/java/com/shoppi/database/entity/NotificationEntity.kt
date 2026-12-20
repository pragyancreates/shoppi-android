package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One company-scoped notification row (schema v9, spec section 6).
 * type / referenceType hold the web wire strings; navigation derives
 * from (reference_type, reference_id) so no link column exists.
 * userId is plain-TEXT provenance with no FK (performed_by precedent).
 * isRead is shared across the company's local users (spec Dv2).
 */
@Entity(
    tableName = "notifications",
    foreignKeys = [
        ForeignKey(
            entity = CompanyEntity::class,
            parentColumns = ["id"],
            childColumns = ["company_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["company_id", "is_read"]),
        Index(value = ["company_id", "type", "reference_id"]),
    ],
)
data class NotificationEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "company_id")
    val companyId: String,
    @ColumnInfo(name = "user_id")
    val userId: String,
    @ColumnInfo(name = "type")
    val type: String,
    @ColumnInfo(name = "title")
    val title: String,
    @ColumnInfo(name = "message")
    val message: String,
    @ColumnInfo(name = "is_read")
    val isRead: Boolean,
    @ColumnInfo(name = "reference_type")
    val referenceType: String,
    @ColumnInfo(name = "reference_id")
    val referenceId: String?,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
)
