package com.shoppi.feature.catalog.print

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.shoppi.model.catalog.Code128B

/**
 * Shared barcode-label drawing (M8 Task 11): the printed label
 * (PDF page via [drawLabel]) and the item-detail preview
 * ([BarcodeLabelPreview]) both draw bars from the same
 * [Code128B.encode] module list and the same [barRuns] geometry, so
 * screen and print cannot diverge. Layout mirrors the web label
 * (BarcodeDisplay.tsx:110-122, PrintBarcodeLabel.tsx:81-97): item
 * name, "SKU: ...", bars, then the human-readable value below the
 * bars. Name, SKU, and value lines are all ellipsized to fit.
 */
object BarcodeLabelCanvas {

    /** Contiguous `true` (bar) module ranges, as module-index ranges. */
    fun barRuns(modules: List<Boolean>): List<IntRange> {
        val runs = mutableListOf<IntRange>()
        var start = -1
        for ((index, isBar) in modules.withIndex()) {
            if (isBar && start < 0) {
                start = index
            } else if (!isBar && start >= 0) {
                runs.add(start..(index - 1))
                start = -1
            }
        }
        if (start >= 0) runs.add(start..modules.lastIndex)
        return runs
    }

    /**
     * Draws one full label (name / SKU / bars / value) into [bounds]
     * on an Android [Canvas] (a PDF page at 180x72pt in production).
     * Text sizes are in the canvas's own units (points for print).
     */
    fun drawLabel(canvas: Canvas, item: LabelItem, bounds: RectF) {
        val padX = 8f
        val availableWidth = bounds.width() - 2 * padX

        val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 10f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val skuPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.DKGRAY
            textSize = 8f
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.CENTER
        }
        val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 9f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.12f
        }
        val barPaint = Paint().apply { color = Color.BLACK }

        val centerX = bounds.centerX()
        var baseline = bounds.top + 6f + namePaint.textSize
        canvas.drawText(
            ellipsize(item.name, namePaint, availableWidth),
            centerX,
            baseline,
            namePaint,
        )
        baseline += skuPaint.textSize + 2f
        canvas.drawText(
            ellipsize("SKU: " + item.sku, skuPaint, availableWidth),
            centerX,
            baseline,
            skuPaint,
        )

        val barsTop = baseline + 3f
        val barsHeight = 26f
        drawBars(
            canvas = canvas,
            modules = Code128B.encode(item.encodedValue),
            left = bounds.left + padX,
            top = barsTop,
            width = availableWidth,
            height = barsHeight,
            paint = barPaint,
        )
        canvas.drawText(
            ellipsize(item.encodedValue, valuePaint, availableWidth),
            centerX,
            barsTop + barsHeight + valuePaint.textSize + 2f,
            valuePaint,
        )
    }

    /** Draws the bar modules of [modules] scaled into the given rect. */
    fun drawBars(
        canvas: Canvas,
        modules: List<Boolean>,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        paint: Paint,
    ) {
        if (modules.isEmpty()) return
        val moduleWidth = width / modules.size
        for (run in barRuns(modules)) {
            val x1 = left + run.first * moduleWidth
            val x2 = left + (run.last + 1) * moduleWidth
            canvas.drawRect(x1, top, x2, top + height, paint)
        }
    }

    /**
     * Truncates [text] with an ellipsis so it fits [maxWidth] (web CSS
     * ellipsis). Internal so device tests can pin the fit directly.
     */
    internal fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 0 && paint.measureText(text.substring(0, end) + "\u2026") > maxWidth) {
            end--
        }
        return if (end <= 0) "\u2026" else text.substring(0, end) + "\u2026"
    }
}

/**
 * Item-detail barcode preview: bars only (small height), drawn from
 * the same [Code128B.encode] modules and [BarcodeLabelCanvas.barRuns]
 * geometry as the printed label. Caller guards with
 * [Code128B.isPrintableBarcode] so a legacy unprintable value shows
 * its text without bars instead of throwing.
 */
@Composable
fun BarcodeLabelPreview(value: String, modifier: Modifier = Modifier) {
    val modules = remember(value) { Code128B.encode(value) }
    val barColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface
    ComposeCanvas(
        modifier = modifier.semantics { contentDescription = "Barcode: " + value },
    ) {
        if (modules.isEmpty()) return@ComposeCanvas
        val moduleWidth = size.width / modules.size
        for (run in BarcodeLabelCanvas.barRuns(modules)) {
            drawRect(
                color = barColor,
                topLeft = Offset(run.first * moduleWidth, 0f),
                size = Size((run.last + 1 - run.first) * moduleWidth, size.height),
            )
        }
    }
}
