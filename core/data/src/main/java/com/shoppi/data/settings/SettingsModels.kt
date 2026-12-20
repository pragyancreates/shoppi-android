package com.shoppi.data.settings

import com.shoppi.database.entity.CategoryEntity

/**
 * Shop-owner details form input, mirroring the web shapes:
 * CompanyDetailsInput (src/lib/company-details.ts:29-41) plus the
 * settings-only CompanyBankInput fields (company-details.ts:50-55),
 * mapped onto the Android company columns. Web address maps to
 * addressLine1; the web single bankBranchIfsc field maps to the
 * pre-existing split Android columns bankBranch / bankIfsc.
 *
 * All text fields except name are nullable form values: null or blank
 * follows the web textOrNull / normalization rules on save (see
 * CompanySettingsRepository). invoicePrefix is nullable because a
 * null prefix means "omitted" and must not rewrite the stored value
 * (web: invoicePrefix !== undefined check).
 */
data class ShopOwnerInput(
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
    val invoicePrefix: String? = null,
    val bankName: String? = null,
    val bankAccountHolder: String? = null,
    val bankAccountNumber: String? = null,
    val bankBranch: String? = null,
    val bankIfsc: String? = null,
)

/**
 * Result of a settings save, following the existing :core:data sealed
 * result pattern (CreateAccountResult / UserMutationResult). On a
 * VALIDATION failure fieldErrors carries the web-shaped field-error
 * map from CompanyDetailsValidation (keys are ShopOwnerInput field
 * names, which coincide with the web CompanyDetailsField keys for every
 * validated field) and message is the first web error message,
 * mirroring saveCompanyDetails throwing
 * Object.values(validation.errors)[0].
 */
sealed interface SettingsResult {
    data class Success(val companyId: String) : SettingsResult

    data class Failure(
        val reason: SettingsFailure,
        val message: String,
        val fieldErrors: Map<String, String> = emptyMap(),
    ) : SettingsResult
}

enum class SettingsFailure { VALIDATION, NOT_FOUND, STORAGE }

/**
 * Global reorder defaults applied to new items, mirroring the web
 * settings fields (src/components/settings/ReorderDefaults.tsx):
 * Default Reorder Point, Default Lead Time (days), Safety Stock
 * Multiplier, and Default Order Quantity.
 *
 * DEVIATION from the Plan 06 brief field list
 * (leadTimeDays/safetyStockQty/reviewPeriodDays/minOrderQty): the web
 * has no safetyStockQty or reviewPeriodDays settings; its fields are
 * reorderPoint, leadTimeDays, safetyMultiplier, and orderQuantity.
 * Web parity is binding, so the web field names and semantics are kept.
 */
data class ReorderDefaults(
    val reorderPoint: Double,
    val leadTimeDays: Int,
    val safetyMultiplier: Double,
    val orderQuantity: Double,
) {
    companion object {
        /** Web FACTORY constants (ReorderDefaults.tsx:9, demo-store.ts:54). */
        val FACTORY = ReorderDefaults(
            reorderPoint = 10.0,
            leadTimeDays = 7,
            safetyMultiplier = 1.5,
            orderQuantity = 25.0,
        )
    }
}

/**
 * A live category with its item count, mirroring the web
 * CategoryManager row (name plus item badge). itemCount is a real DAO
 * count from M8 Task 3: non-tombstoned stock_items in the category, any
 * status (archived included) — see CategoryDao.observeItemCountsByCategory
 * for the web pin. There is no fake counting path.
 */
data class CategoryWithCount(
    val category: CategoryEntity,
    val itemCount: Int,
)

/**
 * Result of a category mutation, following the SettingsResult /
 * UserMutationResult pattern. Failure messages for validation and
 * duplicates are the web CategoryManager strings verbatim
 * ("Name is required", "Category already exists").
 */
sealed interface CategoryResult {
    data class Success(val categoryId: String) : CategoryResult

    data class Failure(
        val reason: CategoryFailure,
        val message: String,
    ) : CategoryResult
}

enum class CategoryFailure { VALIDATION, DUPLICATE_NAME, NOT_FOUND, PROTECTED, STORAGE }
