package com.shoppi.data.ledger

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.party.PartyRepository
import com.shoppi.database.dao.InvoiceDao
import com.shoppi.database.dao.PartyDao
import com.shoppi.database.dao.ReceiptAllocationDao
import com.shoppi.database.dao.ReceiptDao
import com.shoppi.database.entity.PartyEntity
import com.shoppi.model.ledger.LedgerQuery
import com.shoppi.model.ledger.ledgerMatchesQuery
import com.shoppi.model.receipt.DebtKind
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Ledger list/header reads (M14 spec section 4, decisions Dv2-Dv4).
 *
 * Money predicates are copied exactly from the shipped paths so
 * ledger debt cannot drift from CustomerDebtSummary:
 * - invoiceDebt per party = party-linked, source='app', live rows,
 *   grand above paid (InvoiceDao.invoiceDebtPaise; Dv14 tally ruling).
 * - openingPaid per party = SUM of live opening allocations joined
 *   through receipts by party (ReceiptAllocationDao.openingPaidPaise).
 * - openingDue = max(openingBalance - openingPaid, 0);
 *   totalDebt = openingDue + invoiceDebt (PartyRepository derivation).
 *
 * Counts/totals are party-linked source='app' for invoices (Dv3);
 * receipts have no source column and all live receipts count.
 * Unlinked invoices (party_id IS NULL) never count: identity only.
 *
 * Read-only: every function here is a query over the injected DAOs.
 */
class LedgerRepository(
    private val partyDao: PartyDao,
    private val invoiceDao: InvoiceDao,
    private val receiptDao: ReceiptDao,
    private val receiptAllocationDao: ReceiptAllocationDao,
    private val partyRepository: PartyRepository,
) {

    /**
     * Candidate-set paging over the company's live customers
     * (PartyRepository.CustomerCandidatePagingSource precedent):
     * each load recomputes the full pipeline - live customers joined
     * with the three per-party aggregates and the stored opening
     * balance - filters via [ledgerMatchesQuery] (Long counts
     * converted to Int at this boundary), sorts name ascending
     * case-insensitively then partyId, and slices by offset key.
     * Storage exceptions surface as LoadResult.Error, never a
     * failure kind (customers paging precedent).
     */
    fun ledgerPagingSource(companyId: String, query: LedgerQuery): PagingSource<Int, LedgerListRow> =
        LedgerCandidatePagingSource {
            val parties = partyDao.getLiveByCompany(companyId, TYPE_CUSTOMER)
            val invoiceAggByParty = invoiceDao.ledgerAggByParty(companyId).associateBy { it.partyId }
            val receiptAggByParty = receiptDao.ledgerAggByParty(companyId).associateBy { it.partyId }
            val openingPaidByParty = receiptAllocationDao.openingPaidByParty(companyId)
                .associate { it.partyId to it.openingPaidPaise }
            parties.map { party ->
                val invoiceAgg = invoiceAggByParty[party.id]
                val receiptAgg = receiptAggByParty[party.id]
                LedgerListRow(
                    partyId = party.id,
                    name = party.name,
                    phone = party.phone,
                    salesCount = invoiceAgg?.salesCount ?: 0L,
                    salesTotalPaise = invoiceAgg?.salesTotalPaise ?: 0L,
                    receiptCount = receiptAgg?.receiptCount ?: 0L,
                    receiptTotalPaise = receiptAgg?.receiptTotalPaise ?: 0L,
                    totalDebtPaise = party.totalDebtPaise(
                        openingPaidPaise = openingPaidByParty[party.id] ?: 0L,
                        invoiceDebtPaise = invoiceAgg?.invoiceDebtPaise ?: 0L,
                    ),
                )
            }.filter { row ->
                ledgerMatchesQuery(
                    query = query,
                    name = row.name,
                    phone = row.phone,
                    salesCount = row.salesCount.toInt(),
                    receiptCount = row.receiptCount.toInt(),
                    totalDebtPaise = row.totalDebtPaise,
                )
            }.sortedWith(
                compareBy<LedgerListRow> { it.name.lowercase(Locale.ROOT) }.thenBy { it.partyId },
            )
        }

    /**
     * Live header totals over ALL live customers of the company
     * (spec Dv4): customer count, sum of per-party total debt, and
     * debtor count (totalDebt greater than 0). Recomputes on any
     * party/invoice/receipt write via the four observed flows;
     * distinctUntilChanged suppresses no-op re-emissions. The
     * receipt aggregates ride the combine so a receipt write
     * refreshes even before its opening allocations are read;
     * the debt numbers themselves come from the invoice aggregate
     * plus opening-paid sums above.
     */
    fun observeHeaderTotals(companyId: String): Flow<LedgerHeaderTotals> = combine(
        partyDao.observeLiveByCompany(companyId, TYPE_CUSTOMER),
        invoiceDao.observeLedgerAggByParty(companyId),
        receiptDao.observeLedgerAggByParty(companyId),
        receiptAllocationDao.observeOpeningPaidByParty(companyId),
    ) { parties, invoiceAggs, _, openingPaids ->
        val invoiceDebtByParty = invoiceAggs.associate { it.partyId to it.invoiceDebtPaise }
        val openingPaidByParty = openingPaids.associate { it.partyId to it.openingPaidPaise }
        val debts = parties.map { party ->
            party.totalDebtPaise(
                openingPaidPaise = openingPaidByParty[party.id] ?: 0L,
                invoiceDebtPaise = invoiceDebtByParty[party.id] ?: 0L,
            )
        }
        LedgerHeaderTotals(
            customerCount = parties.size,
            totalDebtPaise = debts.sum(),
            debtorCount = debts.count { it > 0L },
        )
    }.distinctUntilChanged()

    /**
     * Ledger detail (spec section 4/Dv2/Dv8): the summary is delegated
     * to [PartyRepository.customerById] — the single derivation truth —
     * so detail debt cannot drift from the Customers surface. Null iff
     * that summary is null. Verified against customerById
     * (PartyRepository.kt:565-568 over PartyDao.getById, which filters
     * deleted_at IS NULL): missing, tombstoned, non-customer and
     * wrong-company ids all read as absent there, so no extra guard
     * is needed (pinned in LedgerDetailHistoryTest). Open invoices
     * come from [InvoiceDao.listDueForParty] (party-linked, live,
     * source='app', grand above paid; date/invoice_no/id ascending),
     * due = grand - paid.
     */
    suspend fun ledgerDetail(companyId: String, partyId: String): LedgerDetail? {
        val summary = partyRepository.customerById(companyId, partyId) ?: return null
        val openInvoices = invoiceDao.listDueForParty(companyId, partyId).map { invoice ->
            LedgerOpenInvoice(
                invoiceId = invoice.id,
                invoiceNo = invoice.invoiceNo,
                dateIso = invoice.invoiceDate,
                grandTotalPaise = invoice.grandTotalPaise,
                paidPaise = invoice.amountPaidPaise,
                duePaise = invoice.grandTotalPaise - invoice.amountPaidPaise,
            )
        }
        return LedgerDetail(summary = summary, openInvoices = openInvoices)
    }

    /**
     * Merged Sale/Receipt history paging (spec Dv6/Dv7; web parity
     * buildLedgerHistoryRows, src/lib/ledger-filters.ts:166-219):
     * candidate merge of all party-linked invoices (all sources) and
     * party receipts with allocations, sorted date desc then id asc
     * (string compare), sliced by offset key. Imported sale rows
     * (source != 'app') carry paymentStatus null and duePaise 0 —
     * imported rows never borrow dues/status (web rule). Receipt
     * rows are imported=false pinned (no source column, B2);
     * allocation labels are "Opening balance" for opening rows and
     * the stored invoice-number snapshot otherwise, grouped by
     * receipt in rowid order. A missing/tombstoned/non-customer/
     * wrong-company party yields empty pages (pre-flight ruling).
     */
    fun historyPagingSource(companyId: String, partyId: String): PagingSource<Int, LedgerHistoryRow> =
        LedgerCandidatePagingSource {
            if (liveCustomer(companyId, partyId) == null) {
                emptyList()
            } else {
                val allocationsByReceiptId = receiptAllocationDao.listForParty(companyId, partyId)
                    .groupBy { it.receiptId }
                val saleRows = invoiceDao.listForPartyHistory(companyId, partyId).map { invoice ->
                    val imported = invoice.source != SOURCE_APP
                    LedgerSaleHistoryRow(
                        id = invoice.id,
                        dateIso = invoice.invoiceDate,
                        invoiceNo = invoice.invoiceNo,
                        grandTotalPaise = invoice.grandTotalPaise,
                        paymentStatus = if (imported) {
                            null
                        } else {
                            derivedStatus(invoice.amountPaidPaise, invoice.grandTotalPaise)
                        },
                        duePaise = if (imported) {
                            0L
                        } else {
                            invoice.grandTotalPaise - invoice.amountPaidPaise
                        },
                        imported = imported,
                    )
                }
                val receiptRows = receiptDao.listForParty(companyId, partyId).map { receipt ->
                    LedgerReceiptHistoryRow(
                        id = receipt.id,
                        dateIso = receipt.receiptDate,
                        receiptNo = receipt.receiptNo,
                        amountPaise = receipt.amountPaise,
                        paymentMode = receipt.paymentMode,
                        note = receipt.note,
                        allocations = allocationsByReceiptId[receipt.id].orEmpty().map { allocation ->
                            LedgerAllocationRef(
                                label = if (allocation.allocationType == ALLOCATION_OPENING) {
                                    OPENING_LABEL
                                } else {
                                    allocation.invoiceNo.orEmpty()
                                },
                                amountPaise = allocation.amountPaise,
                            )
                        },
                    )
                }
                (saleRows + receiptRows).sortedWith(
                    compareByDescending<LedgerHistoryRow> { it.dateIso }.thenBy { it.id },
                )
            }
        }

    /**
     * Statement source data (spec section 4/Dv9; web parity
     * loadCustomerDocuments, src/lib/customer-documents.ts:26-64):
     * null under the same conditions as [ledgerDetail] (the live-
     * customer guard mirrors customerById exactly; the delegated
     * summary is re-checked null for safety). Party fields come from
     * the stored party row; openingDue/openingDate/openingNote/
     * totalDebtPaise come from the delegated summary (authoritative
     * Dv9 input). Invoices are party-linked live source='app' rows
     * of every payment state incl. fully paid (the builder filters);
     * receipts are all live party receipts with allocations grouped
     * per receipt in rowid order, allocation_type mapped to
     * [DebtKind] (opening else invoice, ReceiptRepository precedent).
     */
    suspend fun statementData(companyId: String, partyId: String): StatementData? {
        val party = liveCustomer(companyId, partyId) ?: return null
        val summary = partyRepository.customerById(companyId, partyId) ?: return null
        val allocationsByReceiptId = receiptAllocationDao.listForParty(companyId, partyId)
            .groupBy { it.receiptId }
        val invoices = invoiceDao.listForPartyHistory(companyId, partyId)
            .filter { it.source == SOURCE_APP }
            .map { invoice ->
                StatementInvoiceSource(
                    id = invoice.id,
                    invoiceNo = invoice.invoiceNo,
                    dateIso = invoice.invoiceDate,
                    grandTotalPaise = invoice.grandTotalPaise,
                    paidPaise = invoice.amountPaidPaise,
                )
            }
        val receipts = receiptDao.listForParty(companyId, partyId).map { receipt ->
            StatementReceiptSource(
                id = receipt.id,
                receiptNo = receipt.receiptNo,
                dateIso = receipt.receiptDate,
                paymentMode = receipt.paymentMode,
                allocations = allocationsByReceiptId[receipt.id].orEmpty().map { allocation ->
                    StatementAllocationSource(
                        kind = if (allocation.allocationType == ALLOCATION_OPENING) {
                            DebtKind.OPENING
                        } else {
                            DebtKind.INVOICE
                        },
                        invoiceId = allocation.invoiceId,
                        invoiceNo = allocation.invoiceNo,
                        amountPaise = allocation.amountPaise,
                    )
                },
            )
        }
        return StatementData(
            partyId = party.id,
            name = party.name,
            phone = party.phone,
            email = party.email,
            address = party.address,
            city = party.city,
            state = party.state,
            stateCode = party.stateCode,
            gstin = party.gstin,
            openingDuePaise = summary.openingDuePaise,
            openingDateIso = summary.openingBalanceDate,
            openingNote = summary.openingBalanceNote,
            totalDebtPaise = summary.totalDebtPaise,
            invoices = invoices,
            receipts = receipts,
        )
    }

    /**
     * Live-customer guard mirroring PartyRepository.customerById
     * (PartyRepository.kt:565-568): PartyDao.getById is live-only
     * (deleted_at IS NULL), then company + customer-type takeIf.
     */
    private suspend fun liveCustomer(companyId: String, partyId: String): PartyEntity? =
        partyDao.getById(partyId)
            ?.takeIf { it.companyId == companyId && it.partyType == TYPE_CUSTOMER }

    /** Shipped InvoiceRepository derivation (InvoiceRepository.kt derivedStatus, InvoiceListRow status): paid-in-full PAID, part PARTIAL, else UNPAID. */
    private fun derivedStatus(amountPaidPaise: Long, grandTotalPaise: Long): PaymentStatus = when {
        amountPaidPaise >= grandTotalPaise -> PaymentStatus.PAID
        amountPaidPaise > 0L -> PaymentStatus.PARTIAL
        else -> PaymentStatus.UNPAID
    }

    /** PartyRepository debt derivation: openingDue = max(openingBalance - openingPaid, 0); total = openingDue + invoiceDebt. */
    private fun PartyEntity.totalDebtPaise(openingPaidPaise: Long, invoiceDebtPaise: Long): Long {
        val openingDuePaise = maxOf(openingBalancePaise - openingPaidPaise, 0L)
        return openingDuePaise + invoiceDebtPaise
    }

    private companion object {
        const val TYPE_CUSTOMER = "customer"
        const val SOURCE_APP = "app"
        const val ALLOCATION_OPENING = "opening"
        const val OPENING_LABEL = "Opening balance"
    }
}

/**
 * Candidate-set paging source: offset keys, full recompute per
 * load. Ledger-local copy of CustomerCandidatePagingSource's
 * arithmetic (prev/next key rules identical), generic over the
 * list and history row types.
 */
private class LedgerCandidatePagingSource<T : Any>(
    private val loadAll: suspend () -> List<T>,
) : PagingSource<Int, T>() {

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, T> {
        return try {
            val all = loadAll()
            val start = (params.key ?: 0).coerceIn(0, all.size)
            val end = minOf(start + params.loadSize, all.size)
            LoadResult.Page(
                data = all.subList(start, end),
                prevKey = if (start == 0) null else maxOf(0, start - params.loadSize),
                nextKey = if (end >= all.size) null else end,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }

    override fun getRefreshKey(state: PagingState<Int, T>): Int? =
        state.anchorPosition
}
