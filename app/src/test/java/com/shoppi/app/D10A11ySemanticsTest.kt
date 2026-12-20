package com.shoppi.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import com.shoppi.designsystem.components.ShoppiDropdownMenu
import com.shoppi.designsystem.components.ShoppiDropdownMenuItem
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiMinTouchTarget
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.components.ShoppiSwitchRow
import com.shoppi.designsystem.components.ShoppiTextLink
import com.shoppi.designsystem.components.shoppiHeading
import com.shoppi.designsystem.theme.ShoppiTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Task D10 behavioral pins for the reusable a11y seams. Values that Compose
 * cannot expose (icon tint, shape tokens) stay source-pinned; everything here
 * is a real semantics/layout assertion on a rendered host.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp")
class D10A11ySemanticsTest {

    @get:Rule
    val compose = createComposeRule()

    private fun configOf(tag: String, key: SemanticsPropertyKey<*>): Any? =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config[key]

    @Test
    fun textLink_has48dpTargetAndButtonRole_andIsClickable() {
        var clicks = 0
        compose.setContent {
            ShoppiTheme {
                ShoppiTextLink(
                    text = "Open invoice",
                    onClick = { clicks++ },
                    modifier = androidx.compose.ui.Modifier.testTag("d10TextLink"),
                )
            }
        }
        compose.waitForIdle()
        val node = compose.onNodeWithTag("d10TextLink").fetchSemanticsNode()
        assertThat(node.size.height).isAtLeast(ShoppiMinTouchTarget.value.toInt())
        assertThat(configOf("d10TextLink", SemanticsProperties.Role).toString())
            .isEqualTo("Button")
        compose.onNodeWithTag("d10TextLink").performClick()
        assertThat(clicks).isEqualTo(1)
    }

    @Test
    fun switchRow_publishesSwitchRoleAndOnOffState() {
        var checked = false
        compose.setContent {
            ShoppiTheme {
                ShoppiSwitchRow(
                    text = "With debt only",
                    checked = checked,
                    onCheckedChange = { checked = it },
                    modifier = androidx.compose.ui.Modifier.testTag("d10SwitchRow"),
                )
            }
        }
        compose.waitForIdle()
        val node = compose.onNodeWithTag("d10SwitchRow").fetchSemanticsNode()
        assertThat(node.size.height).isAtLeast(ShoppiMinTouchTarget.value.toInt())
        assertThat(configOf("d10SwitchRow", SemanticsProperties.Role).toString())
            .isEqualTo("Switch")
        compose.onNodeWithTag("d10SwitchRow").performClick()
        compose.waitForIdle()
        assertThat(checked).isTrue()
        assertThat(configOf("d10SwitchRow", SemanticsProperties.Role).toString())
            .isEqualTo("Switch")
    }

    @Test
    fun errorState_andSnackbar_arePoliteLiveRegions() {
        compose.setContent {
            ShoppiTheme {
                Column {
                    ShoppiErrorState(
                        title = "Failed to load",
                        message = "Try again",
                        onRetry = {},
                        modifier = androidx.compose.ui.Modifier.testTag("d10Error"),
                    )
                    ShoppiSnackbar(
                        text = "Saved",
                        modifier = androidx.compose.ui.Modifier.testTag("d10Snackbar"),
                    )
                }
            }
        }
        compose.waitForIdle()
        assertThat(configOf("d10Error", SemanticsProperties.LiveRegion)?.toString())
            .contains("Polite")
        assertThat(configOf("d10Snackbar", SemanticsProperties.LiveRegion)?.toString())
            .contains("Polite")
    }

    @Test
    fun headingModifier_marksScreenTitleForNavigation() {
        compose.setContent {
            ShoppiTheme {
                Text(
                    text = "Step 2 of 3",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = androidx.compose.ui.Modifier
                        .testTag("d10Heading")
                        .shoppiHeading(),
                )
            }
        }
        compose.waitForIdle()
        assertThat(configOf("d10Heading", SemanticsProperties.Heading)).isNotNull()
    }

    @Test
    fun dropdownMenu_itemsMeet48dp_andInvokeCallbacks() {
        val expanded = androidx.compose.runtime.mutableStateOf(false)
        var picked = ""
        compose.setContent {
            ShoppiTheme {
                androidx.compose.material3.Button(
                    onClick = { expanded.value = true },
                    modifier = androidx.compose.ui.Modifier.testTag("d10MenuTrigger"),
                ) { Text("Open menu") }
                ShoppiDropdownMenu(
                    expanded = expanded.value,
                    onDismissRequest = { expanded.value = false },
                    modifier = androidx.compose.ui.Modifier.testTag("d10Menu"),
                ) {
                    ShoppiDropdownMenuItem(
                        text = { Text("Change role") },
                        onClick = { picked = "role"; expanded.value = false },
                        modifier = androidx.compose.ui.Modifier.testTag("d10MenuItem"),
                    )
                    ShoppiDropdownMenuItem(
                        text = { Text("Deactivate") },
                        onClick = { picked = "active"; expanded.value = false },
                        enabled = false,
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("d10MenuTrigger").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("d10Menu").assertExists()
        assertThat(compose.onNodeWithTag("d10MenuItem").fetchSemanticsNode().size.height)
            .isAtLeast(ShoppiMinTouchTarget.value.toInt())
        assertThat(configOf("d10Menu", SemanticsProperties.ContentDescription)?.toString())
            .contains("Menu")
        compose.onNodeWithTag("d10MenuItem").performClick()
        compose.waitForIdle()
        assertThat(picked).isEqualTo("role")
        compose.onNodeWithTag("d10Menu").assertDoesNotExist()
    }
}
