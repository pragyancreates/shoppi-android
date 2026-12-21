package com.shoppi.app

import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import com.shoppi.designsystem.theme.LocalShoppiReducedMotion
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.feature.auth.LoginScreen
import com.shoppi.feature.auth.LoginUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h640dp")
class DesignAcceptanceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun liveMotionPreferenceChangesWithoutRecreatingTheScreen() {
        val resolver = compose.activity.contentResolver
        val key = Settings.Global.ANIMATOR_DURATION_SCALE
        val saved = Settings.Global.getString(resolver, key)
        try {
            Settings.Global.putFloat(resolver, key, 1f)
            compose.setContent {
                ShoppiTheme { Text(if (LocalShoppiReducedMotion.current) "Reduced" else "Normal") }
            }
            compose.onNodeWithText("Normal").assertIsDisplayed()
            for (scale in listOf(0f, 1f)) {
                compose.runOnIdle {
                    Settings.Global.putFloat(resolver, key, scale)
                    resolver.notifyChange(Settings.Global.getUriFor(key), null)
                }
                compose.onNodeWithText(if (scale == 0f) "Reduced" else "Normal").assertIsDisplayed()
            }
        } finally {
            Settings.Global.putString(resolver, key, saved)
        }
    }

    @Test
    fun loginSupportsTabAndScrollableActionsAtLargeFontScales() {
        val scale = mutableStateOf(1.3f)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale.value)) {
                ShoppiTheme(darkTheme = scale.value == 2f) {
                    LoginScreen(state = LoginUiState(biometricAvailable = true), onEvent = {})
                }
            }
        }
        compose.onNodeWithTag("identifierField").performClick().performKeyInput { pressKey(Key.Tab) }
        compose.onNodeWithTag("passwordField").assertIsFocused()
        for (size in listOf(1.3f, 2f)) {
            compose.runOnIdle { scale.value = size }
            for (tag in listOf("identifierField", "passwordField", "signInButton", "biometricButton")) {
                compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
            }
        }
    }
}
