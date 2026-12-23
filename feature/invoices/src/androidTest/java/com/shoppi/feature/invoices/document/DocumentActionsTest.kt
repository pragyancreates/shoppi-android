package com.shoppi.feature.invoices.document

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.data.invoice.InvoiceBuyerInput
import com.shoppi.data.invoice.InvoiceDetail
import com.shoppi.data.invoice.InvoiceListRow
import com.shoppi.data.invoice.PaymentStatus
import com.shoppi.data.invoice.StoredInvoiceLine
import com.shoppi.model.Money
import com.shoppi.model.document.safeFilePart
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Invoice document action helpers device tests (M12 Task 9):
 * PDF file naming / cache location / share intent (brief pins),
 * the FileProvider content URI for a written cache file against
 * the installed :app provider (authority derives from the app
 * package name; the feature test package cannot host the :app
 * provider, so the URI is built with the installed app context -
 * requires app-debug.apk installed, per the Task 9 runbook), and
 * device-side [safeFilePart] pins the JVM suite cannot prove on
 * Android ICU (Task 1 carried item): non-ASCII letters and
 * Devanagari combining marks retained, and the 60-code-point cap
 * never splitting a supplementary-plane character.
 */
@RunWith(AndroidJUnit4::class)
class DocumentActionsTest {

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

    private fun simpleLine(n: Int) = StoredInvoiceLine(
        id = "line-$n",
        position = n,
        itemId = "item-$n",
        description = "Synthetic line item " + n.toString().padStart(2, '0'),
        modelNo = null,
        hsnSac = null,
        quantityMilli = 1000L,
        unit = "Nos",
        rateInclusivePaise = 11800L,
        gstRatePercent = 18,
        discountBps = 0,
        taxableAmountPaise = 100000L,
        cgstAmountPaise = 9000L,
        sgstAmountPaise = 9000L,
        igstAmountPaise = 0L,
        lineTotalPaise = 118000L,
        serials = emptyList(),
        isStockTracked = false,
        serviceNote = null,
    )

    private fun fixtureDocument(): Pair<InvoiceDocument, InvoiceLayoutPlan> {
        val detail = InvoiceDetail(
            invoice = InvoiceListRow(
                id = "inv-1",
                invoiceNo = "INV-2026-001",
                invoiceDateIso = "2026-12-10",
                buyerName = "Asha Traders",
                grandTotalPaise = 118000L,
                amountPaidPaise = 0L,
                balanceDuePaise = 118000L,
                paymentStatus = PaymentStatus.UNPAID,
            ),
            buyer = InvoiceBuyerInput(
                name = "Asha Traders",
                phone = "",
                address = "",
                gstin = "",
                stateName = "West Bengal",
                stateCode = "19",
                placeOfSupplyName = "West Bengal",
                placeOfSupplyCode = "19",
            ),
            paymentTerms = "Cash / UPI",
            taxableSubtotalPaise = 100000L,
            cgstTotalPaise = 9000L,
            sgstTotalPaise = 9000L,
            igstTotalPaise = 0L,
            roundOffPaise = 0L,
            partyId = "cust-1",
            sellerName = "Test Store",
            sellerGstin = "19ABCDE1234F1Z5",
            sellerAddressLines = listOf("1 Main St"),
            sellerStateName = "West Bengal",
            sellerCity = "",
            sellerStateCode = "19",
            sellerPincode = "",
            sellerPhone = "",
            sellerEmail = "",
            sellerBankName = "",
            sellerBankAccountHolder = "",
            sellerBankAccountNumber = "",
            sellerBankBranch = "",
            sellerBankIfsc = "",
            lines = listOf(simpleLine(1)),
        )
        val document = buildInvoiceDocument(detail)
        return document to planInvoicePages(document)
    }

    private fun assertNoUnpairedSurrogates(value: String) {
        var index = 0
        while (index < value.length) {
            val ch = value[index]
            if (Character.isHighSurrogate(ch)) {
                assertThat(index + 1 < value.length && Character.isLowSurrogate(value[index + 1]))
                    .isTrue()
                index += 2
            } else {
                assertThat(Character.isLowSurrogate(ch)).isFalse()
                index++
            }
        }
    }

    @Test
    fun pdfFileNameSanitizesInvoiceNo() {
        assertThat(invoicePdfFileName("INV/2026/001")).isEqualTo("Invoice_INV_2026_001.pdf")
        assertThat(invoicePdfFileName("INV-2026-001")).isEqualTo("Invoice_INV_2026_001.pdf")
        assertThat(invoicePdfFileName("")).isEqualTo("Invoice_Invoice.pdf")
        assertThat(invoicePdfFileName("///")).isEqualTo("Invoice_Invoice.pdf")
    }

    @Test
    fun cacheFileIsUnderInvoicesDirWithPdfName() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val file = invoiceCacheFile(context, bareDocument("INV/2026/001"))
        assertThat(file.parentFile?.parentFile?.canonicalPath)
            .isEqualTo(File(context.cacheDir, "invoices").canonicalPath)
        assertThat(file.parentFile?.isDirectory).isTrue()
        assertThat(file.name).isEqualTo("Invoice_INV_2026_001.pdf")
    }

    @Test
    fun shareIntentHasPdfTypeContentStreamAndGrantFlag() {
        val uri = Uri.parse("content://com.shoppi.app.fileprovider/invoices/Invoice_INV_2026_001.pdf")
        val intent = invoiceShareIntent(uri)
        assertThat(intent.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(intent.type).isEqualTo("application/pdf")
        @Suppress("DEPRECATION")
        assertThat(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)).isEqualTo(uri)
        assertThat(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .isNotEqualTo(0)
    }

    @Test
    fun fileProviderReturnsContentUriForWrittenCacheFile() {
        // The provider lives in the installed :app (per the Task 9
        // runbook: app-debug.apk installed before this suite). The
        // feature test package cannot host that provider, and a
        // test uid cannot write into the installed app's cache
        // sandbox, so: (1) write the real PDF to this package's
        // cache file (proves the cache-write path), then (2) build
        // the content URI with the installed app's context -
        // authority from its package name, exactly as production
        // share does (there the app context also owns the cache
        // file). Package visibility to com.shoppi.app is declared
        // in src/androidTest/AndroidManifest.xml (<queries>).
        val testContext: Context = ApplicationProvider.getApplicationContext()
        val appContext: Context? = try {
            testContext.createPackageContext(
                "com.shoppi.app",
                // No INCLUDE_CODE: the installed app's Application
                // is not loaded into the test process.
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
        val written = invoiceCacheFile(testContext, document)
        written.outputStream().use { output ->
            InvoicePdfRenderer.writePdfTo(
                context = testContext,
                document = document,
                plan = plan,
                output = output,
                pageIndices = plan.pages.indices.toList(),
            )
        }
        assertThat(written.exists()).isTrue()
        assertThat(written.length()).isGreaterThan(0L)

        val appCacheFile = invoiceCacheFile(app, document)
        val authority = app.packageName + ".fileprovider"
        val uri = FileProvider.getUriForFile(app, authority, appCacheFile)
        assertThat(uri.scheme).isEqualTo("content")
        assertThat(uri.authority).isEqualTo("com.shoppi.app.fileprovider")
        assertThat(uri.path).endsWith("/Invoice_INV_2026_001.pdf")
    }

    @Test
    fun safeFilePartRetainsNonAsciiLettersAndMarksOnDevice() {
        // Devanagari "namaste" with virama (U+094D, Mn) and vowel
        // sign (U+0947, Mc); NFKC-stable, marks must be retained.
        val namaste = "\u0928\u092E\u0938\u094D\u0924\u0947"
        assertThat(safeFilePart(namaste + "/2026", "fallback"))
            .isEqualTo(namaste + "_2026")
        // Ka + virama + ssa conjunct: the combining mark between
        // two letters is a mark, not a separator.
        val conjunct = "\u0915\u094D\u0937"
        assertThat(safeFilePart("INV-" + conjunct, "fallback"))
            .isEqualTo("INV_" + conjunct)
        // Non-ASCII letters are retained (U+00C9 E-acute, U+00FC u-umlaut).
        assertThat(safeFilePart("CAF\u00C9/2026", "fallback")).isEqualTo("CAF\u00C9_2026")
        assertThat(safeFilePart("M\u00FCnchen", "fallback")).isEqualTo("M\u00FCnchen")
    }

    @Test
    fun safeFilePartCapDoesNotSplitSupplementaryPlaneCharactersOnDevice() {
        // Deseret capital letter U+10400: a supplementary-plane
        // letter (surrogate pair), retained by the letter class.
        val deseret = "\uD801\uDC00"
        val capped = safeFilePart(deseret.repeat(70), "fallback")
        assertThat(capped).isEqualTo(deseret.repeat(60))
        assertThat(capped.codePointCount(0, capped.length)).isEqualTo(60)
        assertThat(capped.length).isEqualTo(120)
        assertNoUnpairedSurrogates(capped)

        // Supplementary character exactly at the cap boundary is
        // kept whole; one past the cap it is excluded whole.
        val atBoundary = safeFilePart("A".repeat(59) + deseret + "B".repeat(10), "fallback")
        assertThat(atBoundary).isEqualTo("A".repeat(59) + deseret)
        assertThat(atBoundary.codePointCount(0, atBoundary.length)).isEqualTo(60)
        assertNoUnpairedSurrogates(atBoundary)
        assertThat(safeFilePart("A".repeat(60) + deseret, "fallback"))
            .isEqualTo("A".repeat(60))

        // Emoji (U+1F600) is a symbol, so separators replace it
        // (web semantics); at the cap boundary the trailing
        // separator is trimmed and no surrogate half survives.
        val emoji = "\uD83D\uDE00"
        val emojiResult = safeFilePart("A".repeat(59) + emoji + "B".repeat(10), "fallback")
        assertThat(emojiResult).isEqualTo("A".repeat(59))
        assertNoUnpairedSurrogates(emojiResult)
        assertThat(safeFilePart(emoji.repeat(70), "fallback")).isEqualTo("fallback")
    }
}
