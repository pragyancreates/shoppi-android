package com.shoppi.data.cloud

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import com.shoppi.data.cloud.sync.PushPayloads
import com.shoppi.data.cloud.sync.RpcOutcome
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Test

private fun ids(rows: List<JsonObject>): List<String> = rows.map { (it["id"] as JsonPrimitive).content }

private fun companyRow(): JsonObject = buildJsonObject {
    put("id", JsonPrimitive("company-1"))
    put("name", JsonPrimitive("Synthetic Store"))
}

/**
 * M22 Task 3: paged download boundary tests (web `fetchAllRows` parity,
 * 1000-row pages). The fake gateway records every range request so an
 * off-by-one that drops or duplicates the boundary row is visible.
 * All identifiers are synthetic.
 */
class CloudDownloaderPagingTest {

    private fun row(id: String): JsonObject = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("company_id", JsonPrimitive("company-1"))
    }

    private fun fakeGateway(
        itemRows: List<JsonObject> = emptyList(),
        categoryRows: List<JsonObject> = emptyList(),
        counts: Map<String, Int> = emptyMap(),
    ) = FakeGateway(
        rows = mapOf(
            "stock_items" to itemRows,
            "categories" to categoryRows,
            "user_profiles" to emptyList(),
            "company_presets" to emptyList(),
            "company_custom_presets" to emptyList(),
            "parties" to emptyList(),
        ),
        counts = counts,
    )

    @Test fun `zero rows yields empty bundle and a single initial page`(): Unit = runBlocking {
        val gateway = fakeGateway()
        val downloader = CloudDownloader(gateway)

        val download = downloader.downloadMasterAndCounts("company-1") {}

        assertThat(download.items).isEmpty()
        assertThat(download.parties).isEmpty()
        assertThat(download.categories).isEmpty()
        assertThat(download.counts.isEmpty).isTrue()
        assertThat(gateway.pageCalls("stock_items")).containsExactly(0 to 999)
        assertThat(gateway.countCalls).containsExactly(
            "stock_items", "parties", "invoices", "vouchers", "purchase_orders", "stock_movements",
        )
    }

    @Test fun `999 rows are downloaded in one page`(): Unit = runBlocking {
        val rows = (1..999).map { row("item-$it") }
        val gateway = fakeGateway(itemRows = rows, counts = mapOf("stock_items" to 999))

        val download = CloudDownloader(gateway).downloadMasterAndCounts("company-1") {}

        assertThat(download.items.map { it.id }).containsExactlyElementsIn(ids(rows)).inOrder()
        assertThat(gateway.pageCalls("stock_items")).containsExactly(0 to 999)
    }

    @Test fun `exactly 1000 rows fetches a trailing empty page then stops`(): Unit = runBlocking {
        val rows = (1..1000).map { row("item-$it") }
        val gateway = fakeGateway(itemRows = rows, counts = mapOf("stock_items" to 1000))

        val download = CloudDownloader(gateway).downloadMasterAndCounts("company-1") {}

        assertThat(download.items.map { it.id }).containsExactlyElementsIn(ids(rows)).inOrder()
        // I1: a full page always fetches one more; total never terminates paging.
        assertThat(gateway.pageCalls("stock_items")).containsExactly(0 to 999, 1000 to 1999)
    }

    @Test fun `stale low count does not truncate the downloaded rows`(): Unit = runBlocking {
        val rows = (1..1200).map { row("item-$it") }
        // Count says 500 although 1200 rows exist (rows added after count).
        val gateway = fakeGateway(itemRows = rows, counts = mapOf("stock_items" to 500))

        val download = CloudDownloader(gateway).downloadMasterAndCounts("company-1") {}

        assertThat(gateway.pageCalls("stock_items")).containsExactly(0 to 999, 1000 to 1999)
        assertThat(download.items.map { it.id }).containsExactlyElementsIn(ids(rows)).inOrder()
        assertThat(download.items).hasSize(1200)
    }

    @Test fun `missing count fallback of zero does not cap the download`(): Unit = runBlocking {
        val rows = (1..1200).map { row("item-$it") }
        // Explicit 0 simulates the production missing-count fallback
        // (`countOrNull() ?: 0`). It must only affect progress, never termination.
        val gateway = fakeGateway(itemRows = rows, counts = mapOf("stock_items" to 0))

        val download = CloudDownloader(gateway).downloadMasterAndCounts("company-1") {}

        assertThat(download.counts.items).isEqualTo(0)
        assertThat(download.items).hasSize(1200)
        assertThat(gateway.pageCalls("stock_items")).containsExactly(0 to 999, 1000 to 1999)
    }

    @Test fun `1001 rows make two contiguous pages without duplicates`(): Unit = runBlocking {
        val rows = (1..1001).map { row("item-$it") }
        val gateway = fakeGateway(itemRows = rows, counts = mapOf("stock_items" to 1001))

        val download = CloudDownloader(gateway).downloadMasterAndCounts("company-1") {}

        assertThat(gateway.pageCalls("stock_items")).containsExactly(0 to 999, 1000 to 1999)
        assertThat(download.items.map { it.id }).containsExactlyElementsIn(ids(rows)).inOrder()
        assertThat(download.items.map { it.id }.toSet()).hasSize(1001)
    }

    @Test fun `unknown-count table pages until a short page and keeps order`(): Unit = runBlocking {
        val rows = (1..2500).map { row("cat-$it") }
        val gateway = fakeGateway(categoryRows = rows)

        val download = CloudDownloader(gateway).downloadMasterAndCounts("company-1") {}

        assertThat(gateway.pageCalls("categories")).containsExactly(0 to 999, 1000 to 1999, 2000 to 2999)
        assertThat(download.categories.map { it.id }).containsExactlyElementsIn(ids(rows)).inOrder()
    }

    @Test fun `progress reports downloaded count and known totals`(): Unit = runBlocking {
        val rows = (1..1001).map { row("item-$it") }
        val gateway = fakeGateway(itemRows = rows, counts = mapOf("stock_items" to 1001))
        val progress = mutableListOf<CloudDownloadProgress>()

        CloudDownloader(gateway).downloadMasterAndCounts("company-1") { progress += it }

        assertThat(progress.filter { it.entityKind == "stock_items" })
            .containsExactly(
                CloudDownloadProgress("stock_items", 1000, 1001),
                CloudDownloadProgress("stock_items", 1001, 1001),
            ).inOrder()
        assertThat(progress.first { it.entityKind == "companies" })
            .isEqualTo(CloudDownloadProgress("companies", 1, 1))
    }

    private class FakeGateway(
        private val rows: Map<String, List<JsonObject>>,
        private val counts: Map<String, Int>,
    ) : CloudGateway {
        private val calls = mutableListOf<Triple<String, Int, Int>>()
        val countCalls = mutableListOf<String>()

        fun pageCalls(table: String): List<Pair<Int, Int>> = calls
            .filter { it.first == table }
            .map { it.second to it.third }

        override suspend fun signInWithPassword(email: String, password: String): GatewayAuthResult =
            GatewayAuthResult.InvalidCredentials

        override suspend fun signInWithGoogleIdToken(idToken: String): GatewayAuthResult =
            throw UnsupportedOperationException("T8 seam unused by downloader tests")

        override suspend fun fetchProfileAndCompany(authUserId: String): Pair<CloudProfile?, CloudCompanySnapshot?> =
            null to null

        override suspend fun isMaintenanceMode(): Boolean = false

        // Fix round 1 / Important 2: display-only seam; T3 download tests never call it.
        override suspend fun currentUserEmail(): String? = null

        override suspend fun revokeSession() {}

        override suspend fun fetchCompanyById(companyId: String): JsonObject = companyRow()

        override suspend fun fetchPage(table: String, companyId: String, from: Int, to: Int): List<JsonObject> {
            calls += Triple(table, from, to)
            val all = rows[table].orEmpty()
            if (from >= all.size) return emptyList()
            return all.subList(from, minOf(to + 1, all.size))
        }

        override suspend fun fetchCount(table: String, companyId: String): Int {
            countCalls += table
            return counts[table] ?: rows[table].orEmpty().size
        }

        // ---- M23 Task 4 write surface: unused by these M22 suites ----
        override suspend fun upsertMaster(table: String, row: JsonObject, expectedVersion: Long?): RpcOutcome =
            RpcOutcome.Transport

        override suspend fun deleteMasterRow(table: String, id: String, expectedVersion: Long?): RpcOutcome =
            RpcOutcome.Transport

        override suspend fun createInvoiceV2(
            payload: JsonObject,
            items: JsonArray,
            idempotencyKey: String,
            clientInvoiceId: String,
        ): RpcOutcome = RpcOutcome.Transport

        override suspend fun deleteInvoiceRpc(invoiceId: String): RpcOutcome = RpcOutcome.Transport

        override suspend fun createReceiptV2(
            payload: JsonObject,
            idempotencyKey: String,
            clientVoucherId: String,
        ): RpcOutcome = RpcOutcome.Transport

        override suspend fun deleteReceiptRpc(voucherId: String): RpcOutcome = RpcOutcome.Transport

        override suspend fun setOpeningDebt(
            partyId: String,
            amountRupees: String,
            dateIso: String,
            note: String?,
        ): RpcOutcome = RpcOutcome.Transport

        override suspend fun createPurchaseOrderV2(
            payload: JsonObject,
            items: JsonArray,
            idempotencyKey: String,
            clientPoId: String,
        ): RpcOutcome = RpcOutcome.Transport

        override suspend fun updatePurchaseOrderRpc(
            poId: String,
            payload: JsonObject,
            items: JsonArray,
        ): RpcOutcome = RpcOutcome.Transport

        override suspend fun cancelPurchaseOrderRpc(poId: String): RpcOutcome = RpcOutcome.Transport

        override suspend fun receivePurchaseOrderV2(
            poId: String,
            items: JsonArray,
            idempotencyKey: String,
            notes: String?,
            clientReceiptId: String,
        ): RpcOutcome = RpcOutcome.Transport

        override suspend fun recordMovementV2(call: PushPayloads.MovementCall): RpcOutcome =
            RpcOutcome.Transport

        override suspend fun fetchChangeLog(companyId: String, afterSeq: Long, limit: Int): List<SyncChange> =
            emptyList()

        override suspend fun fetchRowsByIds(
            table: String,
            companyId: String,
            ids: List<String>,
            idColumn: String,
        ): List<JsonObject> = emptyList()

        override suspend fun minChangeSeq(companyId: String): Long? = null
        override suspend fun maxChangeSeq(companyId: String): Long = 0L
    }
}
