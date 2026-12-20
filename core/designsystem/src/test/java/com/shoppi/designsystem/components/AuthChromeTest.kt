package com.shoppi.designsystem.components

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AuthChromeTest {
    @Test
    fun readyForKeyboardAndLandscape_afterInsetsReduceTheViewport() {
        assertThat(authScrollsWholePage(800.dp, fontScale = 1f)).isFalse()
        assertThat(authScrollsWholePage(560.dp, fontScale = 1f)).isFalse()
        assertThat(authScrollsWholePage(559.dp, fontScale = 1f)).isTrue()
        assertThat(authScrollsWholePage(260.dp, fontScale = 1f)).isTrue()
        assertThat(authScrollsWholePage(Dp.Infinity, fontScale = 1f)).isTrue()
    }

    @Test
    fun largeTextLetsTheFooterScrollEvenInTallWindows() {
        assertThat(authScrollsWholePage(800.dp, fontScale = 1.3f)).isTrue()
        assertThat(authScrollsWholePage(800.dp, fontScale = 2f)).isTrue()
    }
}
