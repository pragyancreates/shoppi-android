package com.shoppi.data.cloud

import com.shoppi.data.cloud.sync.StoreSync

import android.database.SQLException
import com.shoppi.data.clock.Clock
import com.shoppi.data.db.TransactionRunner
import com.shoppi.data.sync.SyncStateKeys
import com.shoppi.database.ShoppiDatabase
import com.shoppi.database.entity.SyncStateEntity
import kotlinx.coroutines.CancellationException
import java.util.UUID

/**
 * The bundle the ViewModel assembles from the T3/T4 mapper outputs (spec §6.6).
 * It deliberately carries no DTOs: reconciliation re-derives from INSERTED Room
 * rows only, so any mapper/derivation predicate drift fails safe as a mismatch
 * instead of being "fixed" by trusting the wire values again.
 */
data class MappedImport(
    val master: MappedMasterData,
    val financial: MappedFinancialData,
    val derivations: CloudDerivations,
    /** Wave #5: pre-download change-log head captured by the downloader (used for bootstrap). */
    val capturedHeadSeq: Long? = null,
)

enum class ImportTarget { FIRST_RUN, SETTINGS_REPLACE }

sealed interface CloudImportResult {
    data class Success(val summary: CloudImportSummary) : CloudImportResult
    data class Failure(val reason: CloudImportFailure) : CloudImportResult
}

/** Entity-level failures only: no row values, emails, or secrets ever leak. */
sealed interface CloudImportFailure {
    data object TargetNotEmpty : CloudImportFailure
    data object AdminRequired : CloudImportFailure
    data class CountMismatch(val entityKind: String) : CloudImportFailure
    data class SumMismatch(val entityKind: String) : CloudImportFailure
    data class MappingFailed(val message: String) : CloudImportFailure
    /** Fix round 1: a storage/constraint failure during purge or insert. Carries
     * only the entity kind of the phase that failed — never SQL or row values. */
    data class WriteFailed(val entityKind: String) : CloudImportFailure
}

data class CloudImportSummary(
    val companyId: String,
    val counts: CloudCounts,
    val invoiceGrandTotalPaise: Long,
    val stockSumMilli: Long,
    val derivedDebtPaise: Long,
    val skippedPartyCount: Int,
    val stockDriftWarnings: Int,
)

/**
 * M22 Task 5 — one-transaction, reconciled cutover import (spec §6.6/§6.8, Dv8).
 *
 * Order inside the single `TransactionRunner.inTransaction`:
 * admin backstop (C2) → target-empty guard (+ shell delete for SETTINGS_REPLACE)
 * → FK-ordered inserts → in-transaction re-derivation and comparison →
 * `sync_state` writes → commit. Any mismatch throws, so Room rolls back every
 * write; guard/admin failures return [CloudImportFailure] without writing.
 *
 * The signing user's password hash is NOT a parameter (R-PF1): the T3 mapper
 * already embedded it in [MappedMasterData.users] before this call.
 */
class CloudImportRepository(
    private val transactionRunner: TransactionRunner,
    private val clock: Clock,
    /**
     * M23 T8 post-import cursor bootstrap. Invoked EXACTLY ONCE after a
     * successful commit (both FIRST_RUN and SETTINGS_REPLACE share this single
     * site). Production :app supplies a real gateway-backed lambda; a hook
     * failure leaves the captured head and marker committed with the store.
     */
    private val afterCommit: suspend (companyId: String, capturedHeadSeq: Long?) -> Unit = { _, _ -> },
) {

    suspend fun importStore(
        mapped: MappedImport,
        target: ImportTarget,
        signingAuthUserId: String,
    ): CloudImportResult {
        val result = StoreSync.changeLink { importTransaction(mapped, target, signingAuthUserId) }
        if (result is CloudImportResult.Success) {
            try {
                afterCommit(result.summary.companyId, mapped.capturedHeadSeq)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The legacy guard is needed only for imports without a captured head.
            }
        }
        return result
    }

    private suspend fun importTransaction(
        mapped: MappedImport,
        target: ImportTarget,
        signingAuthUserId: String,
    ): CloudImportResult = try {
        transactionRunner.inTransaction { db ->
            // (a) C2 backstop: the bundle must contain an admin AND the signer
            // must map to one of the imported admin users. The VM gates too.
            val hasAdmin = mapped.master.users.any { it.isImportAdmin() }
            val signerIsAdmin = mapped.master.users.any {
                it.id == signingAuthUserId && it.isImportAdmin()
            }
            if (!hasAdmin || !signerIsAdmin) {
                return@inTransaction CloudImportResult.Failure(CloudImportFailure.AdminRequired)
            }

            // (b) Target-empty guard, inside the transaction. Semantics stay
            // live-row based: tombstones do not make a target non-empty.
            val existing = db.companyDao().getFirstLiveCompany()
            when (target) {
                ImportTarget.FIRST_RUN -> {
                    if (existing != null) {
                        return@inTransaction CloudImportResult.Failure(CloudImportFailure.TargetNotEmpty)
                    }
                }
                ImportTarget.SETTINGS_REPLACE -> {
                    if (existing != null && hasBusinessRows(db, existing.id)) {
                        return@inTransaction CloudImportResult.Failure(CloudImportFailure.TargetNotEmpty)
                    }
                }
            }

            // (b2) Physical cleanup (fix round 1). The outbox is cleared on BOTH
            // targets: imported state is server-true (Dv8) and sync_outbox has
            // no company_id to cascade. The replaced shell — or a dead company
            // from a past life on FIRST_RUN — is purged children-first INCLUDING
            // tombstones, so NO_ACTION / RESTRICT cross-FKs can never trip a
            // trigger-order-dependent company-CASCADE failure.
            var phase = ENTITY_COMPANIES
            try {
                phase = ENTITY_OUTBOX
                db.importPurgeDao().deleteAllOutbox()
                phase = ENTITY_COMPANIES
                if (target == ImportTarget.SETTINGS_REPLACE && existing != null) {
                    purgeCompany(db, existing.id)
                } else if (target == ImportTarget.FIRST_RUN) {
                    for (id in db.companyDao().getAllCompanyIds()) purgeCompany(db, id)
                }
                // (c) FK-safe insert order; track the phase for entity-level errors.
                insertAll(db, mapped) { phase = it }
            } catch (storage: SQLException) {
                throw ImportWriteFailure(CloudImportFailure.WriteFailed(phase))
            }

            // (d) Re-derive from the rows just inserted and compare to the
            // mapper's derivations. Skip accounting (non-trading parties,
            // dangling custom presets, non-app receipts) was already applied by
            // T3/T4; this compares post-skip mapped list sizes.
            val companyId = mapped.master.company.id
            val counts = CloudCounts(
                items = db.stockItemDao().countLiveByCompany(companyId),
                parties = db.partyDao().countLiveByCompany(companyId),
                invoices = db.invoiceDao().countLiveByCompany(companyId),
                vouchers = db.voucherDao().countLiveByCompany(companyId),
                purchaseOrders = db.purchaseOrderDao().countLiveByCompany(companyId),
                movements = db.stockMovementDao().countLiveByCompany(companyId),
            )
            checkCount(ENTITY_ITEMS, counts.items, mapped.master.items.size)
            checkCount(ENTITY_PARTIES, counts.parties, mapped.master.parties.size)
            checkCount(ENTITY_INVOICES, counts.invoices, mapped.financial.invoices.size)
            checkCount(ENTITY_INVOICES, counts.invoices, mapped.derivations.invoiceCount)
            checkCount(ENTITY_VOUCHERS, counts.vouchers, mapped.financial.vouchers.size)
            checkCount(ENTITY_PURCHASE_ORDERS, counts.purchaseOrders, mapped.financial.purchaseOrders.size)
            checkCount(ENTITY_MOVEMENTS, counts.movements, mapped.financial.movements.size)

            val grandTotalPaise = db.invoiceDao().grandTotalSumPaise(companyId)
            val stockSumMilli = db.stockItemDao().sumCurrentStockMilli(companyId)
            val derivedDebtPaise = deriveDebtFromDb(db, companyId)
            checkSum(ENTITY_INVOICES, grandTotalPaise, mapped.derivations.invoiceGrandTotalPaise)
            checkSum(ENTITY_ITEMS, stockSumMilli, mapped.derivations.stockSumMilli)
            checkSum(ENTITY_LEDGER, derivedDebtPaise, mapped.derivations.derivedDebtPaise)

            // (e) sync_state only — no sync_outbox rows (Dv8). Reuse the steady
            // device id when one already exists (app_settings is the canonical
            // DeviceIdProvider store; sync_state mirrors it for M23).
            val deviceId = db.appSettingDao().getByKey(KEY_DEVICE_ID)?.value
                ?: db.syncStateDao().getByKey(KEY_DEVICE_ID)?.value
                ?: UUID.randomUUID().toString()
            val now = clock.nowMillis()
            // A restart before afterCommit must resume at the pre-download head.
            for (key in CLEARED_ON_IMPORT) db.syncStateDao().deleteByKey(key)
            mapped.capturedHeadSeq?.let { head ->
                db.syncStateDao().put(SyncStateEntity(SyncStateKeys.SYNC_CURSOR_SEQ, head.toString(), now))
                db.syncStateDao().put(SyncStateEntity(SyncStateKeys.SYNC_BOOTSTRAPPED, "1", now))
            }
            db.syncStateDao().put(SyncStateEntity(CloudSessionStore.KEY_CLOUD_COMPANY_ID, companyId, now))
            db.syncStateDao().put(
                SyncStateEntity(CloudSessionStore.KEY_CLOUD_COMPANY_STATUS, mapped.master.companyStatus, now),
            )
            // Wave #4: survives sign-out so a same-company sign-in can relink the
            // existing local store without replace-import / BlockedChoice.
            db.syncStateDao().put(
                SyncStateEntity(CloudSessionStore.KEY_CLOUD_LAST_COMPANY_ID, companyId, now),
            )
            db.syncStateDao().put(SyncStateEntity(KEY_DEVICE_ID, deviceId, now))

            // (f) Commit result. Drift is warning-only (spec §6.6 rule 3).
            CloudImportResult.Success(
                CloudImportSummary(
                    companyId = companyId,
                    counts = counts,
                    invoiceGrandTotalPaise = grandTotalPaise,
                    stockSumMilli = stockSumMilli,
                    derivedDebtPaise = derivedDebtPaise,
                    skippedPartyCount = mapped.master.report.skippedPartyIds.size,
                    stockDriftWarnings = db.stockMovementDao().countStockDriftByCompany(companyId),
                ),
            )
        }
    } catch (write: ImportWriteFailure) {
        CloudImportResult.Failure(write.reason)
    } catch (integrity: ImportIntegrityFailure) {
        CloudImportResult.Failure(integrity.reason)
    } catch (mapping: ImportMappingException) {
        CloudImportResult.Failure(CloudImportFailure.MappingFailed(mapping.entityKind))
    }

    /**
     * Read-only mirror of [importStore]'s guard: true exactly when the guard
     * would pass. FIRST_RUN — no live company. SETTINGS_REPLACE — no live
     * company, or a company shell with zero business rows (a missing company
     * also passes: there is no shell to replace).
     */
    suspend fun isLocalStoreEmptyForImport(target: ImportTarget): Boolean =
        transactionRunner.inTransaction { db ->
            val existing = db.companyDao().getFirstLiveCompany()
            when (target) {
                ImportTarget.FIRST_RUN -> existing == null
                ImportTarget.SETTINGS_REPLACE -> existing == null || !hasBusinessRows(db, existing.id)
            }
        }

    // ------------------------------------------------------------- internals

    private suspend fun hasBusinessRows(db: ShoppiDatabase, companyId: String): Boolean =
        db.stockItemDao().countLiveByCompany(companyId) > 0 ||
            db.partyDao().countLiveByCompany(companyId) > 0 ||
            db.invoiceDao().countLiveByCompany(companyId) > 0 ||
            db.voucherDao().countLiveByCompany(companyId) > 0 ||
            db.purchaseOrderDao().countLiveByCompany(companyId) > 0 ||
            db.stockMovementDao().countLiveByCompany(companyId) > 0

    /**
     * Children before parents — derived from the entity FKs: receipt_allocations
     * (RESTRICT invoice, CASCADE receipt) → receipts (RESTRICT party) →
     * invoice_serials → invoice_lines → invoices (RESTRICT party) → movements →
     * stock_items (NO_ACTION category) → custom presets (NO_ACTION category) →
     * PO receipt items → PO receipts → PO items → POs → vouchers → drafts →
     * sequences → notifications → categories → parties → local_users → company.
     * All DELETEs are physical, so tombstones are removed too.
     */
    private suspend fun purgeCompany(db: ShoppiDatabase, companyId: String) {
        val purge = db.importPurgeDao()
        purge.deleteAllocations(companyId)
        purge.deleteReceipts(companyId)
        purge.deleteInvoiceSerials(companyId)
        purge.deleteInvoiceLines(companyId)
        purge.deleteInvoices(companyId)
        purge.deleteMovements(companyId)
        purge.deleteItems(companyId)
        purge.deleteCustomPresets(companyId)
        purge.deletePoReceiptItems(companyId)
        purge.deletePoReceipts(companyId)
        purge.deletePoItems(companyId)
        purge.deletePos(companyId)
        purge.deleteVouchers(companyId)
        purge.deleteInvoiceDrafts(companyId)
        purge.deleteSequences(companyId)
        purge.deleteNotifications(companyId)
        purge.deleteCategories(companyId)
        purge.deleteParties(companyId)
        purge.deleteUsers(companyId)
        db.companyDao().deleteById(companyId)
    }

    private suspend fun insertAll(db: ShoppiDatabase, mapped: MappedImport, onPhase: (String) -> Unit) {
        val master = mapped.master
        val financial = mapped.financial
        onPhase(ENTITY_COMPANIES); db.companyDao().insert(master.company)
        onPhase(ENTITY_USERS); master.users.forEach { db.localUserDao().insert(it) }
        onPhase(ENTITY_CATEGORIES); master.categories.forEach { db.categoryDao().insert(it) }
        onPhase(ENTITY_PRESETS); master.companyPresets.forEach { db.companyPresetDao().insertIgnore(it) }
        onPhase(ENTITY_CUSTOM_PRESETS); master.customPresets.forEach { db.companyCustomPresetDao().insert(it) }
        onPhase(ENTITY_PARTIES); master.parties.forEach { db.partyDao().insert(it) }
        onPhase(ENTITY_ITEMS); master.items.forEach { db.stockItemDao().insert(it) }
        onPhase(ENTITY_INVOICES); financial.invoices.forEach { db.invoiceDao().insert(it) }
        onPhase(ENTITY_INVOICE_ITEMS)
        if (financial.invoiceItems.isNotEmpty()) db.invoiceLineDao().insertAll(financial.invoiceItems)
        onPhase(ENTITY_SERIALS)
        if (financial.serials.isNotEmpty()) db.invoiceSerialDao().insertAll(financial.serials)
        onPhase(ENTITY_VOUCHERS); financial.vouchers.forEach { db.voucherDao().insert(it) }
        onPhase(ENTITY_RECEIPTS); financial.receipts.forEach { db.receiptDao().insert(it) }
        onPhase(ENTITY_ALLOCATIONS)
        if (financial.allocations.isNotEmpty()) db.receiptAllocationDao().insertAll(financial.allocations)
        onPhase(ENTITY_PURCHASE_ORDERS); financial.purchaseOrders.forEach { db.purchaseOrderDao().insert(it) }
        onPhase(ENTITY_PO_ITEMS)
        if (financial.purchaseOrderItems.isNotEmpty()) db.purchaseOrderItemDao().insertAll(financial.purchaseOrderItems)
        onPhase(ENTITY_PO_RECEIPTS)
        financial.purchaseOrderReceipts.forEach { db.purchaseOrderReceiptDao().insert(it) }
        onPhase(ENTITY_PO_RECEIPT_ITEMS)
        if (financial.purchaseOrderReceiptItems.isNotEmpty()) {
            db.purchaseOrderReceiptItemDao().insertAll(financial.purchaseOrderReceiptItems)
        }
        onPhase(ENTITY_MOVEMENTS); financial.movements.forEach { db.stockMovementDao().insert(it) }
        onPhase(ENTITY_SEQUENCES); financial.sequences.forEach { db.numberSequenceDao().upsert(it) }
    }

    /**
     * Local debt derivation, identical to the shipped readers:
     * `InvoiceDao.ledgerAggByParty:275-287` (party-linked, source='app', grand
     * above paid), `ReceiptAllocationDao.openingPaidByParty:116-127` (opening
     * allocations joined through their receipt by party), and
     * `LedgerRepository.PartyEntity.totalDebtPaise:306-309`
     * (max(openingBalance − openingPaid, 0) + invoiceDebt), summed over live
     * customers. This is the DB mirror of `CloudReconciliation.deriveFromDownload`.
     */
    private suspend fun deriveDebtFromDb(db: ShoppiDatabase, companyId: String): Long {
        val invoiceDebtByParty = db.invoiceDao().ledgerAggByParty(companyId)
            .associate { it.partyId to it.invoiceDebtPaise }
        val openingPaidByParty = db.receiptAllocationDao().openingPaidByParty(companyId)
            .associate { it.partyId to it.openingPaidPaise }
        return db.partyDao().customerOpeningBalances(companyId).sumOf { party ->
            maxOf(party.openingBalancePaise - (openingPaidByParty[party.partyId] ?: 0L), 0L) +
                (invoiceDebtByParty[party.partyId] ?: 0L)
        }
    }

    private fun checkCount(entityKind: String, actual: Int, expected: Int) {
        if (actual != expected) {
            throw ImportIntegrityFailure(CloudImportFailure.CountMismatch(entityKind))
        }
    }

    private fun checkSum(entityKind: String, actual: Long, expected: Long) {
        if (actual != expected) {
            throw ImportIntegrityFailure(CloudImportFailure.SumMismatch(entityKind))
        }
    }

    private fun com.shoppi.database.entity.LocalUserEntity.isImportAdmin(): Boolean =
        role.equals(ROLE_ADMIN, ignoreCase = true) && isActive

    /** Thrown inside the transaction so Room rolls every write back. */
    private class ImportIntegrityFailure(val reason: CloudImportFailure) :
        RuntimeException("Import integrity failure: ${reason.javaClass.simpleName}")

    /** Fix round 1: a raw SQLite/constraint failure during purge or insert. Thrown
     * inside the tx (so all writes roll back) and mapped to a Failure outside. */
    private class ImportWriteFailure(val reason: CloudImportFailure) :
        RuntimeException("Import storage failure: ${reason.javaClass.simpleName}")

    private companion object {
        val CLEARED_ON_IMPORT = listOf(
            SyncStateKeys.SYNC_CURSOR_SEQ,
            SyncStateKeys.SYNC_APPLIED_SEQS,
            SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT,
            SyncStateKeys.SYNC_LAST_SNAPSHOT_COUNTS,
            SyncStateKeys.SYNC_LAST_PULL_AT,
            SyncStateKeys.SYNC_LAST_PUSH_AT,
            SyncStateKeys.SYNC_LAST_ATTEMPT,
            SyncStateKeys.SYNC_LAST_SUCCESS,
            SyncStateKeys.SYNC_LAST_RESULT,
            SyncStateKeys.SYNC_LAST_ERROR,
            SyncStateKeys.SYNC_BOOTSTRAPPED,
        )
        const val ROLE_ADMIN = "admin"
        const val KEY_DEVICE_ID = "device_id"
        const val ENTITY_COMPANIES = "companies"
        const val ENTITY_OUTBOX = "sync_outbox"
        const val ENTITY_USERS = "local_users"
        const val ENTITY_CATEGORIES = "categories"
        const val ENTITY_PRESETS = "company_presets"
        const val ENTITY_CUSTOM_PRESETS = "company_custom_presets"
        const val ENTITY_ITEMS = "stock_items"
        const val ENTITY_PARTIES = "parties"
        const val ENTITY_INVOICES = "invoices"
        const val ENTITY_INVOICE_ITEMS = "invoice_items"
        const val ENTITY_SERIALS = "invoice_serials"
        const val ENTITY_VOUCHERS = "vouchers"
        const val ENTITY_RECEIPTS = "receipts"
        const val ENTITY_ALLOCATIONS = "receipt_allocations"
        const val ENTITY_PURCHASE_ORDERS = "purchase_orders"
        const val ENTITY_PO_ITEMS = "purchase_order_items"
        const val ENTITY_PO_RECEIPTS = "purchase_order_receipts"
        const val ENTITY_PO_RECEIPT_ITEMS = "purchase_order_receipt_items"
        const val ENTITY_MOVEMENTS = "stock_movements"
        const val ENTITY_SEQUENCES = "number_sequences"
        const val ENTITY_LEDGER = "ledger"
    }
}
