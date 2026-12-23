package com.shoppi.feature.receipts.document

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.receipt.ReceiptDetail
import com.shoppi.data.receipt.ReceiptDetailAllocation
import com.shoppi.model.receipt.DebtKind
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Receipt document share/save action device tests (M13 Task 9,
 * spec section 9): PDF file naming / `receipts/` cache location /
 * share intent pins, and the FileProvider content URI for a
 * written cache file against the installed :app provider (the
 * `receipts/` cache-path added to :app file_paths.xml; requires
 * app-debug.apk installed first, M12 DocumentActionsTest
 * Assume-guard pattern — the feature test package cannot host
 * the :app provider).
 */
@RunWith(AndroidJUnit4::class)
class ReceiptShareActionsTest {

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

    private fun fixtureDocument(): Pair<ReceiptDocument, ReceiptPlan> {
        val detail = ReceiptDetail(
            id = "rcpt-1",
            receiptNo = "RCPT/20261213/001",
            receiptDateIso = "2026-12-13",
            partyId = "cust-1",
            partyName = "Asha Traders",
            partyPhone = "9800000001",
            amountPaise = 100_000L,
            paymentMode = "Cash",
            note = null,
            allocations = listOf(
                ReceiptDetailAllocation(DebtKind.OPENING, null, null, 50_000L),
                ReceiptDetailAllocation(DebtKind.INVOICE, "inv-1", "INV/2026/001", 50_000L),
            ),
        )
        val document = ReceiptDocumentBuilder.build(
            detail = detail,
            companyName = "Test Store",
            companyAddressLines = listOf("1 Main St"),
            companyGstin = "18ABCDE1234F1Z5",
            companyPhone = null,
            companyEmail = null,
        )
        return document to ReceiptLayoutPlan.calculate(document)
    }

    @Test
    fun pdfFileNameSanitizesReceiptNo() {
        assertThat(receiptPdfFileName("RCPT/20261213/001")).isEqualTo("Receipt_RCPT_20261213_001.pdf")
        assertThat(receiptPdfFileName("RCPT-2026-001")).isEqualTo("Receipt_RCPT_2026_001.pdf")
        assertThat(receiptPdfFileName("")).isEqualTo("Receipt_Receipt.pdf")
        assertThat(receiptPdfFileName("///")).isEqualTo("Receipt_Receipt.pdf")
    }

    @Test
    fun cacheFileIsUnderReceiptsDirWithPdfName() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val file = receiptCacheFile(context, bareDocument("RCPT/20261213/001"))
        assertThat(file.parentFile?.parentFile?.canonicalPath)
            .isEqualTo(File(context.cacheDir, "receipts").canonicalPath)
        assertThat(file.parentFile?.isDirectory).isTrue()
        assertThat(file.name).isEqualTo("Receipt_RCPT_20261213_001.pdf")
    }

    @Test
    fun shareIntentHasPdfTypeContentStreamAndGrantFlag() {
        val uri = Uri.parse("content://com.shoppi.app.fileprovider/receipts/Receipt_RCPT_20261213_001.pdf")
        val intent = receiptShareIntent(uri)
        assertThat(intent.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(intent.type).isEqualTo("application/pdf")
        @Suppress("DEPRECATION")
        assertThat(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)).isEqualTo(uri)
        assertThat(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .isNotEqualTo(0)
    }

    @Test
    fun fileProviderReturnsContentUriForWrittenCacheFile() {
        // Mirrors M12 DocumentActionsTest: write the real PDF to
        // this package's `receipts/` cache file (proves the
        // cache-write path), then build the content URI with the
        // installed app's context (authority from its package
        // name; the :app file_paths.xml `receipts/` cache-path
        // resolves the app-owned cache file in production).
        // Package visibility to com.shoppi.app is declared in
        // src/androidTest/AndroidManifest.xml (<queries>).
        val testContext: Context = ApplicationProvider.getApplicationContext()
        val appContext: Context? = try {
            testContext.createPackageContext(
                "com.shoppi.app",
                Context.CONTEXT_IGNORE_SECURITY,
            )
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
        assumeTrue(
            "installed :app (app-debug.apk) required for FileProvider URI",
            appContext != null,
        )
        val app = appContext!!

        val (document, plan) = fixtureDocument()
        val written = receiptCacheFile(testContext, document)
        written.outputStream().use { output ->
            ReceiptPdfRenderer.writePdfTo(
                context = testContext,
                document = document,
                plan = plan,
                output = output,
                pageIndices = plan.pages.indices.toList(),
            )
        }
        assertThat(written.exists()).isTrue()
        assertThat(written.length()).isGreaterThan(0L)

        val appCacheFile = receiptCacheFile(app, document)
        val authority = app.packageName + ".fileprovider"
        val uri = FileProvider.getUriForFile(app, authority, appCacheFile)
        assertThat(uri.scheme).isEqualTo("content")
        assertThat(uri.authority).isEqualTo("com.shoppi.app.fileprovider")
        assertThat(uri.path).endsWith("/Receipt_RCPT_20261213_001.pdf")
    }
}
