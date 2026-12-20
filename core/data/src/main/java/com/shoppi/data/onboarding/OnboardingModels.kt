package com.shoppi.data.onboarding

import com.shoppi.data.account.CreateAccountFailure
import com.shoppi.model.gst.ShopType

/**
 * In-progress onboarding details, persisted as a restorable draft
 * before the admin password exists. Deliberately carries no password
 * fields: the password is supplied only at finish time and is never
 * stored in the draft.
 */
data class OnboardingDraft(
    val companyName: String,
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
    val shopType: ShopType,
    val adminDisplayName: String,
    val adminUsername: String,
    val adminEmail: String,
)

sealed interface FinishOnboardingResult {
    data class Success(val companyId: String, val userId: String) : FinishOnboardingResult

    data class Failure(val reason: CreateAccountFailure, val message: String) : FinishOnboardingResult
}
