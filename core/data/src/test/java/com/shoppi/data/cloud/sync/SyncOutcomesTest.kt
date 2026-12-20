package com.shoppi.data.cloud.sync

import com.google.common.truth.Truth.assertThat

import com.shoppi.data.cloud.SyncChange
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * M23 Task 4: pure outcome taxonomy tests (red-first).
 *
 * The applied 00058 v2 functions return JSON objects for all RPCs except
 * record_stock_movement_v2, which returns a numeric scalar. Parsers must be
 * defensive (missing keys -> Rejected, never throw) so the sync engine can
 * classify every response without SDK exceptions escaping.
 */
class SyncOutcomesTest {

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

    private inline fun <reified T : Throwable> expectThrows(block: () -> Unit): T {
        try {
            block()
        } catch (t: Throwable) {
            if (t is T) return t
            throw AssertionError("Expected ${T::class.java.name}, got ${t::class.java.name}", t)
        }
        throw AssertionError("Expected ${T::class.java.name} but nothing was thrown")
    }

    @Test
    fun `invoice applied when success and not duplicate`() {
        val body = obj("""{"success":true,"duplicate":false,"invoice_id":"inv-1","line_ids":["l-1"]}""")

        val outcome = invoiceOutcome(body)

        assertThat(outcome).isInstanceOf(RpcOutcome.Applied::class.java)
        assertThat((outcome as RpcOutcome.Applied).body).isEqualTo(body)
    }

    @Test
    fun `invoice duplicate with matching fingerprint is Duplicate`() {
        val body = obj("""{"success":true,"duplicate":true,"fingerprint_matches":true,"invoice_id":"inv-1"}""")

        assertThat(invoiceOutcome(body)).isEqualTo(RpcOutcome.Duplicate(body))
    }

    @Test
    fun `invoice duplicate with null fingerprint is Duplicate`() {
        val body = obj("""{"success":true,"duplicate":true,"fingerprint_matches":null,"invoice_id":"inv-1"}""")

        assertThat(invoiceOutcome(body)).isEqualTo(RpcOutcome.Duplicate(body))
    }

    @Test
    fun `invoice fingerprint mismatch is Rejected with kind marker and server text`() {
        val body = obj("""{"success":true,"duplicate":true,"fingerprint_matches":false,"invoice_id":"inv-1"}""")

        val outcome = invoiceOutcome(body)

        assertThat(outcome).isInstanceOf(RpcOutcome.Rejected::class.java)
        val rejected = outcome as RpcOutcome.Rejected
        assertThat(rejected.message).startsWith(OUTCOME_FINGERPRINT_MISMATCH)
        assertThat(rejected.message).contains("fingerprint")
        assertThat(rejected.isVersionMismatch).isFalse()
    }

    @Test
    fun `invoice success false passes through server message`() {
        val body = obj("""{"success":false,"message":"Invoice number is already in use."}""")

        val outcome = invoiceOutcome(body)

        assertThat(outcome).isInstanceOf(RpcOutcome.Rejected::class.java)
        assertThat((outcome as RpcOutcome.Rejected).message).contains("Invoice number is already in use.")
    }

    @Test
    fun `malformed and missing keys never throw`() {
        val missingSuccess = invoiceOutcome(obj("""{"invoice_id":"inv-1"}"""))
        assertThat(missingSuccess).isInstanceOf(RpcOutcome.Rejected::class.java)
        assertThat((missingSuccess as RpcOutcome.Rejected).message).startsWith(OUTCOME_MALFORMED)

        val nonObject = invoiceOutcome(JsonPrimitive(7))
        assertThat(nonObject).isInstanceOf(RpcOutcome.Rejected::class.java)
        assertThat((nonObject as RpcOutcome.Rejected).message).startsWith(OUTCOME_MALFORMED)

        val nullBody = invoiceOutcome(null)
        assertThat(nullBody).isInstanceOf(RpcOutcome.Rejected::class.java)
    }

    @Test
    fun `receipt purchase order and receive parsers map duplicate and applied`() {
        val receiptApplied = obj("""{"success":true,"duplicate":false,"receipt_id":"r-1"}""")
        val receiptDup = obj("""{"success":true,"duplicate":true,"receipt_id":"r-1"}""")
        assertThat(receiptOutcome(receiptApplied)).isEqualTo(RpcOutcome.Applied(receiptApplied))
        assertThat(receiptOutcome(receiptDup)).isEqualTo(RpcOutcome.Duplicate(receiptDup))

        val poApplied = obj("""{"success":true,"duplicate":false,"id":"po-1"}""")
        val poDup = obj("""{"success":true,"duplicate":true,"id":"po-1"}""")
        assertThat(purchaseOrderOutcome(poApplied)).isEqualTo(RpcOutcome.Applied(poApplied))
        assertThat(purchaseOrderOutcome(poDup)).isEqualTo(RpcOutcome.Duplicate(poDup))

        val recvApplied = obj("""{"success":true,"duplicate":false,"receipt_id":"pr-1"}""")
        val recvDup = obj("""{"success":true,"duplicate":true,"receipt_id":"pr-1"}""")
        assertThat(receiveOutcome(recvApplied)).isEqualTo(RpcOutcome.Applied(recvApplied))
        assertThat(receiveOutcome(recvDup)).isEqualTo(RpcOutcome.Duplicate(recvDup))

        val malformed = receiptOutcome(obj("""{"receipt_id":"r-1"}"""))
        assertThat((malformed as RpcOutcome.Rejected).message).startsWith(OUTCOME_MALFORMED)
    }

    @Test
    fun `movement numeric scalar is Applied while malformed is Rejected`() {
        val scalar = JsonPrimitive("125.000")
        assertThat(movementOutcome(scalar)).isEqualTo(RpcOutcome.Applied(scalar))

        val malformed = movementOutcome(obj("""{"success":true}"""))
        assertThat((malformed as RpcOutcome.Rejected).message).startsWith(OUTCOME_MALFORMED)

        // M1: toDoubleOrNull accepts NaN/Infinity; the v2 SQL rejects them explicitly.
        listOf("NaN", "Infinity", "-Infinity", "garbage").forEach { text ->
            val rejected = movementOutcome(JsonPrimitive(text))
            assertThat(rejected).isInstanceOf(RpcOutcome.Rejected::class.java)
            assertThat((rejected as RpcOutcome.Rejected).message).startsWith(OUTCOME_MALFORMED)
        }
    }

    @Test
    fun `classifier extracts the server message field from json error text`() {
        // M2: PostgrestRestException messages can embed raw JSON with SQLSTATE/details.
        val raw = """{"code":"P0001","message":"Invoice number is already in use.","details":"dup"}"""
        assertThat(classifyRpcErrorCore(false, raw))
            .isEqualTo(RpcOutcome.Rejected("Invoice number is already in use."))
        assertThat(classifyRpcErrorCore(false, """{"code":"P0001"}"""))
            .isEqualTo(RpcOutcome.Rejected("""{"code":"P0001"}"""))
        assertThat(classifyRpcErrorCore(false, "  plain error  "))
            .isEqualTo(RpcOutcome.Rejected("plain error"))
    }

    @Test
    fun `sync failure adapter rethrows cancellation instead of classifying it`() {
        // I3: cancellation (incl. TimeoutCancellationException) must never become Rejected.
        assertThat(classifySyncFailure(IOException("offline"))).isEqualTo(RpcOutcome.Transport)
        assertThat(classifySyncFailure(IllegalStateException("boom")))
            .isEqualTo(RpcOutcome.Rejected("boom"))
        expectThrows<CancellationException> { classifySyncFailure(CancellationException("cancelled")) }
    }

    @Test
    fun `sync change decoder is strict about malformed rows`() {
        // M3: silently dropping a malformed seq would hide a cursor-prefix gap.
        val row = obj("""{"seq":"12","table_name":"parties","entity_id":"p-1","op":"UPDATE"}""")
        assertThat(decodeSyncChange(row)).isEqualTo(SyncChange(12L, "parties", "p-1", "UPDATE"))
        expectThrows<IllegalArgumentException> {
            decodeSyncChange(obj("""{"seq":"12","table_name":"parties","entity_id":"p-1"}"""))
        }
        expectThrows<IllegalArgumentException> {
            decodeSyncChange(obj("""{"seq":"bad","table_name":"parties","entity_id":"p-1","op":"UPDATE"}"""))
        }
    }

    @Test
    fun `delete success applies and rejection passes server message through`() {
        val ok = obj("""{"success":true,"restored":true}""")
        assertThat(deleteOutcome(ok)).isEqualTo(RpcOutcome.Applied(ok))

        val refused = obj("""{"success":false,"message":"Invoice has receipt allocations."}""")
        val outcome = deleteOutcome(refused)
        assertThat(outcome).isInstanceOf(RpcOutcome.Rejected::class.java)
        assertThat((outcome as RpcOutcome.Rejected).message).contains("receipt allocations")
    }

    @Test
    fun `version mismatch rejection carries the kind flag for the engine`() {
        val mismatch = RpcOutcome.Rejected("row_version mismatch", isVersionMismatch = true)
        assertThat(mismatch.isVersionMismatch).isTrue()
        assertThat(RpcOutcome.Rejected("plain").isVersionMismatch).isFalse()
    }

    @Test
    fun `classifier core maps io to transport message to rejected and null to generic`() {
        assertThat(classifyRpcErrorCore(causeIsIo = true, message = "offline"))
            .isEqualTo(RpcOutcome.Transport)
        assertThat(classifyRpcErrorCore(causeIsIo = true, message = null))
            .isEqualTo(RpcOutcome.Transport)
        assertThat(classifyRpcErrorCore(causeIsIo = false, message = "permission denied for table invoices"))
            .isEqualTo(RpcOutcome.Rejected("permission denied for table invoices"))
        assertThat(classifyRpcErrorCore(causeIsIo = false, message = null))
            .isEqualTo(RpcOutcome.Rejected(OUTCOME_UNEXPECTED))
        assertThat(classifyRpcErrorCore(causeIsIo = false, message = "  "))
            .isEqualTo(RpcOutcome.Rejected(OUTCOME_UNEXPECTED))
    }

    @Test
    fun `classifier adapter keeps io subtypes as transport`() {
        assertThat(classifyRpcError(IOException("offline"))).isEqualTo(RpcOutcome.Transport)
        assertThat(classifyRpcError(SocketTimeoutException("timeout"))).isEqualTo(RpcOutcome.Transport)
    }

    @Test
    fun `outcome marker constants are pinned`() {
        assertThat(OUTCOME_FINGERPRINT_MISMATCH).isEqualTo("FINGERPRINT_MISMATCH")
        assertThat(OUTCOME_VERSION_MISMATCH).isEqualTo("VERSION_MISMATCH")
        assertThat(OUTCOME_MALFORMED).isEqualTo("MALFORMED_SYNC_RESPONSE")
        assertThat(OUTCOME_UNEXPECTED).isEqualTo("Unexpected sync error")
    }

    // Gate fix SECONDARY: pure parser of the row returned by conditional/
    // unconditional master upserts. Missing/malformed -> null, never a guess.
    @Test
    fun `serverRowVersion parses returned master rows defensively`() {
        assertThat(serverRowVersion(obj("""{"id":"i1","row_version":7}"""))).isEqualTo(7L)
        assertThat(serverRowVersion(obj("""{"row_version":"4"}"""))).isNull()
        assertThat(serverRowVersion(obj("""{"row_version":null}"""))).isNull()
        assertThat(serverRowVersion(obj("""{"id":"i1"}"""))).isNull()
        assertThat(serverRowVersion(JsonPrimitive(3))).isNull()
    }
}