package com.shoppi.feature.analytics.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shoppi.designsystem.theme.ShoppiChartColors
import com.shoppi.designsystem.theme.ShoppiMonoTextStyle
import com.shoppi.designsystem.theme.ShoppiSpacing

/** One horizontal bar (web category/spend bar datum, native form). */
data class BarRow(
    val label: String,
    val valueText: String,
    val fraction: Float,
    val rawValue: Double,
)

/** Web YAxis tickFormatter: labels over 18 chars clip to 17 + ellipsis. */
internal fun truncateBarLabel(label: String): String =
    if (label.length > 18) label.take(17) + "\u2026" else label

private val BarLabelWidth = 128.dp
private val BarHeight = 20.dp
private val BarMinTapHeight = 48.dp

/**
 * Horizontal Canvas bars with text labels/values (M19 spec 5.8, Dv1 -
 * hand-rolled, no chart dependency). Each row is a >=48dp tap target
 * when [onBarTap] is non-null; the container semantics carry the
 * caller-built [contentDescription] (web aria-label + headline
 * summary). Colors come from the DS green-only chart palette; negative values
 * are hatched + signed in text, never a non-green hue. Row test tags are
 * "shoppi-bar-row-{index}".
 */
@Composable
fun ShoppiBarChart(
    rows: List<BarRow>,
    onBarTap: ((Int) -> Unit)?,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val palette = ShoppiChartColors()
    val barColor = palette[0]
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    Column(
        modifier = modifier.semantics { this.contentDescription = contentDescription },
        verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.extraSmall),
    ) {
        rows.forEachIndexed { index, row ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = BarMinTapHeight)
                    .testTag("shoppi-bar-row-$index")
                    .then(if (onBarTap != null) Modifier.clickable(role = Role.Button) { onBarTap(index) } else Modifier)
                    .padding(vertical = ShoppiSpacing.extraSmall),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
            ) {
                Text(
                    text = truncateBarLabel(row.label),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(BarLabelWidth),
                )
                Canvas(modifier = Modifier.weight(1f).height(BarHeight)) {
                    val radius = CornerRadius(BarHeight.toPx() / 2f, BarHeight.toPx() / 2f)
                    drawRoundRect(color = trackColor, cornerRadius = radius)
                    val fillWidth = size.width * row.fraction.coerceIn(0f, 1f)
                    if (fillWidth > 0f) {
                        drawRoundRect(
                            color = barColor,
                            size = Size(fillWidth, size.height),
                            cornerRadius = radius,
                        )
                        if (row.rawValue < 0) {
                            // Negative/outlier values are distinguished by hatching
                            // and a minus sign in the value text, never by a hue.
                            clipRect(right = fillWidth) {
                                val step = 8.dp.toPx()
                                var x = -size.height
                                while (x < fillWidth) {
                                    drawLine(
                                        color = trackColor,
                                        start = Offset(x, size.height),
                                        end = Offset(x + size.height, 0f),
                                        strokeWidth = 1.dp.toPx(),
                                    )
                                    x += step
                                }
                            }
                        }
                    }
                }
                Text(
                    text = if (row.rawValue < 0 && '-' !in row.valueText && '−' !in row.valueText) {
                        "-${row.valueText}"
                    } else {
                        row.valueText
                    },
                    style = ShoppiMonoTextStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
