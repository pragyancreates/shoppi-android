package com.shoppi.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.designsystem.components.ShoppiDropdownField
import com.shoppi.designsystem.components.ShoppiTabRow
import com.shoppi.designsystem.theme.ShoppiTheme
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pins for the two T3 DS fixes, measured with this harness:
 * - Dropdown width: semantics boundsInRoot widths (px) of the inner text
 *   field vs its fixed-width parent box. Pre-fix the inner field rendered
 *   at natural (~60%) width (phase-6 DS debt note); post-fix it must span
 *   the parent's full width (within a couple of px of rounding).
 * - Scrollable tab row: rendering + selection only. Actual scroll offset
 *   under overflow is not asserted (not honestly measurable/targetable
 *   from this harness without pixel/scroll-state probes).
 */
@RunWith(AndroidJUnit4::class)
class SettingsDsFixesTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun dropdownFieldFillsParentWidthAndStillSelects() {
        val selected = AtomicReference<String?>(null)
        composeRule.setContent {
            ShoppiTheme {
                Box(
                    modifier = Modifier
                        .width(320.dp)
                        .testTag("dropdownParent"),
                ) {
                    ShoppiDropdownField(
                        value = "Alpha",
                        onSelect = { selected.set(it) },
                        options = listOf("Alpha", "Beta"),
                        optionLabel = { it },
                        label = "State",
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val parentWidth = composeRule.onNodeWithTag("dropdownParent")
            .fetchSemanticsNode().boundsInRoot.width
        // The dropdown text field is PrimaryNotEditable: it exposes
        // EditableText semantics but no SetText action, so match the
        // field node by its EditableText value instead.
        val fieldNode = SemanticsMatcher.expectValue(
            SemanticsProperties.EditableText,
            AnnotatedString("Alpha"),
        )
        val fieldWidth = composeRule.onNode(fieldNode)
            .fetchSemanticsNode().boundsInRoot.width
        // Field must span (essentially) the full parent width, not ~60%.
        assertThat(fieldWidth).isWithin(4f).of(parentWidth)

        composeRule.onNodeWithText("Alpha").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Beta").assertIsDisplayed()
        composeRule.onNodeWithText("Beta").performClick()
        assertThat(selected.get()).isEqualTo("Beta")
    }

    @Test
    fun scrollableTabRowRendersAndSelects() {
        val selectedIndex = AtomicInteger(-1)
        composeRule.setContent {
            ShoppiTheme {
                Box(modifier = Modifier.width(320.dp)) {
                    ShoppiTabRow(
                        tabs = listOf(
                            "Shop Owner Info",
                            "Categories",
                            "Reorder Defaults",
                            "Users",
                            "System",
                            "Presets",
                        ),
                        selectedIndex = 0,
                        onSelect = { selectedIndex.set(it) },
                        modifier = Modifier.fillMaxWidth(),
                        scrollable = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Shop Owner Info").assertIsDisplayed()
        composeRule.onNodeWithText("Categories").performClick()
        composeRule.waitForIdle()
        assertThat(selectedIndex.get()).isEqualTo(1)
    }
}
