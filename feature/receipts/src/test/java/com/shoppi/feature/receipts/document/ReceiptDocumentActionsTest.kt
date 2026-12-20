package com.shoppi.feature.receipts.document

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Receipt document actions JVM pins (M13 Task 9, spec section 9):
 * the SAF save file name (`Receipt_{safeFilePart(receiptNo)}.pdf`)
 * and the await-pattern adapted from M12 `AwaitDocumentTest` —
 * keyed by receiptNo with a non-null plan, timeout bounded,
 * caller cancellation propagates (6-pin shape).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReceiptDocumentActionsTest {

    private fun bareDocument(receiptNo: String) = ReceiptDocument(
        companyName = "",
        companyAddressRows = emptyList(),
        companyGstin = null,
        companyPhone = null,
        companyEmail = null,
        customerName = "",
        customerPhone = null,
        receiptNo = receiptNo,
        dateLabel = "",
        amountPaise = 0L,
        amountInWords = "",
        paymentMode = null,
        note = null,
        allocations = emptyList(),
        appliedTotalPaise = 0L,
    )

    private fun loadedState(receiptNo: String): ReceiptDocumentUiState {
        val document = bareDocument(receiptNo)
        return ReceiptDocumentUiState(
            loading = false,
            document = document,
            plan = ReceiptLayoutPlan.calculate(document),
        )
    }

    @Test fun pdfFileNameSanitizesReceiptNo() {
        assertThat(receiptPdfFileName("RCPT/20261213/001")).isEqualTo("Receipt_RCPT_20261213_001.pdf")
        assertThat(receiptPdfFileName("RCPT-2026-001")).isEqualTo("Receipt_RCPT_2026_001.pdf")
        assertThat(receiptPdfFileName("")).isEqualTo("Receipt_Receipt.pdf")
        assertThat(receiptPdfFileName("///")).isEqualTo("Receipt_Receipt.pdf")
    }

    @Test
    fun alreadyLoadedResolvesImmediately() = runTest {
        val state = loadedState("RCPT/20261213/001")
        val flow = MutableStateFlow(state)

        val result = awaitReceiptDocument(flow, "RCPT/20261213/001", timeoutMillis = 10_000L)

        assertThat(result?.first).isEqualTo(state.document)
        assertThat(result?.second).isEqualTo(state.plan)
    }

    @Test
    fun delayedMatchingEmissionResolves() = runTest {
        val flow = MutableStateFlow(ReceiptDocumentUiState())
        val deferred = async {
            awaitReceiptDocument(flow, "RCPT/20261213/001", timeoutMillis = 10_000L)
        }
        advanceTimeBy(50L)
        val loaded = loadedState("RCPT/20261213/001")
        flow.value = loaded
        advanceUntilIdle()

        val result = deferred.await()
        assertThat(result?.first).isEqualTo(loaded.document)
        assertThat(result?.second).isEqualTo(loaded.plan)
    }

    @Test
    fun timeoutReturnsNullWhenNeverMatching() = runTest {
        val flow = MutableStateFlow(ReceiptDocumentUiState())
        val deferred = async {
            awaitReceiptDocument(flow, "RCPT/20261213/001", timeoutMillis = 200L)
        }
        advanceTimeBy(201L)
        advanceUntilIdle()

        assertThat(deferred.await()).isNull()
    }

    @Test
    fun wrongReceiptEmissionDoesNotResolve() = runTest {
        val flow = MutableStateFlow(ReceiptDocumentUiState())
        val deferred = async {
            awaitReceiptDocument(flow, "RCPT/20261213/001", timeoutMillis = 10_000L)
        }
        flow.value = loadedState("RCPT/20261213/002")
        advanceTimeBy(5_000L)
        // Flush queued work without advancing virtual time: an
        // advanceUntilIdle here would jump past the 10s timeout.
        runCurrent()
        assertThat(deferred.isCompleted).isFalse()

        val loaded = loadedState("RCPT/20261213/001")
        flow.value = loaded
        advanceUntilIdle()

        val result = deferred.await()
        assertThat(result?.first?.receiptNo).isEqualTo("RCPT/20261213/001")
        assertThat(result?.second).isEqualTo(loaded.plan)
    }

    @Test
    fun wrongReceiptOnlyEmissionsTimeOutToNull() = runTest {
        val flow = MutableStateFlow(loadedState("RCPT/20261213/002"))
        val deferred = async {
            awaitReceiptDocument(flow, "RCPT/20261213/001", timeoutMillis = 500L)
        }
        advanceTimeBy(501L)
        advanceUntilIdle()

        assertThat(deferred.await()).isNull()
    }

    @Test
    fun cancellationPropagates() = runTest {
        val flow = MutableStateFlow(ReceiptDocumentUiState())
        val deferred = async {
            awaitReceiptDocument(flow, "RCPT/20261213/001", timeoutMillis = 10_000L)
        }
        advanceTimeBy(10L)
        deferred.cancel()

        var cancelled = false
        try {
            deferred.await()
        } catch (e: CancellationException) {
            cancelled = true
        }
        assertThat(cancelled).isTrue()
        assertThat(deferred.isCancelled).isTrue()
    }
}
