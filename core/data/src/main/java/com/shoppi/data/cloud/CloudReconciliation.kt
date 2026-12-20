package com.shoppi.data.cloud

import com.shoppi.model.Money
import kotlinx.serialization.json.JsonElement

/**
 * Pre-commit reconciliation totals derived purely from the downloaded DTOs
 * (spec §6.6 rule 2). Task 5 re-derives the same numbers from the inserted Room
 * rows and aborts on any mismatch; no row PII ever reaches an error.
 */
data class CloudDerivations(
    val invoiceCount: Int,
    val invoiceGrandTotalPaise: Long,
    val stockSumMilli: Long,
    val derivedDebtPaise: Long,
)

object CloudReconciliation {

    /**
     * Debt mirrors the shipped local reads exactly:
     * - invoiceDebt per party = party-linked, `source='app'`, grand above paid
     *   (`InvoiceDao.invoiceDebtPaise:115-123`, `ledgerAggByParty:277-287`; Dv14).
     * - openingPaid per party = opening allocations joined through receipts by
     *   party (`ReceiptAllocationDao.openingPaidByParty:116-127`). Only app-receipt
     *   vouchers (C4 predicate, web `receipt-model.ts:40-44`) are synthesized into
     *   local receipts/allocations, so only their allocations offset opening debt.
     * - openingDue = max(openingBalance - openingPaid, 0), total = openingDue +
     *   invoiceDebt (`PartyEntity.totalDebtPaise` via `LedgerRepository:306-309`),
     *   summed over live **customers** (`:113`, `:119-122`). Unlinked invoices and
     *   tally-source invoices never contribute (Dv3/Dv14).
     */
    fun deriveFromDownload(download: CloudDownload): CloudDerivations {
        var invoiceGrandTotalPaise = 0L
        for (d in download.invoices) {
            invoiceGrandTotalPaise += moneyPaise(d.grandTotal, ENTITY_INVOICES, d.id)
        }

        // Gate fix: use the mapper's signed parser so oversold (negative)
        // items contribute to the stock sum instead of aborting reconciliation.
        var stockSumMilli = 0L
        for (d in download.items) {
            val value = d.currentStock ?: continue
            stockSumMilli += CloudImportMapper.signedQuantity(value, ENTITY_ITEMS, d.id)
        }

        val customerIds = download.parties
            .filter { it.partyType == TYPE_CUSTOMER }
            .map { it.id }
            .toSet()
        val appReceiptVoucherIds = download.vouchers
            .filter { isAppReceipt(it) }
            .map { it.id }
            .toSet()
        val voucherPartyById = download.vouchers.associate { it.id to it.partyId }

        val openingPaidByParty = HashMap<String, Long>()
        for (a in download.allocations) {
            if (a.allocationType != ALLOCATION_OPENING) continue
            if (a.receiptVoucherId !in appReceiptVoucherIds) continue
            val partyId = voucherPartyById[a.receiptVoucherId]
            if (partyId == null || partyId !in customerIds) continue
            openingPaidByParty[partyId] =
                (openingPaidByParty[partyId] ?: 0L) + moneyPaise(a.amount, ENTITY_ALLOCATIONS, a.id)
        }

        val invoiceDebtByParty = HashMap<String, Long>()
        for (d in download.invoices) {
            val partyId = d.partyId
            if (partyId == null || partyId !in customerIds) continue
            if ((d.source ?: SOURCE_APP) != SOURCE_APP) continue
            val grand = moneyPaise(d.grandTotal, ENTITY_INVOICES, d.id)
            val paid = moneyPaise(d.amountPaid, ENTITY_INVOICES, d.id)
            val due = grand - paid
            if (due > 0L) invoiceDebtByParty[partyId] = (invoiceDebtByParty[partyId] ?: 0L) + due
        }

        var derivedDebtPaise = 0L
        for (p in download.parties) {
            if (p.partyType != TYPE_CUSTOMER) continue
            val openingBalance = moneyPaise(p.openingBalance, ENTITY_PARTIES, p.id)
            val openingDue = maxOf(openingBalance - (openingPaidByParty[p.id] ?: 0L), 0L)
            derivedDebtPaise += openingDue + (invoiceDebtByParty[p.id] ?: 0L)
        }

        return CloudDerivations(
            invoiceCount = download.invoices.size,
            invoiceGrandTotalPaise = invoiceGrandTotalPaise,
            stockSumMilli = stockSumMilli,
            derivedDebtPaise = derivedDebtPaise,
        )
    }

    internal fun moneyPaise(
        value: String?,
        entityKind: String,
        cloudId: String,
        fallback: Long = 0L,
    ): Long {
        if (value == null) return fallback
        return try {
            Money.fromRupees(value).paise
        } catch (_: Exception) {
            throw ImportMappingException(entityKind, cloudId)
        }
    }

    /** Web runtime predicate (C4): type + `raw_payload.source`, never the voucher `source` column. */
    internal fun isAppReceipt(voucher: CloudVoucherDto): Boolean =
        voucher.voucherType == VOUCHER_TYPE_RECEIPT && rawPayloadSource(voucher.rawPayload) == "app"

    internal fun rawPayloadSource(payload: JsonElement?): String? = payloadString(payload, KEY_SOURCE)

    private const val ENTITY_INVOICES = "invoices"
    private const val ENTITY_ITEMS = "stock_items"
    private const val ENTITY_PARTIES = "parties"
    private const val ENTITY_ALLOCATIONS = "receipt_allocations"
    private const val TYPE_CUSTOMER = "customer"
    private const val SOURCE_APP = "app"
    private const val ALLOCATION_OPENING = "opening"
    private const val VOUCHER_TYPE_RECEIPT = "Receipt"
    private const val KEY_SOURCE = "source"
}
