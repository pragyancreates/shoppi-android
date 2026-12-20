package com.shoppi.app.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiChip
import com.shoppi.designsystem.components.ShoppiConfirmDialog
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiListItem
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiPaginationFooter
import com.shoppi.designsystem.components.ShoppiPaginationState
import com.shoppi.designsystem.components.ShoppiSectionHeader
import com.shoppi.designsystem.components.ShoppiSkeleton
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.components.ShoppiTabRow
import com.shoppi.designsystem.theme.ShoppiTheme
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.google.common.truth.Truth.assertThat

@RunWith(AndroidJUnit4::class)
class ShoppiDisplayComponentsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test
    fun cardClickableFiresAndNonClickableDoesNot() {
        val clicks = AtomicInteger(0)
        composeRule.setContent {
            ShoppiTheme {
                Column {
                    ShoppiCard(onClick = { clicks.incrementAndGet() }) {
                        androidx.compose.material3.Text("Tappable card")
                    }
                    ShoppiCard {
                        androidx.compose.material3.Text("Static card")
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertThat(composeRule.onNodeWithText("Static card").fetchSemanticsNode().config.contains(SemanticsActions.OnClick)).isFalse()
        composeRule.onNodeWithText("Tappable card").performClick()
        assertThat(clicks.get()).isEqualTo(1)
    }

    @Test
    fun badgeShowsRequiredTextForEveryTone() {
        composeRule.setContent {
            ShoppiTheme {
                Column {
                    ShoppiBadge(text = "Neutral badge", tone = ShoppiBadgeTone.Neutral)
                    ShoppiBadge(
                        text = "In stock",
                        tone = ShoppiBadgeTone.Success,
                        leadingIcon = ShoppiIcons.Check,
                    )
                    ShoppiBadge(text = "Low stock", tone = ShoppiBadgeTone.Warning)
                    ShoppiBadge(text = "Out of stock", tone = ShoppiBadgeTone.Error)
                    ShoppiBadge(text = "Synced", tone = ShoppiBadgeTone.Info)
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Neutral badge").assertExists()
        composeRule.onNodeWithText("In stock").assertExists()
        composeRule.onNodeWithText("Low stock").assertExists()
        composeRule.onNodeWithText("Out of stock").assertExists()
        composeRule.onNodeWithText("Synced").assertExists()
    }

    @Test
    fun chipClickFiresCallback() {
        val clicks = AtomicInteger(0)
        composeRule.setContent {
            ShoppiTheme {
                ShoppiChip(
                    label = "Groceries",
                    selected = false,
                    onClick = { clicks.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Groceries").performClick()
        assertThat(clicks.get()).isEqualTo(1)
    }

    @Test
    fun tabTapSelectsIndex() {
        val selected = AtomicInteger(0)
        composeRule.setContent {
            ShoppiTheme {
                var index by remember { mutableStateOf(0) }
                ShoppiTabRow(
                    tabs = listOf("Sales", "Purchases"),
                    selectedIndex = index,
                    onSelect = {
                        index = it
                        selected.set(it)
                    },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Purchases").performClick()
        assertThat(selected.get()).isEqualTo(1)
        composeRule.onNodeWithText("Purchases").assertIsSelected()
    }

    @Test
    fun confirmDialogConfirmFiresConfirmThenDismissExactlyOnce() {
        val confirms = AtomicInteger(0)
        val dismisses = AtomicInteger(0)
        composeRule.setContent {
            ShoppiTheme {
                ShoppiConfirmDialog(
                    title = "Delete item?",
                    message = "This cannot be undone.",
                    confirmText = "Delete",
                    onConfirm = { confirms.incrementAndGet() },
                    onDismiss = { dismisses.incrementAndGet() },
                    destructive = true,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Delete item?").assertExists()
        composeRule.onNodeWithText("Delete").performClick()
        assertThat(confirms.get()).isEqualTo(1)
        assertThat(dismisses.get()).isEqualTo(1)
    }

    @Test
    fun confirmDialogDismissFiresDismissExactlyOnce() {
        val confirms = AtomicInteger(0)
        val dismisses = AtomicInteger(0)
        composeRule.setContent {
            ShoppiTheme {
                ShoppiConfirmDialog(
                    title = "Discard changes?",
                    message = "Unsaved changes will be lost.",
                    confirmText = "Discard",
                    onConfirm = { confirms.incrementAndGet() },
                    onDismiss = { dismisses.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Cancel").performClick()
        assertThat(confirms.get()).isEqualTo(0)
        assertThat(dismisses.get()).isEqualTo(1)
    }

    @Test
    fun adaptiveSheetRendersAndScrimDismissesAtPhoneWidth() {
        val dismisses = AtomicInteger(0)
        composeRule.setContent {
            ShoppiTheme {
                var show by remember { mutableStateOf(true) }
                if (show) {
                    ShoppiAdaptiveSheet(
                        onDismiss = {
                            dismisses.incrementAndGet()
                            show = false
                        },
                    ) {
                        androidx.compose.material3.Text("Sheet body")
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Sheet body").assertExists()
        // Tap the scrim above the sheet (top of the root). Back-press
        // dismissal is the same Dialog/ModalBottomSheet onDismissRequest
        // path; the device pin uses the scrim touch, which instrumentation
        // can inject reliably (activity dispatcher does not reach the
        // dialog window's own back dispatcher).
        // Two roots exist while the sheet shows (activity + dialog
        // window); tap the scrim near the top of the dialog root.
        val roots = composeRule.onAllNodes(isRoot()).fetchSemanticsNodes()
        val dialogRootIndex = roots.indexOfFirst { it.boundsInRoot.width > 0f }
        val dialogRootBounds = roots[dialogRootIndex].boundsInRoot
        composeRule.onAllNodes(isRoot())[dialogRootIndex].performTouchInput {
            click(
                androidx.compose.ui.geometry.Offset(
                    dialogRootBounds.width / 2f,
                    dialogRootBounds.height * 0.05f,
                ),
            )
        }
        composeRule.waitUntil(timeoutMillis = 5000) { dismisses.get() == 1 }
        assertThat(dismisses.get()).isEqualTo(1)
        composeRule.onNodeWithText("Sheet body").assertDoesNotExist()
    }

    @Test
    fun adaptiveSheetExpandedScrimDismissesOnceAndPanelTapDoesNot() {
        val dismisses = AtomicInteger(0)
        // Caller-owned visibility (component contract): the test drives
        // the hide itself after pinning the dismiss guard.
        val showState = mutableStateOf(true)
        composeRule.setContent {
            ShoppiTheme {
                // Force the expanded (>=600dp) branch on phone hardware
                // via overflow simulation (same technique as
                // ShoppiShellTest medium/expanded branches). NOTE: the
                // expanded branch presents in a Dialog window, which is
                // still phone-wide (392dp < 400dp panel), so no physical
                // scrim strip is tappable by coordinates on this device:
                // the scrim tap below invokes the scrim node's OnClick
                // semantics action directly (Android performClick would
                // inject a center touch, which lands on the panel here),
                // while the panel tap uses a real coordinate touch.
                Box(modifier = Modifier.requiredWidth(700.dp).requiredHeight(800.dp)) {
                    if (showState.value) {
                        ShoppiAdaptiveSheet(
                            onDismiss = { dismisses.incrementAndGet() },
                        ) {
                            androidx.compose.material3.Text("Expanded sheet body")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Expanded sheet body").assertExists()

        // Real coordinate tap inside the panel (on non-clickable body
        // text): must NOT fall through to the scrim.
        composeRule.onNodeWithText("Expanded sheet body").performTouchInput {
            click(center)
        }
        composeRule.waitForIdle()
        assertThat(dismisses.get()).isEqualTo(0)
        composeRule.onNodeWithText("Expanded sheet body").assertExists()

        // Scrim tap: fires onDismiss exactly once even on rapid repeats
        // (single-fire guard), while the sheet is still composed.
        fun tapScrim() {
            val node = composeRule.onNodeWithTag("shoppi-adaptive-sheet-scrim").fetchSemanticsNode()
            composeRule.runOnIdle { node.config[SemanticsActions.OnClick].action!!.invoke() }
        }
        tapScrim()
        composeRule.waitUntil(timeoutMillis = 5000) { dismisses.get() == 1 }
        tapScrim()
        composeRule.waitForIdle()
        assertThat(dismisses.get()).isEqualTo(1)

        // Caller hides in response to the dismiss: content is gone.
        showState.value = false
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Expanded sheet body").assertDoesNotExist()
    }

    @Test
    fun snackbarActionFires() {
        val actions = AtomicInteger(0)
        composeRule.setContent {
            ShoppiTheme {
                ShoppiSnackbar(
                    text = "Item deleted",
                    actionLabel = "Undo",
                    onAction = { actions.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Item deleted").assertExists()
        composeRule.onNodeWithText("Undo").performClick()
        assertThat(actions.get()).isEqualTo(1)
    }

    @Test
    fun emptyStateActionFires() {
        val actions = AtomicInteger(0)
        composeRule.setContent {
            ShoppiTheme {
                ShoppiEmptyState(
                    title = "No items yet",
                    message = "Items you add will appear here.",
                    icon = ShoppiIcons.Inventory2,
                    actionText = "Add item",
                    onAction = { actions.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("No items yet").assertExists()
        composeRule.onNodeWithText("Add item").performClick()
        assertThat(actions.get()).isEqualTo(1)
    }

    @Test
    fun errorStateRetryFires() {
        val retries = AtomicInteger(0)
        composeRule.setContent {
            ShoppiTheme {
                ShoppiErrorState(
                    title = "Could not load",
                    message = "Check your connection and try again.",
                    onRetry = { retries.incrementAndGet() },
                    icon = ShoppiIcons.Error,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Could not load").assertExists()
        composeRule.onNodeWithText("Retry").performClick()
        assertThat(retries.get()).isEqualTo(1)
    }

    @Test
    fun loadingStateShowsProgressSemantics() {
        composeRule.setContent {
            ShoppiTheme {
                ShoppiLoadingState(message = "Loading sales")
            }
        }
        composeRule.waitForIdle()
        composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertExists()
        composeRule.onNodeWithText("Loading sales").assertExists()
    }

    @Test
    fun skeletonRenders() {
        composeRule.setContent {
            ShoppiTheme {
                ShoppiSkeleton(modifier = Modifier.testTag("skeleton-box"))
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("skeleton-box").assertExists()
    }

    @Test
    fun listItemClickFiresAndTrailingTextShown() {
        val clicks = AtomicInteger(0)
        composeRule.setContent {
            ShoppiTheme {
                ShoppiListItem(
                    title = "Rice 5kg",
                    supportingText = "Grocery",
                    leadingIcon = ShoppiIcons.Inventory2,
                    trailingText = "Rs 450",
                    onClick = { clicks.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Rs 450").assertExists()
        composeRule.onNodeWithText("Rice 5kg").performClick()
        assertThat(clicks.get()).isEqualTo(1)
    }

    @Test
    fun sectionHeaderActionFires() {
        val actions = AtomicInteger(0)
        composeRule.setContent {
            ShoppiTheme {
                ShoppiSectionHeader(
                    title = "Recent sales",
                    actionText = "See all",
                    onAction = { actions.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Recent sales").assertExists()
        composeRule.onNodeWithText("See all").performClick()
        assertThat(actions.get()).isEqualTo(1)
    }

    @Test
    fun paginationErrorRetryFires() {
        val retries = AtomicInteger(0)
        composeRule.setContent {
            ShoppiTheme {
                ShoppiPaginationFooter(
                    state = ShoppiPaginationState.Error(message = "Could not load more"),
                    onRetry = { retries.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Could not load more").assertExists()
        composeRule.onNodeWithText("Retry").performClick()
        assertThat(retries.get()).isEqualTo(1)
    }

    @Test
    fun paginationLoadingShowsProgress() {
        composeRule.setContent {
            ShoppiTheme {
                ShoppiPaginationFooter(state = ShoppiPaginationState.Loading)
            }
        }
        composeRule.waitForIdle()
        composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertExists()
    }
}