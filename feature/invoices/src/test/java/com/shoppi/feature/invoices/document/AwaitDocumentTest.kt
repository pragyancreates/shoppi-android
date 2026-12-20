package com.shoppi.feature.invoices.document

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.Money
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * awaitDocument JVM pins (Task 9 fix round 1): the SAF-after-
 * process-death race — a saved pending invoice number survives
 * (rememberSaveable) but the document reloads asynchronously, so
 * the save write must await the matching reload instead of failing
 * spuriously. Fake StateFlow emissions pin: already-loaded resolves,
 * delayed matching emission resolves, timeout without a match
 * returns null, a wrong-invoice emission does not resolve, and
 * coroutine cancellation propagates (never a null/failure result).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AwaitDocumentTest {

    private fun bareDocument(invoiceNo: String) = InvoiceDocument(
        invoiceNo = invoiceNo,
        dateLabel = "",
        paymentTermsLabel = "",
        sellerLines = emptyList(),
        buyerLines = emptyList(),
        lines = emptyList(),
        totalQuantityLabel = "",
        taxableSubtotal = Money(0L),
        taxRows = emptyList(),
        roundOff = null,
        grandTotal = Money(0L),
        amountInWords = "",
        interState = false,
        taxAnalysisRows = emptyList(),
        taxInWords = "",
        bankLines = emptyList(),
        signatureSellerName = "",
    )

    private fun loadedState(invoiceNo: String): InvoiceDocumentUiState {
        val document = bareDocument(invoiceNo)
        return InvoiceDocumentUiState(
            loading = false,
            document = document,
            plan = planInvoicePages(document),
        )
    }

    @Test
    fun alreadyLoadedResolvesImmediately() = runTest {
        val state = loadedState("INV-1")
        val flow = MutableStateFlow(state)

        val result = awaitDocument(flow, "INV-1", timeoutMillis = 10_000L)

        assertThat(result?.first).isEqualTo(state.document)
        assertThat(result?.second).isEqualTo(state.plan)
    }

    @Test
    fun delayedMatchingEmissionResolves() = runTest {
        val flow = MutableStateFlow(InvoiceDocumentUiState())
        val deferred = async {
            awaitDocument(flow, "INV-1", timeoutMillis = 10_000L)
        }
        advanceTimeBy(50L)
        val loaded = loadedState("INV-1")
        flow.value = loaded
        advanceUntilIdle()

        val result = deferred.await()
        assertThat(result?.first).isEqualTo(loaded.document)
        assertThat(result?.second).isEqualTo(loaded.plan)
    }

    @Test
    fun timeoutReturnsNullWhenNeverMatching() = runTest {
        val flow = MutableStateFlow(InvoiceDocumentUiState())
        val deferred = async {
            awaitDocument(flow, "INV-1", timeoutMillis = 200L)
        }
        advanceTimeBy(201L)
        advanceUntilIdle()

        assertThat(deferred.await()).isNull()
    }

    @Test
    fun wrongInvoiceEmissionDoesNotResolve() = runTest {
        val flow = MutableStateFlow(InvoiceDocumentUiState())
        val deferred = async {
            awaitDocument(flow, "INV-1", timeoutMillis = 10_000L)
        }
        flow.value = loadedState("INV-2")
        advanceTimeBy(5_000L)
        // Flush queued work without advancing virtual time: an
        // advanceUntilIdle here would jump past the 10s timeout.
        runCurrent()
        assertThat(deferred.isCompleted).isFalse()

        val loaded = loadedState("INV-1")
        flow.value = loaded
        advanceUntilIdle()

        val result = deferred.await()
        assertThat(result?.first?.invoiceNo).isEqualTo("INV-1")
        assertThat(result?.second).isEqualTo(loaded.plan)
    }

    @Test
    fun wrongInvoiceOnlyEmissionsTimeOutToNull() = runTest {
        val flow = MutableStateFlow(loadedState("INV-2"))
        val deferred = async {
            awaitDocument(flow, "INV-1", timeoutMillis = 500L)
        }
        advanceTimeBy(501L)
        advanceUntilIdle()

        assertThat(deferred.await()).isNull()
    }

    @Test
    fun cancellationPropagates() = runTest {
        val flow = MutableStateFlow(InvoiceDocumentUiState())
        val deferred = async {
            awaitDocument(flow, "INV-1", timeoutMillis = 10_000L)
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
