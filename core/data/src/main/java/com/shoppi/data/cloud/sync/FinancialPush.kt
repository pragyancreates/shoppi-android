package com.shoppi.data.cloud.sync

import com.shoppi.data.cloud.CloudGateway
import com.shoppi.data.voucher.MovementIds
import com.shoppi.data.voucher.VoucherIds
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.dao.scanOutbox
import com.shoppi.database.entity.InvoiceEntity
import com.shoppi.database.entity.InvoiceLineEntity
import com.shoppi.database.entity.InvoiceSerialEntity
import com.shoppi.database.entity.PurchaseOrderEntity
import com.shoppi.database.entity.PurchaseOrderItemEntity
import com.shoppi.database.entity.PurchaseOrderReceiptEntity
import com.shoppi.database.entity.PurchaseOrderReceiptItemEntity
import com.shoppi.database.entity.ReceiptAllocationEntity
import com.shoppi.database.entity.ReceiptEntity
import com.shoppi.database.entity.StockMovementEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.VoucherEntity
import com.shoppi.model.Money
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

/**
 * Reads CURRENT local financial state for coalesced push (C1). Production
 * implementation over the real DAOs is Task 8 wiring; tests supply their own.
 */
interface FinancialEntityReader {
    suspend fun invoice(id: String): InvoiceEntity?
    suspend fun invoiceLines(invoiceId: String): List<InvoiceLineEntity>
    suspend fun invoiceSerials(invoiceId: String): List<InvoiceSerialEntity>
    suspend fun receipt(id: String): ReceiptEntity?
    suspend fun allocationsForReceipt(receiptId: String): List<ReceiptAllocationEntity>
    suspend fun purchaseOrder(id: String): PurchaseOrderEntity?
    suspend fun poItems(poId: String): List<PurchaseOrderItemEntity>
    suspend fun poReceipt(receiptId: String): PurchaseOrderReceiptEntity?
    suspend fun poReceiptItems(receiptId: String): List<PurchaseOrderReceiptItemEntity>
    suspend fun stockMovement(id: String): StockMovementEntity?
}

/** Narrow local-state writes owned by sync only (no repository behavior change). */
interface FinancialEntityWriter {
    suspend fun restampReceiptNumber(companyId: String, receiptId: String, number: String)
    suspend fun restampPoNumber(companyId: String, poId: String, number: String)
    suspend fun restampPoReceiptNumber(companyId: String, receiptId: String, number: Int)

    /** S7 refresh: delete-by-receipt + insert fetched rows must be atomic. */
    suspend fun replaceAllocations(companyId: String, receiptId: String, rows: List<ReceiptAllocationEntity>)

    /** Wave #5 voucher adoption: upsert the server voucher row (same id as server). */
    suspend fun upsertVoucher(voucher: VoucherEntity)

    /** Wave #5 voucher adoption: remove the divergent local deterministic/random voucher row. */
    suspend fun deleteVoucher(companyId: String, voucherId: String)

    /** Wave #5 voucher adoption: repoint invoice voucher_id backlink. */
    suspend fun repointInvoiceVoucher(companyId: String, invoiceId: String, voucherId: String)

    /** Wave #5 voucher adoption: repoint receipt voucher_id backlink. */
    suspend fun repointReceiptVoucher(companyId: String, receiptId: String, voucherId: String)

    /** Wave #5 voucher adoption: repoint purchase_order_receipts voucher_id backlink. */
    suspend fun repointPurchaseOrderReceiptVoucher(companyId: String, receiptId: String, voucherId: String)

    /**
     * Fix-round I5: groups sync-state writes (allocation replace + number
     * restamp) in one transaction. Task 8 wires a Room-backed implementation;
     * inert default runs the block directly for tests without a DB.
     */
    suspend fun <T> inTransaction(block: suspend () -> T): T
}

/**
 * M23 Task 6 financial phase (plus fix round). Due financial ops are coalesced
 * per aggregate from CURRENT local state (C1) and applied in dependency order;
 * RPC-caused side-effect rows (stock movements / vouchers of the same local tx)
 * are acked as a supersede set instead of replayed (RF3). Covered stock_items
 * are pushed here (not in master phase) with their snapshot adjusted back by
 * the movement deltas that phase 2 applies server-side (INV-A/INV-B). Gates
 * consult all non-terminal outbox rows (PENDING+FAILED+CONFLICT), not only the
 * due snapshot (I3). Any ambiguity defers the affected item and aggregate
 * without guessing (INV-D).
 */
internal class FinancialPush(
    private val outboxDao: SyncOutboxDao,
    private val gateway: CloudGateway,
    private val masterReader: MasterEntityReader,
    private val reader: FinancialEntityReader,
    private val writer: FinancialEntityWriter,
    private val linkCompanyId: String,
    private val now: Long,
    /** Gate fix SECONDARY: covered stock_item upserts resync their version on ack. */
    private val versionWriter: MasterVersionWriter = NoOpMasterVersionWriter,
) {
    private data class Group(val entityType: String, val entityId: String, val ops: List<SyncOutboxEntity>)

    internal enum class MoveKind { INVOICE, PO_RECEIVE, STANDALONE, AMBIGUOUS }

    internal data class MoveFact(
        val op: SyncOutboxEntity,
        val itemId: String?,
        val deltaMilli: Long,
        val kind: MoveKind,
        val refId: String?,
    )

    /** Computed before the master phase so covered stock_item groups can be skipped there. */
    data class Coverage(
        val coveredItems: Set<String>,
        val deltaByItem: Map<String, Long>,
        val movesByOpId: Map<String, MoveFact>,
        val ambiguous: Boolean,
        /** Covered items whose aggregate will NOT run this pass: never push a snapshot. */
        val deferredItems: Set<String>,
    )

    private sealed interface UnitResult {
        data class Ack(val extraIds: List<String> = emptyList()) : UnitResult
        data class Fail(val error: String) : UnitResult
        data class Conflict(val error: String) : UnitResult
        data object Deferred : UnitResult
    }

    suspend fun coverage(due: List<SyncOutboxEntity>): Coverage {
        val dueIds = due.map { it.opId }.toSet()
        // I3: coverage/gates see ALL non-terminal work, not just the due snapshot.
        // N3: gate rows are link-scoped; a null/other-company stamp is inert and
        // already defers at its own group level, so it must not block this link.
        val movementOps = stampedNonTerminal(TYPE_MOVEMENT)
        val invoiceOps = stampedNonTerminal(TYPE_INVOICE)
        val receiptOps = stampedNonTerminal(TYPE_PO_RECEIPT)

        val facts = LinkedHashMap<String, MoveFact>()
        var ambiguous = false
        movementOps.filter(::stamped).forEach { op ->
            val fact = parseMove(op)
            facts[op.opId] = fact
            if (fact.kind == MoveKind.AMBIGUOUS) ambiguous = true
        }

        val covered = LinkedHashSet<String>()
        val deferred = LinkedHashSet<String>()
        facts.values.forEach { fact ->
            val itemId = fact.itemId ?: return@forEach
            if (fact.kind == MoveKind.AMBIGUOUS) return@forEach
            covered += itemId
            val runs = when (fact.kind) {
                MoveKind.STANDALONE -> fact.op.opId in dueIds
                MoveKind.INVOICE -> aggregateRuns(invoiceOps, fact.refId, dueIds)
                MoveKind.PO_RECEIVE -> {
                    val receiptIds = receiptOps.filter { stamped(it) && reader.poReceipt(it.entityId)?.purchaseOrderId == fact.refId }
                        .map { it.entityId }.toSet()
                    if (receiptIds.isEmpty()) true
                    else receiptIds.any { id -> receiptOps.any { op -> op.entityId == id && op.opId in dueIds } }
                }
                MoveKind.AMBIGUOUS -> true
            }
            if (!runs) deferred += itemId
        }
        invoiceOps.filter(::stamped).forEach { op ->
            reader.invoiceLines(op.entityId).forEach { line ->
                val itemId = line.itemId ?: return@forEach
                covered += itemId
                if (!aggregateRuns(invoiceOps, op.entityId, dueIds)) deferred += itemId
            }
        }
        receiptOps.filter(::stamped).forEach { op ->
            val receipt = reader.poReceipt(op.entityId)
            if (receipt != null) reader.poItems(receipt.purchaseOrderId).forEach { line ->
                val itemId = line.itemId ?: return@forEach
                covered += itemId
                if (!aggregateRuns(receiptOps, op.entityId, dueIds)) deferred += itemId
            }
        }

        // M1 (documented): delta intentionally includes ALL non-terminal movement
        // deltas, including aggregates that terminate absent/conflict this pass.
        val delta = LinkedHashMap<String, Long>()
        facts.values.forEach { fact ->
            val itemId = fact.itemId
            if (fact.kind != MoveKind.AMBIGUOUS && itemId != null) {
                delta[itemId] = (delta[itemId] ?: 0L) + fact.deltaMilli
            }
        }
        return Coverage(covered, delta, facts, ambiguous, deferred)
    }

    suspend fun push(due: List<SyncOutboxEntity>, cov: Coverage): PushReport {
        var acked = 0; var failed = 0; var conflicts = 0; var deferred = 0
        val handled = LinkedHashSet<String>()
        val ackedIds = LinkedHashSet<String>()
        val dueIds = due.map { it.opId }.toSet()
        val dueIndex = due.mapIndexed { index, op -> op.opId to index }.toMap()
        val itemGroups = linkedGroups(due.filter { it.entityType == TYPE_ITEM && stamped(it) }).associateBy { it.entityId }
        val groups = linkedGroups(due.filter { it.entityType in FINANCIAL_TYPES && stamped(it) })
        val pushedItems = LinkedHashSet<String>()

        suspend fun ids(vararg gs: Group) = gs.flatMap { it.ops.map { op -> op.opId } }
        suspend fun ack(ids: List<String>) {
            val fresh = ids.filter { it in dueIds && it !in handled }
            if (fresh.isNotEmpty()) {
                fresh.chunked(SyncEngine.DUE_LIMIT).forEach { outboxDao.ack(it) }
                handled.addAll(fresh)
                ackedIds.addAll(fresh)
                acked += fresh.size
            }
        }
        suspend fun fail(ids: List<String>, error: String, now: Long) {
            val fresh = ids.filter { it in dueIds && it !in handled }
            fresh.forEach { opId ->
                val op = due.first { it.opId == opId }
                val attempt = op.attemptCount + 1
                outboxDao.markFailed(opId, attempt, MasterPush.nextAttemptAt(attempt, now), error)
                handled.add(opId)
            }
            failed += fresh.size
        }
        suspend fun conflict(ids: List<String>, error: String) {
            val fresh = ids.filter { it in dueIds && it !in handled }
            fresh.forEach { outboxDao.markConflict(it, error); handled.add(it) }
            conflicts += fresh.size
        }
        /** I5: per-unit containment mirrors MasterPush — a throw fails only its group. */
        suspend fun apply(group: Group, unit: suspend () -> UnitResult) {
            val result = try {
                unit()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                UnitResult.Fail("$MAPPING_ERROR ${e::class.java.simpleName}")
            }
            when (result) {
                is UnitResult.Ack -> ack(ids(group) + result.extraIds)
                is UnitResult.Fail -> fail(ids(group), result.error, now)
                is UnitResult.Conflict -> conflict(ids(group), result.error)
                UnitResult.Deferred -> Unit
            }
        }

        /** I3 gates: non-terminal rows for an entity (PENDING + FAILED + CONFLICT). */
        suspend fun outstanding(entityType: String, entityId: String): Boolean =
            stampedNonTerminal(entityType).any { it.entityId == entityId }

        /** I1: PO create still outstanding (not acked this pass). */
        suspend fun poCreateOutstanding(poId: String): Boolean {
            val createOps = stampedNonTerminal(TYPE_PO)
                .filter { it.entityId == poId && it.baseRowVersion == null }
            return createOps.isNotEmpty() && createOps.any { it.opId !in ackedIds }
        }

        /** INV-A/INV-B: adjusted item upsert(s) and their acks BEFORE a dependent RPC. */
        suspend fun pushItems(itemIds: Collection<String>): UnitResult {
            for (itemId in itemIds) {
                if (itemId in pushedItems) continue
                if (itemId in cov.deferredItems) return UnitResult.Deferred // I3: aggregate not running
                val group = itemGroups[itemId] ?: continue // no pending op: item already server-side (INV-B)
                if (group.ops.any { it.opType == OP_DELETE }) return UnitResult.Deferred
                val entity = masterReader.stockItem(itemId) ?: return UnitResult.Deferred
                val adjusted = entity.copy(currentStockMilli = entity.currentStockMilli - (cov.deltaByItem[itemId] ?: 0L))
                val row = try {
                    PushPayloads.stockItemPayload(adjusted)
                } catch (e: Exception) {
                    return UnitResult.Fail("$MAPPING_ERROR ${e::class.java.simpleName}")
                }
                // Gate fix SECONDARY: the covered item is upserted here (not by
                // MasterPush), so resync its server row_version in the same tx as
                // the ack — same crash/dedupe reasoning as the master path.
                suspend fun itemAcked(serverVersion: Long?) {
                    pushedItems.add(itemId)
                    versionWriter.inTransaction {
                        ack(group.ops.map { it.opId })
                        serverVersion?.let { versionWriter.updateRowVersion("stock_item", itemId, it) }
                    }
                }
                when (val outcome = gateway.upsertMaster(TABLE_ITEM, row, group.ops.first().baseRowVersion)) {
                    is RpcOutcome.Applied -> itemAcked(serverRowVersion(outcome.body))
                    is RpcOutcome.Duplicate -> itemAcked(serverRowVersion(outcome.body))
                    is RpcOutcome.Rejected -> return UnitResult.Conflict(outcome.message)
                    RpcOutcome.Transport -> return UnitResult.Fail(MasterPush.TRANSPORT_ERROR)
                }
            }
            return UnitResult.Ack(emptyList())
        }

        suspend fun supersedeInvoice(invoiceId: String): List<String> {
            val moves = cov.movesByOpId.values
                .filter { it.kind == MoveKind.INVOICE && it.refId == invoiceId }
                .map { it.op.opId }
            // Wave #5: include the deterministic local voucher AND any adopted
            // server voucher id repointed into the invoice row.
            val voucherIds = setOfNotNull(VoucherIds.voucherIdForSales(invoiceId), reader.invoice(invoiceId)?.voucherId)
            val vouchers = groups.filter { it.entityType == TYPE_VOUCHER && it.entityId in voucherIds }
                .flatMap { it.ops.map { op -> op.opId } }
            return moves + vouchers
        }

        suspend fun supersedeReceipt(receiptId: String): List<String> {
            val voucherIds = setOfNotNull(
                VoucherIds.voucherIdForReceipt(receiptId),
                reader.receipt(receiptId)?.voucherId,
                receiptId,
            )
            return groups.filter { it.entityType == TYPE_VOUCHER && it.entityId in voucherIds }
                .flatMap { it.ops.map { op -> op.opId } }
        }

        /** I4: cutoff = due index of the first receive op; earlier PO/update ops stay unsquashed. */
        suspend fun supersedeReceive(
            poId: String,
            receiptId: String,
            cutoff: Int,
            previousVoucherId: String? = null,
        ): List<String> {
            val raw = LinkedHashSet<String>()
            cov.movesByOpId.values
                .filter { it.kind == MoveKind.PO_RECEIVE && it.refId == poId }
                .forEach { raw.add(it.op.opId) }
            val voucherIds = setOfNotNull(reader.poReceipt(receiptId)?.voucherId, previousVoucherId)
            if (voucherIds.isNotEmpty()) groups.filter { it.entityType == TYPE_VOUCHER && it.entityId in voucherIds }
                .forEach { g -> g.ops.forEach { raw.add(it.opId) } }
            val lineIds = reader.poReceiptItems(receiptId).map { it.id }.toSet()
            groups.filter { it.entityType == TYPE_PO_RECEIPT_ITEM && it.entityId in lineIds }
                .forEach { g -> g.ops.forEach { raw.add(it.opId) } }
            val poItemIds = reader.poItems(poId).map { it.id }.toSet()
            groups.filter { it.entityType == TYPE_PO_ITEM && it.entityId in poItemIds }
                .forEach { g -> g.ops.forEach { raw.add(it.opId) } }
            groups.filter { it.entityType == TYPE_PO && it.entityId == poId }
                .forEach { g -> g.ops.forEach { raw.add(it.opId) } }
            // N1: the per-receipt voucher op is recorded BEFORE the receive op in
            // the receive tx (PurchaseOrderRepository:739-754), putting it above the
            // cutoff. Exempt the matched voucher id so it is superseded, not replayed.
            val exemptVoucherOps = if (voucherIds.isNotEmpty()) groups
                .filter { it.entityType == TYPE_VOUCHER && it.entityId in voucherIds }
                .flatMap { it.ops.map { op -> op.opId } }.toSet() else emptySet()
            return raw.filter { it in exemptVoucherOps || (dueIndex[it] ?: Int.MAX_VALUE) >= cutoff }
        }

        suspend fun invoiceCreate(invId: String, group: Group): UnitResult {
            val invoice = reader.invoice(invId) ?: return UnitResult.Deferred
            val payload = try {
                // The number is live, but create_receipt_v2 applies later payments
                // separately. Only the original sale payment belongs in this RPC.
                val create = group.ops.first().takeIf { it.baseRowVersion == null }
                val paidAtSale = create?.let {
                    (Json.parseToJsonElement(it.payloadJson) as? JsonObject)?.long("amount_paid_paise")
                }
                PushPayloads.invoicePayload(
                    invoice.copy(amountPaidPaise = paidAtSale ?: invoice.amountPaidPaise),
                    reader.invoiceLines(invId),
                    reader.invoiceSerials(invId).groupBy { it.invoiceLineId },
                )
            } catch (e: Exception) {
                return UnitResult.Fail("$MAPPING_ERROR ${e::class.java.simpleName}")
            }
            val itemResult = pushItems(reader.invoiceLines(invId).mapNotNull { it.itemId })
            if (itemResult !is UnitResult.Ack) return itemResult
            return when (val outcome = gateway.createInvoiceV2(payload.invoice, payload.items, group.ops.first().opId, invId)) {
                is RpcOutcome.Applied, is RpcOutcome.Duplicate -> {
                    // Wave #5 voucher adoption: the server creates its own random-id
                    // Sales voucher; adopt it locally, delete the divergent deterministic
                    // local voucher, and repoint the invoice backlink in one tx.
                    val body = when (outcome) {
                        is RpcOutcome.Applied -> outcome.body
                        is RpcOutcome.Duplicate -> outcome.body
                        else -> null
                    }
                    val serverVoucherId = (body as? JsonObject)?.text("voucher_id")
                    if (!serverVoucherId.isNullOrBlank()) {
                        val (voucher, error) = loadServerVoucher(serverVoucherId)
                        if (voucher == null) return UnitResult.Fail(error ?: "$OUTCOME_MALFORMED voucher $serverVoucherId")
                        val divergent = VoucherIds.voucherIdForSales(invId)
                        writer.inTransaction {
                            if (divergent != voucher.id) writer.deleteVoucher(linkCompanyId, divergent)
                            writer.upsertVoucher(voucher)
                            writer.repointInvoiceVoucher(linkCompanyId, invId, voucher.id)
                        }
                    }
                    UnitResult.Ack(supersedeInvoice(invId))
                }
                is RpcOutcome.Rejected -> UnitResult.Conflict(outcome.message)
                RpcOutcome.Transport -> UnitResult.Fail(MasterPush.TRANSPORT_ERROR)
            }
        }

        suspend fun invoiceDelete(invId: String, group: Group): UnitResult {
            val server = gateway.fetchRowsByIds(TABLE_INVOICES, linkCompanyId, listOf(invId))
            if (server.isEmpty()) return UnitResult.Ack(supersedeInvoice(invId))
            val itemIds = cov.movesByOpId.values
                .filter { it.kind == MoveKind.INVOICE && it.refId == invId }
                .mapNotNull { it.itemId }
            val itemResult = pushItems(itemIds)
            if (itemResult !is UnitResult.Ack) return itemResult
            return when (val outcome = gateway.deleteInvoiceRpc(invId)) {
                is RpcOutcome.Applied, is RpcOutcome.Duplicate -> UnitResult.Ack(supersedeInvoice(invId))
                is RpcOutcome.Rejected -> UnitResult.Conflict(outcome.message)
                RpcOutcome.Transport -> UnitResult.Fail(MasterPush.TRANSPORT_ERROR)
            }
        }

        suspend fun receiptCreate(receiptId: String, group: Group): UnitResult {
            val receipt = reader.receipt(receiptId) ?: return UnitResult.Deferred
            // I3 dependency gate: allocation invoice still outstanding anywhere in outbox.
            if (reader.allocationsForReceipt(receiptId).any { it.invoiceId != null && outstanding(TYPE_INVOICE, it.invoiceId!!) }) {
                return UnitResult.Deferred
            }
            val payload = try {
                PushPayloads.receiptPayload(receipt)
            } catch (e: Exception) {
                return UnitResult.Fail("$MAPPING_ERROR ${e::class.java.simpleName}")
            }
            val body = when (val outcome = gateway.createReceiptV2(payload, group.ops.first().opId, receiptId)) {
                is RpcOutcome.Applied -> outcome.body as? JsonObject
                is RpcOutcome.Duplicate -> outcome.body as? JsonObject
                is RpcOutcome.Rejected -> return UnitResult.Conflict(outcome.message)
                RpcOutcome.Transport -> return UnitResult.Fail(MasterPush.TRANSPORT_ERROR)
            }
            // M3: server number is mandatory; never ack with a stale local number.
            val number = body?.text("receipt_no") ?: return UnitResult.Fail(MALFORMED_RECEIPT_NUMBER)
            // Wave #5 voucher adoption: create_receipt_voucher_v2 returns
            // receipt_id == the client voucher id (and its vouchers row id).
            // Adopt the server voucher row, delete the divergent deterministic
            // local voucher, repoint the receipt backlink — same local tx as the
            // allocation refresh + number restamp (I5).
            val localReceipt = reader.receipt(receiptId)
            val divergentVoucherId = localReceipt?.voucherId ?: VoucherIds.voucherIdForReceipt(receiptId)
            val serverVoucherId = body?.text("receipt_id")?.takeIf { it.isNotBlank() }
            val adoptedVoucher: VoucherEntity? = if (serverVoucherId != null) {
                val (voucher, error) = loadServerVoucher(serverVoucherId)
                if (voucher == null) return UnitResult.Fail(error ?: "$OUTCOME_MALFORMED voucher $serverVoucherId")
                voucher
            } else {
                null
            }
            // S7: allocations are server-computed; empty/unparseable fetch must not ack.
            // Live schema column is receipt_voucher_id (00030/00058 web truth); a
            // transport/server error HERE is retryable FAILED with the server message
            // preserved — never a permanent "mapping <Exception>" loop.
            val rows = try {
                gateway.fetchRowsByIds(
                    TABLE_ALLOCATIONS, linkCompanyId, listOf(receiptId), ALLOCATION_RECEIPT_COLUMN,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return UnitResult.Fail(allocationFetchFailure(e))
            }
            val mapped = rows.mapNotNull { mapAllocation(it, receiptId) }
            if (mapped.isEmpty()) return UnitResult.Fail(MALFORMED_ALLOCATIONS)
            // I5: voucher adoption + delete-by-receipt + insert + number restamp in one local transaction.
            writer.inTransaction {
                if (adoptedVoucher != null) {
                    if (divergentVoucherId != adoptedVoucher.id) {
                        writer.deleteVoucher(linkCompanyId, divergentVoucherId)
                    }
                    writer.upsertVoucher(adoptedVoucher)
                    writer.repointReceiptVoucher(linkCompanyId, receiptId, adoptedVoucher.id)
                }
                writer.replaceAllocations(linkCompanyId, receiptId, mapped)
                writer.restampReceiptNumber(linkCompanyId, receiptId, number)
            }
            return UnitResult.Ack(supersedeReceipt(receiptId))
        }

        suspend fun receiptReverse(receiptId: String, group: Group): UnitResult {
            // Wave #5: the server store for receipts is `vouchers`, and the RPC
            // takes the SERVER voucher id: local receipt.id == server voucher id
            // for locally-created pushed receipts (p_client_voucher_id = receiptId)
            // and for imported receipts (import id = voucher id; voucherId field
            // holds the server id as well). A legacy local-only receipt whose
            // voucherId is the deterministic hash still derives server id = receiptId.
            val localReceipt = reader.receipt(receiptId)
            val voucherId = deriveServerReceiptVoucherId(localReceipt, receiptId)
            val server = gateway.fetchRowsByIds(TABLE_VOUCHERS, linkCompanyId, listOf(voucherId))
            if (server.isEmpty()) return UnitResult.Ack(supersedeReceipt(receiptId))
            return when (val outcome = gateway.deleteReceiptRpc(voucherId)) {
                is RpcOutcome.Applied, is RpcOutcome.Duplicate -> UnitResult.Ack(supersedeReceipt(receiptId))
                is RpcOutcome.Rejected -> UnitResult.Conflict(outcome.message)
                RpcOutcome.Transport -> UnitResult.Fail(MasterPush.TRANSPORT_ERROR)
            }
        }

        suspend fun invoiceUpdate(invId: String, group: Group): UnitResult {
            val invoice = reader.invoice(invId) ?: return UnitResult.Deferred
            val server = gateway.fetchRowsByIds(TABLE_INVOICES, linkCompanyId, listOf(invId)).firstOrNull()
            if (server == null) return invoiceCreate(invId, group)
            val equal = try {
                invoiceMatchesServer(invoice, server)
            } catch (e: Exception) {
                return UnitResult.Fail("$MAPPING_ERROR ${e::class.java.simpleName}")
            }
            if (equal) return UnitResult.Ack(supersedeInvoice(invId))
            return UnitResult.Conflict("$OUTCOME_POST_PUSH_EDIT Invoice changed locally after it was pushed; delete and recreate it instead.")
        }

        suspend fun poCreate(poId: String, group: Group): UnitResult {
            val po = reader.purchaseOrder(poId) ?: return UnitResult.Deferred
            val payload = try {
                PushPayloads.purchaseOrderPayload(po) to PushPayloads.purchaseOrderItemsPayload(reader.poItems(poId))
            } catch (e: Exception) {
                return UnitResult.Fail("$MAPPING_ERROR ${e::class.java.simpleName}")
            }
            val body = when (val outcome = gateway.createPurchaseOrderV2(payload.first, payload.second, group.ops.first().opId, poId)) {
                is RpcOutcome.Applied -> outcome.body as? JsonObject
                is RpcOutcome.Duplicate -> outcome.body as? JsonObject
                is RpcOutcome.Rejected -> return UnitResult.Conflict(outcome.message)
                RpcOutcome.Transport -> return UnitResult.Fail(MasterPush.TRANSPORT_ERROR)
            }
            val number = body?.text("po_number") ?: return UnitResult.Fail(MALFORMED_PO_NUMBER)
            writer.restampPoNumber(linkCompanyId, poId, number)
            val poItemIds = reader.poItems(poId).map { it.id }.toSet()
            val itemOps = groups.filter { it.entityType == TYPE_PO_ITEM && it.entityId in poItemIds }
                .flatMap { it.ops.map { op -> op.opId } }
            return UnitResult.Ack(itemOps)
        }

        suspend fun poUpdate(poId: String, group: Group): UnitResult {
            val po = reader.purchaseOrder(poId) ?: return UnitResult.Deferred
            val server = gateway.fetchRowsByIds(TABLE_POS, linkCompanyId, listOf(poId)).firstOrNull()
            if (server == null) return poCreate(poId, group)
            val payload = try {
                PushPayloads.purchaseOrderPayload(po) to PushPayloads.purchaseOrderItemsPayload(reader.poItems(poId))
            } catch (e: Exception) {
                return UnitResult.Fail("$MAPPING_ERROR ${e::class.java.simpleName}")
            }
            val outcome = when (val outcome = gateway.updatePurchaseOrderRpc(poId, payload.first, payload.second)) {
                is RpcOutcome.Applied, is RpcOutcome.Duplicate -> outcome
                is RpcOutcome.Rejected -> return UnitResult.Conflict(outcome.message)
                RpcOutcome.Transport -> return UnitResult.Fail(MasterPush.TRANSPORT_ERROR)
            }
            val poItemIds = reader.poItems(poId).map { it.id }.toSet()
            val itemOps = groups.filter { it.entityType == TYPE_PO_ITEM && it.entityId in poItemIds }
                .flatMap { it.ops.map { op -> op.opId } }
            return UnitResult.Ack(itemOps)
        }

        suspend fun poCancel(group: Group): UnitResult {
            val poId = group.entityId
            val neverCreated = group.ops.any { it.baseRowVersion == null } || poCreateOutstanding(poId)
            if (!neverCreated) {
                val server = gateway.fetchRowsByIds(TABLE_POS, linkCompanyId, listOf(poId))
                if (server.isNotEmpty()) {
                    return when (val outcome = gateway.cancelPurchaseOrderRpc(poId)) {
                        is RpcOutcome.Applied, is RpcOutcome.Duplicate -> UnitResult.Ack(emptyList())
                        is RpcOutcome.Rejected -> UnitResult.Conflict(outcome.message)
                        RpcOutcome.Transport -> UnitResult.Fail(MasterPush.TRANSPORT_ERROR)
                    }
                }
            }
            // M6: no server counterpart: ack the create+cancel group and its item ops.
            val poItemIds = reader.poItems(poId).map { it.id }.toSet()
            val itemOps = groups.filter { it.entityType == TYPE_PO_ITEM && it.entityId in poItemIds }
                .flatMap { it.ops.map { op -> op.opId } }
            return UnitResult.Ack(itemOps)
        }

        suspend fun poReceive(receiptId: String, group: Group, cutoff: Int): UnitResult {
            val receipt = reader.poReceipt(receiptId) ?: return UnitResult.Deferred
            val poId = receipt.purchaseOrderId
            // I1: defer while the PO create is not acked this pass and still outstanding.
            if (poCreateOutstanding(poId)) return UnitResult.Deferred
            val itemIds = reader.poReceiptItems(receiptId).mapNotNull { line ->
                reader.poItems(poId).firstOrNull { it.id == line.purchaseOrderItemId }?.itemId
            }
            val itemResult = pushItems(itemIds)
            if (itemResult !is UnitResult.Ack) return itemResult
            val lines = try {
                PushPayloads.receiveItemsPayload(reader.poReceiptItems(receiptId))
            } catch (e: Exception) {
                return UnitResult.Fail("$MAPPING_ERROR ${e::class.java.simpleName}")
            }
            val body = when (val outcome = gateway.receivePurchaseOrderV2(
                poId, lines, group.ops.first().opId, receipt.notes, receiptId,
            )) {
                is RpcOutcome.Applied -> outcome.body as? JsonObject
                is RpcOutcome.Duplicate -> outcome.body as? JsonObject
                is RpcOutcome.Rejected -> return UnitResult.Conflict(outcome.message)
                RpcOutcome.Transport -> return UnitResult.Fail(MasterPush.TRANSPORT_ERROR)
            }
            // M3: server receipt number is mandatory; PurchaseOrderReceiptEntity has
            // no voucher_no column (schema unchanged in Wave #5) — the adopted server
            // voucher row carries the authoritative voucher_no/voucher_number.
            val number = body?.text("receipt_number")?.toIntOrNull()
                ?: return UnitResult.Fail(MALFORMED_PO_RECEIPT_NUMBER)
            val localVoucherId = receipt.voucherId
            val adoptedVoucher: VoucherEntity? = body?.text("voucher_id")
                ?.takeIf { it.isNotBlank() }
                ?.let { serverVoucherId ->
                    val (voucher, error) = loadServerVoucher(serverVoucherId)
                    if (voucher == null) return UnitResult.Fail(error ?: "$OUTCOME_MALFORMED voucher $serverVoucherId")
                    voucher
                }
            writer.inTransaction {
                if (adoptedVoucher != null) {
                    if (localVoucherId != null && localVoucherId != adoptedVoucher.id) {
                        writer.deleteVoucher(linkCompanyId, localVoucherId)
                    }
                    writer.upsertVoucher(adoptedVoucher)
                    writer.repointPurchaseOrderReceiptVoucher(linkCompanyId, receiptId, adoptedVoucher.id)
                }
                writer.restampPoReceiptNumber(linkCompanyId, receiptId, number)
            }
            return UnitResult.Ack(supersedeReceive(poId, receiptId, cutoff, localVoucherId))
        }

        suspend fun standaloneMove(opId: String, group: Group): UnitResult {
            val fact = cov.movesByOpId[opId] ?: return UnitResult.Deferred
            if (fact.op.opId !in dueIds) return UnitResult.Deferred // I3
            // Wave #2: the outbox payload is the durable record of the intended
            // movement. A later local reconciliation can remove the movement row
            // while its op survives; decode the payload instead of failing forever.
            val movement = reader.stockMovement(group.entityId)
                ?: movementFromPayload(group.ops.first())
                ?: return UnitResult.Fail("$MAPPING_ERROR missing movement")
            val itemResult = pushItems(listOfNotNull(movement.itemId))
            if (itemResult !is UnitResult.Ack) return itemResult
            val call = try {
                PushPayloads.movementCall(movement, group.ops.first().opId, movement.id)
            } catch (e: Exception) {
                return UnitResult.Fail("$MAPPING_ERROR ${e::class.java.simpleName}")
            }
            return when (val outcome = gateway.recordMovementV2(call)) {
                is RpcOutcome.Applied, is RpcOutcome.Duplicate -> UnitResult.Ack(emptyList())
                is RpcOutcome.Rejected -> UnitResult.Conflict(outcome.message)
                RpcOutcome.Transport -> UnitResult.Fail(MasterPush.TRANSPORT_ERROR)
            }
        }

        // INV-D: any ambiguous movement defers all financial units and covered items.
        if (cov.ambiguous) {
            // M4: already-acked item ops are not counted again.
            deferred += due.count {
                stamped(it) && it.opId !in handled &&
                    (it.entityType in FINANCIAL_TYPES || (it.entityType == TYPE_ITEM && it.entityId in cov.coveredItems))
            }
            return PushReport(acked, failed, conflicts, deferred, 0, false)
        }

        fun byType(type: String) = groups.filter { it.entityType == type }

        val invoiceGroups = byType(TYPE_INVOICE)
        val receiptGroups = byType(TYPE_RECEIPT)
        val poGroups = byType(TYPE_PO)
        val receiveGroups = byType(TYPE_PO_RECEIPT)
        val standaloneGroups = groups.filter {
            it.entityType == TYPE_MOVEMENT && cov.movesByOpId[it.ops.first().opId]?.kind == MoveKind.STANDALONE
        }

        // Phase 2 dependency order: PO create -> invoice create/delete ->
        // receipt create/reverse -> invoice-update compare -> PO update/cancel/receive
        // -> standalone movements. Receipt deletes precede invoice updates so the
        // server is post-reverse at compare time (I2 poisons them on failure).
        for (g in poGroups.filter { it.ops.first().baseRowVersion == null && reader.purchaseOrder(it.entityId)?.status != STATUS_CANCELLED }) {
            apply(g) { poCreate(g.entityId, g) }
        }
        for (g in invoiceGroups.filter { it.ops.first().baseRowVersion == null && it.ops.first().opType != OP_DELETE }) {
            apply(g) { invoiceCreate(g.entityId, g) }
        }
        for (g in invoiceGroups.filter { it.ops.first().opType == OP_DELETE }) {
            apply(g) { invoiceDelete(g.entityId, g) }
        }
        for (g in receiptGroups.filter { it.ops.first().opType != OP_DELETE }) {
            apply(g) { receiptCreate(g.entityId, g) }
        }
        val reverseGroups = receiptGroups.filter { it.ops.first().opType == OP_DELETE }
        for (g in reverseGroups) {
            apply(g) { receiptReverse(g.entityId, g) }
        }
        // I2: a reverse that was not acked leaves the server pre-reverse; any
        // invoice update compare would be a false post-push-edit CONFLICT.
        // Wave #5 drain consistency: an outstanding reverse op that already
        // failed into backoff on an earlier drain iteration still poisons.
        val reversePoisoned = reverseGroups.any { g -> g.ops.any { it.opId !in ackedIds } } ||
            stampedNonTerminal(TYPE_RECEIPT).any {
                it.opType == OP_DELETE && it.opId !in ackedIds
            }
        if (!reversePoisoned) {
            for (g in invoiceGroups.filter { it.ops.first().baseRowVersion != null && it.ops.first().opType != OP_DELETE }) {
                apply(g) { invoiceUpdate(g.entityId, g) }
            }
        }

        // I4: run PO updates even when a receive is pending; an unacked update
        // blocks only that PO's receive this pass (no supersede of its ops).
        val blockedReceivePos = LinkedHashSet<String>()
        for (g in poGroups.filter {
            it.ops.first().baseRowVersion != null && reader.purchaseOrder(it.entityId)?.status != STATUS_CANCELLED
        }) {
            apply(g) { poUpdate(g.entityId, g) }
            if (g.ops.any { it.opId !in ackedIds }) blockedReceivePos += g.entityId
        }
        for (g in poGroups.filter { reader.purchaseOrder(it.entityId)?.status == STATUS_CANCELLED }) {
            apply(g) { poCancel(g) }
        }
        for (g in receiveGroups) {
            val poId = reader.poReceipt(g.entityId)?.purchaseOrderId
            // Wave #5 drain consistency: an outstanding PO update (including one
            // that just FAILED into backoff on an earlier drain iteration) still
            // defers the receive.
            val updateOutstanding = poId != null && stampedNonTerminal(TYPE_PO).any { op ->
                op.entityId == poId && op.baseRowVersion != null && op.opId !in ackedIds
            }
            if (poId != null && (poId in blockedReceivePos || updateOutstanding)) continue
            val cutoff = dueIndex[g.ops.first().opId] ?: Int.MAX_VALUE
            apply(g) { poReceive(g.entityId, g, cutoff) }
        }
        for (g in standaloneGroups) {
            apply(g) { standaloneMove(g.ops.first().opId, g) }
        }

        // Everything not acked/failed/conflicted (unsuperseded vouchers, backfill
        // ops, unreferenced detail rows) stays PENDING and is counted as deferred.
        deferred += due.count {
            it.opId !in handled && stamped(it) &&
                (it.entityType in FINANCIAL_TYPES || (it.entityType == TYPE_ITEM && it.entityId in cov.coveredItems))
        }
        return PushReport(acked, failed, conflicts, deferred, 0, false)
    }

    // ---------- helpers ----------

    /**
     * Wave #5: fetch + map the authoritative server voucher row for adoption.
     * Returns (entity, null) on success or (null, retryable failure message).
     */
    private suspend fun loadServerVoucher(serverVoucherId: String): Pair<VoucherEntity?, String?> {
        val rows = try {
            gateway.fetchRowsByIds(TABLE_VOUCHERS, linkCompanyId, listOf(serverVoucherId))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null to allocationFetchFailure(e)
        }
        val row = rows.firstOrNull { (it["id"] as? JsonPrimitive)?.content == serverVoucherId }
            ?: rows.firstOrNull()
            ?: return null to "$OUTCOME_MALFORMED voucher $serverVoucherId"
        val entity = try {
            MergeMappings.map("vouchers", row, linkCompanyId, null, now) as? VoucherEntity
        } catch (e: Exception) {
            return null to "$MAPPING_ERROR ${e::class.java.simpleName}"
        }
        return if (entity != null) {
            entity to null
        } else {
            null to "$OUTCOME_MALFORMED voucher $serverVoucherId"
        }
    }

    /**
     * Wave #5 discard side-effect set: every non-terminal op of the aggregate
     * itself PLUS its side effects (shared coverage helpers / parseMove reuse):
     * - invoice: deterministic/adopted voucher op, sale movement ops (payload
     *   reference scan + deterministic ids), covered stock_item ops.
     * - receipt: deterministic/adopted voucher op (no movement/stock effects).
     * - purchase_order: child item/receipt/receipt-item ops, their voucher ops,
     *   PO-receive movement ops, covered item ops.
     * - purchase_order_receipt: voucher op, child receipt-item ops, receive
     *   movement ops, covered item ops.
     * Unknown types fall back to the exact-entity ops only.
     */
    suspend fun discardSideEffectOpIds(entityType: String, entityId: String): Set<String> {
        val ids = LinkedHashSet<String>()
        suspend fun addFor(type: String, id: String) {
            outboxDao.pendingForEntity(type, id).forEach { ids += it.opId }
            outboxDao.conflicts()
                .filter { it.entityType == type && it.entityId == id }
                .forEach { ids += it.opId }
        }
        suspend fun addVoucher(idsToAdd: Collection<String>) {
            idsToAdd.filter { it.isNotBlank() }.forEach { addFor(TYPE_VOUCHER, it) }
        }
        suspend fun addItems(itemIds: Collection<String>) {
            itemIds.filter { it.isNotBlank() }.toSet().forEach { addFor(TYPE_ITEM, it) }
        }
        // All non-terminal movement rows (covered via parseMove: shared with coverage).
        val movementOps = outboxDao.allNonTerminalForType(TYPE_MOVEMENT, Int.MAX_VALUE)
        suspend fun addMovementOps(refType: String, refId: String, computedIds: Collection<String>) {
            val computed = computedIds.toSet()
            movementOps.filter { op ->
                val fact = parseMove(op)
                (fact.refId == refId && when (refType) {
                    "invoice" -> fact.kind == MoveKind.INVOICE
                    "purchase_order" -> fact.kind == MoveKind.PO_RECEIVE
                    else -> false
                }) || op.entityId in computed
            }.forEach { ids += it.opId }
            computed.forEach { addFor(TYPE_MOVEMENT, it) }
        }
        suspend fun addPoReceiptSideEffects(receiptId: String, poId: String?) {
            addFor(TYPE_PO_RECEIPT, receiptId)
            val receipt = reader.poReceipt(receiptId)
            addVoucher(listOfNotNull(receipt?.voucherId))
            val lines = reader.poReceiptItems(receiptId)
            lines.forEach { addFor(TYPE_PO_RECEIPT_ITEM, it.id) }
            val poItems = poId?.let { reader.poItems(it) }.orEmpty()
            val poItemById = poItems.associateBy { it.id }
            val coveredItemIds = lines.mapNotNull { line ->
                poItemById[line.purchaseOrderItemId]?.itemId
            } + poItems.mapNotNull { it.itemId }
            addItems(coveredItemIds)
            val ref = poId ?: receipt?.purchaseOrderId ?: ""
            addMovementOps(
                "purchase_order", ref,
                lines.map { MovementIds.receiveMovementId(receiptId, it.id) },
            )
        }

        when (entityType) {
            TYPE_INVOICE -> {
                addFor(TYPE_INVOICE, entityId)
                val voucherIds = setOfNotNull(
                    VoucherIds.voucherIdForSales(entityId),
                    reader.invoice(entityId)?.voucherId,
                )
                addVoucher(voucherIds)
                val lines = reader.invoiceLines(entityId)
                addItems(lines.mapNotNull { it.itemId })
                addMovementOps(
                    "invoice", entityId,
                    lines.map { MovementIds.saleMovementId(entityId, it.id) },
                )
            }
            TYPE_RECEIPT -> {
                addFor(TYPE_RECEIPT, entityId)
                addVoucher(
                    setOfNotNull(
                        VoucherIds.voucherIdForReceipt(entityId),
                        reader.receipt(entityId)?.voucherId,
                        entityId,
                    ),
                )
            }
            TYPE_PO_RECEIPT -> addPoReceiptSideEffects(entityId, null)
            TYPE_PO -> {
                addFor(TYPE_PO, entityId)
                val poItems = reader.poItems(entityId)
                poItems.forEach { addFor(TYPE_PO_ITEM, it.id) }
                val poItemById = poItems.associateBy { it.id }
                val receiptIds = outboxDao.allNonTerminalForType(TYPE_PO_RECEIPT, Int.MAX_VALUE)
                    .map { it.entityId }
                    .distinct()
                    .filter { rid -> reader.poReceipt(rid)?.purchaseOrderId == entityId }
                receiptIds.forEach { rid ->
                    addFor(TYPE_PO_RECEIPT, rid)
                    val receipt = reader.poReceipt(rid)
                    addVoucher(listOfNotNull(receipt?.voucherId))
                    val lines = reader.poReceiptItems(rid)
                    lines.forEach { addFor(TYPE_PO_RECEIPT_ITEM, it.id) }
                    lines.mapNotNull { poItemById[it.purchaseOrderItemId]?.itemId }
                        .let { addItems(it) }
                }
                addItems(poItems.mapNotNull { it.itemId })
                val computed = receiptIds.flatMap { rid ->
                    reader.poReceiptItems(rid).map { MovementIds.receiveMovementId(rid, it.id) }
                }
                addMovementOps("purchase_order", entityId, computed)
            }
            else -> addFor(entityType, entityId)
        }
        return ids
    }

    private fun stamped(op: SyncOutboxEntity) = op.companyId == linkCompanyId

    /** N3: all non-terminal rows of one type, filtered to the current link company. */
    private suspend fun stampedNonTerminal(type: String): List<SyncOutboxEntity> =
        outboxDao.scanOutbox(now, SyncEngine.DUE_LIMIT, type, linkCompanyId)

    private fun aggregateRuns(ops: List<SyncOutboxEntity>, entityId: String?, dueIds: Set<String>): Boolean {
        val mine = ops.filter { it.entityId == entityId }
        if (mine.isEmpty()) return true // no outstanding aggregate work
        return mine.any { it.opId in dueIds }
    }

    private fun linkedGroups(ops: List<SyncOutboxEntity>): List<Group> {
        val map = LinkedHashMap<Pair<String, String>, Group>()
        ops.forEach { op ->
            val key = op.entityType to op.entityId
            val existing = map[key]
            map[key] = if (existing == null) Group(op.entityType, op.entityId, listOf(op))
                else existing.copy(ops = existing.ops + op)
        }
        return map.values.toList()
    }

    private fun parseMove(op: SyncOutboxEntity): MoveFact {
        val obj = try {
            Json.parseToJsonElement(op.payloadJson) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return MoveFact(op, null, 0L, MoveKind.AMBIGUOUS, null)
        val delta = obj.long("quantityDeltaMilli") ?: return MoveFact(op, null, 0L, MoveKind.AMBIGUOUS, null)
        val type = obj.text("movementType")?.lowercase()
            ?: return MoveFact(op, null, 0L, MoveKind.AMBIGUOUS, null)
        if (type !in KNOWN_MOVEMENT_TYPES) return MoveFact(op, null, 0L, MoveKind.AMBIGUOUS, null)
        val refType = obj.textOrNull("referenceType")
        val refId = obj.textOrNull("referenceId")
        val kind = when {
            refType == "manual" && refId == null -> MoveKind.STANDALONE
            refType == "invoice" && refId != null -> MoveKind.INVOICE
            refType == "purchase_order" && refId != null -> MoveKind.PO_RECEIVE
            else -> MoveKind.AMBIGUOUS
        }
        val itemId = obj.textOrNull("itemId")
        return MoveFact(op, itemId, delta, kind, refId)
    }

    /**
     * Wave #2 live fallback: rebuild a standalone movement from its outbox
     * payload when the local row is gone (e.g. removed by a later local
     * reconciliation). The payload is written atomically with the movement in
     * `ItemRepository.adjustStock`, so it is the durable intent record. Returns
     * null for malformed payloads so the unit still fails loudly/contained.
     */
    private fun movementFromPayload(op: SyncOutboxEntity): StockMovementEntity? {
        val obj = try {
            Json.parseToJsonElement(op.payloadJson) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null
        val id = obj.text("id") ?: return null
        if (id != op.entityId) return null
        val movementType = obj.text("movementType") ?: return null
        val delta = obj.long("quantityDeltaMilli") ?: return null
        return StockMovementEntity(
            id = id,
            companyId = obj.text("companyId") ?: linkCompanyId,
            itemId = obj.textOrNull("itemId"),
            movementType = movementType,
            quantityDeltaMilli = delta,
            referenceType = obj.textOrNull("referenceType"),
            referenceId = obj.textOrNull("referenceId"),
            referenceNo = obj.textOrNull("referenceNo"),
            notes = obj.textOrNull("notes"),
            performedBy = obj.textOrNull("performedBy"),
            createdAt = obj.long("createdAt") ?: now,
            updatedAt = obj.long("updatedAt") ?: now,
            rowVersion = obj.long("rowVersion") ?: 1L,
            deletedAt = obj.long("deletedAt"),
        )
    }

    private suspend fun mapAllocation(row: JsonObject, receiptId: String): ReceiptAllocationEntity? {
        val id = row.text("id") ?: return null
        // M3: server rows carry `amount` (rupees); the old amount_paise fallback is dead.
        val amount = row.text("amount") ?: return null
        val paise = try {
            Money.fromRupees(amount).paise
        } catch (_: Exception) {
            return null
        }
        val invoiceId = row.textOrNull("invoice_id")
        return ReceiptAllocationEntity(
            id = id,
            companyId = linkCompanyId,
            // Wave #4 canonical allocation keying: LOCAL receipt_allocations rows
            // are keyed by the local receipt entity id everywhere (replaceAllocations
            // delete key, detail reads, and the pending guard). Invariant: the
            // server receipt_voucher_id equals the local receipt.id — the v2
            // create_receipt_voucher_v2 call passes clientVoucherId = local
            // receipt id, and M22 import synthesizes receipts with id = voucher id.
            // Use the caller's receiptId, never a differently-derived voucher id.
            receiptId = receiptId,
            invoiceId = invoiceId,
            allocationType = row.text("allocation_type") ?: "invoice",
            invoiceNo = row.textOrNull("invoice_no") ?: invoiceId?.let { reader.invoice(it)?.invoiceNo },
            amountPaise = paise,
            createdAt = row.iso("created_at") ?: now,
            updatedAt = row.iso("updated_at") ?: now,
            rowVersion = row.text("row_version")?.toLongOrNull() ?: 1L,
            deletedAt = null,
        )
    }

    /**
     * M2: compare every header field PushPayloads.invoicePayload emits, plus the
     * party/date/number/total subset already pinned. Line-level fields and
     * `place_of_supply_code`/seller snapshot fields are NOT emitted by that
     * payload (server derives them), so they are excluded — documented residual.
     */
    private fun invoiceMatchesServer(local: InvoiceEntity, server: JsonObject): Boolean {
        if (server.textOrNull("invoice_no") != local.invoiceNo) return false
        if (server.textOrNull("invoice_date") != local.invoiceDate) return false
        if (server.textOrNull("buyer_name") != local.buyerName) return false
        if (server.textOrNull("payment_terms") != local.paymentTerms) return false
        if (!optionalEqual(server, "buyer_contact", local.buyerContact)) return false
        if (!optionalEqual(server, "buyer_address", local.buyerAddress)) return false
        if (!optionalEqual(server, "buyer_gstin", local.buyerGstin)) return false
        if (!optionalEqual(server, "buyer_state", local.buyerState)) return false
        if (!optionalEqual(server, "buyer_state_code", local.buyerStateCode)) return false
        if (!optionalEqual(server, "place_of_supply", local.placeOfSupply)) return false
        if (server.textOrNull("party_id") != local.partyId?.takeIf { it.isNotBlank() }) return false
        return server.money("amount_paid") == local.amountPaidPaise &&
            server.money("grand_total") == local.grandTotalPaise &&
            server.money("taxable_subtotal") == local.taxableSubtotalPaise &&
            server.money("cgst_total") == local.cgstTotalPaise &&
            server.money("sgst_total") == local.sgstTotalPaise &&
            server.money("igst_total") == local.igstTotalPaise &&
            server.money("round_off") == local.roundOffPaise
    }

    private fun optionalEqual(server: JsonObject, key: String, local: String?): Boolean =
        server.textOrNull(key) == local?.takeIf { it.isNotBlank() }

    private fun JsonObject.money(key: String): Long {
        val raw = textOrNull(key) ?: return 0L
        return Money.fromRupees(raw).paise
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.content

    private fun JsonObject.textOrNull(key: String): String? = text(key)
        ?.takeIf { it.isNotBlank() && it != "null" }

    private fun JsonObject.long(key: String): Long? = text(key)?.toLongOrNull()

    private fun JsonObject.iso(key: String): Long? = try {
        text(key)?.let { Instant.parse(it).toEpochMilli() }
    } catch (_: Exception) {
        null
    }

    companion object {
        internal const val TYPE_INVOICE = "invoice"
        internal const val TYPE_RECEIPT = "receipt"
        internal const val TYPE_PO = "purchase_order"
        internal const val TYPE_PO_ITEM = "purchase_order_item"
        internal const val TYPE_PO_RECEIPT = "purchase_order_receipt"
        internal const val TYPE_PO_RECEIPT_ITEM = "purchase_order_receipt_item"
        internal const val TYPE_VOUCHER = "voucher"
        internal const val TYPE_MOVEMENT = "stock_movement"
        internal const val TYPE_ITEM = "stock_item"
        internal const val TABLE_ITEM = "stock_items"
        internal const val TABLE_INVOICES = "invoices"
        internal const val TABLE_RECEIPTS = "receipts"
        internal const val TABLE_VOUCHERS = "vouchers"
        internal const val TABLE_POS = "purchase_orders"
        internal const val TABLE_ALLOCATIONS = "receipt_allocations"
        /** Live server column on receipt_allocations (web mig 00030; NOT receipt_id). */
        internal const val ALLOCATION_RECEIPT_COLUMN = "receipt_voucher_id"
        internal const val OP_DELETE = "DELETE"
        internal const val STATUS_CANCELLED = "cancelled"
        internal const val MAPPING_ERROR = "mapping"
        internal const val MALFORMED_ALLOCATIONS = "$OUTCOME_MALFORMED receipt allocations"
        internal const val MALFORMED_RECEIPT_NUMBER = "$OUTCOME_MALFORMED receipt number"
        internal const val MALFORMED_PO_NUMBER = "$OUTCOME_MALFORMED po number"
        internal const val MALFORMED_PO_RECEIPT_NUMBER = "$OUTCOME_MALFORMED purchase receipt number"
        internal val FINANCIAL_TYPES = setOf(
            TYPE_INVOICE, TYPE_RECEIPT, TYPE_PO, TYPE_PO_ITEM, TYPE_PO_RECEIPT,
            TYPE_PO_RECEIPT_ITEM, TYPE_VOUCHER, TYPE_MOVEMENT,
        )
        private val KNOWN_MOVEMENT_TYPES = setOf(
            "opening", "adjustment", "adjusted", "sale", "shipped", "purchase",
            "received", "return", "invoice_reversal",
        )

        /**
         * Retryable allocation-fetch failure text: preserve the server/SDK
         * message verbatim (extracting a PostgREST JSON `message` when present),
         * falling back to OUTCOME_UNEXPECTED for blank messages.
         */
        /**
         * Wave #5 receipt-reverse derivation (pinned by tests for both shapes):
         * - locally-created receipt: voucherId is the deterministic local hash;
         *   the RPC used clientVoucherId = receipt.id, so the server voucher id
         *   IS receipt.id.
         * - imported/adopted receipt: voucherId is the server voucher id (== receipt.id).
         * A legacy local-only receipt whose voucherId is the hash also resolves to receipt.id.
         */
        internal fun deriveServerReceiptVoucherId(receipt: ReceiptEntity?, receiptId: String): String {
            val localHash = VoucherIds.voucherIdForReceipt(receiptId)
            val field = receipt?.voucherId?.takeIf { it.isNotBlank() }
            return if (field != null && field != localHash) field else receiptId
        }

        internal fun allocationFetchFailure(cause: Throwable): String {
            val raw = cause.message?.trim()?.takeIf { it.isNotBlank() } ?: return OUTCOME_UNEXPECTED
            val parsed = try {
                Json.parseToJsonElement(raw)
            } catch (_: Exception) {
                null
            }
            val server = ((parsed as? JsonObject)?.get("message") as? JsonPrimitive)?.content
            return server?.takeIf { it.isNotBlank() } ?: raw
        }
    }
}
