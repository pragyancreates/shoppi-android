package com.shoppi.feature.daybook.document

import com.google.common.truth.Truth.assertThat
import com.shoppi.model.daybook.DaybookTotals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Daybook document actions JVM pins (M15 Task 10; M13
 * ReceiptDocumentActionsTest precedent adapted): the PDF file name
 * (`Daybook_{from|All}_{to|All}.pdf`, the in-module
 * `DaybookCsv.fileName` shape) and the await pattern — first state
 * with document + plan non-null (no identity key: the model
 * carries no from/to fields, ruling R8). Per controller ruling the
 * timeout THROWS [TimeoutCancellationException] (deviation from
 * M13's null-on-timeout `withTimeoutOrNull`); caller cancellation
 * propagates as a plain [CancellationException], never swallowed.
 * Cache-path / share-intent pins need Android classes and live in
 * the device DaybookShareActionsTest (M13 ReceiptShareActionsTest
 * precedent).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DaybookDocumentActionsTest {

    private fun bareDocument(entryCount: Int = 1): DaybookDocument {
        val entries = List(entryCount) { index ->
            DaybookDocumentEntry(
                dateLabel = "14-Dec-2026",
                voucherType = "Sales",
                voucherNo = "INV/2026/${index + 1}",
                partyName = "Asha Traders",
                particulars = "Tax Invoice",
                debitPaise = 118_000L,
                creditPaise = null,
                paymentMode = "Cash",
            )
        }
        return DaybookDocument(
            companyName = "Test Store",
            companyAddressRows = listOf("1 Main St"),
            companyGstin = null,
            companyPhone = null,
            periodLabel = "2026-12-01 to 2026-12-14",
            generatedDateLabel = "2026-12-14",
            entries = entries,
            totals = DaybookTotals(118_000L * entryCount, 0L, entryCount),
        )
    }

    private fun loadedState(document: DaybookDocument = bareDocument()) =
        DaybookDocumentUiState(
            loading = false,
            document = document,
            plan = DaybookLayoutPlan.plan(document),
        )

    @Test fun pdfFileName_boundedNullAndMixedBounds() {
        assertThat(daybookPdfFileName("2026-12-01", "2026-12-14"))
            .isEqualTo("Daybook_2026-12-01_2026-12-14.pdf")
        assertThat(daybookPdfFileName(null, null))
            .isEqualTo("Daybook_All_All.pdf")
        assertThat(daybookPdfFileName("2026-12-01", null))
            .isEqualTo("Daybook_2026-12-01_All.pdf")
        assertThat(daybookPdfFileName(null, "2026-12-14"))
            .isEqualTo("Daybook_All_2026-12-14.pdf")
    }

    @Test
    fun alreadyLoadedResolvesImmediately() = runTest {
        val loaded = loadedState()
        val flow = MutableStateFlow(loaded)

        val result = awaitDaybookDocument(flow, timeoutMillis = 10_000L)

        assertThat(result.first).isEqualTo(loaded.document)
        assertThat(result.second).isEqualTo(loaded.plan)
    }

    @Test
    fun delayedEmissionResolves() = runTest {
        val flow = MutableStateFlow(DaybookDocumentUiState())
        val deferred = async {
            awaitDaybookDocument(flow, timeoutMillis = 10_000L)
        }
        advanceTimeBy(50L)
        val loaded = loadedState()
        flow.value = loaded
        advanceUntilIdle()

        val result = deferred.await()
        assertThat(result.first).isEqualTo(loaded.document)
        assertThat(result.second).isEqualTo(loaded.plan)
    }

    @Test
    fun documentWithoutPlanDoesNotResolve() = runTest {
        val flow = MutableStateFlow(DaybookDocumentUiState())
        val deferred = async {
            awaitDaybookDocument(flow, timeoutMillis = 10_000L)
        }
        val document = bareDocument()
        flow.value = DaybookDocumentUiState(loading = false, document = document, plan = null)
        advanceTimeBy(100L)
        runCurrent()
        assertThat(deferred.isCompleted).isFalse()

        val loaded = loadedState(document)
        flow.value = loaded
        advanceUntilIdle()

        val result = deferred.await()
        assertThat(result.first).isEqualTo(loaded.document)
        assertThat(result.second).isEqualTo(loaded.plan)
    }

    @Test
    fun timeoutThrowsTimeoutCancellationException() = runTest {
        // Controller ruling: await timeout throws (withTimeout), it
        // does not return null (M13 withTimeoutOrNull deviation).
        val flow = MutableStateFlow(DaybookDocumentUiState())
        val deferred = async {
            awaitDaybookDocument(flow, timeoutMillis = 200L)
        }
        advanceTimeBy(201L)
        advanceUntilIdle()

        var timedOut = false
        try {
            deferred.await()
        } catch (e: TimeoutCancellationException) {
            timedOut = true
        }
        assertThat(timedOut).isTrue()
    }

    @Test
    fun cancellationPropagatesAsPlainCancellation() = runTest {
        val flow = MutableStateFlow(DaybookDocumentUiState())
        val deferred = async {
            awaitDaybookDocument(flow, timeoutMillis = 10_000L)
        }
        advanceTimeBy(10L)
        deferred.cancel()

        var plainCancellation = false
        try {
            deferred.await()
        } catch (e: TimeoutCancellationException) {
            // Timeout subclass: caller cancellation must NOT surface as this.
            plainCancellation = false
        } catch (e: CancellationException) {
            plainCancellation = true
        }
        assertThat(plainCancellation).isTrue()
        assertThat(deferred.isCancelled).isTrue()
    }
}
