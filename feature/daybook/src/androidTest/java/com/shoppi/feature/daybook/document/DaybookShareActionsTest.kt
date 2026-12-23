package com.shoppi.feature.daybook.document

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.model.daybook.DaybookEntry
import com.shoppi.model.daybook.DaybookTotals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate

/**
 * Daybook document share/cache action device tests (M15 Task 10;
 * M13 ReceiptShareActionsTest precedent): the `daybook/` cache
 * location, the share intent (PDF type, content stream, read-grant
 * flag), and the FileProvider content URI for a written cache file
 * against the installed :app provider (the `daybook/` cache-path
 * in :app file_paths.xml; requires app-debug.apk installed first,
 * the M12 Assume-guard pattern — the feature test package cannot
 * host the :app provider).
 */
@RunWith(AndroidJUnit4::class)
class DaybookShareActionsTest {

    private fun fixtureDocument(): Pair<DaybookDocument, DaybookPlan> {
        val entry = DaybookEntry(
            id = "v-1",
            companyId = "company-1",
            dateIso = "2026-12-14",
            voucherType = "Sales",
            voucherNumber = "INV/2026/001",
            partyName = "Asha Traders",
            particulars = "Tax Invoice to Asha Traders",
            totalAmountPaise = 118_000L,
            storedPaymentMode = null,
            source = "app",
            tallyGuid = null,
            invoiceId = null,
            receiptId = null,
        )
        val document = DaybookDocumentBuilder.build(
            companyName = "Test Store",
            companyAddressLines = listOf("1 Main St"),
            companyGstin = "18ABCDE1234F1Z5",
            companyPhone = null,
            entries = listOf(entry),
            fromIso = "2026-12-01",
            toIso = "2026-12-14",
            today = LocalDate.of(2026, 12, 14),
        )
        // Pin the totals the written PDF must carry (builder authoritative).
        assertThat(document.totals).isEqualTo(DaybookTotals(118_000L, 0L, 1))
        return document to DaybookLayoutPlan.plan(document)
    }

    @Test
    fun cacheFileIsUnderDaybookDirWithPdfName() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val fileName = daybookPdfFileName("2026-12-01", "2026-12-14")
        val file = daybookCacheFile(context, fileName)
        assertThat(file.parentFile?.parentFile?.canonicalPath)
            .isEqualTo(File(context.cacheDir, "daybook").canonicalPath)
        assertThat(file.parentFile?.isDirectory).isTrue()
        assertThat(file.name).isEqualTo("Daybook_2026-12-01_2026-12-14.pdf")
    }

    @Test
    fun shareIntentHasPdfTypeContentStreamAndGrantFlag() {
        val uri = Uri.parse(
            "content://com.shoppi.app.fileprovider/daybook/" +
                "Daybook_2026-12-01_2026-12-14.pdf",
        )
        val intent = daybookShareIntent(uri)
        assertThat(intent.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(intent.type).isEqualTo("application/pdf")
        @Suppress("DEPRECATION")
        assertThat(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)).isEqualTo(uri)
        assertThat(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .isNotEqualTo(0)
    }

    @Test
    fun fileProviderReturnsContentUriForWrittenCacheFile() {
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
        val fileName = daybookPdfFileName("2026-12-01", "2026-12-14")
        val written = daybookCacheFile(testContext, fileName)
        written.outputStream().use { output ->
            DaybookPdfRenderer.writePdfTo(
                context = testContext,
                document = document,
                plan = plan,
                output = output,
                pageIndices = plan.pages.indices.toList(),
            )
        }
        assertThat(written.exists()).isTrue()
        assertThat(written.length()).isGreaterThan(0L)

        val appCacheFile = daybookCacheFile(app, fileName)
        val authority = app.packageName + ".fileprovider"
        val uri = FileProvider.getUriForFile(app, authority, appCacheFile)
        assertThat(uri.scheme).isEqualTo("content")
        assertThat(uri.authority).isEqualTo("com.shoppi.app.fileprovider")
        assertThat(uri.path).endsWith("/Daybook_2026-12-01_2026-12-14.pdf")
    }
}
