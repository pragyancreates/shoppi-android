package com.shoppi.designsystem.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Strict Material 3 Expressive typography guard (D2).
 *
 * All 15 M3 roles must be explicitly defined with Geist and the exact
 * size / line-height / weight from the redesign plan. Numeric and serial
 * text uses GeistMono through [ShoppiMonoTextStyle].
 */
class TypographyTokensTest {

    private data class RoleSpec(
        val name: String,
        val fontSize: TextUnit,
        val lineHeight: TextUnit,
        val fontWeight: FontWeight,
    )

    private val specs = listOf(
        RoleSpec("displayLarge", 57.sp, 64.sp, FontWeight.Bold),
        RoleSpec("displayMedium", 45.sp, 52.sp, FontWeight.Bold),
        RoleSpec("displaySmall", 36.sp, 44.sp, FontWeight.SemiBold),
        RoleSpec("headlineLarge", 32.sp, 40.sp, FontWeight.SemiBold),
        RoleSpec("headlineMedium", 28.sp, 36.sp, FontWeight.SemiBold),
        RoleSpec("headlineSmall", 24.sp, 32.sp, FontWeight.SemiBold),
        RoleSpec("titleLarge", 20.sp, 28.sp, FontWeight.SemiBold),
        RoleSpec("titleMedium", 16.sp, 24.sp, FontWeight.Medium),
        RoleSpec("titleSmall", 14.sp, 20.sp, FontWeight.Medium),
        RoleSpec("bodyLarge", 16.sp, 24.sp, FontWeight.Normal),
        RoleSpec("bodyMedium", 14.sp, 20.sp, FontWeight.Normal),
        RoleSpec("bodySmall", 12.sp, 16.sp, FontWeight.Normal),
        RoleSpec("labelLarge", 14.sp, 20.sp, FontWeight.Medium),
        RoleSpec("labelMedium", 12.sp, 16.sp, FontWeight.Medium),
        RoleSpec("labelSmall", 11.sp, 16.sp, FontWeight.Medium),
    )

    private fun styleFor(name: String): TextStyle = when (name) {
        "displayLarge" -> ShoppiTypography.displayLarge
        "displayMedium" -> ShoppiTypography.displayMedium
        "displaySmall" -> ShoppiTypography.displaySmall
        "headlineLarge" -> ShoppiTypography.headlineLarge
        "headlineMedium" -> ShoppiTypography.headlineMedium
        "headlineSmall" -> ShoppiTypography.headlineSmall
        "titleLarge" -> ShoppiTypography.titleLarge
        "titleMedium" -> ShoppiTypography.titleMedium
        "titleSmall" -> ShoppiTypography.titleSmall
        "bodyLarge" -> ShoppiTypography.bodyLarge
        "bodyMedium" -> ShoppiTypography.bodyMedium
        "bodySmall" -> ShoppiTypography.bodySmall
        "labelLarge" -> ShoppiTypography.labelLarge
        "labelMedium" -> ShoppiTypography.labelMedium
        "labelSmall" -> ShoppiTypography.labelSmall
        else -> error("Unknown role: $name")
    }

    @Test
    fun allRoles_useGeistWithExactTokens() {
        specs.forEach { spec ->
            val style = styleFor(spec.name)
            assertWithMessage("%s fontFamily", spec.name)
                .that(style.fontFamily).isEqualTo(Geist)
            assertWithMessage("%s fontSize", spec.name)
                .that(style.fontSize).isEqualTo(spec.fontSize)
            assertWithMessage("%s lineHeight", spec.name)
                .that(style.lineHeight).isEqualTo(spec.lineHeight)
            assertWithMessage("%s fontWeight", spec.name)
                .that(style.fontWeight).isEqualTo(spec.fontWeight)
        }
    }

    @Test
    fun bodyLarge_is16sp() {
        assertWithMessage("bodyLarge fontSize")
            .that(ShoppiTypography.bodyLarge.fontSize).isEqualTo(16.sp)
    }

    @Test
    fun monoStyle_usesGeistMono() {
        assertWithMessage("ShoppiMonoTextStyle fontFamily")
            .that(ShoppiMonoTextStyle.fontFamily).isEqualTo(GeistMono)
    }
}
