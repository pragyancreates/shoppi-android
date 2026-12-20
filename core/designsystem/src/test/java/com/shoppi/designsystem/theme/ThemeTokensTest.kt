package com.shoppi.designsystem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Strict Material 3 Expressive palette pin (D1). Every role of both schemes
 * is asserted against the exact values in the plan's palette table; no role
 * may silently fall back to a Material 3 default.
 */
class ThemeTokensTest {

    @Test
    fun lightScheme_setsEveryRole_withDesignedValues() {
        assertThat(ShoppiLightScheme.primary).isEqualTo(Color(0xFF006D3C))
        assertThat(ShoppiLightScheme.onPrimary).isEqualTo(Color(0xFFFFFFFF))
        assertThat(ShoppiLightScheme.primaryContainer).isEqualTo(Color(0xFFD3F2DF))
        assertThat(ShoppiLightScheme.onPrimaryContainer).isEqualTo(Color(0xFF00210F))
        assertThat(ShoppiLightScheme.secondary).isEqualTo(Color(0xFF1D6A48))
        assertThat(ShoppiLightScheme.onSecondary).isEqualTo(Color(0xFFFFFFFF))
        assertThat(ShoppiLightScheme.secondaryContainer).isEqualTo(Color(0xFFD9F2E4))
        assertThat(ShoppiLightScheme.onSecondaryContainer).isEqualTo(Color(0xFF002014))
        assertThat(ShoppiLightScheme.tertiary).isEqualTo(Color(0xFF35664A))
        assertThat(ShoppiLightScheme.onTertiary).isEqualTo(Color(0xFFFFFFFF))
        assertThat(ShoppiLightScheme.tertiaryContainer).isEqualTo(Color(0xFFD8F0E0))
        assertThat(ShoppiLightScheme.onTertiaryContainer).isEqualTo(Color(0xFF04200F))
        assertThat(ShoppiLightScheme.error).isEqualTo(Color(0xFF005A30))
        assertThat(ShoppiLightScheme.onError).isEqualTo(Color(0xFFFFFFFF))
        assertThat(ShoppiLightScheme.errorContainer).isEqualTo(Color(0xFFD0EAD8))
        assertThat(ShoppiLightScheme.onErrorContainer).isEqualTo(Color(0xFF001A0C))
        assertThat(ShoppiLightScheme.background).isEqualTo(Color(0xFFFFFFFF))
        assertThat(ShoppiLightScheme.onBackground).isEqualTo(Color(0xFF0A1F14))
        assertThat(ShoppiLightScheme.surface).isEqualTo(Color(0xFFFFFFFF))
        assertThat(ShoppiLightScheme.onSurface).isEqualTo(Color(0xFF0A1F14))
        assertThat(ShoppiLightScheme.surfaceVariant).isEqualTo(Color(0xFFE7F3EC))
        assertThat(ShoppiLightScheme.onSurfaceVariant).isEqualTo(Color(0xFF2F4A39))
        assertThat(ShoppiLightScheme.inverseSurface).isEqualTo(Color(0xFF0B1811))
        assertThat(ShoppiLightScheme.inverseOnSurface).isEqualTo(Color(0xFFE8F4EC))
        assertThat(ShoppiLightScheme.inversePrimary).isEqualTo(Color(0xFF7BD8A3))
        assertThat(ShoppiLightScheme.outline).isEqualTo(Color(0xFF5C7866))
        assertThat(ShoppiLightScheme.outlineVariant).isEqualTo(Color(0xFF6D8A77))
        assertThat(ShoppiLightScheme.scrim).isEqualTo(Color(0xFF000000))
        assertThat(ShoppiLightScheme.surfaceTint).isEqualTo(Color(0xFF006D3C))
        assertThat(ShoppiLightScheme.surfaceBright).isEqualTo(Color(0xFFFFFFFF))
        assertThat(ShoppiLightScheme.surfaceDim).isEqualTo(Color(0xFFE1EFE6))
        assertThat(ShoppiLightScheme.surfaceContainerLowest).isEqualTo(Color(0xFFFFFFFF))
        assertThat(ShoppiLightScheme.surfaceContainerLow).isEqualTo(Color(0xFFF4FAF6))
        assertThat(ShoppiLightScheme.surfaceContainer).isEqualTo(Color(0xFFEDF7F0))
        assertThat(ShoppiLightScheme.surfaceContainerHigh).isEqualTo(Color(0xFFE5F2E9))
        assertThat(ShoppiLightScheme.surfaceContainerHighest).isEqualTo(Color(0xFFDCEEE2))
    }

    @Test
    fun darkScheme_setsEveryRole_withDesignedValues() {
        assertThat(ShoppiDarkScheme.primary).isEqualTo(Color(0xFF7AD9A3))
        assertThat(ShoppiDarkScheme.onPrimary).isEqualTo(Color(0xFF00391D))
        assertThat(ShoppiDarkScheme.primaryContainer).isEqualTo(Color(0xFF00522C))
        assertThat(ShoppiDarkScheme.onPrimaryContainer).isEqualTo(Color(0xFFA2F4C6))
        assertThat(ShoppiDarkScheme.secondary).isEqualTo(Color(0xFF8CCBA8))
        assertThat(ShoppiDarkScheme.onSecondary).isEqualTo(Color(0xFF003823))
        assertThat(ShoppiDarkScheme.secondaryContainer).isEqualTo(Color(0xFF0B4A30))
        assertThat(ShoppiDarkScheme.onSecondaryContainer).isEqualTo(Color(0xFFB8E6CE))
        assertThat(ShoppiDarkScheme.tertiary).isEqualTo(Color(0xFF9AD6B5))
        assertThat(ShoppiDarkScheme.onTertiary).isEqualTo(Color(0xFF003824))
        assertThat(ShoppiDarkScheme.tertiaryContainer).isEqualTo(Color(0xFF124C32))
        assertThat(ShoppiDarkScheme.onTertiaryContainer).isEqualTo(Color(0xFFB9EFD4))
        assertThat(ShoppiDarkScheme.error).isEqualTo(Color(0xFF8FD3A8))
        assertThat(ShoppiDarkScheme.onError).isEqualTo(Color(0xFF00210F))
        assertThat(ShoppiDarkScheme.errorContainer).isEqualTo(Color(0xFF0F3D24))
        assertThat(ShoppiDarkScheme.onErrorContainer).isEqualTo(Color(0xFFB7ECC9))
        assertThat(ShoppiDarkScheme.background).isEqualTo(Color(0xFF000000))
        assertThat(ShoppiDarkScheme.onBackground).isEqualTo(Color(0xFFE8F4EC))
        assertThat(ShoppiDarkScheme.surface).isEqualTo(Color(0xFF000000))
        assertThat(ShoppiDarkScheme.onSurface).isEqualTo(Color(0xFFE8F4EC))
        assertThat(ShoppiDarkScheme.surfaceVariant).isEqualTo(Color(0xFF102418))
        assertThat(ShoppiDarkScheme.onSurfaceVariant).isEqualTo(Color(0xFFB4CDC0))
        assertThat(ShoppiDarkScheme.inverseSurface).isEqualTo(Color(0xFFE8F4EC))
        assertThat(ShoppiDarkScheme.inverseOnSurface).isEqualTo(Color(0xFF0B1811))
        assertThat(ShoppiDarkScheme.inversePrimary).isEqualTo(Color(0xFF006D3C))
        assertThat(ShoppiDarkScheme.outline).isEqualTo(Color(0xFF8FB8A0))
        assertThat(ShoppiDarkScheme.outlineVariant).isEqualTo(Color(0xFF4E7B60))
        assertThat(ShoppiDarkScheme.scrim).isEqualTo(Color(0xFF000000))
        assertThat(ShoppiDarkScheme.surfaceTint).isEqualTo(Color(0xFF7AD9A3))
        assertThat(ShoppiDarkScheme.surfaceBright).isEqualTo(Color(0xFF1B3524))
        assertThat(ShoppiDarkScheme.surfaceDim).isEqualTo(Color(0xFF000000))
        assertThat(ShoppiDarkScheme.surfaceContainerLowest).isEqualTo(Color(0xFF000000))
        assertThat(ShoppiDarkScheme.surfaceContainerLow).isEqualTo(Color(0xFF050B07))
        assertThat(ShoppiDarkScheme.surfaceContainer).isEqualTo(Color(0xFF0A140D))
        assertThat(ShoppiDarkScheme.surfaceContainerHigh).isEqualTo(Color(0xFF101F15))
        assertThat(ShoppiDarkScheme.surfaceContainerHighest).isEqualTo(Color(0xFF162C1D))
    }

    @Test
    fun fixedRoles_areSharedIdenticallyAcrossBothSchemes() {
        assertThat(ShoppiLightScheme.primaryFixed).isEqualTo(Color(0xFFCFF4DE))
        assertThat(ShoppiDarkScheme.primaryFixed).isEqualTo(ShoppiLightScheme.primaryFixed)
        assertThat(ShoppiLightScheme.primaryFixedDim).isEqualTo(Color(0xFF9BE4BC))
        assertThat(ShoppiDarkScheme.primaryFixedDim).isEqualTo(ShoppiLightScheme.primaryFixedDim)
        assertThat(ShoppiLightScheme.onPrimaryFixed).isEqualTo(Color(0xFF002110))
        assertThat(ShoppiDarkScheme.onPrimaryFixed).isEqualTo(ShoppiLightScheme.onPrimaryFixed)
        assertThat(ShoppiLightScheme.onPrimaryFixedVariant).isEqualTo(Color(0xFF00522C))
        assertThat(ShoppiDarkScheme.onPrimaryFixedVariant).isEqualTo(ShoppiLightScheme.onPrimaryFixedVariant)
        assertThat(ShoppiLightScheme.secondaryFixed).isEqualTo(Color(0xFFD7F2E4))
        assertThat(ShoppiDarkScheme.secondaryFixed).isEqualTo(ShoppiLightScheme.secondaryFixed)
        assertThat(ShoppiLightScheme.secondaryFixedDim).isEqualTo(Color(0xFFA5DCBF))
        assertThat(ShoppiDarkScheme.secondaryFixedDim).isEqualTo(ShoppiLightScheme.secondaryFixedDim)
        assertThat(ShoppiLightScheme.onSecondaryFixed).isEqualTo(Color(0xFF002014))
        assertThat(ShoppiDarkScheme.onSecondaryFixed).isEqualTo(ShoppiLightScheme.onSecondaryFixed)
        assertThat(ShoppiLightScheme.onSecondaryFixedVariant).isEqualTo(Color(0xFF0A4E35))
        assertThat(ShoppiDarkScheme.onSecondaryFixedVariant).isEqualTo(ShoppiLightScheme.onSecondaryFixedVariant)
        assertThat(ShoppiLightScheme.tertiaryFixed).isEqualTo(Color(0xFFD8F0E0))
        assertThat(ShoppiDarkScheme.tertiaryFixed).isEqualTo(ShoppiLightScheme.tertiaryFixed)
        assertThat(ShoppiLightScheme.tertiaryFixedDim).isEqualTo(Color(0xFFA7D9BD))
        assertThat(ShoppiDarkScheme.tertiaryFixedDim).isEqualTo(ShoppiLightScheme.tertiaryFixedDim)
        assertThat(ShoppiLightScheme.onTertiaryFixed).isEqualTo(Color(0xFF04200F))
        assertThat(ShoppiDarkScheme.onTertiaryFixed).isEqualTo(ShoppiLightScheme.onTertiaryFixed)
        assertThat(ShoppiLightScheme.onTertiaryFixedVariant).isEqualTo(Color(0xFF1E4D34))
        assertThat(ShoppiDarkScheme.onTertiaryFixedVariant).isEqualTo(ShoppiLightScheme.onTertiaryFixedVariant)
    }

    @Test
    fun backdrops_areStrictWhiteAndBlack() {
        assertThat(ShoppiLightScheme.background).isEqualTo(Color.White)
        assertThat(ShoppiLightScheme.surface).isEqualTo(Color.White)
        assertThat(ShoppiDarkScheme.background).isEqualTo(Color.Black)
        assertThat(ShoppiDarkScheme.surface).isEqualTo(Color.Black)
    }

    @Test
    fun schemes_areDistinctButShareFixedRoles() {
        assertThat(ShoppiDarkScheme.primary).isNotEqualTo(ShoppiLightScheme.primary)
        assertThat(ShoppiDarkScheme.background).isNotEqualTo(ShoppiLightScheme.background)
        assertThat(ShoppiDarkScheme.primaryFixed).isEqualTo(ShoppiLightScheme.primaryFixed)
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
    fun motion_exposesExpressiveSpecTokens_only() {
        val tokenNames = ShoppiMotion::class.java.methods.map { it.name }

        listOf(
            "fastSpatial",
            "defaultSpatial",
            "slowSpatial",
            "fastEffects",
            "defaultEffects",
            "slowEffects",
        ).forEach { assertThat(tokenNames).contains(it) }

        // Legacy fixed-duration/easing tokens were replaced in D3; no
        // call site may still reach them through ShoppiMotion.
        listOf(
            "getFastMillis",
            "getMediumMillis",
            "getEmphasizedEasing",
            "durationMillis",
        ).forEach { assertThat(tokenNames).doesNotContain(it) }
    }
}
