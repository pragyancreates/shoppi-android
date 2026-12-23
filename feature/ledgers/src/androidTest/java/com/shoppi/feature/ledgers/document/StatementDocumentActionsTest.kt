package com.shoppi.feature.ledgers.document

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Statement document action device tests (M14 Task 8, spec section
 * 8/Dv10): PDF file naming (`Statement_{safeFilePart(name)}_{asOf}.pdf`,
 * web CustomerStatementDialog.tsx:126-129 shape), the `statements/`
 * cache location, the share intent, and the SAF process-death await
 * (M12/M13 pattern). [StatementDocument] carries no partyId (Task 6
 * model), so the empty-name fallback falls back on document identity
 * fields: `Customer_{gstin-or-phone first 8}` when available, else
 * `Customer`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class StatementDocumentActionsTest {

    private fun bareDocument(
        name: String = "Asha Traders",
        gstin: String? = null,
        phone: String? = "9800000001",
        asOfIso: String = "2026-12-13",
    ) = StatementDocument(
        asOfIso = asOfIso,
        company = StatementCompanyHeader(
            name = "Test Store",
            addressLines = listOf("1 Main St"),
            gstin = null,
            phone = null,
            email = null,
        ),
        customer = StatementCustomerBlock(
            name = name,
            addressLines = emptyList(),
            phone = phone,
            gstin = gstin,
            stateLine = null,
        ),
        opening = null,
        invoices = emptyList(),
        payments = emptyList(),
        adjustmentPaise = 0L,
        totalDuePaise = 0L,
        amountInWords = "INR Zero Only",
        hasOutstanding = false,
    )

    @Test
    fun pdfFileNameUsesSafeNamePartAndAsOf() {
        assertThat(statementPdfFileName(bareDocument()))
            .isEqualTo("Statement_Asha_Traders_2026-12-13.pdf")
        assertThat(statementPdfFileName(bareDocument(name = "Asha/Traders")))
            .isEqualTo("Statement_Asha_Traders_2026-12-13.pdf")
    }

    @Test
    fun pdfFileNameEmptyNameFallsBackToCustomerWithIdentityPrefix() {
        // No partyId on the model: the fallback keys on the GSTIN
        // first, then the phone (document identity fields), trimmed
        // to 8 chars like the web `partyId.slice(0, 8)` shape.
        assertThat(
            statementPdfFileName(
                bareDocument(name = "", gstin = "18ABCDE1234F1Z5", phone = null),
            ),
        ).isEqualTo("Statement_Customer_18ABCDE1_2026-12-13.pdf")
        assertThat(
            statementPdfFileName(bareDocument(name = "", gstin = null)),
        ).isEqualTo("Statement_Customer_98000000_2026-12-13.pdf")
        assertThat(
            statementPdfFileName(bareDocument(name = "///", gstin = null, phone = null)),
        ).isEqualTo("Statement_Customer_2026-12-13.pdf")
    }

    @Test
    fun pdfFileNameCapsNamePartAt60CodePoints() {
        val name = "A".repeat(70)
        assertThat(statementPdfFileName(bareDocument(name = name)))
            .isEqualTo("Statement_" + "A".repeat(60) + "_2026-12-13.pdf")
    }

    @Test
    fun cacheFileIsUnderStatementsDirWithPdfName() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val fileName = statementPdfFileName(bareDocument())
        val file = statementCacheFile(context, fileName)
        assertThat(statementCacheFile(context, fileName)).isNotEqualTo(file)
        assertThat(file.parentFile?.parentFile?.canonicalPath)
            .isEqualTo(File(context.cacheDir, "statements").canonicalPath)
        assertThat(file.parentFile?.isDirectory).isTrue()
        assertThat(file.name).isEqualTo("Statement_Asha_Traders_2026-12-13.pdf")
    }

    @Test
    fun shareIntentHasPdfTypeContentStreamAndGrantFlag() {
        val uri = Uri.parse(
            "content://com.shoppi.app.fileprovider/statements/" +
                "Statement_Asha_Traders_2026-12-13.pdf",
        )
        val intent = statementShareIntent(uri)
        assertThat(intent.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(intent.type).isEqualTo("application/pdf")
        @Suppress("DEPRECATION")
        assertThat(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)).isEqualTo(uri)
        assertThat(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .isNotEqualTo(0)
    }

    private fun loadedState(document: StatementDocument) = StatementDocumentUiState(
        loading = false,
        document = document,
        plan = planStatementPages(document),
    )

    @Test
    fun awaitResolvesForMatchingIdentityKey() = runTest {
        val document = bareDocument(gstin = "18ABCDE1234F1Z5")
        val loaded = loadedState(document)
        val flow = MutableStateFlow(loaded)

        val result = awaitStatementDocument(
            flow, statementIdentityKey(document), timeoutMillis = 10_000L,
        )

        assertThat(result?.first).isEqualTo(loaded.document)
        assertThat(result?.second).isEqualTo(loaded.plan)
    }

    @Test
    fun awaitTimesOutForWrongIdentityKey() = runTest {
        val document = bareDocument(gstin = "18ABCDE1234F1Z5")
        val flow = MutableStateFlow(loadedState(document))
        val deferred = async {
            awaitStatementDocument(flow, "someone-else", timeoutMillis = 200L)
        }
        advanceTimeBy(201L)
        advanceUntilIdle()

        assertThat(deferred.await()).isNull()
    }

    @Test
    fun awaitCancellationPropagates() = runTest {
        val flow = MutableStateFlow(StatementDocumentUiState())
        val deferred = async {
            awaitStatementDocument(flow, "whoever", timeoutMillis = 10_000L)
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
