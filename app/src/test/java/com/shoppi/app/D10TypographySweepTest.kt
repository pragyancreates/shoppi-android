package com.shoppi.app

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * Task D10 residual guards for properties Compose semantics cannot expose:
 * raw type overrides in MAIN UI code and raw dropdown menus. The five paper
 * sheets and the print/PDF renderers are intentionally excluded — their
 * `sheetTextStyle`/point metrics are faithful document content, not UI type.
 */
class D10TypographySweepTest {

    @Test
    fun mainUi_hasNoRawFontWeightSizeOrFamilyOverrides() {
        mainUiFiles().forEach { file ->
            val text = file.readText()
            listOf("FontWeight.", "fontWeight =", "fontSize =", "fontFamily =").forEach { token ->
                assertWithMessage("$file contains raw '$token'")
                    .that(text.contains(token)).isFalse()
            }
        }
    }

    @Test
    fun appAndFeatures_haveNoRawDropdownMenuCalls() {
        val rawMenu = Regex("(?<!Shoppi)(?<!Exposed)DropdownMenu\\(")
        mainUiFiles().forEach { file ->
            assertWithMessage("$file opens a raw DropdownMenu")
                .that(rawMenu.containsMatchIn(file.readText())).isFalse()
        }
    }

    private fun mainUiFiles(): List<File> {
        val roots = listOf("app/src/main/java") +
            File(".").resolve("feature")
                .listFiles { dir -> dir.isDirectory }
                .orEmpty()
                .map { "feature/${it.name}/src/main/java" } +
            listOf("core/scanner/src/main/java")
        return roots.mapNotNull { locateOrNull(it) }
            .flatMap { root ->
                root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            }
            .filterNot { isExcluded(it) }
            .toList()
    }

    private fun isExcluded(file: File): Boolean {
        val path = file.path.replace('\\', '/')
        // Faithful paper content in the five document sheets.
        if (path.contains("/document/") && path.substringAfterLast('/').let { name ->
                listOf(
                    "InvoiceDocumentSheet.kt",
                    "ReceiptDocumentSheet.kt",
                    "StatementDocumentSheet.kt",
                    "DaybookDocumentSheet.kt",
                    "PurchaseOrderDocumentSheet.kt",
                ).contains(name)
            }
        ) {
            return true
        }
        // Print/PDF output metrics must remain byte-behavior identical.
        return path.substringAfterLast('/').let { name ->
            name.contains("PdfRenderer") || name.contains("PrintAdapter") ||
                name.contains("LayoutPlan") || name.endsWith("Layout.kt")
        }
    }

    private fun locateOrNull(relative: String): File? {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        repeat(6) {
            val current = dir ?: return null
            val candidate = File(current, relative)
            if (candidate.exists()) return candidate
            dir = current.parentFile
        }
        return null
    }
}
