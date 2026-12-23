package com.shoppi.data.cloud.sync

import com.google.common.truth.Truth.assertThat
import com.shoppi.data.clock.Clock
import com.shoppi.data.cloud.CloudCompanySnapshot
import com.shoppi.data.cloud.CloudDownloader
import com.shoppi.data.cloud.CloudGateway
import com.shoppi.data.cloud.CloudProfile
import com.shoppi.data.cloud.GatewayAuthResult
import com.shoppi.data.cloud.SyncChange
import com.shoppi.data.sync.SyncStateKeys
import com.shoppi.database.dao.SyncOutboxDao
import com.shoppi.database.dao.SyncStateDao
import com.shoppi.database.entity.CategoryEntity
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.database.entity.CompanyPresetEntity
import com.shoppi.database.entity.LocalUserEntity
import com.shoppi.database.entity.PartyEntity
import com.shoppi.database.entity.StockItemEntity
import com.shoppi.database.entity.SyncOutboxEntity
import com.shoppi.database.entity.SyncStateEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Test
import java.util.UUID

/**
 * M23 Task 5 JVM engine tests. No Room, no device, no network: the gateway,
 * outbox DAO, sync-state DAO and entity reader are hand fakes (documented
 * duplication vs the androidTest FakeSyncGateway; no shared test-fixtures
 * source set exists in this repo).
 */
class SyncEngineMasterTest {

    private val now = 1_800_000_000_000L
    private val linkId = "cloud-company-1"

    // ---------- fakes ----------

    private class FakeOutboxDao : SyncOutboxDao {
        override suspend fun countConflicts() = conflicts().size
        override suspend fun hasConflict(type: String, id: String, company: String?) =
            conflicts().any { it.entityType == type && it.entityId == id && (company == null || it.companyId == company) }
        var movementScans = 0
        override suspend fun scanPage(after: Long, through: Long, now: Long, limit: Int, type: String?, company: String?) =
            fakePage(after, through, now, limit, type, company).also {
                if (after == 0L && type == "stock_movement") movementScans++
            }
        val rows = mutableListOf<SyncOutboxEntity>()
        var throwOnGates = false

        override suspend fun insertAll(rows: List<SyncOutboxEntity>) { rows.forEach { insert(it) } }

        override suspend fun insert(entry: SyncOutboxEntity) { rows.add(entry) }
        override suspend fun pending(limit: Int): List<SyncOutboxEntity> =
            rows.filter { it.status == "PENDING" }.take(limit)
        override suspend fun updateStatus(opId: String, status: String, error: String?) {
            val i = rows.indexOfFirst { it.opId == opId }
            if (i >= 0) rows[i] = rows[i].copy(status = status, error = error)
        }
        override suspend fun due(nowMillis: Long, limit: Int): List<SyncOutboxEntity> = rows
            .filter { it.status == "PENDING" || (it.status == "FAILED" && it.nextAttemptAt <= nowMillis) }
            .take(limit)
        override suspend fun ack(opIds: List<String>) { rows.removeAll { it.opId in opIds } }
        override suspend fun markFailed(opId: String, attempt: Int, nextAttemptAt: Long, error: String) {
            val i = rows.indexOfFirst { it.opId == opId }
            if (i >= 0) rows[i] = rows[i].copy(status = "FAILED", attemptCount = attempt, nextAttemptAt = nextAttemptAt, error = error)
        }
        override suspend fun markConflict(opId: String, error: String) {
            val i = rows.indexOfFirst { it.opId == opId }
            if (i >= 0) rows[i] = rows[i].copy(status = "CONFLICT", error = error)
        }
        override suspend fun pendingForEntity(entityType: String, entityId: String): List<SyncOutboxEntity> =
            rows.filter { it.entityType == entityType && it.entityId == entityId && it.status in setOf("PENDING", "FAILED") }
        override suspend fun allNonTerminalForType(entityType: String, limit: Int): List<SyncOutboxEntity> {
            if (throwOnGates) throw IllegalStateException("coverage probe failed")
            return rows.filter { it.entityType == entityType && it.status in setOf("PENDING", "FAILED", "CONFLICT") }.take(limit)
        }
        override suspend fun countPending(): Int = rows.count { it.status in setOf("PENDING", "FAILED") }
        override suspend fun conflicts(): List<SyncOutboxEntity> = rows.filter { it.status == "CONFLICT" }
        override suspend fun stampNullCompany(companyId: String): Int {
            var n = 0
            rows.replaceAll { i ->
                if (i.companyId == null) { n++; i.copy(companyId = companyId) } else i
            }
            return n
        }
    }

    private class FakeStateDao : SyncStateDao {
        var cursorWrites = 0
        val rows = mutableMapOf<String, SyncStateEntity>()
        override suspend fun getByKey(key: String): SyncStateEntity? = rows[key]
        override suspend fun put(state: SyncStateEntity) {
            if (state.key == SyncStateKeys.SYNC_CURSOR_SEQ) cursorWrites++
            rows[state.key] = state
        }
        override suspend fun deleteByKey(key: String) { rows.remove(key) }

        fun link(companyId: String? = "cloud-company-1", status: String? = null) {
            if (companyId != null) rows["cloud_company_id"] = SyncStateEntity("cloud_company_id", companyId, 1L)
            if (status != null) rows["cloud_company_status"] = SyncStateEntity("cloud_company_status", status, 1L)
        }
    }

    private data class Call(val method: String, val args: Map<String, String?>) {
        fun arg(key: String): String? = args[key]
    }

    /** Minimal hand fake: only the sync surface is scriptable; auth/download are inert. */
    private class HandGateway : CloudGateway {
        val calls = mutableListOf<Call>()
        var defaultOutcome: RpcOutcome? = RpcOutcome.Applied(Json.parseToJsonElement("{}") as JsonObject)
        var upsert: ((String, Long?) -> RpcOutcome)? = null
        var delete: ((String, Long?) -> RpcOutcome)? = null
        var debt: ((String, String, String, String?) -> RpcOutcome)? = null
        var partyRows: (List<String>) -> List<JsonObject> = { emptyList() }
        var throwCancellationOnUpsert = false
        var beforeReply: suspend () -> Unit = {}
        var maxSeq: Long = 0L
        var minSeq: Long? = null

        private fun add(method: String, vararg args: Pair<String, String?>) {
            calls.add(Call(method, args.toMap()))
        }

        override suspend fun signInWithPassword(email: String, password: String): GatewayAuthResult =
            GatewayAuthResult.InvalidCredentials
        override suspend fun signInWithGoogleIdToken(idToken: String): GatewayAuthResult =
            GatewayAuthResult.InvalidCredentials
        override suspend fun fetchProfileAndCompany(authUserId: String): Pair<CloudProfile?, CloudCompanySnapshot?> =
            null to null
        override suspend fun isMaintenanceMode(): Boolean = false
        override suspend fun currentUserEmail(): String? = null
        override suspend fun revokeSession() = Unit
        override suspend fun fetchCompanyById(companyId: String): JsonObject? = null
        override suspend fun fetchPage(table: String, companyId: String, from: Int, to: Int): List<JsonObject> = emptyList()
        override suspend fun fetchCount(table: String, companyId: String): Int = 0

        override suspend fun upsertMaster(table: String, row: JsonObject, expectedVersion: Long?): RpcOutcome {
            add("upsertMaster", "table" to table, "row" to row.toString(), "expected" to expectedVersion?.toString())
            if (throwCancellationOnUpsert) throw CancellationException("cancelled")
            beforeReply()
            return upsert?.invoke(table, expectedVersion) ?: defaultOutcome ?: throw IllegalStateException("Unscripted upsertMaster")
        }
        override suspend fun deleteMasterRow(table: String, id: String, expectedVersion: Long?): RpcOutcome {
            add("deleteMasterRow", "table" to table, "id" to id, "expected" to expectedVersion?.toString())
            return delete?.invoke(table, expectedVersion) ?: defaultOutcome ?: throw IllegalStateException("Unscripted deleteMasterRow")
        }
        override suspend fun createInvoiceV2(payload: JsonObject, items: JsonArray, idempotencyKey: String, clientInvoiceId: String): RpcOutcome {
            add("createInvoiceV2"); return defaultOutcome ?: throw IllegalStateException("Unscripted gateway call")
        }
        override suspend fun deleteInvoiceRpc(invoiceId: String): RpcOutcome { add("deleteInvoiceRpc"); return defaultOutcome ?: throw IllegalStateException("Unscripted gateway call") }
        override suspend fun createReceiptV2(payload: JsonObject, idempotencyKey: String, clientVoucherId: String): RpcOutcome {
            add("createReceiptV2"); return defaultOutcome ?: throw IllegalStateException("Unscripted gateway call")
        }
        override suspend fun deleteReceiptRpc(voucherId: String): RpcOutcome { add("deleteReceiptRpc"); return defaultOutcome ?: throw IllegalStateException("Unscripted gateway call") }
        override suspend fun setOpeningDebt(partyId: String, amountRupees: String, dateIso: String, note: String?): RpcOutcome {
            add("setOpeningDebt", "partyId" to partyId, "amount" to amountRupees, "date" to dateIso, "note" to note)
            return debt?.invoke(partyId, amountRupees, dateIso, note) ?: defaultOutcome ?: throw IllegalStateException("Unscripted setOpeningDebt")
        }
        override suspend fun createPurchaseOrderV2(payload: JsonObject, items: JsonArray, idempotencyKey: String, clientPoId: String): RpcOutcome {
            add("createPurchaseOrderV2"); return defaultOutcome ?: throw IllegalStateException("Unscripted gateway call")
        }
        override suspend fun updatePurchaseOrderRpc(poId: String, payload: JsonObject, items: JsonArray): RpcOutcome {
            add("updatePurchaseOrderRpc"); return defaultOutcome ?: throw IllegalStateException("Unscripted gateway call")
        }
        override suspend fun cancelPurchaseOrderRpc(poId: String): RpcOutcome { add("cancelPurchaseOrderRpc"); return defaultOutcome ?: throw IllegalStateException("Unscripted gateway call") }
        override suspend fun receivePurchaseOrderV2(poId: String, items: JsonArray, idempotencyKey: String, notes: String?, clientReceiptId: String): RpcOutcome {
            add("receivePurchaseOrderV2"); return defaultOutcome ?: throw IllegalStateException("Unscripted gateway call")
        }
        override suspend fun recordMovementV2(call: PushPayloads.MovementCall): RpcOutcome {
            add("recordMovementV2"); return defaultOutcome ?: throw IllegalStateException("Unscripted gateway call")
        }
        override suspend fun fetchChangeLog(companyId: String, afterSeq: Long, limit: Int): List<SyncChange> {
            add("fetchChangeLog", "after" to afterSeq.toString())
            return emptyList()
        }
        override suspend fun fetchRowsByIds(table: String, companyId: String, ids: List<String>, idColumn: String): List<JsonObject> {
            add("fetchRowsByIds", "table" to table, "ids" to ids.joinToString(","))
            return partyRows(ids)
        }
        override suspend fun minChangeSeq(companyId: String): Long? = minSeq
        override suspend fun maxChangeSeq(companyId: String): Long = maxSeq
    }

    private class Reader : MasterEntityReader {
        val companies = mutableMapOf<String, CompanyEntity>()
        val categories = mutableMapOf<String, CategoryEntity>()
        val parties = mutableMapOf<String, PartyEntity>()
        val items = mutableMapOf<String, StockItemEntity>()
        val presets = mutableMapOf<Pair<String, String>, CompanyPresetEntity>()
        val custom = mutableMapOf<String, CompanyCustomPresetEntity>()
        val users = mutableMapOf<String, LocalUserEntity>()
        override suspend fun company(id: String) = companies[id]
        override suspend fun category(id: String) = categories[id]
        override suspend fun party(id: String) = parties[id]
        override suspend fun stockItem(id: String) = items[id]
        override suspend fun companyPreset(companyId: String, presetKey: String) = presets[companyId to presetKey]
        override suspend fun customPreset(id: String) = custom[id]
        override suspend fun user(id: String) = users[id]
    }

    private fun engine(
        outbox: FakeOutboxDao,
        state: FakeStateDao,
        gw: HandGateway,
        reader: Reader,
        hasSession: Boolean = true,
        hasRows: suspend () -> Boolean = { false },
    ) = SyncEngine(outbox, state, gw, reader, { hasSession }, object : Clock { override fun nowMillis() = now },
        financialReader = NoopFinancialReader, financialWriter = NoopFinancialWriter,
        mergeWriter = NoopMergeWriter, hasLocalBusinessRows = hasRows,
    )

    @Test
    fun `three triggers share one upload while edits proceed and conflict actions wait`(): Unit = runBlocking {
        withTimeout(5000) {
            val box = FakeOutboxDao()
            box.insert(op("category", "cat1"))
            box.insert(op("category", "other", status = "CONFLICT", id = "retry"))
            val state = FakeStateDao().apply { link() }
            val reader = Reader().apply { categories["cat1"] = category() }
            val release = CompletableDeferred<Unit>()
            val gw = HandGateway().apply { beforeReply = { release.await() } }
            val passes = listOf(SyncTrigger.PERIODIC, SyncTrigger.FOREGROUND, SyncTrigger.MANUAL).map {
                async(start = CoroutineStart.UNDISPATCHED) { engine(box, state, gw, reader).runSyncPass(it) }
            }
            val retry = async(start = CoroutineStart.UNDISPATCHED) { engine(box, state, gw, reader).retryOp("retry") }
            assertThat(retry.isCompleted).isFalse()
            val edit = op("category", "offline", stamp = null)
            box.insert(edit)
            assertThat(box.rows).contains(edit)
            assertThat(gw.calls.count { it.method == "upsertMaster" }).isEqualTo(1)
            release.complete(Unit)
            passes.forEach { it.await() }
            assertThat(retry.await()).isTrue()
            assertThat(gw.calls.count { it.method == "upsertMaster" }).isEqualTo(1)
            assertThat(box.rows).contains(edit)
        }
    }

    @Test
    fun `identity change cancels active and queued work and restore retires old engines`(): Unit = runBlocking {
        withTimeout(5000) {
            val box = FakeOutboxDao()
            box.insert(op("category", "cat1"))
            val state = FakeStateDao().apply { link() }
            val reader = Reader().apply { categories["cat1"] = category() }
            val gw = HandGateway().apply { beforeReply = { CompletableDeferred<Unit>().await() } }
            val sync = engine(box, state, gw, reader)
            val active = async(start = CoroutineStart.UNDISPATCHED) { sync.runPushOnly() }
            val queued = async(start = CoroutineStart.UNDISPATCHED) { sync.discardUpload("category", "cat1") }
            StoreSync.changeLink { state.link(linkId) }
            active.join()
            queued.join()
            assertThat(active.isCancelled && queued.isCancelled).isTrue()
            assertThat(box.countPending()).isEqualTo(1)
            assertThat(state.rows).doesNotContainKey(SyncStateKeys.SYNC_LAST_PUSH_AT)
            StoreSync.changeLink(restore = true) {}
            expectThrows<CancellationException> { sync.runPushOnly() }
            gw.beforeReply = {}
            val fresh = engine(box, state, gw, reader)
            box.throwOnGates = true
            assertThat(fresh.runPushOnly().coverageFailed).isTrue()
            box.throwOnGates = false
            assertThat(fresh.runPushOnly().acked).isEqualTo(1)
            assertThat(fresh.runPushOnly().acked).isEqualTo(0)
        }
    }

    @Test
    fun `late successful reply cannot acknowledge after unlink or replacement`(): Unit = runBlocking {
        for (replacement in listOf(null, "replacement")) {
            val box = FakeOutboxDao()
            box.insert(op("category", "cat1"))
            val state = FakeStateDao().apply { link() }
            val gw = HandGateway().apply {
                beforeReply = {
                    state.deleteByKey("cloud_company_id")
                    state.link(replacement)
                }
            }
            val sync = engine(box, state, gw, Reader().apply { categories["cat1"] = category() })
            expectThrows<CancellationException> { sync.runSyncPass(SyncTrigger.PERIODIC) }
            assertThat(box.rows.single().status).isEqualTo("PENDING")
            assertThat(state.rows).doesNotContainKey(SyncStateKeys.SYNC_LAST_PUSH_AT)
        }
    }

    // ---------- entity factories ----------

    private fun company(id: String = "c1", cloudId: String? = "cloud-c1") = CompanyEntity(
        id = id, name = "Test Co", gstin = null, phone = null, email = null,
        addressLine1 = null, addressLine2 = null, city = null, state = null, stateCode = null,
        pincode = null, invoicePrefix = "INV", bankName = null, bankAccountHolder = null,
        bankAccountNumber = null, bankBranch = null, bankIfsc = null, shopType = null,
        onboardingCompletedAt = null, cloudCompanyId = cloudId, createdAt = 1L, updatedAt = 1L,
        rowVersion = 1L, deletedAt = null,
    )
    private fun category(id: String = "cat1") = CategoryEntity(
        id = id, companyId = linkId, name = "General", slug = "general", createdAt = 1L,
        updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun party(
        id: String = "p1", paise: Long = 1500L, date: String? = "2026-01-02", note: String? = "opening",
    ) = PartyEntity(
        id = id, companyId = linkId, name = "Acme", nameKey = "acme", partyType = "customer",
        parentGroup = "", balanceType = "debit", phone = null, phoneNormalized = null, email = null,
        address = null, city = null, state = null, stateCode = null, gstin = null,
        openingBalancePaise = paise, openingBalanceDate = date, openingBalanceNote = note,
        currentBalancePaise = 0L, contactPerson = null, notes = null, leadTimeDays = null,
        paymentTerms = null, minOrderQtyMilli = null, isActive = true, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun item(id: String = "i1", name: String = "Widget", attributes: String = "{}") = StockItemEntity(
        id = id, companyId = linkId, sku = "SKU-$id", barcode = null, barcodeKey = null, name = name,
        brand = null, modelNo = null, categoryId = "cat1", sourceName = "manual", hsnSac = null,
        gstRateBp = 1800L, unit = "pcs", currentStockMilli = 5000L, reorderPointMilli = 1000L,
        costPricePaise = 10000L, sellingPricePaise = 15000L, supplierId = null, status = "active",
        isStockTracked = true, attributesJson = attributes, presetKey = null,
        modelNoNotApplicable = false, needsReview = false, tallyGuid = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null,
    )
    private fun user(id: String = "u1", cloudId: String? = "cloud-u1") = LocalUserEntity(
        id = id, companyId = linkId, username = "admin", email = "a@b.c", displayName = "Admin",
        role = "admin", passwordHash = "h", passwordSalt = "s", passwordParams = "p",
        isActive = true, failedAttempts = 0, lockedUntil = null, lastLoginAt = null,
        createdAt = 1L, updatedAt = 1L, rowVersion = 1L, deletedAt = null, cloudUserId = cloudId,
    )

    private fun op(
        entityType: String, entityId: String, opType: String = "UPSERT", base: Long? = null,
        stamp: String? = linkId, status: String = "PENDING", attempt: Int = 0, next: Long = 0L,
        id: String = UUID.randomUUID().toString(), payload: String = "{}",
    ) = SyncOutboxEntity(
        opId = id, entityType = entityType, entityId = entityId, opType = opType,
        payloadJson = payload, baseRowVersion = base, createdAt = 1L, status = status,
        error = null, companyId = stamp, attemptCount = attempt, nextAttemptAt = next,
    )

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

    @Test fun fiveHundredOperationsUseOneCoverageSnapshot(): Unit = runBlocking {
        val box = FakeOutboxDao()
        val state = FakeStateDao().also { it.link() }
        val reader = Reader()
        val gateway = HandGateway()
        repeat(500) {
            val id = "cat$it"
            box.rows += op("category", id)
            reader.categories[id] = category().copy(id = id)
        }
        val engine = engine(box, state, gateway, reader)
        val start = System.nanoTime()
        val report = engine.runPushOnly()
        val elapsed = System.nanoTime() - start
        assertThat(report.acked).isEqualTo(500)
        assertThat(box.movementScans).isEqualTo(1)
        assertThat(gateway.calls).hasSize(500)
        println("SyncDrain operations=500 coverage=${box.movementScans} rpc=${gateway.calls.size} elapsedNs=$elapsed")
    }

    @Test fun failedUploadWithSuccessfulDeltaPreservesLastSuccess(): Unit = runBlocking {
        val box = FakeOutboxDao().also { it.rows += op("category", "cat1") }
        val state = FakeStateDao().also {
            it.link()
            it.put(SyncStateEntity(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT, now.toString(), now))
            it.put(SyncStateEntity(SyncStateKeys.SYNC_LAST_SUCCESS, "42", 42L))
        }
        val gw = HandGateway().also { it.defaultOutcome = RpcOutcome.Transport }
        val result = engine(box, state, gw, Reader().also { it.categories["cat1"] = category() })
            .runSyncPass(SyncTrigger.PERIODIC)
        assertThat(result.retry).isTrue()
        assertThat(state.rows[SyncStateKeys.SYNC_LAST_RESULT]?.value).isEqualTo("PUSH_FAILED")
        assertThat(state.rows[SyncStateKeys.SYNC_LAST_SUCCESS]?.value).isEqualTo("42")
    }

    @Test fun fiveHundredDeletesCommitTenCursors(): Unit = runBlocking {
        val log = (1L..500L).map { SyncChange(it, "categories", "c$it", "DELETE") }
        val gateway = object : ChangeLogPullTest.StubGateway() {
            override suspend fun fetchChangeLog(c: String, a: Long, l: Int) = log.filter { it.seq > a }.take(l)
        }
        val state = FakeStateDao()
        val result = ChangeLogPull.pullDelta(gateway, FakeOutboxDao(), NoopMergeWriter, state, linkId, 0L, now)
        assertThat(result.applied).isEqualTo(500)
        assertThat(result.cursorSeq).isEqualTo(500L)
        assertThat(state.cursorWrites).isEqualTo(10)
    }

    @Test fun lateTombstoneSurvivesSparseReplayAndLocalDeferral(): Unit = runBlocking {
        val state = FakeStateDao()
        val outbox = FakeOutboxDao()
        val log = mutableListOf(SyncChange(102L, "categories", "first", "DELETE"))
        val starts = mutableListOf<Long>()
        val gateway = object : ChangeLogPullTest.StubGateway() {
            override suspend fun fetchChangeLog(c: String, a: Long, l: Int): List<SyncChange> {
                starts += a
                return log.filter { it.seq > a }.sortedBy { it.seq }.take(l)
            }
        }
        val deletes = mutableListOf<String>()
        val writer = object : MergeWriter by NoopMergeWriter {
            override suspend fun delete(table: String, entityId: String) { deletes += entityId }
        }
        suspend fun pull(cursor: Long) =
            ChangeLogPull.pullDelta(gateway, outbox, writer, state, linkId, cursor, 100L)
        assertThat(pull(100).cursorSeq).isEqualTo(102L)
        log += SyncChange(101L, "categories", "late", "DELETE")
        log += SyncChange(9001L, "categories", "far", "DELETE")
        outbox.insert(op("category", "late"))
        assertThat(pull(102).cursorSeq).isEqualTo(102L)
        outbox.rows.clear()
        assertThat(pull(102).cursorSeq).isEqualTo(9001L)
        assertThat(pull(9001).cursorSeq).isEqualTo(9001L)
        assertThat(starts).containsExactly(0L, 0L, 0L, 8501L).inOrder()
        assertThat(deletes).containsExactly("first", "late", "far")
    }

    @Test fun deltaRechecksEditsBeforeApply() = pullRace(snapshot = false)

    @Test fun repairRechecksEditsBeforeUpsertAndAbsenceDelete() = pullRace(snapshot = true)

    private fun pullRace(snapshot: Boolean) = runBlocking {
        val outbox = FakeOutboxDao()
        val state = FakeStateDao()
        val cursor = SyncStateKeys.SYNC_CURSOR_SEQ
        state.put(SyncStateEntity(cursor, "7", 1L))
        val remote = obj("""{"id":"cat1","company_id":"$linkId","name":"Remote","slug":"remote","row_version":2}""")
        val gateway = object : ChangeLogPullTest.StubGateway() {
            override suspend fun maxChangeSeq(c: String) = 10L
            override suspend fun fetchCompanyById(id: String) =
                obj("""{"id":"$linkId","name":"Test Co","invoice_prefix":"INV","row_version":1}""")
            override suspend fun fetchPage(t: String, c: String, f: Int, to: Int) =
                if (t == "categories" && f == 0) listOf(remote) else emptyList()
            override suspend fun fetchChangeLog(c: String, a: Long, l: Int) = listOf(
                SyncChange(8L, "categories", "cat1", "UPDATE"),
                SyncChange(9L, "categories", "cat2", "DELETE"),
                SyncChange(10L, "invoice_items", "line", "DELETE"),
            ).filter { it.seq > a }
            override suspend fun fetchRowsByIds(t: String, c: String, ids: List<String>, col: String) = listOf(remote)
        }
        val edits = listOf(op("category", "cat1"), op("category", "cat2"), op("invoice", "new"))
        val local = mutableMapOf("cat1" to category(), "cat2" to category("cat2"))
        var parent: String? = "old"
        val preflight = CompletableDeferred<Unit>()
        val commit = async {
            preflight.await()
            local.replaceAll { _, row -> row.copy(name = "Local") }
            parent = "new"
            edits.forEach { outbox.insert(it) }
        }
        val writer = object : MergeWriter by NoopMergeWriter {
            override suspend fun <T> inTransaction(block: suspend () -> T): T {
                // Commit after preflight, immediately before acquiring the write transaction.
                preflight.complete(Unit)
                commit.await()
                return block()
            }
            override suspend fun current(table: String, entityId: String) = local[entityId]
            override suspend fun localRows(table: String) = when (table) {
                "categories" -> local.mapValues { 1L }
                "invoice_items" -> mapOf("line" to 1L)
                else -> emptyMap()
            }
            override suspend fun parentIdOf(table: String, entityId: String) = parent
            override suspend fun upsert(table: String, entity: Any) {
                if (entity is CategoryEntity) local[entity.id] = entity
            }
            override suspend fun delete(table: String, entityId: String) {
                if (table == "invoice_items") parent = null else local.remove(entityId)
            }
        }
        repeat(3) { attempt ->
            val dirty = attempt < 2
            if (!dirty) outbox.ack(edits.map { it.opId })
            val deferred = if (snapshot) {
                val result = SnapshotMerge(
                    CloudDownloader(gateway), gateway, writer, outbox, state, linkId, 100L,
                ).repair()
                assertThat(result.incomplete).isEqualTo(dirty)
                assertThat(state.getByKey(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT) == null)
                    .isEqualTo(dirty)
                result.deferred
            } else {
                val result = ChangeLogPull.pullDelta(gateway, outbox, writer, state, linkId, 7L, 100L)
                assertThat(result.failed).isFalse()
                result.deferred
            }
            assertThat(deferred).isEqualTo(if (dirty) 3 else 0)
            assertThat(state.getByKey(cursor)?.value).isEqualTo(if (dirty) "7" else "10")
            if (dirty) {
                assertThat(local.values.map { it.name }).containsExactly("Local", "Local")
                assertThat(parent).isEqualTo("new")
                assertThat(outbox.pending(10)).containsExactlyElementsIn(edits)
            }
        }
        assertThat(local.keys).containsExactly("cat1")
        assertThat(local["cat1"]?.name).isEqualTo("Remote")
        assertThat(parent).isNull()
        Unit
    }
    private inline fun <reified T : Throwable> expectThrows(block: () -> Unit): T {
        try { block() } catch (t: Throwable) {
            if (t is T) return t
            throw AssertionError("Expected ${T::class.java.name}, got ${t::class.java.name}", t)
        }
        throw AssertionError("Expected ${T::class.java.name} but nothing was thrown")
    }

    private fun report(acked: Int = 0, failed: Int = 0, conflicts: Int = 0, deferred: Int = 0,
                       skipped: Int = 0, paused: Boolean = false) =
        PushReport(acked, failed, conflicts, deferred, skipped, paused)

    // ---------- tests ----------

    @Test
    fun `ineligible without link makes zero gateway calls and leaves ops pending`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1")) }
        val state = FakeStateDao()
        val gw = HandGateway()

        val result = engine(outbox, state, gw, Reader()).runPushOnly()

        assertThat(result).isEqualTo(report())
        assertThat(gw.calls).isEmpty()
        assertThat(outbox.rows.single().status).isEqualTo("PENDING")
    }

    @Test
    fun `session seam false stays ineligible even with a linked company`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1")) }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway()

        assertThat(engine(outbox, state, gw, Reader(), hasSession = false).runPushOnly()).isEqualTo(report())
        assertThat(gw.calls).isEmpty()
        assertThat(outbox.rows.single().status).isEqualTo("PENDING")
    }

    @Test
    fun `session seam true with a linked company pushes`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1")) }
        val reader = Reader().also { it.parties["p1"] = party() }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway()

        assertThat(engine(outbox, state, gw, reader, hasSession = true).runPushOnly())
            .isEqualTo(report(acked = 1))
        // Wave #5: locally-created customer with opening debt upserts first, then
        // calls setOpeningDebt before the op is acked.
        assertThat(gw.calls.map { it.method }).containsExactly("upsertMaster", "setOpeningDebt").inOrder()
    }

    @Test
    fun `wrong company stamp and null stamp are deferred inert`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also {
            it.rows.add(op("party", "wrong", stamp = "other-company"))
            it.rows.add(op("category", "nullstamp", stamp = null))
        }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway()

        val result = engine(outbox, state, gw, Reader()).runPushOnly()

        assertThat(result).isEqualTo(report(deferred = 2))
        assertThat(gw.calls).isEmpty()
        assertThat(outbox.rows.map { it.status }).containsExactly("PENDING", "PENDING")
    }

    @Test
    fun `suspended and archived pause push with zero calls and retain ops`(): Unit = runBlocking {
        for (status in listOf("suspended", "archived")) {
            val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1")) }
            val state = FakeStateDao().also { it.link(status = status) }
            val gw = HandGateway()

            val result = engine(outbox, state, gw, Reader()).runPushOnly()

            assertThat(result).isEqualTo(report(paused = true))
            assertThat(gw.calls).isEmpty()
            assertThat(outbox.rows.single().status).isEqualTo("PENDING")
        }
    }

    @Test
    fun `transport backoff schedule caps at one hour`(): Unit = runBlocking {
        val outbox = FakeOutboxDao()
        val reader = Reader()
        val attempts = listOf(0, 1, 2, 3)
        attempts.forEachIndexed { i, attempt ->
            val id = "i$i"
            outbox.rows.add(op("stock_item", id, status = if (attempt == 0) "PENDING" else "FAILED",
                attempt = attempt, next = if (attempt == 0) 0L else now - 1L))
            reader.items[id] = item(id)
        }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway().also { it.defaultOutcome = RpcOutcome.Transport }

        val result = engine(outbox, state, gw, reader).runPushOnly()

        assertThat(result).isEqualTo(report(failed = 4))
        val expectedDelays = listOf(60_000L, 300_000L, 900_000L, 3_600_000L)
        outbox.rows.forEachIndexed { i, row ->
            assertThat(row.status).isEqualTo("FAILED")
            assertThat(row.attemptCount).isEqualTo(attempts[i] + 1)
            assertThat(row.nextAttemptAt - now in expectedDelays[i] * 4 / 5..expectedDelays[i]).isTrue()
            assertThat(row.error).isEqualTo("Transport")
        }
    }

    @Test
    fun `rejection marks conflict and is never retried automatically`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1")) }
        val reader = Reader().also { it.parties["p1"] = party() }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway().also { it.upsert = { _, _ -> RpcOutcome.Rejected("admin only") } }
        val engine = engine(outbox, state, gw, reader)

        assertThat(engine.runPushOnly()).isEqualTo(report(conflicts = 1))
        assertThat(outbox.rows.single().status).isEqualTo("CONFLICT")
        assertThat(outbox.rows.single().error).isEqualTo("admin only")

        val callsAfterFirst = gw.calls.size
        assertThat(engine.runPushOnly()).isEqualTo(report())
        assertThat(gw.calls).hasSize(callsAfterFirst)
    }

    @Test
    fun `version mismatch marks conflict with verbatim prefix message`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1", base = 5L)) }
        val reader = Reader().also { it.parties["p1"] = party() }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway().also { it.upsert = { _, _ -> versionMismatch("row changed on server") } }

        assertThat(engine(outbox, state, gw, reader).runPushOnly()).isEqualTo(report(conflicts = 1))
        assertThat(outbox.rows.single().error).isEqualTo("$OUTCOME_VERSION_MISMATCH row changed on server")
    }

    @Test
    fun `local-only company and user are skipped without ack while others push`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also {
            it.rows.add(op("company", "c1"))
            it.rows.add(op("user", "u1"))
            it.rows.add(op("party", "p1"))
        }
        val reader = Reader().also {
            it.companies["c1"] = company(cloudId = null)
            it.users["u1"] = user(cloudId = null)
            it.parties["p1"] = party()
        }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway()

        val result = engine(outbox, state, gw, reader).runPushOnly()

        assertThat(result).isEqualTo(report(acked = 1, skipped = 2))
        assertThat(gw.calls.map { it.method }).containsExactly("upsertMaster", "setOpeningDebt").inOrder()
        assertThat(outbox.rows.map { it.entityType to it.status })
            .containsExactly("company" to "PENDING", "user" to "PENDING")
    }

    @Test
    fun `successful push stamps sync last push at`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("category", "cat1", stamp = linkId)) }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway()
        val engine = engine(outbox, state, gw, Reader().also { it.categories["cat1"] = category() })

        assertThat(engine.runPushOnly().acked).isEqualTo(1)

        assertThat(state.rows[SyncStateKeys.SYNC_LAST_PUSH_AT]?.value).isEqualTo(now.toString())
    }

    @Test
    fun `mixed null plus relinked stamp group pushes stamped ops and defers only null stamp`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also {
            it.rows.add(op("category", "cat1", stamp = linkId, id = "op-link"))
            it.rows.add(op("category", "cat1", stamp = null, id = "op-null"))
        }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway()
        val reader = Reader().also { it.categories["cat1"] = category() }

        val report = engine(outbox, state, gw, reader).runPushOnly()

        assertThat(report.acked).isEqualTo(1)
        assertThat(report.deferred).isEqualTo(1)
        assertThat(gw.calls.map { it.method }).containsExactly("upsertMaster")
        assertThat(outbox.rows.single().opId).isEqualTo("op-null")
        assertThat(outbox.rows.single().companyId).isNull()
    }

    @Test
    fun `legacy guard fires only when bootstrapped marker absent and local rows exist`(): Unit = runBlocking {
        val outbox = FakeOutboxDao()
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway().also {
            it.maxSeq = 50L
            it.minSeq = 1L
        }
        var rows = true
        val engine = engine(outbox, state, gw, Reader(), hasRows = { rows })

        engine.runSyncPass(SyncTrigger.PERIODIC)
        assertThat(state.rows[SyncStateKeys.SYNC_CURSOR_SEQ]?.value).isEqualTo("50")
        assertThat(state.rows[SyncStateKeys.SYNC_BOOTSTRAPPED]?.value).isEqualTo("1")

        // Marker present: even with local rows and a zeroed cursor the guard must not re-bootstrap.
        state.rows[SyncStateKeys.SYNC_CURSOR_SEQ] = SyncStateEntity(SyncStateKeys.SYNC_CURSOR_SEQ, "0", 1L)
        gw.calls.clear()
        rows = true
        engine.runSyncPass(SyncTrigger.PERIODIC)
        assertThat(gw.calls.none { it.method == "maxChangeSeq" }).isTrue()
    }

    @Test
    fun `jsonNull opening fields are equivalent to null and do not call debt`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1", base = 5L)) }
        val reader = Reader().also { it.parties["p1"] = party(paise = 0L, date = null, note = null) }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway().also {
            it.partyRows = {
                listOf(obj("""{"opening_balance":"0.00","opening_balance_date":null,"opening_balance_note":null}"""))
            }
        }

        assertThat(engine(outbox, state, gw, reader).runPushOnly()).isEqualTo(report(acked = 1))
        assertThat(gw.calls.map { it.method }).containsExactly("fetchRowsByIds", "upsertMaster").inOrder()
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `absent imported user delete uses cloud id from oldest op payload and acks`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also {
            it.rows.add(op("user", "u1", opType = "DELETE", base = 4L,
                payload = """{"cloudUserId":"cloud-u1"}""", id = "op-1"))
            it.rows.add(op("user", "u1", opType = "DELETE", base = 4L,
                payload = """{"cloudUserId":"cloud-u1"}""", id = "op-2"))
        }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway()

        assertThat(engine(outbox, state, gw, Reader()).runPushOnly()).isEqualTo(report(acked = 2))
        assertThat(gw.calls.single().method).isEqualTo("deleteMasterRow")
        assertThat(gw.calls.single().arg("table")).isEqualTo("user_profiles")
        assertThat(gw.calls.single().arg("id")).isEqualTo("cloud-u1")
        assertThat(gw.calls.single().arg("expected")).isEqualTo("4")
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `absent local only user delete acks silently without gateway call`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also {
            it.rows.add(op("user", "u1", opType = "DELETE",
                payload = """{"cloudUserId":null}"""))
        }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway()

        assertThat(engine(outbox, state, gw, Reader()).runPushOnly()).isEqualTo(report(acked = 1))
        assertThat(gw.calls).isEmpty()
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `absent imported user without derivable cloud id stays inert`(): Unit = runBlocking {
        for (payload in listOf("{}", "NOT-JSON")) {
            val outbox = FakeOutboxDao().also {
                it.rows.add(op("user", "u1", opType = "DELETE", payload = payload))
            }
            val state = FakeStateDao().also { it.link() }
            val gw = HandGateway()

            assertThat(engine(outbox, state, gw, Reader()).runPushOnly())
                .isEqualTo(report(skipped = 1))
            assertThat(gw.calls).isEmpty()
            assertThat(outbox.rows.single().status).isEqualTo("PENDING")
        }
    }

    @Test
    fun `absent company group remains inert because no company delete writer exists`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also {
            it.rows.add(op("company", "c1", opType = "DELETE"))
        }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway()

        assertThat(engine(outbox, state, gw, Reader()).runPushOnly())
            .isEqualTo(report(skipped = 1))
        assertThat(gw.calls).isEmpty()
        assertThat(outbox.rows.single().status).isEqualTo("PENDING")
    }
    @Test
    fun `coalesced edits produce one upsert with latest state and oldest base version`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also {
            it.rows.add(op("stock_item", "i1", base = 1L, id = "op-1"))
            it.rows.add(op("stock_item", "i1", base = 2L, id = "op-2"))
            it.rows.add(op("stock_item", "i1", base = 3L, id = "op-3"))
        }
        val reader = Reader().also { it.items["i1"] = item(name = "Latest") }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway()

        val result = engine(outbox, state, gw, reader).runPushOnly()

        assertThat(result).isEqualTo(report(acked = 3))
        assertThat(gw.calls).hasSize(1)
        assertThat(gw.calls.single().arg("table")).isEqualTo("stock_items")
        assertThat(gw.calls.single().arg("expected")).isEqualTo("1")
        assertThat(gw.calls.single().arg("row")).contains("Latest")
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `delete group with absent local entity calls deleteMasterRow and acks`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1", opType = "DELETE", base = 7L)) }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway()

        val result = engine(outbox, state, gw, Reader()).runPushOnly()

        assertThat(result).isEqualTo(report(acked = 1))
        assertThat(gw.calls.single().method).isEqualTo("deleteMasterRow")
        assertThat(gw.calls.single().arg("table")).isEqualTo("parties")
        assertThat(gw.calls.single().arg("id")).isEqualTo("p1")
        assertThat(gw.calls.single().arg("expected")).isEqualTo("7")
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `opening debt comparison calls debt before upsert when server differs`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1", base = 5L)) }
        val reader = Reader().also { it.parties["p1"] = party() }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway().also {
            var fetches = 0
            it.partyRows = {
                fetches++
                if (fetches == 1) {
                    listOf(obj("""{"opening_balance":"10.00","opening_balance_date":"2026-01-01","opening_balance_note":null}"""))
                } else {
                    listOf(obj("""{"opening_balance":"15.00","opening_balance_date":"2026-01-02","opening_balance_note":"opening","row_version":9}"""))
                }
            }
        }

        val result = engine(outbox, state, gw, reader).runPushOnly()

        assertThat(result).isEqualTo(report(acked = 1))
        assertThat(gw.calls.map { it.method })
            .containsExactly("fetchRowsByIds", "setOpeningDebt", "fetchRowsByIds", "upsertMaster").inOrder()
        val debt = gw.calls[1]
        assertThat(debt.arg("partyId")).isEqualTo("p1")
        assertThat(debt.arg("amount")).isEqualTo("15.00")
        assertThat(debt.arg("date")).isEqualTo("2026-01-02")
        assertThat(debt.arg("note")).isEqualTo("opening")
        assertThat(gw.calls[3].arg("expected")).isEqualTo("9")
        assertThat(gw.calls[3].arg("row")).doesNotContain("opening_balance")
    }

    @Test
    fun `opening debt comparison with equal values skips debt call`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1", base = 5L)) }
        val reader = Reader().also { it.parties["p1"] = party() }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway().also {
            it.partyRows = { listOf(obj("""{"opening_balance":"15.00","opening_balance_date":"2026-01-02","opening_balance_note":"opening"}""")) }
        }

        assertThat(engine(outbox, state, gw, reader).runPushOnly()).isEqualTo(report(acked = 1))
        assertThat(gw.calls.map { it.method }).containsExactly("fetchRowsByIds", "upsertMaster").inOrder()
    }

    @Test
    fun `unconditional create party with opening debt upserts then calls setOpeningDebt before ack`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1")) }
        val reader = Reader().also { it.parties["p1"] = party() }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway()

        assertThat(engine(outbox, state, gw, reader).runPushOnly()).isEqualTo(report(acked = 1))
        // Wave #5 (i): row must exist before debt RPC; unconditional upsert first.
        assertThat(gw.calls.map { it.method }).containsExactly("upsertMaster", "setOpeningDebt").inOrder()
        assertThat(gw.calls.first().arg("expected")).isNull()
        assertThat(gw.calls.last().arg("amount")).isEqualTo("15.00")
    }

    @Test
    fun `unconditional create party with zero opening debt skips setOpeningDebt`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1")) }
        val reader = Reader().also { it.parties["p1"] = party(paise = 0L, date = null, note = null) }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway()

        assertThat(engine(outbox, state, gw, reader).runPushOnly()).isEqualTo(report(acked = 1))
        assertThat(gw.calls.map { it.method }).containsExactly("upsertMaster")
    }

    @Test
    fun `locally created party create debt transport failure retries and dedupes upsert`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1")) }
        val reader = Reader().also { it.parties["p1"] = party() }
        val state = FakeStateDao().also { it.link() }
        var failDebt = true
        val gw = HandGateway().also {
            it.debt = { _, _, _, _ ->
                if (failDebt) RpcOutcome.Transport else RpcOutcome.Applied(Json.parseToJsonElement("{}") as JsonObject)
            }
        }

        val first = engine(outbox, state, gw, reader).runPushOnly()
        assertThat(first.failed).isEqualTo(1)
        assertThat(outbox.rows.single().status).isEqualTo("FAILED")
        assertThat(gw.calls.map { it.method }).containsExactly("upsertMaster", "setOpeningDebt").inOrder()

        // Retry after backoff: upsert is unconditional (PK dedupe), then debt succeeds.
        failDebt = false
        gw.calls.clear()
        outbox.updateStatus(outbox.rows.single().opId, "PENDING", null)
        val second = engine(outbox, state, gw, reader).runPushOnly()
        assertThat(second.acked).isEqualTo(1)
        assertThat(gw.calls.map { it.method }).containsExactly("upsertMaster", "setOpeningDebt").inOrder()
        assertThat(outbox.rows).isEmpty()
    }

    @Test
    fun `lost opening debt response retry refreshes expected version and upserts clean`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1", base = 5L)) }
        val reader = Reader().also { it.parties["p1"] = party() }
        val state = FakeStateDao().also { it.link() }
        // Attempt 1: server differs -> debt RPC succeeds server-side but response is lost
        // (Transport). Attempt 2: server opening now matches and row_version bumped to 6;
        // retry must refresh expected=6 and upsert clean (no VERSION_MISMATCH conflict).
        var attempt = 0
        val gw = HandGateway().also {
            it.partyRows = {
                if (attempt == 0) {
                    listOf(obj("""{"id":"p1","opening_balance":"0.00","row_version":5}"""))
                } else {
                    listOf(obj("""{"opening_balance":"15.00","opening_balance_date":"2026-01-02","opening_balance_note":"opening","row_version":6}"""))
                }
            }
            it.debt = { _, _, _, _ -> attempt++; RpcOutcome.Transport }
        }

        val first = engine(outbox, state, gw, reader).runPushOnly()
        assertThat(first.failed).isEqualTo(1)
        assertThat(outbox.rows.single().status).isEqualTo("FAILED")

        outbox.updateStatus(outbox.rows.single().opId, "PENDING", null)
        gw.calls.clear()
        val second = engine(outbox, state, gw, reader).runPushOnly()
        assertThat(second.acked).isEqualTo(1)
        assertThat(second.conflicts).isEqualTo(0)
        assertThat(gw.calls.map { it.method }).containsExactly("fetchRowsByIds", "upsertMaster").inOrder()
        assertThat(gw.calls.last().arg("expected")).isEqualTo("6")
        assertThat(gw.calls.none { it.method == "setOpeningDebt" }).isTrue()
    }

    @Test
    fun `opening debt rejection conflicts whole group without upsert`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also {
            it.rows.add(op("party", "p1", base = 5L, id = "op-1"))
            it.rows.add(op("party", "p1", base = 6L, id = "op-2"))
        }
        val reader = Reader().also { it.parties["p1"] = party() }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway().also {
            it.partyRows = { listOf(obj("""{"opening_balance":"10.00"}""")) }
            it.debt = { _, _, _, _ -> RpcOutcome.Rejected("admin only") }
        }

        assertThat(engine(outbox, state, gw, reader).runPushOnly()).isEqualTo(report(conflicts = 2))
        assertThat(gw.calls.map { it.method }).containsExactly("fetchRowsByIds", "setOpeningDebt").inOrder()
        assertThat(outbox.rows.map { it.status }).containsExactly("CONFLICT", "CONFLICT")
    }

    @Test
    fun `opening debt transport fails whole group with backoff and no upsert`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1", base = 5L)) }
        val reader = Reader().also { it.parties["p1"] = party() }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway().also {
            it.partyRows = { listOf(obj("""{"opening_balance":"10.00"}""")) }
            it.debt = { _, _, _, _ -> RpcOutcome.Transport }
        }

        assertThat(engine(outbox, state, gw, reader).runPushOnly()).isEqualTo(report(failed = 1))
        assertThat(gw.calls.map { it.method }).containsExactly("fetchRowsByIds", "setOpeningDebt").inOrder()
        assertThat(outbox.rows.single().nextAttemptAt - now in 48_000L..60_000L).isTrue()
    }

    @Test
    fun `malformed server opening balance fails group with mapping error`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1", base = 5L)) }
        val reader = Reader().also { it.parties["p1"] = party() }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway().also {
            it.partyRows = { listOf(obj("""{"opening_balance":"not-money"}""")) }
        }

        assertThat(engine(outbox, state, gw, reader).runPushOnly()).isEqualTo(report(failed = 1))
        assertThat(gw.calls.map { it.method }).containsExactly("fetchRowsByIds")
        assertThat(outbox.rows.single().error).startsWith("mapping")
    }
    @Test
    fun `builder exception fails its group and other groups still proceed`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also {
            it.rows.add(op("stock_item", "bad"))
            it.rows.add(op("stock_item", "good"))
        }
        val reader = Reader().also {
            it.items["bad"] = item("bad", attributes = "{\"broken\":")
            it.items["good"] = item("good")
        }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway()

        val result = engine(outbox, state, gw, reader).runPushOnly()

        assertThat(result).isEqualTo(report(acked = 1, failed = 1))
        val failed = outbox.rows.single()
        assertThat(failed.entityId).isEqualTo("bad")
        assertThat(failed.status).isEqualTo("FAILED")
        assertThat(failed.error).startsWith("mapping")
        assertThat(gw.calls).hasSize(1)
        assertThat(gw.calls.single().arg("row")).contains("good")
    }

    @Test
    fun `cancellation is rethrown and never marked`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1")) }
        val reader = Reader().also { it.parties["p1"] = party() }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway().also { it.throwCancellationOnUpsert = true }

        val thrown = expectThrows<CancellationException> { engine(outbox, state, gw, reader).runPushOnly() }
        assertThat(thrown.message).isEqualTo("cancelled")
        assertThat(outbox.rows.single().status).isEqualTo("PENDING")
    }

    @Test
    fun `financial operations are deferred untouched`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("invoice", "inv1")) }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway()

        assertThat(engine(outbox, state, gw, Reader()).runPushOnly()).isEqualTo(report(deferred = 1))
        assertThat(gw.calls).isEmpty()
        assertThat(outbox.rows.single().status).isEqualTo("PENDING")
    }

    @Test
    fun `retry moves conflict to pending and discard deletes all non-terminal rows`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also {
            it.rows.add(op("party", "p1", id = "conflict-op", status = "CONFLICT"))
            it.rows.add(op("party", "p2", id = "pending-op"))
            it.rows.add(op("party", "p2", id = "failed-op", status = "FAILED", next = now - 1))
            it.rows.add(op("party", "p2", id = "conflict-op-2", status = "CONFLICT"))
        }
        val state = FakeStateDao().also { it.link() }
        val engine = engine(outbox, state, HandGateway(), Reader())

        assertThat(engine.retryOp("conflict-op")).isTrue()
        assertThat(outbox.rows.first { it.opId == "conflict-op" }.status).isEqualTo("PENDING")
        assertThat(engine.retryOp("conflict-op")).isFalse()
        assertThat(engine.retryOp("missing")).isFalse()

        assertThat(engine.discardUpload("party", "p2")).isEqualTo(3)
        assertThat(outbox.rows.map { it.opId }).containsExactly("conflict-op")
    }

    @Test
    fun `runSyncPass reports stored cursor and no pull in Task 5`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1")) }
        val reader = Reader().also { it.parties["p1"] = party() }
        val state = FakeStateDao().also {
            it.link()
            it.rows[SyncStateKeys.SYNC_CURSOR_SEQ] = SyncStateEntity(SyncStateKeys.SYNC_CURSOR_SEQ, "42", 1L)
        }
        val gw = HandGateway()

        val result = engine(outbox, state, gw, reader).runSyncPass(SyncTrigger.MANUAL)

        assertThat(result.push).isEqualTo(report(acked = 1))
        assertThat(result.pullApplied).isEqualTo(0)
        assertThat(result.pulledDeferred).isEqualTo(0)
        assertThat(result.cursorSeq).isEqualTo(42L)
    }

    @Test
    fun `legacy imported store bootstraps cursor before replaying log`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also { it.rows.add(op("party", "p1")) }
        val state = FakeStateDao().also {
            it.link()
            // Legacy shape: rows present, cursor 0 (absent), no verified stamp.
            it.rows[SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT] =
                SyncStateEntity(SyncStateKeys.SYNC_SNAPSHOT_VERIFIED_AT, now.toString(), now)
        }
        val gw = HandGateway().also {
            it.maxSeq = 1100L
            it.minSeq = 1100L
        }

        val result = engine(outbox, state, gw, Reader(), hasRows = { true })
            .runSyncPass(SyncTrigger.MANUAL)

        // Seed to the head, then request only its 500-sequence overlap.
        assertThat(state.rows[SyncStateKeys.SYNC_CURSOR_SEQ]?.value).isEqualTo("1100")
        assertThat(result.cursorSeq).isEqualTo(1100L)
        assertThat(gw.calls.filter { it.method == "fetchChangeLog" && it.arg("after") == "0" }).isEmpty()
        assertThat(gw.calls.filter { it.method == "fetchChangeLog" }.map { it.arg("after") })
            .containsExactly("600")
        // Guard is inert when the store is empty (fresh import of an empty company).
        val emptyState = FakeStateDao().also { it.link() }
        val emptyGw = HandGateway().also { it.maxSeq = 0L }
        engine(FakeOutboxDao(), emptyState, emptyGw, Reader(), hasRows = { false })
            .runSyncPass(SyncTrigger.PERIODIC)
        assertThat(emptyState.rows[SyncStateKeys.SYNC_CURSOR_SEQ]).isNull()
    }

    @Test
    fun `pendingCount reflects actionable rows only`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also {
            it.rows.add(op("party", "p1"))
            it.rows.add(op("party", "p2", status = "FAILED", next = now + 1000))
            it.rows.add(op("party", "p3", status = "CONFLICT"))
        }
        assertThat(engine(outbox, FakeStateDao(), HandGateway(), Reader()).pendingCount()).isEqualTo(2)
    }
    @Test
    fun `coverage failure yields empty report with zero gateway calls`(): Unit = runBlocking {
        val outbox = FakeOutboxDao().also {
            it.throwOnGates = true
            it.rows.add(op("party", "p1"))
        }
        val state = FakeStateDao().also { it.link() }
        val gw = HandGateway()
        val result = engine(outbox, state, gw, Reader()).runSyncPass(SyncTrigger.PERIODIC)
        assertThat(result.push).isEqualTo(SyncEngine.EMPTY_REPORT.copy(coverageFailed = true))
        assertThat(result.pullApplied).isEqualTo(0)
        assertThat(gw.calls).isEmpty() // coverage runs before any gateway call
        assertThat(state.rows[SyncStateKeys.SYNC_LAST_ERROR]?.value).isEqualTo("coverage")
        assertThat(outbox.rows).hasSize(1)
    }
}
