package com.shoppi.app.documents

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * D9 source-level rollout pins. Everything observable (zoom arithmetic,
 * paper white in both schemes, preview renders at 328dp) is pinned by JVM /
 * Robolectric tests; these pins cover the wiring that is not exposed through
 * Compose semantics: shared-preview adoption, raw primitive containment,
 * wrapping action rows, in-viewport live regions and IME insets.
 */
class D9RolloutWiringTest {

    @Test
    fun allFiveDocumentSheetsUseTheSharedZoomablePreview() {
        val sheets = documentSheets()
        assertThat(sheets).hasSize(5)
        sheets.forEach { file ->
            val src = file.readText()
            assertThat(src).contains("ShoppiDocumentPreview(")
            assertThat(src).contains("rememberShoppiDocumentScale()")
            // The old fontScale=1 pinning is gone (real-sp content now).
            assertThat(src).doesNotContain("Font scale pinned to 1")
            assertThat(src).doesNotContain("density*fontScale")
        }
    }

    @Test
    fun d9FeaturesHaveNoRawDialogDatePickerOrProgressCalls() {
        val offenders = featureSources("invoices", "receipts", "ledgers", "daybook", "purchaseorders")
            .filter { file ->
                val src = file.readText()
                RAW_CALLS.any { call -> Regex("""(?<!\w)${Regex.escape(call)}""").containsMatchIn(src) }
            }
            .map { it.name }
        assertThat(offenders).isEmpty()
    }

    @Test
    fun documentActionRowsWrapOnCompactWidths() {
        documentHosts().forEach { file ->
            assertThat(file.readText()).contains("FlowRow")
        }
    }

    @Test
    fun documentActionErrorsAreLiveRegions() {
        documentHosts().forEach { file ->
            val source = file.readText()
            assertThat(
                source.contains("shoppiPoliteLiveRegion()") ||
                    source.contains("liveRegion = LiveRegionMode.Polite"),
            ).isTrue()
        }
    }

    @Test
    fun entryAndListSurfacesConsumeImeInsets() {
        val files = listOf(
            featureFile("receipts", "receive/ReceivePaymentScreen.kt"),
            featureFile("invoices", "editor/InvoiceEditorScreen.kt"),
            featureFile("invoices", "list/InvoiceListScreen.kt"),
            featureFile("receipts", "list/ReceiptListScreen.kt"),
            featureFile("ledgers", "list/LedgerListScreen.kt"),
            featureFile("daybook", "list/DaybookListScreen.kt"),
            featureFile("purchaseorders", "list/PurchaseOrdersListScreen.kt"),
        )
        files.forEach { file ->
            val src = file.readText()
            assertThat(src.contains("shoppiListImePadding()") || src.contains("imePadding()"))
                .isTrue()
        }
    }

    @Test
    fun legacyAliasesAndRawWeightsAreAbsentOutsidePaperContent() {
        val uiFiles = listOf(
            featureFile("purchaseorders", "detail/PurchaseOrderDetailSheet.kt"),
            featureFile("invoices", "editor/InvoiceEditorScreen.kt"),
            featureFile("receipts", "receive/ReceivePaymentScreen.kt"),
        )
        uiFiles.forEach { file ->
            val src = file.readText()
            assertThat(
                Regex("""\bShoppi(?:Secondary|Primary|Muted|Destructive|Background|Border|Input|StockHealthy|StockLow|StockOut)\b""")
                    .doesNotMatchAny(listOf(src)),
            ).isTrue()
            assertThat(src).doesNotContain("FontFamily.Monospace")
            assertThat(src).doesNotContain("FontFamily.Default")
        }
    }

    @Test
    fun noSheetHostsHardcodedChromeColors() {
        // Paper stays white/black; the *chrome* uses scheme roles. The PO
        // host shares a file with its paper renderer (which legitimately
        // owns the paper's Ink/ShadedRow tokens), so only the four dedicated
        // chrome hosts are pinned here.
        listOf(
            featureFile("invoices", "document/InvoiceDocumentScreen.kt"),
            featureFile("receipts", "document/ReceiptDocumentScreen.kt"),
            featureFile("ledgers", "document/StatementDocumentScreen.kt"),
            featureFile("daybook", "list/DaybookPreviewSheet.kt"),
        ).forEach { file ->
            assertThat(file.readText()).doesNotContain("Color(0xFF")
        }
    }

    private companion object {
        val RAW_CALLS = listOf(
            "DatePickerDialog(",
            "AlertDialog(",
            "CircularProgressIndicator(",
            "LinearProgressIndicator(",
        )

        fun documentSheets(): List<File> = listOf(
            featureFile("invoices", "document/InvoiceDocumentSheet.kt"),
            featureFile("receipts", "document/ReceiptDocumentSheet.kt"),
            featureFile("ledgers", "document/StatementDocumentSheet.kt"),
            featureFile("daybook", "document/DaybookDocumentSheet.kt"),
            featureFile("purchaseorders", "document/PurchaseOrderDocumentSheet.kt"),
        )

        fun documentHosts(): List<File> = listOf(
            featureFile("invoices", "document/InvoiceDocumentScreen.kt"),
            featureFile("receipts", "document/ReceiptDocumentScreen.kt"),
            featureFile("ledgers", "document/StatementDocumentScreen.kt"),
            featureFile("daybook", "list/DaybookPreviewSheet.kt"),
            featureFile("purchaseorders", "document/PurchaseOrderDocumentSheet.kt"),
        )

        fun featureSources(vararg modules: String): List<File> {
            val root = repoRoot()
            return modules.flatMap { module ->
                val dir = File(root, "feature/$module/src/main/java")
                if (!dir.isDirectory) return@flatMap emptyList()
                dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
            }
        }

        fun featureFile(module: String, relative: String): File =
            File(repoRoot(), "feature/$module/src/main/java/com/shoppi/feature/$module/$relative")

        fun repoRoot(): File {
            var dir: File? = File(System.getProperty("user.dir") ?: ".")
            for (i in 0 until 8) {
                val current = dir ?: break
                if (File(current, "feature").isDirectory && File(current, "app").isDirectory) {
                    return current
                }
                dir = current.parentFile
            }
            error("Cannot locate repo root from ${System.getProperty("user.dir") ?: "."}")
        }
    }
}

private fun <T> Regex.doesNotMatchAny(values: Iterable<T>): Boolean =
    values.none { containsMatchIn(it.toString()) }
