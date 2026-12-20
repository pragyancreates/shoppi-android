package com.shoppi.data.account

data class CompanyDraft(
    val name: String,
    val gstin: String? = null,
    val phone: String? = null,
    val email: String? = null,
    val addressLine1: String? = null,
    val addressLine2: String? = null,
    val city: String? = null,
    val state: String? = null,
    val stateCode: String? = null,
    val pincode: String? = null,
    val invoicePrefix: String,
    val shopType: String? = null,
)

data class AdminDraft(val displayName: String, val username: String, val email: String)

sealed interface CreateAccountResult {
    data class Success(val userId: String) : CreateAccountResult

    data class Failure(val reason: CreateAccountFailure, val message: String) : CreateAccountResult
}

enum class CreateAccountFailure { DUPLICATE_USERNAME, DUPLICATE_EMAIL, STORAGE }
