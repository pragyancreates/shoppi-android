package com.shoppi.designsystem.theme

import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * D4 expressive shape pins. Token values are read at runtime; the two new
 * named shapes are resolved reflectively so this file compiles (and fails,
 * rather than breaking the whole test module) before D4 implements them.
 */
class ComponentShapeTokensTest {

    @Test
    fun shoppiShapes_useExpressiveRadiusScale() {
        assertThat(ShoppiShapes.extraSmall).isEqualTo(RoundedCornerShape(8.dp))
        assertThat(ShoppiShapes.small).isEqualTo(RoundedCornerShape(12.dp))
        assertThat(ShoppiShapes.medium).isEqualTo(RoundedCornerShape(16.dp))
        assertThat(ShoppiShapes.large).isEqualTo(RoundedCornerShape(24.dp))
        assertThat(ShoppiShapes.extraLarge).isEqualTo(RoundedCornerShape(32.dp))
    }

    @Test
    fun shoppiPill_isFullyRounded() {
        val pill = topLevelShape("getShoppiPill")

        assertThat(pill).isInstanceOf(RoundedCornerShape::class.java)
        val corners = pill as RoundedCornerShape
        assertThat(corners.topStart).isEqualTo(CornerSize(50))
        assertThat(corners.topEnd).isEqualTo(CornerSize(50))
        assertThat(corners.bottomStart).isEqualTo(CornerSize(50))
        assertThat(corners.bottomEnd).isEqualTo(CornerSize(50))
    }

    @Test
    fun shoppiSheetShape_roundsOnlyTheTopCorners() {
        val sheet = topLevelShape("getShoppiSheetShape")

        assertThat(sheet).isInstanceOf(RoundedCornerShape::class.java)
        val corners = sheet as RoundedCornerShape
        assertThat(corners.topStart).isEqualTo(CornerSize(32.dp))
        assertThat(corners.topEnd).isEqualTo(CornerSize(32.dp))
        assertThat(corners.bottomStart).isEqualTo(CornerSize(0.dp))
        assertThat(corners.bottomEnd).isEqualTo(CornerSize(0.dp))
    }

    private fun topLevelShape(getter: String): Any =
        Class.forName("com.shoppi.designsystem.theme.ShapeKt")
            .getDeclaredMethod(getter)
            .invoke(null) ?: error("Missing shape token: $getter")
}
