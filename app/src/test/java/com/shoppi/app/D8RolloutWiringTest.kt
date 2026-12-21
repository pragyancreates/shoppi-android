package com.shoppi.app

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * Task D8 source pins for properties that Compose semantics cannot expose:
 * insets modifiers, motion tokens, palette ownership and raw-dialog/menu
 * containment. Semantics-visible behavior is pinned behaviorally in the
 * feature tests (D4/D5 precedent: precise source pins only for non-semantics
 * props).
 */
class D8RolloutWiringTest {

    @Test
    fun globalSearch_appliesDsImePadding() {
        val source = source("feature/dashboard/src/main/java/com/shoppi/feature/dashboard/search/GlobalSearchScreen.kt")
        assertThat(source).contains("shoppiListImePadding()")
    }

    @Test
    fun catalog_usesShoppiMotionWithoutRawPaletteOrTypeOverrides() {
        val screen = source("feature/catalog/src/main/java/com/shoppi/feature/catalog/CatalogScreen.kt")
        assertThat(screen).contains("ShoppiMotion.")
        assertNoRawPaletteOrType("feature/catalog/src/main")
    }

    @Test
    fun parties_haveNoRawPaletteOrTypeOverrides() {
        assertNoRawPaletteOrType("feature/parties/src/main")
        listOf(
            "feature/parties/src/main/java/com/shoppi/feature/parties/customers/CustomerDirectoryScreen.kt",
            "feature/parties/src/main/java/com/shoppi/feature/parties/suppliers/SuppliersScreen.kt",
        ).forEach { path ->
            assertWithMessage(path).that(source(path)).contains("ShoppiMotion.")
        }
    }

    @Test
    fun analyticsCharts_consumeDsGreenChartPalette() {
        listOf(
            "feature/analytics/src/main/java/com/shoppi/feature/analytics/charts/BarChart.kt",
            "feature/analytics/src/main/java/com/shoppi/feature/analytics/charts/DonutChart.kt",
            "feature/analytics/src/main/java/com/shoppi/feature/analytics/charts/LineChart.kt",
        ).forEach { path ->
            val chart = source(path)
            assertWithMessage(path).that(chart).contains("ShoppiChartColors()")
            assertWithMessage(path).that(chart).doesNotContain("scheme.error")
            assertWithMessage(path).that(chart).doesNotContain("scheme.secondary")
        }
    }

    @Test
    fun charts_markNegativeValuesWithoutHue() {
        val bar = source("feature/analytics/src/main/java/com/shoppi/feature/analytics/charts/BarChart.kt")
        val donut = source("feature/analytics/src/main/java/com/shoppi/feature/analytics/charts/DonutChart.kt")
        assertWithMessage("bar hatching").that(bar).contains("row.rawValue < 0")
        assertWithMessage("donut outlier is explicit, not a hue-key heuristic")
            .that(donut).doesNotContain("colorIndex == 3")
        assertWithMessage("donut outlier covers status flag and negative value")
            .that(donut).contains("isDonutOutlier(slice: DonutSlice)")
        assertWithMessage("donut minus marker").that(donut).contains("− ")

        val screen = source("feature/analytics/src/main/java/com/shoppi/feature/analytics/AnalyticsScreen.kt")
        assertWithMessage("stock-status caller marks NEGATIVE only")
            .that(screen).contains("outlier = slice.kind == StockStatus.NEGATIVE")
        assertWithMessage("cost caller marks no outliers")
            .that(screen).doesNotContain("colorIndex = 3")
    }

    @Test
    fun d8Features_haveNoRawDialogPickerOrMenuCalls() {
        val roots = listOf(
            "feature/catalog/src/main",
            "feature/parties/src/main",
            "feature/dashboard/src/main",
            "feature/analytics/src/main",
            "core/scanner/src/main",
        )
        val forbidden = listOf(
            "(?<!Shoppi)AlertDialog\\(",
            "(?<!Shoppi)DatePickerDialog\\(",
            "(?<!Shoppi)DropdownMenu\\(",
        )
        roots.forEach { root ->
            sourceFiles(root).forEach { file ->
                forbidden.forEach { pattern ->
                    assertWithMessage("$file contains raw $pattern")
                        .that(Regex(pattern).containsMatchIn(file.readText())).isFalse()
                }
            }
        }
    }

    private fun assertNoRawPaletteOrType(root: String) {
        sourceFiles(root).forEach { file ->
            val text = file.readText()
            listOf("FontWeight.", "FontFamily.Monospace", "Color(0x").forEach { token ->
                assertWithMessage("$file contains $token")
                    .that(text.contains(token)).isFalse()
            }
        }
    }

    private fun source(relative: String): String = locate(relative).readText()

    private fun sourceFiles(relativeRoot: String): List<File> =
        locate(relativeRoot).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private fun locate(relative: String): File {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(6) {
            val candidate = File(dir, relative)
            if (candidate.exists()) return candidate
            dir = dir.parentFile ?: error("Cannot locate $relative")
        }
        error("Cannot locate $relative from ${System.getProperty("user.dir") ?: "."}")
    }
}
