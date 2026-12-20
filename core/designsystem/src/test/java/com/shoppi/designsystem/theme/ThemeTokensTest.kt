package com.shoppi.designsystem.theme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ThemeTokensTest {

    @Test
    fun darkScheme_setsEveryLightRole_withDesignedValues() {
        assertThat(ShoppiDarkScheme.primary).isEqualTo(Color(0xFF469974))
        assertThat(ShoppiDarkScheme.onPrimary).isEqualTo(Color(0xFF0A1811))
        assertThat(ShoppiDarkScheme.primaryContainer).isEqualTo(Color(0xFF123B28))
        assertThat(ShoppiDarkScheme.onPrimaryContainer).isEqualTo(Color(0xFFD7EBDD))
        assertThat(ShoppiDarkScheme.secondary).isEqualTo(Color(0xFFD09945))
        assertThat(ShoppiDarkScheme.onSecondary).isEqualTo(Color(0xFF0E1913))
        assertThat(ShoppiDarkScheme.background).isEqualTo(Color(0xFF0E2016))
        assertThat(ShoppiDarkScheme.onBackground).isEqualTo(Color(0xFFE9E7E2))
        assertThat(ShoppiDarkScheme.surface).isEqualTo(Color(0xFF14271B))
        assertThat(ShoppiDarkScheme.onSurface).isEqualTo(Color(0xFFE9E7E2))
        assertThat(ShoppiDarkScheme.surfaceVariant).isEqualTo(Color(0xFF21362A))
        assertThat(ShoppiDarkScheme.onSurfaceVariant).isEqualTo(Color(0xFFA3B0A7))
        assertThat(ShoppiDarkScheme.error).isEqualTo(Color(0xFFF26D72))
        assertThat(ShoppiDarkScheme.onError).isEqualTo(Color(0xFF330B0D))
        assertThat(ShoppiDarkScheme.outline).isEqualTo(Color(0xFF4A5D52))
        assertThat(ShoppiDarkScheme.outlineVariant).isEqualTo(Color(0xFF33473B))
    }

    @Test
    fun darkScheme_keyRolesDistinctFromLightScheme() {
        assertThat(ShoppiDarkScheme.background).isNotEqualTo(ShoppiBackground)
        assertThat(ShoppiDarkScheme.surface).isNotEqualTo(ShoppiCard)
        assertThat(ShoppiDarkScheme.primary).isNotEqualTo(ShoppiPrimary)
    }

    @Test
    fun spacing_scaleIsStrictlyIncreasing() {
        assertThat(ShoppiSpacing.extraSmall).isEqualTo(4.dp)
        assertThat(ShoppiSpacing.small).isEqualTo(8.dp)
        assertThat(ShoppiSpacing.medium).isEqualTo(12.dp)
        assertThat(ShoppiSpacing.large).isEqualTo(16.dp)
        assertThat(ShoppiSpacing.extraLarge).isEqualTo(24.dp)
        assertThat(ShoppiSpacing.screenHorizontalPhone).isEqualTo(16.dp)
        assertThat(ShoppiSpacing.screenHorizontalTablet).isEqualTo(32.dp)
        assertThat(ShoppiSpacing.small > ShoppiSpacing.extraSmall).isTrue()
        assertThat(ShoppiSpacing.medium > ShoppiSpacing.small).isTrue()
        assertThat(ShoppiSpacing.large > ShoppiSpacing.medium).isTrue()
        assertThat(ShoppiSpacing.extraLarge > ShoppiSpacing.large).isTrue()
        assertThat(ShoppiSpacing.screenHorizontalTablet > ShoppiSpacing.screenHorizontalPhone).isTrue()
    }

    @Test
    fun motion_durationsPositiveAndOrdered() {
        assertThat(ShoppiMotion.fastMillis).isEqualTo(150)
        assertThat(ShoppiMotion.mediumMillis).isEqualTo(300)
        assertThat(ShoppiMotion.fastMillis).isGreaterThan(0)
        assertThat(ShoppiMotion.mediumMillis).isGreaterThan(0)
        assertThat(ShoppiMotion.fastMillis).isLessThan(ShoppiMotion.mediumMillis)
        assertThat(ShoppiMotion.emphasizedEasing).isEqualTo(FastOutSlowInEasing)
    }
}
