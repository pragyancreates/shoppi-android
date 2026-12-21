package com.shoppi.feature.analytics.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.theme.ShoppiChartColors
import com.shoppi.designsystem.theme.ShoppiMonoTextStyle
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.catalog.StockStatus

/**
 * One donut slice; [percentText] is pre-formatted by the caller (web label).
 * [colorIndex] keys the hue by slice identity (web binds color by status
 * name), never by position in the filtered slice list. [outlier] is an
 * explicit caller marker (e.g. NEGATIVE stock status); it is deliberately
 * independent of [colorIndex], because other callers key hue by position and
 * an index-3 slice is then an ordinary positive category.
 */
data class DonutSlice(
    val label: String,
    val value: Double,
    val percentText: String,
    val colorIndex: Int,
    val outlier: Boolean = false,
)

/**
 * The only signals that may dash a donut arc and its legend marker: an
 * explicit caller outlier flag or a genuinely negative value. A color index
 * is never a signal — it is only a palette key.
 */
internal fun isDonutOutlier(slice: DonutSlice): Boolean = slice.outlier || slice.value < 0

/**
 * Stable donut color keys for stock-status slices (web STATUS_LABELS order:
 * In Stock 0, Low Stock 1, Out of Stock 2), so hues stay attached to the
 * status when other slices are filtered out.
 */
internal fun stockStatusDonutColorIndex(kind: StockStatus): Int = when (kind) {
    StockStatus.IN -> 0
    StockStatus.LOW -> 1
    StockStatus.OUT -> 2
    StockStatus.NEGATIVE -> 3
}

private val DonutSize = 168.dp
private val DonutStroke = 30.dp
private const val DonutGapDegrees = 2f

/**
 * Canvas donut with center total and a text legend (M19 spec 5.8, Dv1).
 * Slice colors come from the DS green-only chart palette and stay keyed by
 * status identity. Only slices explicitly flagged by the caller or carrying a
 * negative value get a dashed arc, legend marker and text sign; a palette index is never
 * an outlier signal. No amber/red hue is ever used. The container semantics carry the caller-built
 * [contentDescription] (web aria-label + headline summary); [centerText] is
 * formatted by the caller.
 */
@Composable
fun ShoppiDonutChart(
    slices: List<DonutSlice>,
    centerText: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val palette = ShoppiChartColors()
    val trackColor = scheme.surfaceVariant
    val total = slices.sumOf { it.value }

    val plot: @Composable () -> Unit = {
        Box(modifier = Modifier.size(DonutSize), contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.size(DonutSize)) {
                val strokeWidth = DonutStroke.toPx()
                val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
                val arcTopLeft = Offset(strokeWidth / 2f, strokeWidth / 2f)
                if (total <= 0.0) {
                    drawArc(
                        color = trackColor,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = arcTopLeft,
                        size = arcSize,
                        style = Stroke(width = strokeWidth),
                    )
                } else {
                    var startAngle = -90f
                    slices.forEach { slice ->
                        val sweep = (360.0 * slice.value / total).toFloat()
                        val inset = if (sweep > DonutGapDegrees * 2f) DonutGapDegrees else 0f
                        if (sweep > 0f) {
                            val isOutlier = isDonutOutlier(slice)
                            drawArc(
                                color = palette[slice.colorIndex.mod(palette.size)],
                                startAngle = startAngle + inset,
                                sweepAngle = sweep - inset * 2f,
                                useCenter = false,
                                topLeft = arcTopLeft,
                                size = arcSize,
                                style = Stroke(
                                    width = strokeWidth,
                                    pathEffect = if (isOutlier) {
                                        PathEffect.dashPathEffect(
                                            floatArrayOf(6.dp.toPx(), 4.dp.toPx()),
                                        )
                                    } else {
                                        null
                                    },
                                ),
                            )
                        }
                        startAngle += sweep
                    }
                }
            }
            Text(
                text = centerText,
                style = ShoppiMonoTextStyle,
                color = scheme.onSurface,
            )
        }
    }
    val legend: @Composable (Modifier) -> Unit = { legendModifier ->
        Column(
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            modifier = legendModifier,
        ) {
            slices.forEach { slice ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                ) {
                    if (isDonutOutlier(slice)) {
                        Canvas(modifier = Modifier.size(ShoppiSpacing.medium)) {
                            drawLine(
                                color = scheme.onSurface,
                                start = Offset(0f, center.y),
                                end = Offset(size.width, center.y),
                                strokeWidth = 4.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(
                                    floatArrayOf(6.dp.toPx(), 4.dp.toPx()),
                                ),
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .size(ShoppiSpacing.medium)
                                .clip(CircleShape)
                                .background(palette[slice.colorIndex.mod(palette.size)]),
                        )
                    }
                    Text(
                        text = if (isDonutOutlier(slice)) {
                            "− ${slice.label} ${slice.percentText}"
                        } else {
                            "${slice.label} ${slice.percentText}"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurface,
                    )
                }
            }
        }
    }

    BoxWithConstraints(modifier = modifier.semantics { this.contentDescription = contentDescription }) {
        if (maxWidth < 360.dp || LocalDensity.current.fontScale >= 1.5f) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            ) {
                plot()
                legend(Modifier.align(Alignment.Start))
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.large),
            ) {
                plot()
                legend(Modifier.weight(1f))
            }
        }
    }
}
