package com.shoppi.feature.analytics.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.theme.ShoppiChartColors
import com.shoppi.designsystem.theme.ShoppiMonoTextStyle
import com.shoppi.designsystem.theme.ShoppiSpacing
import java.util.Locale
import kotlin.math.ceil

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

private val LineStrokeWidth = 2.dp
private val LineDotRadius = 3.dp
private val DefaultPlotHeight = 180.dp

/** Tick label: whole numbers render bare, fractions to one decimal. */
internal fun formatLineTick(value: Float): String =
    if (value == value.toInt().toFloat()) value.toInt().toString()
    else String.format(Locale.US, "%.1f", value)

/** Left positions for fitted ticks. Keep the endpoints when they fit, then fill the interior. */
internal fun fitLineLabels(
    widths: List<Int>,
    centers: List<Float>,
    start: Float,
    end: Float,
    gap: Float,
): List<Float?> {
    if (widths.isEmpty()) return emptyList()
    val positions = widths.mapIndexed { index, width ->
        if (width > end - start) null else (centers[index] - width / 2f).coerceIn(start, end - width)
    }
    val placed = MutableList<Float?>(widths.size) { null }
    val last = widths.lastIndex
    placed[0] = positions[0]
    var previousRight = placed[0]?.plus(widths[0]) ?: (start - gap)
    val lastLeft = positions[last]?.takeIf { last != 0 && it >= previousRight + gap }
    for (index in 1 until last) {
        val left = positions[index] ?: continue
        if (left >= previousRight + gap && left + widths[index] <= (lastLeft?.minus(gap) ?: end)) {
            placed[index] = left
            previousRight = left + widths[index]
        }
    }
    if (last != 0) placed[last] = lastLeft
    return placed
}

/**
 * Canvas line chart with legend, gridlines, axis labels and dots
 * (M19 spec 5.8, Dv1). [modifier] should bound the height (the plot
 * fills what remains under the legend); unbounded heights fall back
 * to a 180dp plot. [referenceLineY] draws a dashed horizontal
 * reference (web demand-chart reorder point in T9) with a tinted
 * zone below it and an optional [referenceLineLabel] in the wrapping legend.
 * Series colors cycle the DS green-only chart palette; the web trends
 * order (received / shipped dashed / adjusted) is preserved by series order
 * and dashing, never by a non-green hue. The container semantics carry the
 * caller-built [contentDescription] (web aria-label + headline summary).
 */
@OptIn(ExperimentalLayoutApi::class)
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
    val palette = ShoppiChartColors()
    val legendColors = series.mapIndexed { index, _ -> palette[index % palette.size] }
    // Give the reference a high-contrast role and its own dash pattern.
    val referenceColor = scheme.onSurfaceVariant

    BoxWithConstraints(
        modifier = modifier.semantics { this.contentDescription = contentDescription },
    ) {
        val unboundedHeight = !constraints.hasBoundedHeight
        Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
            ) {
                series.forEachIndexed { index, item ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
                    ) {
                        LineSwatch(color = legendColors[index], pattern = seriesPattern(index, item))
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
                        LineSwatch(color = referenceColor, pattern = LinePattern.Reference)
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
                    .then(if (unboundedHeight) Modifier.height(DefaultPlotHeight) else Modifier.weight(1f)),
            ) {
                val tickStyle = ShoppiMonoTextStyle.copy(color = scheme.onSurfaceVariant)
                var maxY = 0f
                var minY = 0f
                series.forEach { item ->
                    item.points.filterNotNull().forEach { point ->
                        maxY = maxOf(maxY, point)
                        minY = minOf(minY, point)
                    }
                }
                if (referenceLineY != null) {
                    maxY = maxOf(maxY, referenceLineY)
                    minY = minOf(minY, referenceLineY)
                }
                if (maxY == minY) maxY = minY + 1f

                val tickGap = 6.dp.toPx()
                val tickCount = 3
                val yLabels = (0..tickCount).map { index ->
                    val value = minY + (maxY - minY) * (index.toFloat() / tickCount)
                    textMeasurer.measure(formatLineTick(value), tickStyle)
                }
                val yLabelHeight = yLabels.maxOf { it.size.height }.toFloat()
                val xLabelHeight = if (xLabels.isEmpty()) 0f else yLabelHeight + tickGap
                val leftPad = (yLabels.maxOf { it.size.width } + tickGap).coerceAtMost(size.width * 0.45f)
                val rightPad = 8.dp.toPx()
                val topPad = yLabelHeight / 2f
                val bottomPad = maxOf(yLabelHeight / 2f, xLabelHeight)
                val plotLeft = leftPad
                val plotTop = topPad
                val plotWidth = (size.width - leftPad - rightPad).coerceAtLeast(0f)
                val plotHeightPx = (size.height - topPad - bottomPad).coerceAtLeast(0f)
                if (plotWidth == 0f || plotHeightPx == 0f) return@Canvas
                val plotBottom = plotTop + plotHeightPx
                fun yFor(value: Float): Float =
                    plotBottom - ((value - minY) / (maxY - minY)) * plotHeightPx
                fun xFor(index: Int, count: Int): Float =
                    if (count <= 1) plotLeft + plotWidth / 2f
                    else plotLeft + plotWidth * index / (count - 1)

                val gridColor = scheme.outlineVariant.copy(alpha = 0.6f)
                for ((tickIndex, measured) in yLabels.withIndex()) {
                    val fraction = tickIndex.toFloat() / tickCount
                    val y = plotBottom - fraction * plotHeightPx
                    drawLine(gridColor, Offset(plotLeft, y), Offset(plotLeft + plotWidth, y), 1.dp.toPx())
                    val labelX = plotLeft - measured.size.width - tickGap
                    val skipInterior = plotHeightPx / tickCount < yLabelHeight && tickIndex in 1 until tickCount
                    if (labelX >= 0f && !skipInterior) {
                        drawText(measured, topLeft = Offset(labelX, y - measured.size.height / 2f))
                    }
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
                        color = referenceColor.copy(alpha = 0.08f),
                        topLeft = Offset(plotLeft, refY),
                        size = androidx.compose.ui.geometry.Size(plotWidth, plotBottom - refY),
                    )
                    drawLine(
                        color = referenceColor,
                        start = Offset(plotLeft, refY),
                        end = Offset(plotLeft + plotWidth, refY),
                        strokeWidth = LineStrokeWidth.toPx(),
                        pathEffect = linePathEffect(LinePattern.Reference),
                    )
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
                            pathEffect = linePathEffect(seriesPattern(seriesIndex, item)),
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
                    val stride = maxOf(1, ceil((xLabels.size - 1) / 4.0).toInt())
                    val indices = xLabels.indices.filter { it % stride == 0 || it == xLabels.lastIndex }
                    val labels = indices.map { textMeasurer.measure(xLabels[it], tickStyle) }
                    val positions = fitLineLabels(
                        widths = labels.map { it.size.width },
                        centers = indices.map { xFor(it, xLabels.size) },
                        start = plotLeft,
                        end = plotLeft + plotWidth,
                        gap = tickGap,
                    )
                    positions.forEachIndexed { index, left ->
                        if (left != null) drawText(labels[index], topLeft = Offset(left, plotBottom + tickGap))
                    }
                }
            }
        }
    }
}

private enum class LinePattern { Solid, Dashed, Dotted, Reference }

private fun seriesPattern(index: Int, series: LineSeries): LinePattern = when {
    series.dashed -> LinePattern.Dashed
    index == 2 -> LinePattern.Dotted
    else -> LinePattern.Solid
}

private fun Density.linePathEffect(pattern: LinePattern): PathEffect? = when (pattern) {
    LinePattern.Solid -> null
    LinePattern.Dashed -> PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
    LinePattern.Dotted -> PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 4.dp.toPx()))
    LinePattern.Reference -> PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 3.dp.toPx(), 2.dp.toPx(), 3.dp.toPx()))
}

@Composable
private fun LineSwatch(color: Color, pattern: LinePattern) {
    Canvas(modifier = Modifier.width(24.dp).height(8.dp)) {
        drawLine(
            color = color,
            start = Offset(0f, size.height / 2f),
            end = Offset(size.width, size.height / 2f),
            strokeWidth = LineStrokeWidth.toPx(),
            cap = androidx.compose.ui.graphics.StrokeCap.Round,
            pathEffect = linePathEffect(pattern),
        )
    }
}
