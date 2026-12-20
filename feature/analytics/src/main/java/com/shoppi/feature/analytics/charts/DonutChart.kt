package com.shoppi.feature.analytics.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.theme.GeistMono
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.catalog.StockStatus

/**
 * One donut slice; [percentText] is pre-formatted by the caller (web label).
 * [colorIndex] keys the hue by slice identity (web binds color by status
 * name), never by position in the filtered slice list.
 */
data class DonutSlice(
    val label: String,
    val value: Double,
    val percentText: String,
    val colorIndex: Int,
)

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
 * Slice colors cycle a scheme-role palette whose first three entries
 * are the web stock-status hues (healthy green / low amber / out red
 * via primary / secondary / error roles). The container semantics
 * carry the caller-built [contentDescription] (web aria-label +
 * headline summary); [centerText] is formatted by the caller.
 * headline summary); [centerText] is formatted by the caller.
 */
@Composable
fun ShoppiDonutChart(
    slices: List<DonutSlice>,
    centerText: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val palette = listOf(
        scheme.primary,
        scheme.secondary,
        scheme.error,
        scheme.tertiary,
        scheme.onSurfaceVariant,
        scheme.outline,
    )
    val trackColor = scheme.surfaceVariant
    val total = slices.sumOf { it.value }

    Row(
        modifier = modifier.semantics { this.contentDescription = contentDescription },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.large),
    ) {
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
                            drawArc(
                                color = palette[slice.colorIndex.mod(palette.size)],
                                startAngle = startAngle + inset,
                                sweepAngle = sweep - inset * 2f,
                                useCenter = false,
                                topLeft = arcTopLeft,
                                size = arcSize,
                                style = Stroke(width = strokeWidth),
                            )
                        }
                        startAngle += sweep
                    }
                }
            }
            Text(
                text = centerText,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontFamily = GeistMono,
                    fontWeight = FontWeight.Bold,
                ),
                color = scheme.onSurface,
            )
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            modifier = Modifier.weight(1f),
        ) {
            slices.forEach { slice ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                ) {
                    Box(
                        modifier = Modifier
                            .size(ShoppiSpacing.medium)
                            .clip(CircleShape)
                            .background(palette[slice.colorIndex.mod(palette.size)]),
                    )
                    Text(
                        text = "${slice.label} ${slice.percentText}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurface,
                    )
                }
            }
        }
    }
}