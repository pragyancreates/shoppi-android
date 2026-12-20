package com.shoppi.feature.purchaseorders.document

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.database.entity.CompanyEntity
import com.shoppi.model.purchase.PurchaseOrder
import com.shoppi.model.purchase.PurchaseOrderLine
import com.shoppi.model.purchase.PurchaseOrderStatus
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * PO document share/cache action device tests (M16 Task 12;
 * mirror of M15 DaybookShareActionsTest): the `purchase-orders/`
 * cache location, the share intent (PDF type, content stream,
 * read-grant flag), and the FileProvider content URI for a
 * written cache file against the installed :app provider (the
 * `purchase-orders/` cache-path in :app file_paths.xml; requires
 * the :app debug APK installed first — the runner installs only
 * this test APK, Task 6/M15 lesson — plus the androidTest
 * `<queries>` manifest landed in Task 6 so the test package can
 * see `com.shoppi.app`).
 *
 * The FileProvider pin must EXECUTE, not assumption-skip: the
 * Task 12 run installs `:app:assembleDebug` first and the runner
 * log must show this class's tests passing with code 0 (the
 * assume guard below only skips when the :app package is
 * genuinely absent; with :app installed every assertion runs).
 */
@RunWith(AndroidJUnit4::class)
class PurchaseOrderShareActionsTest {

    private fun fixtureDocument(): Pair<PurchaseOrderDocument, PurchaseOrderPlan> {
        val order = PurchaseOrder(
            id = "po-1",
            poNumber = "PO/7",
            supplierId = "supplier-1",
            supplierName = "Asha Suppliers",
            status = PurchaseOrderStatus.SUBMITTED,
            expectedDeliveryDateIso = "2026-12-20",
            notes = "Handle with care",
            totalCostPaise = 11_800L,
            createdAtMillis = LocalDateTime.of(2026, 12, 14, 12, 0)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
            updatedAtMillis = 1L,
            receivedAtMillis = null,
            cancelledAtMillis = null,
            items = listOf(
                PurchaseOrderLine(
                    id = "line-1",
                    purchaseOrderId = "po-1",
                    itemId = "item-1",
                    itemName = "Widget",
                    sku = "SKU-1",
                    modelNo = null,
                    quantityOrderedMilli = 2_000L,
                    quantityReceivedMilli = 0L,
                    unitCostPaise = 5_900L,
                    lineTotalPaise = 11_800L,
                ),
            ),
            receipts = emptyList(),
        )
        val company = CompanyEntity(
            id = "company-1",
            name = "Test Store",
            gstin = "18ABCDE1234F1Z5",
            phone = null,
            email = null,
            addressLine1 = "1 Main St",
            addressLine2 = null,
            city = "Kolkata",
            state = "West Bengal",
            stateCode = "19",
            pincode = "700001",
            invoicePrefix = "INV",
            bankName = null,
            bankAccountHolder = null,
            bankAccountNumber = null,
            bankBranch = null,
            bankIfsc = null,
            shopType = null,
            onboardingCompletedAt = 1L,
            cloudCompanyId = null,
            createdAt = 1L,
            updatedAt = 1L,
            rowVersion = 1L,
            deletedAt = null,
        )
        val document = purchaseOrderDocument(
            detail = order,
            company = company,
            generatedDisplay = "Dec 14, 2026 1:30 PM",
        )
        // Builder precondition (zero-line documents cannot exist).
        assertThat(document.lines).hasSize(1)
        assertThat(document.poNumber).isEqualTo("PO/7")
        return document to PurchaseOrderLayoutPlan.compute(document)
    }

    @Test
    fun cacheFileIsUnderPurchaseOrdersDirWithPdfName() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val fileName = purchaseOrderPdfFileName("PO/7")
        val file = purchaseOrderCacheFile(context, fileName)
        assertThat(file.parentFile?.canonicalPath)
            .isEqualTo(File(context.cacheDir, "purchase-orders").canonicalPath)
        assertThat(file.parentFile?.isDirectory).isTrue()
        assertThat(file.name).isEqualTo("purchase-order-PO_7.pdf")
    }

    @Test
    fun shareIntentHasPdfTypeContentStreamAndGrantFlag() {
        val uri = Uri.parse(
            "content://com.shoppi.app.fileprovider/purchase-orders/" +
                "purchase-order-PO_7.pdf",
        )
        val intent = purchaseOrderShareIntent(uri)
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
        val fileName = purchaseOrderPdfFileName(document.poNumber)
        val written = purchaseOrderCacheFile(testContext, fileName)
        written.outputStream().use { output ->
            PurchaseOrderPdfRenderer.writePdfTo(
                context = testContext,
                document = document,
                plan = plan,
                output = output,
                pageIndices = plan.pages.indices.toList(),
            )
        }
        assertThat(written.exists()).isTrue()
        assertThat(written.length()).isGreaterThan(0L)

        val appCacheFile = purchaseOrderCacheFile(app, fileName)
        val authority = app.packageName + ".fileprovider"
        val uri = FileProvider.getUriForFile(app, authority, appCacheFile)
        assertThat(uri.scheme).isEqualTo("content")
        assertThat(uri.authority).isEqualTo("com.shoppi.app.fileprovider")
        assertThat(uri.path).endsWith("/purchase-orders/purchase-order-PO_7.pdf")
    }
}
