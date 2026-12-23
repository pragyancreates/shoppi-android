package com.shoppi.feature.catalog.print

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * LabelPrintAdapter device tests (M8 Task 11): real PdfDocument output
 * parsed back with PdfRenderer. Device androidTest is the harness
 * because :feature:catalog has no Robolectric dependency (only :app
 * screenshot tests use Robolectric) and PdfRenderer needs the real
 * framework; the module's existing androidTest suites are the
 * precedent. The framework Layout/Write result callbacks have
 * package-private constructors (android.print), so tests exercise
 * the adapter's layout/write core ([LabelPrintAdapter.buildDocumentInfo],
 * [LabelPrintAdapter.writePdfTo]) that onLayout/onWrite delegate to.
 * The detail "Print Label only with a barcode" gate is already
 * pinned by ItemDetailTest (printLabelButton assertions).
 */
@RunWith(AndroidJUnit4::class)
class LabelPrintTest {

    private fun threeItems(): List<LabelItem> = listOf(
        LabelItem(name = "Alpha Widget", sku = "STK-ALPHA", barcodeValue = "ABC123"),
        LabelItem(name = "Beta Gadget With A Very Long Name Exceeding Label", sku = "STK-BETA", barcodeValue = "0123456789"),
        LabelItem(name = "Gamma Fallback", sku = "STK-GAMMA", barcodeValue = null),
    )

    @Test
    fun labelMediaSizeIsTwoAndHalfByOneInches() {
        // Android MediaSize width/height are mils (1/1000 in), so
        // 2.5x1in is 2500x1000 mils = 180x72 pt pages in the PDF.
        assertThat(LabelPrintAdapter.LABEL_MEDIA_SIZE.id).isEqualTo("LABEL")
        assertThat(LabelPrintAdapter.LABEL_MEDIA_SIZE.widthMils).isEqualTo(2500)
        assertThat(LabelPrintAdapter.LABEL_MEDIA_SIZE.heightMils).isEqualTo(1000)
    }

    @Test
    fun layoutReportsOnePagePerLabel() {
        val adapter = LabelPrintAdapter(ApplicationProvider.getApplicationContext(), threeItems())
        assertThat(adapter.buildDocumentInfo().pageCount).isEqualTo(3)
    }

    @Test
    fun writeProducesPdfWithOneLabelPagePerItem() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("shoppi-labels", ".pdf", context.cacheDir)
        try {
            val adapter = LabelPrintAdapter(ApplicationProvider.getApplicationContext(), threeItems())
            FileOutputStream(file).use { output ->
                adapter.writePdfTo(output, listOf(0, 1, 2))
            }
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    assertThat(renderer.pageCount).isEqualTo(3)
                    for (index in 0 until renderer.pageCount) {
                        renderer.openPage(index).use { page ->
                            assertThat(page.width).isEqualTo(180)
                            assertThat(page.height).isEqualTo(72)
                        }
                    }
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun skuFallbackWhenBarcodeNullOrBlank() {
        // Web bulk rule: value = barcode || sku (PrintBarcodeLabel.tsx:67).
        assertThat(
            LabelItem(name = "Gamma", sku = "STK-GAMMA", barcodeValue = null).encodedValue,
        ).isEqualTo("STK-GAMMA")
        assertThat(
            LabelItem(name = "Gamma", sku = "STK-GAMMA", barcodeValue = "").encodedValue,
        ).isEqualTo("STK-GAMMA")
        assertThat(
            LabelItem(name = "Gamma", sku = "STK-GAMMA", barcodeValue = "  ").encodedValue,
        ).isEqualTo("STK-GAMMA")
        assertThat(
            LabelItem(name = "Gamma", sku = "STK-GAMMA", barcodeValue = "ABC123").encodedValue,
        ).isEqualTo("ABC123")
    }

    @Test
    fun adapterRejectsEmptyAndUnprintableValues() {
        assertThrows(IllegalArgumentException::class.java) {
            LabelPrintAdapter(ApplicationProvider.getApplicationContext(), emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            LabelPrintAdapter(ApplicationProvider.getApplicationContext(),
                listOf(LabelItem(name = "Bad", sku = "STK-BAD", barcodeValue = "ABC\u00e9")),
            )
        }
    }

    @Test
    fun sharedBarRunsStartAfterQuietZone() {
        // Same geometry feeds the detail preview and the printed label.
        val runs = BarcodeLabelCanvas.barRuns(com.shoppi.model.catalog.Code128B.encode("A"))
        assertThat(runs.first()).isEqualTo(10..11)
        assertThat(runs).isNotEmpty()
    }

    @Test
    fun ellipsizeTruncatesLongSkuAndValueToFit() {
        // Fix round 1 Minor 1: SKU and human-readable value lines must
        // be ellipsized like the name, or they clip off the 180pt page.
        val skuPaint = Paint().apply {
            textSize = 8f
            typeface = Typeface.MONOSPACE
        }
        val longSkuLine = "SKU: STK-" + "X".repeat(60)
        val skuResult = BarcodeLabelCanvas.ellipsize(longSkuLine, skuPaint, 164f)
        assertTrue(skuPaint.measureText(skuResult) <= 164f)
        assertThat(skuResult.endsWith("\u2026")).isTrue()
        assertThat(BarcodeLabelCanvas.ellipsize("SKU: STK-1", skuPaint, 164f))
            .isEqualTo("SKU: STK-1")

        val valuePaint = Paint().apply {
            textSize = 9f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.12f
        }
        val longValue = "9".repeat(50)
        val valueResult = BarcodeLabelCanvas.ellipsize(longValue, valuePaint, 164f)
        assertTrue(valuePaint.measureText(valueResult) <= 164f)
        assertThat(valueResult.endsWith("\u2026")).isTrue()
        assertThat(valueResult.length).isLessThan(longValue.length)
    }

    @Test
    fun longSkuAndBarcodeStillProduceValidLabelPdf() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("shoppi-labels-long", ".pdf", context.cacheDir)
        try {
            val adapter = LabelPrintAdapter(ApplicationProvider.getApplicationContext(),
                listOf(
                    LabelItem(
                        name = "A Very Long Item Name That Exceeds The Label Width",
                        sku = "STK-" + "X".repeat(60),
                        barcodeValue = "9".repeat(50),
                    ),
                ),
            )
            FileOutputStream(file).use { output -> adapter.writePdfTo(output, listOf(0)) }
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    assertThat(renderer.pageCount).isEqualTo(1)
                    renderer.openPage(0).use { page ->
                        val bitmap = Bitmap.createBitmap(180, 72, Bitmap.Config.ARGB_8888)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        var darkPixels = 0
                        for (y in 0 until bitmap.height) {
                            for (x in 0 until bitmap.width) {
                                val pixel = bitmap.getPixel(x, y)
                                val green = (pixel shr 8) and 0xFF
                                if (green < 128) darkPixels++
                            }
                        }
                        assertTrue("label page should render ink", darkPixels > 100)
                    }
                }
            }
        } finally {
            file.delete()
        }
    }
}
