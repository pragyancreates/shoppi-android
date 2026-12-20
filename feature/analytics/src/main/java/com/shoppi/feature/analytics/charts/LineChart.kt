package com.shoppi.feature.analytics.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shoppi.designsystem.theme.GeistMono
import com.shoppi.designsystem.theme.ShoppiSpacing
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max

/**
 * One line series (web recharts Line datum, native form). A null
 * point breaks the line (web `connectNulls={false}`): the insights
 * demand series aligns actuals and projections on one shared day
 * axis this way. Non-null lists draw exactly as before.
 */
data class LineSeries(
    val label: String,
    val points: List<Float?>,
    val dashed: Boolean,
)

private val LineLegendHeight = 24.dp
private val LineStrokeWidth = 2.dp
private val LineDotRadius = 3.dp
private val MinPlotHeight = 80.dp
private val DefaultPlotHeight = 180.dp

/** Tick label: whole numbers render bare, fractions to one decimal. */
internal fun formatLineTick(value: Float): String =
    if (value == value.toInt().toFloat()) value.toInt().toString()
    else String.format(Locale.US, "%.1f", value)

/**
 * Canvas line chart with legend, gridlines, axis labels and dots
 * (M19 spec 5.8, Dv1). [modifier] should bound the height (the plot
 * fills what remains under the legend); unbounded heights fall back
 * to a 180dp plot. [referenceLineY] draws a dashed horizontal
 * reference (web demand-chart reorder point in T9) with a tinted
 * zone below it and an optional [referenceLineLabel] at its right
 * end. Series colors cycle primary / muted grey / amber roles - the
 * web trends order (received green, shipped grey dashed, adjusted
 * amber). The container semantics carry the caller-built
 * [contentDescription] (web aria-label + headline summary).
 */
@Composable
fun ShoppiLineChart(
    series: List<LineSeries>,
    xLabels: List<String>,
    contentDescription: String,
    modifier: Modifier = Modifier,
    referenceLineY: Float? = null,
    referenceLineLabel: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val palette = listOf(
        scheme.primary,
        scheme.onSurfaceVariant,
        scheme.secondary,
        scheme.error,
        scheme.tertiary,
    )
    val legendColors = series.mapIndexed { index, _ -> palette[index % palette.size] }

    BoxWithConstraints(
        modifier = modifier.semantics { this.contentDescription = contentDescription },
    ) {
        val plotHeight: Dp =
            if (maxHeight == Dp.Infinity) DefaultPlotHeight
            else (maxHeight - LineLegendHeight - ShoppiSpacing.small).coerceAtLeast(MinPlotHeight)
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(LineLegendHeight),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            ) {
                series.forEachIndexed { index, item ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
                    ) {
                        LineSwatch(color = legendColors[index], dashed = item.dashed)
                        Text(
                            text = item.label,
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
                if (referenceLineLabel != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
                    ) {
                        LineSwatch(color = scheme.error, dashed = true)
                        Text(
                            text = referenceLineLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }
            val textMeasurer = rememberTextMeasurer()
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(plotHeight),
            ) {
                val tickStyle = TextStyle(
                    color = scheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    fontFamily = GeistMono,
                )
                var maxY = 1f
                series.forEach { item ->
                    item.points.forEach { point -> if (point != null) maxY = max(maxY, point) }
                }
                if (referenceLineY != null) maxY = max(maxY, referenceLineY)

                val leftPad = 40.dp.toPx()
                val rightPad = 8.dp.toPx()
                val topPad = 8.dp.toPx()
                val bottomPad = 24.dp.toPx()
                val plotLeft = leftPad
                val plotTop = topPad
                val plotWidth = (size.width - leftPad - rightPad).coerceAtLeast(0f)
                val plotHeightPx = (size.height - topPad - bottomPad).coerceAtLeast(0f)
                val plotBottom = plotTop + plotHeightPx
                fun yFor(value: Float): Float =
                    plotBottom - (value / maxY) * plotHeightPx
                fun xFor(index: Int, count: Int): Float =
                    if (count <= 1) plotLeft + plotWidth / 2f
                    else plotLeft + plotWidth * index / (count - 1)

                val gridColor = scheme.outlineVariant.copy(alpha = 0.6f)
                val ticks = 3
                for (tickIndex in 0..ticks) {
                    val fraction = tickIndex.toFloat() / ticks
                    val y = plotBottom - fraction * plotHeightPx
                    drawLine(gridColor, Offset(plotLeft, y), Offset(plotLeft + plotWidth, y), 1.dp.toPx())
                    val label = formatLineTick(maxY * fraction)
                    val measured = textMeasurer.measure(label, tickStyle)
                    drawText(
                        textMeasurer,
                        label,
                        topLeft = Offset(plotLeft - measured.size.width - 6.dp.toPx(), y - measured.size.height / 2f),
                        style = tickStyle,
                    )
                }
                drawLine(
                    scheme.outlineVariant,
                    Offset(plotLeft, plotTop),
                    Offset(plotLeft, plotBottom),
                    1.dp.toPx(),
                )

                if (referenceLineY != null) {
                    val refY = yFor(referenceLineY)
                    drawRect(
                        color = scheme.error.copy(alpha = 0.08f),
                        topLeft = Offset(plotLeft, refY),
                        size = androidx.compose.ui.geometry.Size(plotWidth, plotBottom - refY),
                    )
                    drawLine(
                        color = scheme.error,
                        start = Offset(plotLeft, refY),
                        end = Offset(plotLeft + plotWidth, refY),
                        strokeWidth = LineStrokeWidth.toPx(),
                        pathEffect = PathEffect.dashPathEffect(
                            floatArrayOf(6.dp.toPx(), 4.dp.toPx()),
                        ),
                    )
                    if (referenceLineLabel != null) {
                        val measured = textMeasurer.measure(referenceLineLabel, tickStyle)
                        drawText(
                            textMeasurer,
                            referenceLineLabel,
                            topLeft = Offset(
                                plotLeft + plotWidth - measured.size.width,
                                refY - measured.size.height - 4.dp.toPx(),
                            ),
                            style = tickStyle.copy(color = scheme.error),
                        )
                    }
                }

                series.forEachIndexed { seriesIndex, item ->
                    if (item.points.isEmpty()) return@forEachIndexed
                    val color = legendColors[seriesIndex]
                    val strokeWidth = LineStrokeWidth.toPx()
                    val path = Path()
                    var drawing = false
                    item.points.forEachIndexed { pointIndex, value ->
                        if (value == null) {
                            drawing = false
                            return@forEachIndexed
                        }
                        val x = xFor(pointIndex, item.points.size)
                        val y = yFor(value)
                        if (!drawing) path.moveTo(x, y) else path.lineTo(x, y)
                        drawing = true
                    }
                    drawPath(
                        path = path,
                        color = color,
                        style = Stroke(
                            width = strokeWidth,
                            cap = androidx.compose.ui.graphics.StrokeCap.Round,
                            join = androidx.compose.ui.graphics.StrokeJoin.Round,
                            pathEffect = if (item.dashed) {
                                PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
                            } else {
                                null
                            },
                        ),
                    )
                    item.points.forEachIndexed { pointIndex, value ->
                        if (value == null) return@forEachIndexed
                        drawCircle(
                            color = color,
                            radius = LineDotRadius.toPx(),
                            center = Offset(xFor(pointIndex, item.points.size), yFor(value)),
                        )
                    }
                }

                if (xLabels.isNotEmpty()) {
                    val stride = max(1, ceil(xLabels.size / 5.0).toInt())
                    xLabels.forEachIndexed { index, label ->
                        if (index % stride != 0 && index != xLabels.lastIndex) return@forEachIndexed
                        val measured = textMeasurer.measure(label, tickStyle)
                        val centerX = if (xLabels.size == 1) {
                            plotLeft + plotWidth / 2f
                        } else {
                            plotLeft + plotWidth * index / (xLabels.size - 1)
                        }
                        val left = (centerX - measured.size.width / 2f)
                            .coerceIn(plotLeft, (plotLeft + plotWidth - measured.size.width).coerceAtLeast(plotLeft))
                        drawText(
                            textMeasurer,
                            label,
                            topLeft = Offset(left, plotBottom + 6.dp.toPx()),
                            style = tickStyle,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LineSwatch(color: Color, dashed: Boolean) {
    Canvas(modifier = Modifier.width(24.dp).height(8.dp)) {
        drawLine(
            color = color,
            start = Offset(0f, size.height / 2f),
            end = Offset(size.width, size.height / 2f),
            strokeWidth = LineStrokeWidth.toPx(),
            cap = androidx.compose.ui.graphics.StrokeCap.Round,
            pathEffect = if (dashed) {
                PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
            } else {
                null
            },
        )
    }
}