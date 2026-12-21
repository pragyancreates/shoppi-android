package com.shoppi.designsystem.theme

import androidx.compose.ui.graphics.Color
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Task D8 chart-palette pins. The plan's chart table dictates exact hex values
 * and a strict green hue for both schemes; negative/outlier series are carried
 * by sign/text/hatching at the call site, never by a non-green hue.
 */
class ChartPaletteTest {

    @Test
    fun lightChartPalette_matchesPlanExactly() {
        assertThat(ShoppiLightChartColors).containsExactly(
            Color(0xFF006D3C),
            Color(0xFF1D6A48),
            Color(0xFF4E8C6B),
            Color(0xFF7FB89A),
            Color(0xFFB9DEC9),
        ).inOrder()
    }

    @Test
    fun darkChartPalette_matchesPlanExactly() {
        assertThat(ShoppiDarkChartColors).containsExactly(
            Color(0xFF7AD9A3),
            Color(0xFF5EB889),
            Color(0xFF3E8F67),
            Color(0xFF2B6B4C),
            Color(0xFF184D35),
        ).inOrder()
    }

    @Test
    fun allChartColors_areChromaticGreen() {
        (ShoppiLightChartColors.mapIndexed { i, c -> "light[$i]" to c } +
            ShoppiDarkChartColors.mapIndexed { i, c -> "dark[$i]" to c })
            .forEach { (name, color) ->
                val (hue, saturation, value) = hsv(color)
                assertWithMessage("$name hue=%.1f saturation=%.2f value=%.2f".format(hue, saturation, value))
                    .that(saturation).isAtLeast(0.08f)
                assertWithMessage("$name hue=%.1f".format(hue))
                    .that(hue).isAtLeast(80f)
                assertWithMessage("$name hue=%.1f".format(hue))
                    .that(hue).isAtMost(170f)
                assertWithMessage("$name value=%.2f".format(value))
                    .that(value).isAtMost(0.98f)
            }
    }

    @Test
    fun chartColorsForScheme_selectsTheMatchingPalette() {
        assertThat(chartColors(isDark = false)).isEqualTo(ShoppiLightChartColors)
        assertThat(chartColors(isDark = true)).isEqualTo(ShoppiDarkChartColors)
    }

    private data class Hsv(val hue: Float, val saturation: Float, val value: Float)

    private fun hsv(color: Color): Hsv {
        val r = color.red
        val g = color.green
        val b = color.blue
        val maxC = maxOf(r, g, b)
        val minC = minOf(r, g, b)
        val delta = maxC - minC
        val hue = when {
            delta == 0f -> 0f
            maxC == r -> ((g - b) / delta) % 6f
            maxC == g -> (b - r) / delta + 2f
            else -> (r - g) / delta + 4f
        }.let { if (it < 0f) it + 6f else it } * 60f
        return Hsv(hue, if (maxC == 0f) 0f else delta / maxC, maxC)
    }
}
