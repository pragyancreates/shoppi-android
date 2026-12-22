package com.shoppi.data.party

import com.shoppi.data.clock.Clock
import com.shoppi.data.db.SoftDelete
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.database.dao.InvoiceDao
import com.shoppi.database.dao.PartyDao
import com.shoppi.database.dao.ReceiptAllocationDao
import com.shoppi.database.dao.StockItemDao
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.model.Money
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.gst.IndianStates
import com.shoppi.model.party.SupplierLookupEntry
import com.shoppi.model.party.normalizePartyName
import com.shoppi.model.party.partyNameKey
import com.shoppi.model.party.phoneNormalized
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.shoppi.model.search.CustomerMatchKind
import com.shoppi.model.search.SearchableCustomer
import com.shoppi.model.search.rankCustomers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.DateTimeException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID

/**
 * Party writes for one company, mirroring the web single parties
 * table and its supplier write path:
 * - src/lib/supplier-write.ts: buildSupplierInsert defaults
 *   (Sundry Creditors/Cr/0), trimmed-or-null optional text, and
 *   supplierDeleteDecision's blocked message.
 * - src/components/suppliers/SupplierFormSheet.tsx: zod validation
 *   messages ("Name is required", "Invalid email",
 *   "Must be 0 or more", "Must be 365 or less") and the
 *   codeForState(state) ?? existing state_code derivation, extended
 *   by spec B5 so a blank state stores a null code.
 * - src/lib/supplier-references.ts: purchase-history counting is
 *   by party_id over Purchase/Payment/Debit Note vouchers, then by
 *   normalized party_name over the same type set (no party_id
 *   predicate) when the id count is zero - the imported-row
 *   fallback. Both reads run in deleteSupplier's transaction
 *   (M15 Dv4, web countVouchersByPartyId / countVouchersByPartyName).
 *
 * Every write checks permission first, then runs one transaction:
 * company exists, scoped party re-read (updates/deletes), validation,
 * duplicate live-name check excluding self (name_key equality within
 * company+type, web lower(btrim(name))), write, and in-tx outbox
 * row(s): party payloads use snake_case web column names, stock_item
 * payloads mirror CategoryRepository's existing stock_item shape.
 * A party of another type/company, a tombstone, or a missing company
 * resolves NOT_FOUND without leaking existence beyond that kind.
 * Storage exceptions propagate after the transaction rolls back.
 *
 * The injected partyDao/stockItemDao/invoiceDao/receiptAllocationDao
 * serve the non-transactional reads below; writes use the
 * transaction-bound DAOs from the tx block, following
 * ItemRepository/CategoryRepository.
 */
class PartyRepository(
    private val transactionRunner: TransactionRunner,
    private val partyDao: PartyDao,
    private val stockItemDao: StockItemDao,
    private val invoiceDao: InvoiceDao,
    private val receiptAllocationDao: ReceiptAllocationDao,
    private val outboxWriter: OutboxWriter,
    private val clock: Clock,
    private val softDelete: SoftDelete,
    private val permissionAllows: (Role, Permission) -> Boolean = RolePermissions::allows,
    /** Dispatcher for grouped-summary query orchestration + merge loops (Step 10: never on the collector/search thread). */
    private val mergeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

    suspend fun createCustomer(companyId: String, role: Role, input: CustomerInput): PartyResult {
        if (!permissionAllows(role, Permission.CUSTOMERS)) {
            return PartyResult.Failure(PartyFailure.PERMISSION_DENIED, CUSTOMER_PERMISSION_MESSAGE)
        }
        return transactionRunner.inTransaction { db ->
            db.companyDao().getById(companyId)
                ?: return@inTransaction PartyResult.Failure(
                    PartyFailure.NOT_FOUND,
                    COMPANY_NOT_FOUND_MESSAGE,
                )
            val errors = validateCustomer(input)
            if (errors.isNotEmpty()) {
                return@inTransaction PartyResult.Failure(
                    PartyFailure.VALIDATION,
                    errors.values.first(),
                    errors.toMap(),
                )
            }
            val partyDaoTx = db.partyDao()
            val nameKey = partyNameKey(input.name.trim())
            if (partyDaoTx.getLiveByNameKey(companyId, TYPE_CUSTOMER, nameKey) != null) {
                return@inTransaction PartyResult.Failure(
                    PartyFailure.DUPLICATE_NAME,
                    CUSTOMER_DUPLICATE_MESSAGE,
                )
            }
            val party = insertCustomerInTx(partyDaoTx, outboxWriter, clock, companyId, input)
            PartyResult.Success(party.id)
        }
    }

    suspend fun updateCustomer(
        companyId: String,
        role: Role,
        partyId: String,
        input: CustomerInput,
    ): PartyResult {
        if (!permissionAllows(role, Permission.CUSTOMERS)) {
            return PartyResult.Failure(PartyFailure.PERMISSION_DENIED, CUSTOMER_PERMISSION_MESSAGE)
        }
        return transactionRunner.inTransaction { db ->
            db.companyDao().getById(companyId)
                ?: return@inTransaction PartyResult.Failure(
                    PartyFailure.NOT_FOUND,
                    COMPANY_NOT_FOUND_MESSAGE,
                )
            val partyDaoTx = db.partyDao()
            val existing = partyDaoTx.getById(partyId)
                ?.takeIf { it.companyId == companyId && it.partyType == TYPE_CUSTOMER }
                ?: return@inTransaction PartyResult.Failure(
                    PartyFailure.NOT_FOUND,
                    CUSTOMER_NOT_FOUND_MESSAGE,
                )
            val errors = validateCustomer(input)
            if (errors.isNotEmpty()) {
                return@inTransaction PartyResult.Failure(
                    PartyFailure.VALIDATION,
                    errors.values.first(),
                    errors.toMap(),
                )
            }
            val name = input.name.trim()
            val nameKey = partyNameKey(name)
            val duplicate = partyDaoTx.getLiveByNameKey(companyId, TYPE_CUSTOMER, nameKey)
            if (duplicate != null && duplicate.id != existing.id) {
                return@inTransaction PartyResult.Failure(
                    PartyFailure.DUPLICATE_NAME,
                    CUSTOMER_DUPLICATE_MESSAGE,
                )
            }
            val phone = trimmedOrNull(input.phone)
            val (state, stateCode) = resolveState(input.state, input.stateCode)
            // Contact fields only: the opening trio, parent group,
            // balance type, and current_balance stay untouched (only
            // the M10 opening-debt writer may change the trio).
            val updated = existing.copy(
                name = name,
                nameKey = nameKey,
                phone = phone,
                phoneNormalized = phoneNormalized(phone),
                email = trimmedOrNull(input.email),
                address = trimmedOrNull(input.address),
                city = trimmedOrNull(input.city),
                state = state,
                stateCode = stateCode,
                gstin = trimmedOrNull(input.gstin),
                updatedAt = clock.nowMillis(),
                rowVersion = existing.rowVersion + 1,
            )
            partyDaoTx.update(updated)
            outboxWriter.record(
                entityType = ENTITY_TYPE,
                entityId = updated.id,
                opType = OP_UPSERT,
                payloadJson = partyPayload(updated),
                baseRowVersion = existing.rowVersion,
            )
            PartyResult.Success(updated.id)
        }
    }

    /** Inline/PO creation path: every new supplier starts active (web default). */
    suspend fun createSupplier(companyId: String, role: Role, input: SupplierInput): PartyResult =
        createSupplierInternal(companyId, role, input, active = true)

    /**
     * C8: create a supplier with its form switch already applied in the
     * SAME transaction. The old VM path inserted active=true then called
     * setSupplierActive; a flip failure left a partial (wrong-status)
     * supplier. Web supplier-write.ts stores is_active in the insert
     * payload, so the status belongs in this one write.
     */
    suspend fun createSupplierWithActive(
        companyId: String,
        role: Role,
        input: SupplierInput,
        active: Boolean,
    ): PartyResult = createSupplierInternal(companyId, role, input, active)

    private suspend fun createSupplierInternal(
        companyId: String,
        role: Role,
        input: SupplierInput,
        active: Boolean,
    ): PartyResult {
        if (!permissionAllows(role, Permission.SUPPLIERS)) {
            return PartyResult.Failure(PartyFailure.PERMISSION_DENIED, SUPPLIER_PERMISSION_MESSAGE)
        }
        return transactionRunner.inTransaction { db ->
            db.companyDao().getById(companyId)
                ?: return@inTransaction PartyResult.Failure(
                    PartyFailure.NOT_FOUND,
                    COMPANY_NOT_FOUND_MESSAGE,
                )
            val errors = validateSupplier(input)
            if (errors.isNotEmpty()) {
                return@inTransaction PartyResult.Failure(
                    PartyFailure.VALIDATION,
                    errors.values.first(),
                    errors.toMap(),
                )
            }
            val partyDaoTx = db.partyDao()
            val name = input.name.trim()
            val nameKey = partyNameKey(name)
            if (partyDaoTx.getLiveByNameKey(companyId, TYPE_SUPPLIER, nameKey) != null) {
                return@inTransaction PartyResult.Failure(
                    PartyFailure.DUPLICATE_NAME,
                    SUPPLIER_DUPLICATE_MESSAGE,
                )
            }
            val now = clock.nowMillis()
            val phone = trimmedOrNull(input.phone)
            val (state, stateCode) = resolveState(input.state, input.stateCode)
            val party = PartyEntity(
                id = UUID.randomUUID().toString(),
                companyId = companyId,
                name = name,
                nameKey = nameKey,
                partyType = TYPE_SUPPLIER,
                parentGroup = SUPPLIER_PARENT_GROUP,
                balanceType = SUPPLIER_BALANCE_TYPE,
                phone = phone,
                phoneNormalized = phoneNormalized(phone),
                email = trimmedOrNull(input.email),
                address = trimmedOrNull(input.address),
                city = trimmedOrNull(input.city),
                state = state,
                stateCode = stateCode,
                gstin = trimmedOrNull(input.gstin),
                openingBalancePaise = 0L,
                openingBalanceDate = null,
                openingBalanceNote = null,
                currentBalancePaise = 0L,
                contactPerson = trimmedOrNull(input.contactName),
                notes = trimmedOrNull(input.notes),
                leadTimeDays = input.leadTimeDays,
                paymentTerms = trimmedOrNull(input.paymentTerms),
                minOrderQtyMilli = input.minOrderQty?.milli,
                isActive = active,
                tallyGuid = null,
                createdAt = now,
                updatedAt = now,
                rowVersion = 1L,
                deletedAt = null,
            )
            partyDaoTx.insert(party)
            outboxWriter.record(
                entityType = ENTITY_TYPE,
                entityId = party.id,
                opType = OP_UPSERT,
                payloadJson = partyPayload(party),
                baseRowVersion = null,
            )
            PartyResult.Success(party.id)
        }
    }

    suspend fun updateSupplier(
        companyId: String,
        role: Role,
        partyId: String,
        input: SupplierInput,
    ): PartyResult {
        if (!permissionAllows(role, Permission.SUPPLIERS)) {
            return PartyResult.Failure(PartyFailure.PERMISSION_DENIED, SUPPLIER_PERMISSION_MESSAGE)
        }
        return transactionRunner.inTransaction { db ->
            db.companyDao().getById(companyId)
                ?: return@inTransaction PartyResult.Failure(
                    PartyFailure.NOT_FOUND,
                    COMPANY_NOT_FOUND_MESSAGE,
                )
            val partyDaoTx = db.partyDao()
            val existing = partyDaoTx.getById(partyId)
                ?.takeIf { it.companyId == companyId && it.partyType == TYPE_SUPPLIER }
                ?: return@inTransaction PartyResult.Failure(
                    PartyFailure.NOT_FOUND,
                    SUPPLIER_NOT_FOUND_MESSAGE,
                )
            val errors = validateSupplier(input)
            if (errors.isNotEmpty()) {
                return@inTransaction PartyResult.Failure(
                    PartyFailure.VALIDATION,
                    errors.values.first(),
                    errors.toMap(),
                )
            }
            val name = input.name.trim()
            val nameKey = partyNameKey(name)
            val duplicate = partyDaoTx.getLiveByNameKey(companyId, TYPE_SUPPLIER, nameKey)
            if (duplicate != null && duplicate.id != existing.id) {
                return@inTransaction PartyResult.Failure(
                    PartyFailure.DUPLICATE_NAME,
                    SUPPLIER_DUPLICATE_MESSAGE,
                )
            }
            val phone = trimmedOrNull(input.phone)
            val (state, stateCode) = resolveState(input.state, input.stateCode)
            // isActive deliberately untouched: activation flips go
            // through setSupplierActive (web form carries the switch
            // in the same payload; Android splits the writes).
            val updated = existing.copy(
                name = name,
                nameKey = nameKey,
                phone = phone,
                phoneNormalized = phoneNormalized(phone),
                email = trimmedOrNull(input.email),
                address = trimmedOrNull(input.address),
                city = trimmedOrNull(input.city),
                state = state,
                stateCode = stateCode,
                gstin = trimmedOrNull(input.gstin),
                contactPerson = trimmedOrNull(input.contactName),
                notes = trimmedOrNull(input.notes),
                leadTimeDays = input.leadTimeDays,
                paymentTerms = trimmedOrNull(input.paymentTerms),
                minOrderQtyMilli = input.minOrderQty?.milli,
                updatedAt = clock.nowMillis(),
                rowVersion = existing.rowVersion + 1,
            )
            partyDaoTx.update(updated)
            outboxWriter.record(
                entityType = ENTITY_TYPE,
                entityId = updated.id,
                opType = OP_UPSERT,
                payloadJson = partyPayload(updated),
                baseRowVersion = existing.rowVersion,
            )
            PartyResult.Success(updated.id)
        }
    }

    suspend fun setSupplierActive(
        companyId: String,
        role: Role,
        partyId: String,
        active: Boolean,
    ): PartyResult {
        if (!permissionAllows(role, Permission.SUPPLIERS)) {
            return PartyResult.Failure(PartyFailure.PERMISSION_DENIED, SUPPLIER_PERMISSION_MESSAGE)
        }
        return transactionRunner.inTransaction { db ->
            db.companyDao().getById(companyId)
                ?: return@inTransaction PartyResult.Failure(
                    PartyFailure.NOT_FOUND,
                    COMPANY_NOT_FOUND_MESSAGE,
                )
            val partyDaoTx = db.partyDao()
            val existing = partyDaoTx.getById(partyId)
                ?.takeIf { it.companyId == companyId && it.partyType == TYPE_SUPPLIER }
                ?: return@inTransaction PartyResult.Failure(
                    PartyFailure.NOT_FOUND,
                    SUPPLIER_NOT_FOUND_MESSAGE,
                )
            val updated = existing.copy(
                isActive = active,
                updatedAt = clock.nowMillis(),
                rowVersion = existing.rowVersion + 1,
            )
            partyDaoTx.update(updated)
            outboxWriter.record(
                entityType = ENTITY_TYPE,
                entityId = updated.id,
                opType = OP_UPSERT,
                payloadJson = partyPayload(updated),
                baseRowVersion = existing.rowVersion,
            )
            PartyResult.Success(updated.id)
        }
    }

    suspend fun deleteSupplier(companyId: String, role: Role, partyId: String): PartyResult {
        if (!permissionAllows(role, Permission.DELETE_SUPPLIER)) {
            return PartyResult.Failure(
                PartyFailure.PERMISSION_DENIED,
                DELETE_SUPPLIER_PERMISSION_MESSAGE,
            )
        }
        return transactionRunner.inTransaction { db ->
            db.companyDao().getById(companyId)
                ?: return@inTransaction PartyResult.Failure(
                    PartyFailure.NOT_FOUND,
                    COMPANY_NOT_FOUND_MESSAGE,
                )
            val partyDaoTx = db.partyDao()
            // Scoped re-read incl. tombstones (PartyDao escape hatch):
            // a tombstoned, other-company, or non-supplier row is
            // NOT_FOUND, matching the web re-read-before-delete guard.
            val existing = partyDaoTx.getByIdIncludingTombstoned(partyId)
                ?.takeIf {
                    it.companyId == companyId &&
                        it.partyType == TYPE_SUPPLIER &&
                        it.deletedAt == null
                }
                ?: return@inTransaction PartyResult.Failure(
                    PartyFailure.NOT_FOUND,
                    SUPPLIER_NOT_FOUND_MESSAGE,
                )
            // Web supplierDeleteDecision (supplier-references.ts:74-85):
            // an id match is authoritative and must not double-count, so
            // the normalized-name fallback runs only when byId is zero.
            // The scan has no party_id predicate (imported rows may carry
            // only party_name) and comparison happens in Kotlin after the
            // read - never in SQL - so no wildcard in a name can change
            // what the query means.
            val voucherDaoTx = db.voucherDao()
            if (voucherDaoTx.countSupplierPurchaseByPartyId(companyId, partyId) > 0) {
                return@inTransaction PartyResult.Failure(
                    PartyFailure.HAS_HISTORY,
                    HAS_HISTORY_MESSAGE,
                )
            }
            val target = normalizePartyName(existing.name)
            if (target.isNotEmpty()) {
                val matches = voucherDaoTx.listSupplierPurchasePartyNames(companyId)
                    .count { normalizePartyName(it) == target }
                if (matches > 0) {
                    return@inTransaction PartyResult.Failure(
                        PartyFailure.HAS_HISTORY,
                        HAS_HISTORY_MESSAGE,
                    )
                }
            }
            val now = clock.nowMillis()
            val stockItemDaoTx = db.stockItemDao()
            // Null supplier_id on every live linked item, archived
            // included (web useCompanyItems universe, spec B3); each
            // row bumps rowVersion and carries its own outbox row,
            // mirroring CategoryRepository's delete reassignment.
            for (item in stockItemDaoTx.getLiveBySupplier(companyId, existing.id)) {
                val nulled = item.copy(
                    supplierId = null,
                    updatedAt = now,
                    rowVersion = item.rowVersion + 1,
                )
                stockItemDaoTx.update(nulled)
                outboxWriter.record(
                    entityType = ENTITY_TYPE_STOCK_ITEM,
                    entityId = nulled.id,
                    opType = OP_UPSERT,
                    payloadJson = stockItemPayload(nulled),
                    baseRowVersion = item.rowVersion,
                )
            }
            val tombstone = softDelete.deleteParty(existing)
            partyDaoTx.update(tombstone)
            outboxWriter.record(
                entityType = ENTITY_TYPE,
                entityId = tombstone.id,
                opType = OP_DELETE,
                payloadJson = partyPayload(tombstone),
                baseRowVersion = existing.rowVersion,
            )
            PartyResult.Success(tombstone.id)
        }
    }

    // ---------- reads (Task 4) ----------

    /**
     * Live customers of the company, name order, with derived debt.
     * Reacts ONLY to party-row changes (the existing trigger,
     * deliberately unchanged): invoice- or receipt-only writes do
     * not re-emit, so opening-paid figures can lag receipt-only
     * updates until the next party emission. The paging and
     * invoice-search paths recompute fresh per load/call instead.
     */
    fun observeCustomers(companyId: String): Flow<List<CustomerDebtSummary>> =
        partyDao.observeLiveByCompany(companyId, TYPE_CUSTOMER).map { parties ->
            groupedCustomerSummaries(companyId, parties)
        }

    /**
     * Candidate-set paging over the company's live customers
     * (spec D7, mirroring web app.customers.tsx and catalog's
     * CandidatePagingSource shape): each load recomputes the full
     * pipeline and slices by offset key. A non-blank [query] ranks
     * with rankCustomers (web src/lib/customer-search.ts via
     * :core:model) and keeps rank order with the similar flag set
     * on fuzzy matches - sort is ignored while searching (web pin).
     * Blank query sorts by NAME (lowercase name, then id),
     * BALANCE (total debt, then lowercase name, then id), SPEND
     * (spendPaise sum, then lowercase name, then id) or ORDERS
     * (orderCount, then lowercase name, then id); direction
     * applies to the primary key only, secondaries stay ascending.
     * The defaults are SPEND descending - the web Customers page
     * initial sort (app.customers.tsx: totalPurchasedAmount desc).
     * Storage exceptions surface as LoadResult.Error (paging error
     * state), never as a PartyResult failure kind.
     */
    fun customerPagingSource(
        companyId: String,
        query: String,
        sortKey: CustomerSort = CustomerSort.SPEND,
        ascending: Boolean = false,
    ): PagingSource<Int, CustomerDirectoryRow> = CustomerCandidatePagingSource {
        val summaries = loadGroupedCustomerSummaries(companyId)
        if (query.isNotBlank()) {
            rankedCustomerRows(summaries, query, summaries.size)
        } else {
            val sorted = when (sortKey) {
                CustomerSort.NAME -> summaries.sortedWith(
                    if (ascending) {
                        compareBy<CustomerDebtSummary> { it.name.lowercase(Locale.ROOT) }
                            .thenBy { it.partyId }
                    } else {
                        compareByDescending<CustomerDebtSummary> { it.name.lowercase(Locale.ROOT) }
                            .thenBy { it.partyId }
                    },
                )
                CustomerSort.BALANCE -> summaries.sortedWith(
                    if (ascending) {
                        compareBy<CustomerDebtSummary> { it.totalDebtPaise }
                            .thenBy { it.name.lowercase(Locale.ROOT) }
                            .thenBy { it.partyId }
                    } else {
                        compareByDescending<CustomerDebtSummary> { it.totalDebtPaise }
                            .thenBy { it.name.lowercase(Locale.ROOT) }
                            .thenBy { it.partyId }
                    },
                )
                CustomerSort.SPEND -> summaries.sortedWith(
                    if (ascending) {
                        compareBy<CustomerDebtSummary> { it.spendPaise }
                            .thenBy { it.name.lowercase(Locale.ROOT) }
                            .thenBy { it.partyId }
                    } else {
                        compareByDescending<CustomerDebtSummary> { it.spendPaise }
                            .thenBy { it.name.lowercase(Locale.ROOT) }
                            .thenBy { it.partyId }
                    },
                )
                CustomerSort.ORDERS -> summaries.sortedWith(
                    if (ascending) {
                        compareBy<CustomerDebtSummary> { it.orderCount }
                            .thenBy { it.name.lowercase(Locale.ROOT) }
                            .thenBy { it.partyId }
                    } else {
                        compareByDescending<CustomerDebtSummary> { it.orderCount }
                            .thenBy { it.name.lowercase(Locale.ROOT) }
                            .thenBy { it.partyId }
                    },
                )
            }
            sorted.map { CustomerDirectoryRow(summary = it, similar = false) }
        }
    }

    /**
     * Ranked customer search for the invoice editor combobox (M11
     * Task 7): the same fresh-per-load rank path as
     * [customerPagingSource] (debt/spend recomputed from the DAO
     * aggregates on every call, unlike the STALE-prone
     * [observeCustomers] flow), capped at the web combobox limit
     * of 20. A blank query returns the first 20 live customers in
     * name order with no similar flags. Shared rank logic lives in
     * [rankedCustomerRows] so the two paths cannot drift. Ranking
     * and the blank-query sort run on [mergeDispatcher] (the same
     * match, ordering and limit as before, off the caller's
     * thread); cancellation propagates through the withContext.
     */
    suspend fun searchCustomersForInvoice(
        companyId: String,
        query: String,
    ): List<CustomerDirectoryRow> {
        val summaries = loadGroupedCustomerSummaries(companyId)
        return withContext(mergeDispatcher) {
            if (query.isBlank()) {
                summaries.sortedWith(
                    compareBy<CustomerDebtSummary> { it.name.lowercase(Locale.ROOT) }
                        .thenBy { it.partyId },
                ).take(INVOICE_CUSTOMER_SEARCH_LIMIT).map {
                    CustomerDirectoryRow(summary = it, similar = false)
                }
            } else {
                rankedCustomerRows(summaries, query, INVOICE_CUSTOMER_SEARCH_LIMIT)
            }
        }
    }

    private fun rankedCustomerRows(
        summaries: List<CustomerDebtSummary>,
        query: String,
        limit: Int,
    ): List<CustomerDirectoryRow> {
        val searchable = summaries.map { SearchableSummary(it) }
        return rankCustomers(query, searchable, limit).map { match ->
            CustomerDirectoryRow(
                summary = match.customer.summary,
                similar = match.kind == CustomerMatchKind.SIMILAR,
            )
        }
    }

    /** One live customer of this company; any other id reads as absent. */
    suspend fun customerById(companyId: String, partyId: String): CustomerDebtSummary? =
        partyDao.getById(partyId)
            ?.takeIf { it.companyId == companyId && it.partyType == TYPE_CUSTOMER }
            ?.toCustomerDebtSummary()

    /**
     * Live suppliers of the company, name order. itemCount is the
     * live any-status linked count (spec section 3 / B3 universe),
     * combined from StockItemDao.observeItemCountsBySupplier so
     * item-only changes re-emit the directory (CategoryRepository
     * observeCategoriesWithCounts precedent; Task 4 carry-in fix -
     * counts previously recomputed only on party emissions).
     */
    fun observeSuppliers(companyId: String): Flow<List<SupplierListItem>> = combine(
        partyDao.observeLiveByCompany(companyId, TYPE_SUPPLIER),
        stockItemDao.observeItemCountsBySupplier(companyId),
    ) { parties, counts ->
        val countBySupplierId = counts.associate { it.supplierId to it.itemCount }
        parties.map { party ->
            party.toSupplierListItem(
                itemCount = countBySupplierId[party.id] ?: 0,
            )
        }
    }

    /**
     * Live items linked to a supplier, any status (archived
     * included; spec section 3 / B3 universe), name order. The
     * supplier detail screen and delete-confirm recount read
     * through here so counts are always a fresh read.
     */
    suspend fun linkedItems(companyId: String, supplierId: String): List<StockItemEntity> =
        stockItemDao.getLiveBySupplier(companyId, supplierId)

    /** One live supplier of this company; any other id reads as absent. */
    suspend fun supplierById(companyId: String, partyId: String): SupplierListItem? {
        val party = partyDao.getById(partyId)
            ?.takeIf { it.companyId == companyId && it.partyType == TYPE_SUPPLIER }
            ?: return null
        return party.toSupplierListItem(
            itemCount = stockItemDao.countLiveBySupplier(companyId, party.id),
        )
    }

    /**
     * Resolution inputs for CSV supplier matching: every live
     * supplier of the company in any active state, name order
     * (:core:model SupplierResolution consumes the isActive flag).
     */
    suspend fun suppliersForResolution(companyId: String): List<SupplierLookupEntry> =
        partyDao.getLiveByCompany(companyId, TYPE_SUPPLIER).map { party ->
            SupplierLookupEntry(id = party.id, name = party.name, isActive = party.isActive)
        }

    // ---------- opening debt (Task 4, spec section 6) ----------

    /**
     * Sets the gross opening balance trio for a live customer,
     * mirroring web set_customer_opening_debt (migration 00031)
     * and OpeningDebtDialog.tsx: admin-only (EDIT_OPENING_DEBT,
     * checked before the transaction), gross must cover the
     * already-paid opening allocations (live SUM, spec section 6.5)
     * and be non-negative, as-of date must be a real ISO calendar
     * date (STRICT resolver, never rolled over). Writes only the
     * three opening columns (+ rowVersion/updatedAt/outbox); the
     * note is trimmed and blank overwrites to null. No history of
     * previous values is kept (web pin). Storage exceptions
     * propagate after rollback; there is no STORAGE failure kind.
     */
    suspend fun setOpeningDebt(
        companyId: String,
        role: Role,
        partyId: String,
        grossPaise: Long,
        dateIso: String,
        note: String?,
    ): PartyResult {
        if (!permissionAllows(role, Permission.EDIT_OPENING_DEBT)) {
            return PartyResult.Failure(
                PartyFailure.PERMISSION_DENIED,
                EDIT_OPENING_DEBT_PERMISSION_MESSAGE,
            )
        }
        return transactionRunner.inTransaction { db ->
            db.companyDao().getById(companyId)
                ?: return@inTransaction PartyResult.Failure(
                    PartyFailure.NOT_FOUND,
                    COMPANY_NOT_FOUND_MESSAGE,
                )
            val partyDaoTx = db.partyDao()
            val existing = partyDaoTx.getById(partyId)
                ?.takeIf { it.companyId == companyId && it.partyType == TYPE_CUSTOMER }
                ?: return@inTransaction PartyResult.Failure(
                    PartyFailure.NOT_FOUND,
                    CUSTOMER_NOT_FOUND_MESSAGE,
                )
            val openingPaidPaise =
                db.receiptAllocationDao().openingPaidPaise(companyId, partyId)
            if (grossPaise < openingPaidPaise || grossPaise < 0L) {
                return@inTransaction PartyResult.Failure(
                    PartyFailure.VALIDATION,
                    "Opening balance cannot be less than the ${Money(openingPaidPaise).formatInr()} already paid.",
                )
            }
            try {
                LocalDate.parse(
                    dateIso,
                    DateTimeFormatter.ISO_LOCAL_DATE.withResolverStyle(ResolverStyle.STRICT),
                )
            } catch (e: DateTimeException) {
                return@inTransaction PartyResult.Failure(
                    PartyFailure.VALIDATION,
                    INVALID_AS_OF_DATE_MESSAGE,
                )
            }
            val updated = existing.copy(
                openingBalancePaise = grossPaise,
                openingBalanceDate = dateIso,
                openingBalanceNote = trimmedOrNull(note.orEmpty()),
                updatedAt = clock.nowMillis(),
                rowVersion = existing.rowVersion + 1,
            )
            partyDaoTx.update(updated)
            outboxWriter.record(
                entityType = ENTITY_TYPE,
                entityId = updated.id,
                opType = OP_UPSERT,
                payloadJson = partyPayload(updated),
                baseRowVersion = existing.rowVersion,
            )
            PartyResult.Success(updated.id)
        }
    }

    /**
     * Debt derivation point (spec D3 + section 11; M13 section 6.5
     * flipped the opening_paid tripwire).
     * invoiceDebtPaise is the Task 2 DAO aggregate: SUM of
     * (grand_total - amount_paid) over party-linked invoices
     * with balance > 0 only - the web customer_ledger_summary
     * predicate (mig 00030:204-206, party_id is not null and
     * balance_due > 0). spendPaise/orderCount use the shared
     * spend predicate (party-linked OR unlinked buyer_name_key
     * match, spec section 11). Web spend (mig 00056
     * customer_invoice_stats; app.customers.tsx buildCustomers)
     * groups purely by lower(btrim(buyer_name)) regardless of
     * party_id and falls back to current_balance when no stat
     * matches (app.customers.tsx:160-161) - both behaviors are
     * deliberate divergences here, pinned in PartyInvoiceDebtTest:
     * linked invoices count for their party even if the buyer
     * snapshot name drifted, invoices linked to another party
     * never count for a name match, and current_balance is never
     * read (spec anti-goal). opening_paid is the live SUM of
     * opening allocations via the injected receiptAllocationDao
     * (web customer_ledger_summary mig 00030 form); setOpeningDebt
     * reads the same sum inside its tx via the transaction-bound
     * DAO (allocations join through receipts by party, so no
     * invoice query is involved).
     */
    private suspend fun PartyEntity.toCustomerDebtSummary(): CustomerDebtSummary =
        toCustomerDebtSummary(
            openingPaidPaise = receiptAllocationDao.openingPaidPaise(companyId, id),
            invoiceDebtPaise = invoiceDao.invoiceDebtPaise(companyId, id),
            spendPaise = invoiceDao.spendPaise(companyId, id, nameKey),
            orderCount = invoiceDao.orderCount(companyId, id, nameKey),
        )

    /**
     * Grouped directory summaries (Step 10): a constant THREE
     * aggregate queries independent of party count - the
     * customer-scoped [ReceiptAllocationDao.customerOpeningPaidByParty]
     * (live parties joined before the SUM; the ledger's
     * openingPaidByParty is untouched for its own readers), the
     * focused app-only [InvoiceDao.invoiceDebtByParty] (never
     * ledgerAggByParty, whose unrelated all-invoices sales SUM
     * could overflow) and the single-statement
     * [InvoiceDao.customerSpendByParty] - merged by the pure
     * [mergeCustomerDebtSummaries]. On a static snapshot, results
     * are identical to running the per-party oracle above over
     * every supplied party (pinned differentially against
     * [customerById] in PartyInvoiceDebtTest); equivalence is
     * claimed on static snapshots only (see below). Query
     * orchestration and the merge loop run on [mergeDispatcher],
     * so collectors and the invoice search never loop over
     * parties on their own thread (Room still executes each
     * query on its executor).
     *
     * No read transaction is taken: Room's withTransaction
     * would hold its transaction lock for read-only work, and
     * [observeCustomers] cannot span a flow emission snapshot
     * in any case. Each statement is atomic; a write landing
     * between statements can tear one emission (the next
     * parties emission / load recomputes everything), the same
     * class of race the per-party oracle had with a narrower
     * window.
     */
    private suspend fun groupedCustomerSummaries(
        companyId: String,
        parties: List<PartyEntity>,
    ): List<CustomerDebtSummary> = withContext(mergeDispatcher) {
        if (parties.isEmpty()) {
            return@withContext emptyList<CustomerDebtSummary>()
        }
        val openingPaidByParty = receiptAllocationDao
            .customerOpeningPaidByParty(companyId, TYPE_CUSTOMER)
            .associate { it.partyId to it.openingPaidPaise }
        val invoiceDebtByParty = invoiceDao.invoiceDebtByParty(companyId, TYPE_CUSTOMER)
            .associate { it.partyId to it.invoiceDebtPaise }
        val spendByParty = invoiceDao.customerSpendByParty(companyId, TYPE_CUSTOMER)
            .associate { it.partyId to it }
        mergeCustomerDebtSummaries(
            parties = parties,
            openingPaidByParty = openingPaidByParty,
            invoiceDebtByParty = invoiceDebtByParty,
            spendByParty = spendByParty,
        )
    }

    /** Fresh live-customer read + [groupedCustomerSummaries] for the paging and invoice-search loads. */
    private suspend fun loadGroupedCustomerSummaries(companyId: String): List<CustomerDebtSummary> =
        groupedCustomerSummaries(
            companyId,
            partyDao.getLiveByCompany(companyId, TYPE_CUSTOMER),
        )

    private fun PartyEntity.toSupplierListItem(itemCount: Int): SupplierListItem =
        SupplierListItem(
            partyId = id,
            name = name,
            contactPerson = contactPerson,
            email = email,
            phone = phone,
            address = address,
            city = city,
            state = state,
            stateCode = stateCode,
            gstin = gstin,
            paymentTerms = paymentTerms,
            leadTimeDays = leadTimeDays,
            minOrderQtyMilli = minOrderQtyMilli,
            notes = notes,
            isActive = isActive,
            itemCount = itemCount,
        )

    private fun validateCustomer(input: CustomerInput): Map<String, String> {
        val errors = LinkedHashMap<String, String>()
        if (input.name.trim().isEmpty()) {
            errors["name"] = NAME_REQUIRED_MESSAGE
        }
        val email = input.email.trim()
        if (email.isNotEmpty() && !EMAIL_PATTERN.matches(email)) {
            errors["email"] = INVALID_EMAIL_MESSAGE
        }
        return errors
    }

    private fun validateSupplier(input: SupplierInput): Map<String, String> {
        val errors = LinkedHashMap<String, String>()
        if (input.name.trim().isEmpty()) {
            errors["name"] = NAME_REQUIRED_MESSAGE
        }
        val email = input.email.trim()
        if (email.isNotEmpty() && !EMAIL_PATTERN.matches(email)) {
            errors["email"] = INVALID_EMAIL_MESSAGE
        }
        input.leadTimeDays?.let { lead ->
            if (lead < 0) {
                errors["leadTimeDays"] = LEAD_MIN_MESSAGE
            } else if (lead > MAX_LEAD_TIME_DAYS) {
                errors["leadTimeDays"] = LEAD_MAX_MESSAGE
            }
        }
        input.minOrderQty?.let { minOrder ->
            if (minOrder.milli < 0) {
                errors["minOrderQty"] = MIN_ORDER_MESSAGE
            }
        }
        return errors
    }

    private fun trimmedOrNull(value: String): String? = partyTrimmedOrNull(value)

    /**
     * Spec B5 state derivation: blank state clears both columns;
     * a canonical state takes its canonical code (ignoring any
     * submitted code); a non-canonical (preserved legacy) state
     * keeps the submitted form-carried code, trimmed-or-null.
     */
    private fun resolveState(state: String, stateCode: String): Pair<String?, String?> =
        partyResolveState(state, stateCode)

    private fun partyPayload(party: PartyEntity): String = partyOutboxPayload(party)

    // Mirrors CategoryRepository.stockItemPayload exactly: the
    // existing stock_item outbox shape, kept identical so sync sees
    // one shape for this entity.
    private fun stockItemPayload(item: StockItemEntity): String = JSONObject().apply {
        put("id", item.id)
        put("companyId", item.companyId)
        put("sku", item.sku)
        put("barcode", item.barcode ?: JSONObject.NULL)
        put("barcodeKey", item.barcodeKey ?: JSONObject.NULL)
        put("name", item.name)
        put("brand", item.brand ?: JSONObject.NULL)
        put("modelNo", item.modelNo ?: JSONObject.NULL)
        put("categoryId", item.categoryId)
        put("sourceName", item.sourceName)
        put("hsnSac", item.hsnSac ?: JSONObject.NULL)
        put("gstRateBp", item.gstRateBp)
        put("unit", item.unit)
        put("currentStockMilli", item.currentStockMilli)
        put("reorderPointMilli", item.reorderPointMilli)
        put("costPricePaise", item.costPricePaise)
        put("sellingPricePaise", item.sellingPricePaise)
        put("supplierId", item.supplierId ?: JSONObject.NULL)
        put("status", item.status)
        put("isStockTracked", item.isStockTracked)
        put("attributesJson", item.attributesJson)
        put("presetKey", item.presetKey ?: JSONObject.NULL)
        put("modelNoNotApplicable", item.modelNoNotApplicable)
        put("needsReview", item.needsReview)
        put("tallyGuid", item.tallyGuid ?: JSONObject.NULL)
        put("createdAt", item.createdAt)
        put("updatedAt", item.updatedAt)
        put("rowVersion", item.rowVersion)
        put("deletedAt", item.deletedAt ?: JSONObject.NULL)
    }.toString()

    private companion object {
        const val ENTITY_TYPE = "party"
        const val ENTITY_TYPE_STOCK_ITEM = "stock_item"
        const val OP_UPSERT = "UPSERT"
        const val OP_DELETE = "DELETE"
        const val TYPE_CUSTOMER = "customer"
        const val TYPE_SUPPLIER = "supplier"
        const val CUSTOMER_PARENT_GROUP = "Sundry Debtors"
        const val CUSTOMER_BALANCE_TYPE = "Dr"
        const val SUPPLIER_PARENT_GROUP = "Sundry Creditors"
        const val SUPPLIER_BALANCE_TYPE = "Cr"
        const val MAX_LEAD_TIME_DAYS = 365
        const val INVOICE_CUSTOMER_SEARCH_LIMIT = 20
        const val NAME_REQUIRED_MESSAGE = "Name is required"
        const val INVALID_EMAIL_MESSAGE = "Invalid email"
        const val LEAD_MIN_MESSAGE = "Must be 0 or more"
        const val LEAD_MAX_MESSAGE = "Must be 365 or less"
        const val MIN_ORDER_MESSAGE = "Must be 0 or more"
        const val CUSTOMER_DUPLICATE_MESSAGE = "Customer already exists"
        const val SUPPLIER_DUPLICATE_MESSAGE = "Supplier already exists"
        const val HAS_HISTORY_MESSAGE =
            "This supplier has purchase history and cannot be deleted. Deactivate it instead."
        const val CUSTOMER_NOT_FOUND_MESSAGE = "Customer not found."
        const val SUPPLIER_NOT_FOUND_MESSAGE = "Supplier not found."
        const val COMPANY_NOT_FOUND_MESSAGE = "Company not found."
        const val CUSTOMER_PERMISSION_MESSAGE = "You do not have permission to manage customers."
        const val SUPPLIER_PERMISSION_MESSAGE = "You do not have permission to manage suppliers."
        const val DELETE_SUPPLIER_PERMISSION_MESSAGE = "Only an admin can delete suppliers."
        const val EDIT_OPENING_DEBT_PERMISSION_MESSAGE = "Only an admin can edit opening debt."
        const val INVALID_AS_OF_DATE_MESSAGE = "Enter a valid as-of date."
        // Same pattern as the existing Android email checks
        // (feature/settings, feature/onboarding); the message stays
        // the web zod string.
        val EMAIL_PATTERN = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
    }
}

/**
 * Trimmed-or-null form text (web party write grammar): blank stores null.
 * Single home shared by [PartyRepository] and the invoice-save customer
 * insert below (M11 extraction; behavior identical to the former private
 * instance helper).
 */
internal fun partyTrimmedOrNull(value: String): String? =
    value.trim().takeIf { it.isNotEmpty() }

/**
 * Spec B5 state derivation: blank state clears both columns; a canonical
 * state takes its canonical code (ignoring any submitted code); a
 * non-canonical (preserved legacy) state keeps the submitted form-carried
 * code, trimmed-or-null. Single home shared by [PartyRepository] and the
 * invoice-save customer insert below.
 */
internal fun partyResolveState(state: String, stateCode: String): Pair<String?, String?> {
    val trimmedState = state.trim().takeIf { it.isNotEmpty() } ?: return null to null
    val canonicalCode = IndianStates.codeForState(trimmedState)
    return trimmedState to (canonicalCode ?: partyTrimmedOrNull(stateCode))
}

/**
 * Snake_case party outbox payload (web column names), moved verbatim from
 * [PartyRepository]'s former private builder so the M11 invoice save can
 * write party create/refresh rows in its own transaction (spec section 9
 * step 9) with the identical shape.
 */
internal fun partyOutboxPayload(party: PartyEntity): String = JSONObject().apply {
    put("id", party.id)
    put("company_id", party.companyId)
    put("name", party.name)
    put("name_key", party.nameKey)
    put("party_type", party.partyType)
    put("parent_group", party.parentGroup)
    put("balance_type", party.balanceType)
    put("phone", party.phone ?: JSONObject.NULL)
    put("phone_normalized", party.phoneNormalized ?: JSONObject.NULL)
    put("email", party.email ?: JSONObject.NULL)
    put("address", party.address ?: JSONObject.NULL)
    put("city", party.city ?: JSONObject.NULL)
    put("state", party.state ?: JSONObject.NULL)
    put("state_code", party.stateCode ?: JSONObject.NULL)
    put("gstin", party.gstin ?: JSONObject.NULL)
    put("opening_balance_paise", party.openingBalancePaise)
    put("opening_balance_date", party.openingBalanceDate ?: JSONObject.NULL)
    put("opening_balance_note", party.openingBalanceNote ?: JSONObject.NULL)
    put("current_balance_paise", party.currentBalancePaise)
    put("contact_person", party.contactPerson ?: JSONObject.NULL)
    put("notes", party.notes ?: JSONObject.NULL)
    put("lead_time_days", party.leadTimeDays ?: JSONObject.NULL)
    put("payment_terms", party.paymentTerms ?: JSONObject.NULL)
    put("min_order_qty_milli", party.minOrderQtyMilli ?: JSONObject.NULL)
    put("is_active", party.isActive)
    put("tally_guid", party.tallyGuid ?: JSONObject.NULL)
    put("created_at", party.createdAt)
    put("updated_at", party.updatedAt)
    put("row_version", party.rowVersion)
    put("deleted_at", party.deletedAt ?: JSONObject.NULL)
}.toString()

/**
 * In-transaction customer insert extracted from
 * [PartyRepository.createCustomer] (M11 spec section 9 step 5, deviation
 * Dv5): builds the customer row with the standalone-create defaults
 * (Sundry Debtors / Dr / opening 0), inserts it through the caller's
 * transaction-bound DAO and writes the snake_case party UPSERT outbox
 * row, then returns the stored entity. Behavior is identical to the
 * former createCustomer body; invoice save calls this inside its own
 * transaction so a party created at save commits or rolls back with
 * the invoice. Callers own validation, the live-name duplicate check
 * and any phone-sentinel clearing (invoice save clears `+91-`/`+91`).
 */
internal suspend fun insertCustomerInTx(
    partyDaoTx: PartyDao,
    outboxWriter: OutboxWriter,
    clock: Clock,
    companyId: String,
    input: CustomerInput,
): PartyEntity {
    val now = clock.nowMillis()
    val phone = partyTrimmedOrNull(input.phone)
    val (state, stateCode) = partyResolveState(input.state, input.stateCode)
    val party = PartyEntity(
        id = UUID.randomUUID().toString(),
        companyId = companyId,
        name = input.name.trim(),
        nameKey = partyNameKey(input.name.trim()),
        partyType = "customer",
        parentGroup = "Sundry Debtors",
        balanceType = "Dr",
        phone = phone,
        phoneNormalized = phoneNormalized(phone),
        email = partyTrimmedOrNull(input.email),
        address = partyTrimmedOrNull(input.address),
        city = partyTrimmedOrNull(input.city),
        state = state,
        stateCode = stateCode,
        gstin = partyTrimmedOrNull(input.gstin),
        openingBalancePaise = 0L,
        openingBalanceDate = null,
        openingBalanceNote = null,
        currentBalancePaise = 0L,
        contactPerson = null,
        notes = null,
        leadTimeDays = null,
        paymentTerms = null,
        minOrderQtyMilli = null,
        isActive = true,
        tallyGuid = null,
        createdAt = now,
        updatedAt = now,
        rowVersion = 1L,
        deletedAt = null,
    )
    partyDaoTx.insert(party)
    outboxWriter.record(
        entityType = "party",
        entityId = party.id,
        opType = "UPSERT",
        payloadJson = partyOutboxPayload(party),
        baseRowVersion = null,
    )
    return party
}

/** rankCustomers input adapter over a debt summary (web SearchableCustomer). */
private data class SearchableSummary(val summary: CustomerDebtSummary) : SearchableCustomer {
    override val id: String = summary.partyId
    override val name: String = summary.name
    override val phone: String? = summary.phone
    override val address: String? = summary.address
    override val gstin: String? = summary.gstin
}

/**
 * Candidate-set paging source: offset keys, full recompute per load.
 * Parties-local copy of catalog's CandidatePagingSource shape (Task 5
 * brief: extraction is hygiene, not this task).
 */
private class CustomerCandidatePagingSource(
    private val loadAll: suspend () -> List<CustomerDirectoryRow>,
) : PagingSource<Int, CustomerDirectoryRow>() {

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, CustomerDirectoryRow> {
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

    override fun getRefreshKey(state: PagingState<Int, CustomerDirectoryRow>): Int? =
        state.anchorPosition
}