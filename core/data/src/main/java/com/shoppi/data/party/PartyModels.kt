package com.shoppi.data.party

import com.shoppi.model.Quantity

/**
 * Customer create/edit form input. All fields are form-carried
 * strings; the repository trims them and stores blank optionals as
 * null (name excepted: blank is a validation error). Mirrors the web
 * buyer/supplier form grammar borrowed for the standalone M10
 * customer form (spec section 8-Dv1); creation on web happens inside
 * invoice save, and M11 reuses this API for that surface.
 */
data class CustomerInput(
    val name: String,
    val phone: String = "",
    val email: String = "",
    val address: String = "",
    val city: String = "",
    val state: String = "",
    val stateCode: String = "",
    val gstin: String = "",
)

/**
 * Supplier create/edit form input, mirroring SupplierFormValues in
 * web src/lib/supplier-write.ts and its zod schema in
 * src/components/suppliers/SupplierFormSheet.tsx. The repository
 * trims all text, stores empty optionals as null, and derives
 * state_code per spec B5. isActive is deliberately absent: create
 * starts active and activation flips go through
 * PartyRepository.setSupplierActive.
 */
data class SupplierInput(
    val name: String,
    val contactName: String = "",
    val email: String = "",
    val phone: String = "",
    val address: String = "",
    val city: String = "",
    val state: String = "",
    val stateCode: String = "",
    val gstin: String = "",
    val paymentTerms: String = "",
    val notes: String = "",
    val leadTimeDays: Int? = null,
    val minOrderQty: Quantity? = null,
)

/**
 * Result of a party mutation, following CategoryResult/ItemResult
 * with a fieldErrors map like SettingsResult/ItemResult. Validation
 * messages are the web strings verbatim (SupplierFormSheet.tsx zod
 * schema; supplier-write.ts null handling). There is deliberately
 * no STORAGE kind: storage exceptions propagate after the
 * transaction rolls back (the brief's failure enum is exact).
 */
sealed interface PartyResult {
    data class Success(val partyId: String) : PartyResult

    data class Failure(
        val reason: PartyFailure,
        val message: String,
        val fieldErrors: Map<String, String> = emptyMap(),
    ) : PartyResult
}

enum class PartyFailure { PERMISSION_DENIED, NOT_FOUND, VALIDATION, DUPLICATE_NAME, HAS_HISTORY }

/**
 * Derived customer debt row (spec D3), mirroring the web
 * customer_ledger_summary derivation (migration 00030 view; mapped
 * in web src/lib/customer-ledger.ts mapSummary): opening_due is the
 * unpaid part of the gross opening balance and total_debt adds
 * invoice debt. Money is paise Long. current_balance_paise is
 * never read here (web dead column for customers; spec Dv7).
 *
 * spendPaise/orderCount (M11, spec section 11) aggregate the
 * shared spend predicate: party-linked invoices plus unlinked
 * invoices whose buyer_name_key matches this customer's name_key.
 * Web mig 00056 groups spend purely by lower(btrim(buyer_name))
 * regardless of party_id; the divergence is deliberate (see
 * [PartyRepository]) and pinned in PartyInvoiceDebtTest.
 */
data class CustomerDebtSummary(
    val partyId: String,
    val name: String,
    val phone: String?,
    val email: String?,
    val address: String?,
    val city: String?,
    val state: String?,
    val stateCode: String?,
    val gstin: String?,
    val openingBalancePaise: Long,
    val openingPaidPaise: Long,
    val openingDuePaise: Long,
    val invoiceDebtPaise: Long,
    val totalDebtPaise: Long,
    val openingBalanceDate: String?,
    val openingBalanceNote: String?,
    val isActive: Boolean,
    /** Lifetime spend (sum of grand totals) under the spec section 11 predicate; 0 for pre-M11 constructions. */
    val spendPaise: Long = 0,
    /** Lifetime invoice count under the same predicate. */
    val orderCount: Int = 0,
)

/**
 * Supplier directory/detail row: the stored supplier fields plus
 * itemCount, the live any-status linked-item count (web
 * useCompanyItems universe, spec section 3).
 */
data class SupplierListItem(
    val partyId: String,
    val name: String,
    val contactPerson: String?,
    val email: String?,
    val phone: String?,
    val address: String?,
    val city: String?,
    val state: String?,
    val stateCode: String?,
    val gstin: String?,
    val paymentTerms: String?,
    val leadTimeDays: Int?,
    val minOrderQtyMilli: Long?,
    val notes: String?,
    val isActive: Boolean,
    val itemCount: Int,
)

/**
 * Customer directory sorts (spec section 4): Name and Balance
 * (derived total debt), plus Spend (grand-total sum) and Orders
 * (invoice count) since M11 (spec section 11; web
 * app.customers.tsx sort keys totalPurchasedAmount /
 * totalPurchasesCount).
 */
enum class CustomerSort { NAME, BALANCE, SPEND, ORDERS }

/**
 * One directory row: the debt summary plus the rankCustomers
 * similar-match flag (web "Similar" badge, app.customers.tsx).
 * Similar is always false outside search ranking.
 */
data class CustomerDirectoryRow(
    val summary: CustomerDebtSummary,
    val similar: Boolean,
)
