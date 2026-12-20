package com.shoppi.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "companies")
data class CompanyEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "gstin")
    val gstin: String?,
    @ColumnInfo(name = "phone")
    val phone: String?,
    @ColumnInfo(name = "email")
    val email: String?,
    @ColumnInfo(name = "address_line_1")
    val addressLine1: String?,
    @ColumnInfo(name = "address_line_2")
    val addressLine2: String?,
    @ColumnInfo(name = "city")
    val city: String?,
    @ColumnInfo(name = "state")
    val state: String?,
    @ColumnInfo(name = "state_code")
    val stateCode: String?,
    @ColumnInfo(name = "pincode")
    val pincode: String?,
    @ColumnInfo(name = "invoice_prefix")
    val invoicePrefix: String,
    @ColumnInfo(name = "bank_name")
    val bankName: String?,
    @ColumnInfo(name = "bank_account_holder")
    val bankAccountHolder: String?,
    @ColumnInfo(name = "bank_account_number")
    val bankAccountNumber: String?,
    @ColumnInfo(name = "bank_branch")
    val bankBranch: String?,
    @ColumnInfo(name = "bank_ifsc")
    val bankIfsc: String?,
    @ColumnInfo(name = "shop_type")
    val shopType: String?,
    @ColumnInfo(name = "onboarding_completed_at")
    val onboardingCompletedAt: Long?,
    @ColumnInfo(name = "cloud_company_id")
    val cloudCompanyId: String?,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
    @ColumnInfo(name = "row_version")
    val rowVersion: Long,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long?,
)
