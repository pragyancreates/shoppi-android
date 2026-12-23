package com.shoppi.data.receipt

import androidx.paging.PagingSource
import androidx.paging.PagingSource.LoadResult
import androidx.paging.PagingSource.LoadParams
import androidx.paging.PagingState
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.invoice.ENTITY_TYPE_INVOICE
import com.shoppi.data.invoice.InvoicePayloads
import com.shoppi.data.sync.OutboxWriter
import com.shoppi.data.user.RolePermissions
import com.shoppi.data.voucher.ENTITY_TYPE_VOUCHER
import com.shoppi.data.voucher.VoucherIds
import com.shoppi.data.voucher.VoucherPayloads
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.dao.InvoiceDao
import com.shoppi.database.dao.InvoiceLineDao
import com.shoppi.database.dao.InvoiceSerialDao
import com.shoppi.database.dao.PartyDao
import com.shoppi.database.dao.ReceiptAllocationDao
import com.shoppi.database.dao.ReceiptDao
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.NumberSequenceEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.ReceiptAllocationEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.entity.VoucherEntity
import com.shoppi.model.Money
import com.shoppi.model.auth.Permission
import com.shoppi.model.auth.Role
import com.shoppi.model.numbering.formatReceiptNumber
import com.shoppi.model.receipt.DebtKind
import com.shoppi.model.receipt.ReceiptAllocationPreview
import com.shoppi.model.receipt.ReceiptAllocationResult
import com.shoppi.model.receipt.ReceiptDebtItem
import com.shoppi.model.receipt.allocateReceipt
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import java.time.DateTimeException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID

/**
 * Atomic receipt create (M13 spec section 6.3 steps 1-11),
 * mirroring the web RPC create_receipt_voucher
 * (docs/migrations/00050_tally_import_guards.sql in Shoppi
 * v-1.01) adapted to local transactions:
 *
 * - Permission (BILLING, both roles) is checked before the
 *   transaction opens; every write below commits or rolls back
 *   together, including the outbox rows.
 * - Shape validation (strict ISO date, positive amount, mode
 *   default) and party validation run BEFORE the idempotency
 *   lookup, so a retry after the party was soft-deleted returns
 *   NOT_FOUND, not the duplicate (web mig 00050 order).
 * - The debt snapshot and oldest-first allocation are recomputed
 *   authoritatively inside the tx from fresh reads via the pure
 *   :core:model allocateReceipt (deviation Dv12); tally invoices
 *   are excluded from the snapshot (deviation Dv14). Invoice
 *   amount_paid_paise is bumped in-tx (deviation Dv1).
 * - Idempotency is stricter than web (deviation Dv5): an exact
 *   normalized-payload match returns the stored receipt with a
 *   live-recomputed total debt; any mismatch on the same key is
 *   a CONFLICT with no writes.
 * - M15 Dv3: each created receipt writes its Receipt Daybook voucher
 *   (deterministic id, web mig 00050 columns: trimmed note or the
 *   default narration, coalesced mode, party state or NULL - never
 *   the hardcoded 'Assam', M13 Dv10) and carries the backlink in the
 *   same insert. Reverse hard-deletes the voucher (backlink first,
 *   then the Receipt/number fallback) and writes a full-snapshot
 *   voucher DELETE row; a missing voucher is a no-op.
 * - The injected receipt/invoice/party DAOs serve the
 *   non-transactional reads (Task 4); writes use the
 *   transaction-bound DAOs from the tx block, following
 *   InvoiceRepository.
 */
class ReceiptRepository(
    private val transactionRunner: TransactionRunner,
    private val receiptDao: ReceiptDao,
    private val receiptAllocationDao: ReceiptAllocationDao,
    private val invoiceDao: InvoiceDao,
    private val invoiceLineDao: InvoiceLineDao,
    private val invoiceSerialDao: InvoiceSerialDao,
    private val partyDao: PartyDao,
    private val outboxWriter: OutboxWriter,
    private val clock: Clock,
    private val permissionAllows: (Role, Permission) -> Boolean = RolePermissions::allows,
) {

    suspend fun createReceipt(
        companyId: String,
        role: Role,
        input: ReceiptCreateInput,
    ): ReceiptCreateResult {
        if (!permissionAllows(role, Permission.BILLING)) {
            return ReceiptCreateResult.Error(
                ReceiptErrorCode.PERMISSION_DENIED, PERMISSION_MESSAGE,
            )
        }
        return transactionRunner.inTransaction { db ->
            // ---- shape validation (step 2, before idempotency) ----
            val receiptDate = parseStrictIsoDate(input.receiptDateIso)
                ?: return@inTransaction validationError("Receipt date is invalid.")
            if (input.amountPaise <= 0L) {
                return@inTransaction validationError(AMOUNT_MESSAGE)
            }
            val paymentMode = input.paymentMode.trim().ifEmpty { DEFAULT_PAYMENT_MODE }
            val note = trimmedOrNull(input.note)

            db.companyDao().getById(companyId)
                ?: return@inTransaction ReceiptCreateResult.Error(
                    ReceiptErrorCode.NOT_FOUND, COMPANY_NOT_FOUND_MESSAGE,
                )
            val partyDaoTx = db.partyDao()
            // getById excludes tombstones, so a soft-deleted party is
            // absent here (NOT_FOUND) exactly like a missing one.
            // Inactive-but-live customers are allowed (spec Dv13).
            val party = partyDaoTx.getById(input.partyId)
                ?.takeIf { it.companyId == companyId && it.partyType == TYPE_CUSTOMER }
                ?: return@inTransaction ReceiptCreateResult.Error(
                    ReceiptErrorCode.NOT_FOUND, CUSTOMER_NOT_FOUND_MESSAGE,
                )

            val receiptDaoTx = db.receiptDao()
            val receiptAllocationDaoTx = db.receiptAllocationDao()
            val invoiceDaoTx = db.invoiceDao()

            // ---- idempotency lookup (step 3) ----
            val existing = receiptDaoTx.getByIdempotencyKey(companyId, input.idempotencyKey)
            if (existing != null) {
                val matches = existing.partyId == input.partyId &&
                    existing.receiptDate == receiptDate.toString() &&
                    existing.amountPaise == input.amountPaise &&
                    existing.paymentMode == paymentMode &&
                    existing.note == note
                if (!matches) {
                    return@inTransaction ReceiptCreateResult.Error(
                        ReceiptErrorCode.CONFLICT, IDEMPOTENCY_CONFLICT_MESSAGE,
                    )
                }
                val liveTotalDebt = debtSnapshot(db, companyId, party).totalDebtPaise
                val storedAllocations = receiptAllocationDaoTx
                    .listForReceipt(companyId, existing.id)
                    .map { it.toResultAllocation() }
                return@inTransaction ReceiptCreateResult.Success(
                    ReceiptResult(
                        receiptId = existing.id,
                        receiptNo = existing.receiptNo,
                        receiptDateIso = existing.receiptDate,
                        amountPaise = existing.amountPaise,
                        paymentMode = existing.paymentMode,
                        note = existing.note,
                        allocations = storedAllocations,
                        totalDebtAfterPaise = liveTotalDebt,
                        duplicate = true,
                    ),
                )
            }

            // ---- debt snapshot + allocation (steps 5-6) ----
            val snapshot = debtSnapshot(db, companyId, party)
            val previews: List<ReceiptAllocationPreview> = when (
                val allocation = allocateReceipt(snapshot.items, input.amountPaise)
            ) {
                is ReceiptAllocationResult.Allocated -> allocation.allocations
                is ReceiptAllocationResult.InvalidAmount ->
                    return@inTransaction validationError(AMOUNT_MESSAGE)
                is ReceiptAllocationResult.ExceedsDebt ->
                    return@inTransaction validationError(
                        "Receipt exceeds outstanding debt. The maximum is " +
                            Money(allocation.totalPaise).formatInr() + ".",
                    )
            }

            // ---- numbering (step 7, InvoiceRepository pattern) ----
            val now = clock.nowMillis()
            val dateSegment = yyyymmdd(receiptDate)
            val sequenceDaoTx = db.numberSequenceDao()
            val last = sequenceDaoTx.get(companyId, RECEIPT_PREFIX, dateSegment)?.lastSequence ?: 0
            val sequence = receiptDaoTx.firstFreeSequence(companyId, "$RECEIPT_PREFIX/$dateSegment/", last + 1)
            val candidate = formatReceiptNumber(receiptDate, sequence)
            sequenceDaoTx.upsert(
                NumberSequenceEntity(
                    companyId = companyId, prefix = RECEIPT_PREFIX,
                    dateYyyymmdd = dateSegment, lastSequence = sequence,
                ),
            )

            // ---- insert receipt + allocations (step 8) ----
            val receiptId = UUID.randomUUID().toString()
            val voucherId = VoucherIds.voucherIdForReceipt(receiptId)
            val receiptEntity = ReceiptEntity(
                id = receiptId,
                companyId = companyId,
                receiptNo = candidate,
                receiptDate = receiptDate.toString(),
                partyId = party.id,
                partyName = party.name,
                partyPhone = party.phone,
                amountPaise = input.amountPaise,
                paymentMode = paymentMode,
                note = note,
                idempotencyKey = input.idempotencyKey,
                createdAt = now,
                updatedAt = now,
                rowVersion = 1L,
                deletedAt = null,
                voucherId = voucherId,
            )
            receiptDaoTx.insert(receiptEntity)

            // Daybook Receipt voucher, adjacent to the source insert and in
            // the same transaction (spec Dv3). Columns mirror web mig 00050:
            // trimmed note or default narration, party state or NULL (never
            // the hardcoded 'Assam' fallback, M13 Dv10), coalesced mode.
            val voucher = VoucherEntity(
                id = voucherId,
                companyId = companyId,
                voucherNumber = candidate,
                voucherType = VOUCHER_TYPE_RECEIPT,
                voucherDate = receiptDate.toString(),
                partyId = party.id,
                partyName = party.name,
                totalAmountPaise = input.amountPaise,
                narration = note ?: DEFAULT_RECEIPT_NARRATION,
                stateName = party.state?.trim()?.ifEmpty { null },
                paymentMode = paymentMode,
                source = SOURCE_APP,
                tallyGuid = null,
                createdAt = now,
                updatedAt = now,
                rowVersion = 1L,
                deletedAt = null,
            )
            db.voucherDao().insert(voucher)
            val allocationEntities = previews.map { preview ->
                ReceiptAllocationEntity(
                    id = UUID.randomUUID().toString(),
                    companyId = companyId,
                    receiptId = receiptId,
                    invoiceId = preview.invoiceId,
                    allocationType = if (preview.kind == DebtKind.OPENING) {
                        ALLOCATION_OPENING
                    } else {
                        ALLOCATION_INVOICE
                    },
                    invoiceNo = preview.invoiceNo,
                    amountPaise = preview.amountPaise,
                    createdAt = now,
                    updatedAt = now,
                    rowVersion = 1L,
                    deletedAt = null,
                )
            }
            receiptAllocationDaoTx.insertAll(allocationEntities)

            // ---- invoice paid bumps (step 9) ----
            val chunks = previews.mapNotNull { it.invoiceId }.distinct().chunked(900)
            val invoices = chunks.flatMap { invoiceDaoTx.getByIds(companyId, it) }.associateBy { it.id }
            val bumped = mutableListOf<Pair<InvoiceEntity, InvoiceEntity>>()
            for (preview in previews) {
                val invoiceId = preview.invoiceId ?: continue
                val original = invoices[invoiceId]
                    ?: error("Receipt allocation references missing invoice $invoiceId")
                // Unreachable-by-construction invariant inside the
                // single tx (spec step 9): the invoice cannot change
                // between snapshot and bump, so a failure here is a
                // bug, not a user error - it propagates and rolls back.
                check(original.amountPaidPaise + preview.amountPaise <= original.grandTotalPaise) {
                    "Receipt allocation exceeds the balance of invoice " + original.invoiceNo + "."
                }
                val updated = original.copy(
                    amountPaidPaise = original.amountPaidPaise + preview.amountPaise,
                    updatedAt = now,
                    rowVersion = original.rowVersion + 1,
                )
                bumped += original to updated
            }

            invoiceDaoTx.updateAll(bumped.map { it.second })
            val pendingOps = outboxWriter.batch()
            pendingOps.record(
                entityType = ENTITY_TYPE_VOUCHER,
                entityId = voucher.id,
                opType = OP_UPSERT,
                payloadJson = VoucherPayloads.voucherPayload(voucher),
                baseRowVersion = null,
            )
            pendingOps.record(
                entityType = ENTITY_TYPE_RECEIPT,
                entityId = receiptId,
                opType = OP_UPSERT,
                payloadJson = ReceiptPayloads.receiptPayload(receiptEntity, allocationEntities),
                baseRowVersion = null,
            )
            val linesByInvoice = chunks.flatMap { db.invoiceLineDao().listForInvoices(companyId, it) }
                .groupBy { it.invoiceId }
            val serialsByInvoice = chunks.flatMap { db.invoiceSerialDao().listForInvoices(companyId, it) }
                .groupBy { it.invoiceId }
            for ((original, updated) in bumped) {
                val lines = linesByInvoice[updated.id].orEmpty()
                val serialsByLineId = serialsByInvoice[updated.id].orEmpty().groupBy { it.invoiceLineId }
                pendingOps.record(
                    entityType = ENTITY_TYPE_INVOICE,
                    entityId = updated.id,
                    opType = OP_UPSERT,
                    payloadJson = InvoicePayloads.invoicePayload(updated, lines, serialsByLineId),
                    baseRowVersion = original.rowVersion,
                )
            }

            // ---- success (step 11) ----
            pendingOps.flush()
            ReceiptCreateResult.Success(
                ReceiptResult(
                    receiptId = receiptId,
                    receiptNo = candidate,
                    receiptDateIso = receiptDate.toString(),
                    amountPaise = input.amountPaise,
                    paymentMode = paymentMode,
                    note = note,
                    allocations = previews.map { preview ->
                        ReceiptResultAllocation(
                            kind = preview.kind,
                            invoiceId = preview.invoiceId,
                            invoiceNo = preview.invoiceNo,
                            amountPaise = preview.amountPaise,
                        )
                    },
                    totalDebtAfterPaise = snapshot.totalDebtPaise - input.amountPaise,
                    duplicate = false,
                ),
            )
        }
    }

    // ---------- reverse (Task 4, spec section 6.4) ----------

    /**
     * Admin-only reverse transaction, mirroring the web
     * delete_receipt_voucher RPC (mig 00050 in Shoppi v-1.01):
     * REVERSE_RECEIPT gate before the tx, per-invoice
     * amount_paid restored as max(paid - alloc, 0) with a
     * version bump and an invoice UPSERT outbox row (base =
     * loaded version), then the allocations and the receipt
     * hard-delete (deviation Dv2) with a receipt DELETE outbox
     * carrying the full pre-delete snapshot payload (spec
     * section 10). Opening allocations restore themselves:
     * deleting their rows returns the derived opening-paid sum
     * to its prior value. Every touched invoice is pre-loaded
     * before any write, so a missing invoice (unreachable by
     * construction: FK RESTRICT plus the invoice-delete guard)
     * aborts NOT_FOUND with zero writes instead of committing a
     * partial restore on an early return.
     */
    suspend fun reverseReceipt(
        companyId: String,
        role: Role,
        receiptId: String,
    ): ReverseReceiptResult {
        if (!permissionAllows(role, Permission.REVERSE_RECEIPT)) {
            return ReverseReceiptResult.Error(
                ReceiptErrorCode.PERMISSION_DENIED, REVERSE_PERMISSION_MESSAGE,
            )
        }
        return transactionRunner.inTransaction { db ->
            val receiptDaoTx = db.receiptDao()
            val receiptAllocationDaoTx = db.receiptAllocationDao()
            val invoiceDaoTx = db.invoiceDao()
            val receipt = receiptDaoTx.getById(companyId, receiptId)
                ?: return@inTransaction ReverseReceiptResult.Error(
                    ReceiptErrorCode.NOT_FOUND, RECEIPT_NOT_FOUND_MESSAGE,
                )
            val allocations = receiptAllocationDaoTx.listForReceipt(companyId, receiptId)
            // Full pre-delete snapshot (M11 delete precedent,
            // spec section 10): built from the loaded rows
            // before anything is hard-deleted.
            val deletePayload = ReceiptPayloads.receiptPayload(receipt, allocations)
            // Daybook voucher to hard-delete with the receipt (spec Dv3):
            // backlink first, then the legacy number fallback.
            val voucherDaoTx = db.voucherDao()
            val voucher = receipt.voucherId?.let { voucherDaoTx.getById(companyId, it) }
                ?: voucherDaoTx.findByNumberAndType(
                    companyId, VOUCHER_TYPE_RECEIPT, receipt.receiptNo,
                )

            val invoiceAllocations = allocations.filter { it.invoiceId != null }
            val chunks = invoiceAllocations.mapNotNull { it.invoiceId }.distinct().chunked(900)
            val invoices = chunks.flatMap { invoiceDaoTx.getByIds(companyId, it) }.associateBy { it.id }
            val originals = LinkedHashMap<String, InvoiceEntity>()
            for (allocation in invoiceAllocations) {
                val invoiceId = allocation.invoiceId ?: continue
                if (invoiceId in originals) continue
                val invoice = invoices[invoiceId]
                    ?: return@inTransaction ReverseReceiptResult.Error(
                        ReceiptErrorCode.NOT_FOUND,
                        INVOICE_NOT_FOUND_FOR_ALLOCATION_MESSAGE,
                    )
                originals[invoiceId] = invoice
            }

            val now = clock.nowMillis()
            val restored = mutableListOf<RestoredInvoice>()
            // Create writes at most one allocation per invoice;
            // applying against the working copy keeps even a
            // duplicated row exact (paid floored at zero like
            // the web greatest(...) truncation defense).
            val workingPaid = originals.mapValues { it.value.amountPaidPaise }.toMutableMap()
            val workingVersion = originals.mapValues { it.value.rowVersion }.toMutableMap()
            val pendingOps = outboxWriter.batch()
            val updates = mutableListOf<InvoiceEntity>()
                        val linesByInvoice = chunks.flatMap { db.invoiceLineDao().listForInvoices(companyId, it) }
                                        .groupBy { it.invoiceId }
                                    val serialsByInvoice = chunks.flatMap { db.invoiceSerialDao().listForInvoices(companyId, it) }
                                        .groupBy { it.invoiceId }
            for (allocation in invoiceAllocations) {
                val invoiceId = allocation.invoiceId ?: continue
                val original = originals.getValue(invoiceId)
                val baseVersion = workingVersion.getValue(invoiceId)
                val restoredPaid = maxOf(workingPaid.getValue(invoiceId) - allocation.amountPaise, 0L)
                val updated = original.copy(
                    amountPaidPaise = restoredPaid,
                    updatedAt = now,
                    rowVersion = baseVersion + 1,
                )
                updates.add(updated)
                workingPaid[invoiceId] = restoredPaid
                workingVersion[invoiceId] = updated.rowVersion
                val lines = linesByInvoice[invoiceId].orEmpty()
                val serialsByLineId = serialsByInvoice[invoiceId].orEmpty().groupBy { it.invoiceLineId }
                pendingOps.record(
                    entityType = ENTITY_TYPE_INVOICE,
                    entityId = invoiceId,
                    opType = OP_UPSERT,
                    payloadJson = InvoicePayloads.invoicePayload(updated, lines, serialsByLineId),
                    baseRowVersion = baseVersion,
                )
                restored += RestoredInvoice(
                    invoiceId = invoiceId,
                    invoiceNo = original.invoiceNo,
                    amountPaise = allocation.amountPaise,
                )
            }

            // Hard delete (Dv2): the voucher snapshot goes out before the
            invoiceDaoTx.updateAll(updates)
            // receipt delete (pre-delete snapshot, spec Dv3), then
            // allocations first, receipt last; the DELETE outbox row
            // carries the snapshot above.
            if (voucher != null) {
                voucherDaoTx.deleteById(companyId, voucher.id)
                pendingOps.record(
                    entityType = ENTITY_TYPE_VOUCHER,
                    entityId = voucher.id,
                    opType = OP_DELETE,
                    payloadJson = VoucherPayloads.voucherDeletePayload(voucher),
                    baseRowVersion = voucher.rowVersion,
                )
            }
            receiptAllocationDaoTx.deleteForReceipt(companyId, receiptId)
            receiptDaoTx.deleteById(companyId, receiptId)
            pendingOps.record(
                entityType = ENTITY_TYPE_RECEIPT,
                entityId = receiptId,
                opType = OP_DELETE,
                payloadJson = deletePayload,
                baseRowVersion = receipt.rowVersion,
            )
            pendingOps.flush()
            ReverseReceiptResult.Success(restored)
        }
    }

    // ---------- reads (Task 4, spec section 6.6) ----------

    /**
     * Offset paging over the company's receipts (invoices list
     * shape over the Task 2 page queries): each load slices
     * ReceiptDao.listForPage by offset key and resolves nextKey
     * against ReceiptDao.countForQuery. Order is receipt_date
     * DESC, receipt_no DESC. [pattern] is the caller-escaped,
     * lowercased LIKE pattern (%term%) or null for no filter -
     * the DAO convention, matching receipt_no and party_name
     * case-insensitively in SQL; the list VM owns escaping
     * (InvoiceRepository.searchPattern precedent). Storage
     * exceptions surface as LoadResult.Error, never a result kind.
     */
    fun receiptPagingSource(
        companyId: String,
        pattern: String?,
    ): PagingSource<Int, ReceiptListItem> = ReceiptListPagingSource(
        receiptDao = receiptDao,
        companyId = companyId,
        pattern = pattern,
    )

    /** Snapshot-faithful detail read, company-scoped (spec section 6.6). */
    suspend fun receiptById(companyId: String, receiptId: String): ReceiptDetail? {
        val receipt = receiptDao.getById(companyId, receiptId) ?: return null
        val allocations = receiptAllocationDao.listForReceipt(companyId, receiptId)
        return ReceiptDetail(
            id = receipt.id,
            receiptNo = receipt.receiptNo,
            receiptDateIso = receipt.receiptDate,
            partyId = receipt.partyId,
            partyName = receipt.partyName,
            partyPhone = receipt.partyPhone,
            amountPaise = receipt.amountPaise,
            paymentMode = receipt.paymentMode,
            note = receipt.note,
            allocations = allocations.map { allocation ->
                ReceiptDetailAllocation(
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

    /**
     * Live outstanding debt for one party feeding the receive
     * form (spec section 6.6): the party row combined with the
     * opening-paid sum flow and the invoice-due flow
     * (PartyRepository.observeSuppliers counts-projection
     * precedent), so a receipt create or reverse re-emits even
     * though no party row changes. Opening due is recomputed
     * from the loaded party row on every emission; tally dues
     * never enter (the listDueForParty source='app' predicate).
     * A party that is not a live customer of this company
     * reads as zero outstanding.
     */
    fun observeOutstandingForParty(companyId: String, partyId: String): Flow<PartyOutstanding> {
        return combine(
            partyDao.observeCustomerOpening(companyId, partyId),
            receiptAllocationDao.observeOpeningPaidPaise(companyId, partyId),
            invoiceDao.observeDueForParty(companyId, partyId),
        ) { openingBalance, openingPaidPaise, dueInvoices ->
            if (openingBalance == null) {
                PartyOutstanding(
                    openingDuePaise = 0L,
                    invoiceDues = emptyList(),
                    totalDebtPaise = 0L,
                )
            } else {
                val openingDue = maxOf(openingBalance - openingPaidPaise, 0L)
                val invoiceDues = dueInvoices.map { invoice ->
                    InvoiceDue(
                        invoiceId = invoice.id,
                        invoiceNo = invoice.invoiceNo,
                        dateIso = invoice.invoiceDate,
                        balancePaise = invoice.grandTotalPaise - invoice.amountPaidPaise,
                    )
                }
                PartyOutstanding(
                    openingDuePaise = openingDue,
                    invoiceDues = invoiceDues,
                    totalDebtPaise = openingDue + invoiceDues.sumOf { it.balancePaise },
                )
            }
        }
    }

    /**
     * Fresh in-tx debt snapshot (spec step 5): opening due first,
     * then party-linked app invoices with a balance due in server
     * order (invoice_date, invoice_no, id via
     * InvoiceDao.listDueForParty). [party] is the row loaded by
     * the caller inside this same tx.
     */
    private suspend fun debtSnapshot(
        db: ShoppiDatabase,
        companyId: String,
        party: PartyEntity,
    ): DebtSnapshot {
        val openingPaid = db.receiptAllocationDao().openingPaidPaise(companyId, party.id)
        val openingDue = maxOf(party.openingBalancePaise - openingPaid, 0L)
        val dues = db.invoiceDao().listDueForParty(companyId, party.id)
        val items = mutableListOf<ReceiptDebtItem>()
        if (openingDue > 0L) {
            items += ReceiptDebtItem(
                kind = DebtKind.OPENING,
                invoiceId = null,
                invoiceNo = null,
                dateIso = party.openingBalanceDate.orEmpty(),
                balancePaise = openingDue,
            )
        }
        var totalDebt = openingDue
        for (invoice in dues) {
            val balance = invoice.grandTotalPaise - invoice.amountPaidPaise
            items += ReceiptDebtItem(
                kind = DebtKind.INVOICE,
                invoiceId = invoice.id,
                invoiceNo = invoice.invoiceNo,
                dateIso = invoice.invoiceDate,
                balancePaise = balance,
            )
            totalDebt += balance
        }
        return DebtSnapshot(items = items, totalDebtPaise = totalDebt)
    }

    private data class DebtSnapshot(
        val items: List<ReceiptDebtItem>,
        val totalDebtPaise: Long,
    )

    private fun ReceiptAllocationEntity.toResultAllocation(): ReceiptResultAllocation =
        ReceiptResultAllocation(
            kind = if (allocationType == ALLOCATION_OPENING) DebtKind.OPENING else DebtKind.INVOICE,
            invoiceId = invoiceId,
            invoiceNo = invoiceNo,
            amountPaise = amountPaise,
        )

    private fun validationError(message: String): ReceiptCreateResult.Error =
        ReceiptCreateResult.Error(ReceiptErrorCode.VALIDATION, message)

    private fun trimmedOrNull(value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() }

    /** Strict ISO yyyy-MM-dd only: no lenient parsing (InvoiceRepository pattern). */
    private fun parseStrictIsoDate(value: String): LocalDate? {
        if (!ISO_DATE_PATTERN.matches(value)) return null
        return try {
            LocalDate.parse(
                value,
                DateTimeFormatter.ISO_LOCAL_DATE.withResolverStyle(ResolverStyle.STRICT),
            )
        } catch (e: DateTimeException) {
            null
        }
    }

    private fun yyyymmdd(date: LocalDate): String = String.format(
        Locale.ROOT, "%04d%02d%02d", date.year, date.monthValue, date.dayOfMonth,
    )

    private companion object {
        const val OP_UPSERT = "UPSERT"
        const val OP_DELETE = "DELETE"
        const val TYPE_CUSTOMER = "customer"
        const val ALLOCATION_OPENING = "opening"
        const val ALLOCATION_INVOICE = "invoice"
        const val RECEIPT_PREFIX = "RCPT"
        const val DEFAULT_PAYMENT_MODE = "Cash"
        const val DEFAULT_RECEIPT_NARRATION = "Receipt against outstanding dues"
        const val SOURCE_APP = "app"
        const val VOUCHER_TYPE_RECEIPT = "Receipt"
        const val PERMISSION_MESSAGE = "You do not have permission to create receipts."
        const val REVERSE_PERMISSION_MESSAGE = "You do not have permission to reverse receipts."
        const val RECEIPT_NOT_FOUND_MESSAGE = "Receipt not found for this company."
        const val INVOICE_NOT_FOUND_FOR_ALLOCATION_MESSAGE =
            "Invoice for a receipt allocation was not found."
        const val COMPANY_NOT_FOUND_MESSAGE = "Company not found."
        const val CUSTOMER_NOT_FOUND_MESSAGE = "Customer not found."
        const val AMOUNT_MESSAGE = "Receipt amount must be greater than zero."
        const val IDEMPOTENCY_CONFLICT_MESSAGE =
            "A receipt with this reference was already recorded with different details."
        val ISO_DATE_PATTERN = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    }
}

/** Receipt list row mapping; sync columns (deleted_at) excluded. */
private fun ReceiptEntity.toListItem(): ReceiptListItem = ReceiptListItem(
    id = id,
    receiptNo = receiptNo,
    receiptDateIso = receiptDate,
    partyName = partyName,
    partyPhone = partyPhone,
    amountPaise = amountPaise,
    paymentMode = paymentMode,
)

/**
 * Offset paging source over the receipt page queries (invoices
 * list shape): keys are row offsets into the filtered,
 * date/no-ordered result; nextKey resolves against the filtered
 * count so the final partial page terminates the chain.
 */
private class ReceiptListPagingSource(
    private val receiptDao: ReceiptDao,
    private val companyId: String,
    private val pattern: String?,
) : PagingSource<Int, ReceiptListItem>() {

    override suspend fun load(
        params: LoadParams<Int>,
    ): LoadResult<Int, ReceiptListItem> {
        return try {
            val total = receiptDao.countForQuery(companyId, pattern)
            val boundary = (params.key ?: 0).coerceIn(0, total)
            // Prepend ends just before the first retained row, even across size changes.
            val size = if (params is LoadParams.Prepend) minOf(boundary, params.loadSize) else params.loadSize
            val offset = when {
                params is LoadParams.Prepend -> boundary - size
                params is LoadParams.Refresh && boundary == total -> maxOf(0, total - size)
                else -> boundary
            }
            val entities = receiptDao.listForPage(companyId, pattern, size, offset)
            val end = offset + entities.size
            LoadResult.Page(
                data = entities.map { it.toListItem() },
                prevKey = offset.takeIf { it > 0 },
                nextKey = if (entities.isEmpty() || end >= total) null else end,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }

    override fun getRefreshKey(state: PagingState<Int, ReceiptListItem>): Int? {
        val anchor = state.anchorPosition ?: return null
        val page = state.closestPageToPosition(anchor) ?: return null
        val item = state.closestItemToPosition(anchor) ?: return null
        val absolute = (page.prevKey ?: 0) + page.data.indexOf(item)
        val size = state.config.pageSize
        val pagesBefore = (state.config.initialLoadSize / size - 1).coerceAtLeast(0) / 2
        return (absolute / size - pagesBefore).coerceAtLeast(0) * size
    }
}
