package com.shoppi.app.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCheckboxRow
import com.shoppi.designsystem.components.ShoppiDestructiveButton
import com.shoppi.designsystem.components.ShoppiDropdownField
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiPaginationFooter
import com.shoppi.designsystem.components.ShoppiPaginationState
import com.shoppi.designsystem.components.ShoppiSectionHeader
import com.shoppi.designsystem.components.ShoppiPasswordField
import com.shoppi.designsystem.components.ShoppiSearchField
import com.shoppi.designsystem.components.ShoppiSwitchRow
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.ShoppiTheme
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.google.common.truth.Truth.assertThat

@RunWith(AndroidJUnit4::class)
class ShoppiInputComponentsTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun buttonsInvokeClickOnceAndDisabledDoesNot() {
        val clicks = AtomicInteger(0)
        val outlined = AtomicInteger(0)
        val text = AtomicInteger(0)
        val destructive = AtomicInteger(0)
        val icon = AtomicInteger(0)
        composeRule.setContent {
            ShoppiTheme {
                Column {
                    ShoppiButton(
                        text = "Save",
                        onClick = { clicks.incrementAndGet() },
                        leadingIcon = Icons.Filled.Add,
                    )
                    ShoppiButton(
                        text = "Disabled save",
                        onClick = { clicks.incrementAndGet() },
                        enabled = false,
                    )
                    ShoppiOutlinedButton(
                        text = "Outline",
                        onClick = { outlined.incrementAndGet() },
                    )
                    ShoppiTextButton(
                        text = "Text action",
                        onClick = { text.incrementAndGet() },
                    )
                    ShoppiDestructiveButton(
                        text = "Delete",
                        onClick = { destructive.incrementAndGet() },
                    )
                    ShoppiIconButton(
                        icon = Icons.Filled.Add,
                        contentDescription = "Add item",
                        onClick = { icon.incrementAndGet() },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Save").performClick()
        assertThat(clicks.get()).isEqualTo(1)
        composeRule.onNodeWithText("Disabled save").performClick()
        assertThat(clicks.get()).isEqualTo(1)
        composeRule.onNodeWithText("Outline").performClick()
        composeRule.onNodeWithText("Text action").performClick()
        composeRule.onNodeWithText("Delete").performClick()
        composeRule.onNodeWithContentDescription("Add item").performClick()
        assertThat(outlined.get()).isEqualTo(1)
        assertThat(text.get()).isEqualTo(1)
        assertThat(destructive.get()).isEqualTo(1)
        assertThat(icon.get()).isEqualTo(1)
    }

    @Test
    fun paginationRetryAndSectionActionRenderAsButtons() {
        // M21 T3: DS Lists actions go through ShoppiTextButton (DS button
        // family). Touch-target note: M3 Button expands its layout/touch
        // area to 48dp via minimumInteractiveComponentSize (Surface.kt),
        // while semantics bounds report the 40dp visual container — a
        // first version of this pin asserting semantics height >= 48dp
        // measured 40.0dp on device and was corrected (see phase-21).
        val edit = AtomicInteger(0)
        val retry = AtomicInteger(0)
        composeRule.setContent {
            ShoppiTheme {
                Column {
                    ShoppiSectionHeader(
                        title = "Section",
                        actionText = "Edit section",
                        onAction = { edit.incrementAndGet() },
                    )
                    ShoppiPaginationFooter(
                        state = ShoppiPaginationState.Error(),
                        onRetry = { retry.incrementAndGet() },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Edit section").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Retry").assertIsDisplayed().performClick()
        assertThat(edit.get()).isEqualTo(1)
        assertThat(retry.get()).isEqualTo(1)
    }

    @Test
    fun textFieldTypingUpdatesValueAndShowsErrorSupportingText() {
        composeRule.setContent {
            ShoppiTheme {
                var value by remember { mutableStateOf("x") }
                ShoppiTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = "Name",
                    isError = true,
                    supportingText = "Name is required",
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Name is required").assertIsDisplayed()
        composeRule.onNode(hasSetTextAction()).performTextReplacement("hello")
        composeRule.onNodeWithText("hello").assertExists()
    }

    @Test
    fun passwordFieldHidesByDefaultAndToggleShows() {
        composeRule.setContent {
            ShoppiTheme {
                var value by remember { mutableStateOf("secret123") }
                ShoppiPasswordField(
                    value = value,
                    onValueChange = { value = it },
                    label = "Password",
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Show password").assertExists()
        // Hidden-by-default is pinned on the editable text/obfuscation
        // semantics: InputText still carries the real value, so assert
        // EditableText is masked bullets and the node is password-obfuscated.
        val hiddenNode = composeRule.onNode(hasSetTextAction()).fetchSemanticsNode()
        val hiddenText = hiddenNode.config[SemanticsProperties.EditableText].text
        assertThat(hiddenText).isNotEqualTo("secret123")
        assertThat(hiddenText.all { it == '\u2022' }).isTrue()
        assertThat(hiddenNode.config[SemanticsProperties.IsPasswordObfuscated]).isTrue()
        composeRule.onNodeWithContentDescription("Show password").performClick()
        composeRule.onNodeWithContentDescription("Hide password").assertExists()
        val shownNode = composeRule.onNode(hasSetTextAction()).fetchSemanticsNode()
        assertThat(shownNode.config[SemanticsProperties.EditableText].text).isEqualTo("secret123")
        composeRule.onNodeWithText("secret123").assertExists()
    }

    @Test
    fun searchFieldClearAbsentWhenEmptyPresentClearsAndImeSearchFires() {
        val searched = AtomicBoolean(false)
        composeRule.setContent {
            ShoppiTheme {
                var value by remember { mutableStateOf("") }
                ShoppiSearchField(
                    value = value,
                    onValueChange = { value = it },
                    placeholder = "Search items",
                    onSearch = { searched.set(true) },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Clear search").assertDoesNotExist()
        composeRule.onNode(hasSetTextAction()).performTextInput("rice")
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Clear search").assertExists()
        composeRule.onNode(hasSetTextAction()).performImeAction()
        assertThat(searched.get()).isTrue()
        composeRule.onNodeWithContentDescription("Clear search").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Clear search").assertDoesNotExist()
        composeRule.onNodeWithText("Search items").assertExists()
    }

    @Test
    fun dropdownSelectingOptionFiresOnSelect() {
        val selected = AtomicReference<String?>(null)
        composeRule.setContent {
            ShoppiTheme {
                var value by remember { mutableStateOf<String?>(null) }
                ShoppiDropdownField(
                    value = value,
                    onSelect = {
                        value = it
                        selected.set(it)
                    },
                    options = listOf("Alpha", "Beta"),
                    optionLabel = { it },
                    label = "Category",
                    placeholder = "Choose category",
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Choose category").performClick()
        composeRule.onNodeWithText("Beta").assertIsDisplayed()
        composeRule.onNodeWithText("Beta").performClick()
        assertThat(selected.get()).isEqualTo("Beta")
        composeRule.onNodeWithText("Beta").assertExists()
    }

    @Test
    fun checkboxAndSwitchRowsToggleOnRowClick() {
        val checkboxChanged = AtomicReference<Boolean?>(null)
        val switchChanged = AtomicReference<Boolean?>(null)
        composeRule.setContent {
            ShoppiTheme {
                Column {
                    var checked by remember { mutableStateOf(false) }
                    var switched by remember { mutableStateOf(false) }
                    ShoppiCheckboxRow(
                        text = "Accept terms",
                        checked = checked,
                        onCheckedChange = {
                            checked = it
                            checkboxChanged.set(it)
                        },
                    )
                    ShoppiSwitchRow(
                        text = "Notifications",
                        checked = switched,
                        onCheckedChange = {
                            switched = it
                            switchChanged.set(it)
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Accept terms").performClick()
        assertThat(checkboxChanged.get()).isTrue()
        composeRule.onNodeWithText("Notifications").performClick()
        assertThat(switchChanged.get()).isTrue()
    }
}
