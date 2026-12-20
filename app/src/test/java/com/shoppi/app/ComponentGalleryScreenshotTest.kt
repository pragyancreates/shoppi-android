package com.shoppi.app

import android.os.Looper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiBadge
import com.shoppi.designsystem.components.ShoppiBadgeTone
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiCheckboxRow
import com.shoppi.designsystem.components.ShoppiChip
import com.shoppi.designsystem.components.ShoppiConfirmDialog
import com.shoppi.designsystem.components.ShoppiDestructiveButton
import com.shoppi.designsystem.components.ShoppiDropdownField
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiErrorState
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiListItem
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiPaginationFooter
import com.shoppi.designsystem.components.ShoppiPaginationState
import com.shoppi.designsystem.components.ShoppiPasswordField
import com.shoppi.designsystem.components.ShoppiSearchField
import com.shoppi.designsystem.components.ShoppiSectionHeader
import com.shoppi.designsystem.components.ShoppiSkeleton
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.components.ShoppiSwitchRow
import com.shoppi.designsystem.components.ShoppiTabRow
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.ShoppiTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp")
class ComponentGalleryScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun galleryInputsPhoneLight() {
        compose.setContent { GalleryHost(darkTheme = false) { GalleryInputs() } }
        settle()
        compose.onNodeWithText("Primary").assertIsDisplayed()
        compose.onNodeWithText("Sample error: name is required").assertIsDisplayed()
        compose.onNodeWithText("Groceries").assertIsDisplayed()
        compose.onNodeWithText("rice").assertIsDisplayed()
        compose.onNodeWithText("Switch off").assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/gallery-inputs-phone-light.png")
    }

    @Test
    fun galleryInputsPhoneDark() {
        compose.setContent { GalleryHost(darkTheme = true) { GalleryInputs() } }
        settle()
        compose.onNodeWithText("Primary").assertIsDisplayed()
        compose.onNodeWithText("Sample error: name is required").assertIsDisplayed()
        compose.onNodeWithText("Groceries").assertIsDisplayed()
        compose.onNodeWithText("rice").assertIsDisplayed()
        compose.onNodeWithText("Switch off").assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/gallery-inputs-phone-dark.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun galleryDisplayTabletLight() {
        compose.setContent { GalleryHost(darkTheme = false) { GalleryDisplay() } }
        settle()
        compose.onNodeWithText("Selected card").assertIsDisplayed()
        compose.onNodeWithText("Out of stock").assertIsDisplayed()
        compose.onNodeWithText("No items yet").assertIsDisplayed()
        compose.onNodeWithText("Could not load").assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/gallery-display-tablet-light.png")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w1280dp-h800dp")
    fun galleryDisplayTabletDark() {
        compose.setContent { GalleryHost(darkTheme = true) { GalleryDisplay() } }
        settle()
        compose.onNodeWithText("Selected card").assertIsDisplayed()
        compose.onNodeWithText("Out of stock").assertIsDisplayed()
        compose.onNodeWithText("No items yet").assertIsDisplayed()
        compose.onNodeWithText("Could not load").assertIsDisplayed()
        compose.onRoot().captureRoboImage("src/test/roborazzi/gallery-display-tablet-dark.png")
    }

    @Test
    fun galleryOverlaysPhoneLight() {
        compose.setContent { GalleryHost(darkTheme = false) { GalleryOverlays() } }
        settle()
        compose.onNodeWithText("Delete item?").assertExists()
        compose.onNodeWithText("Sheet body").assertExists()
        compose.onNodeWithText("Item saved").assertExists()
        compose.onRoot().captureRoboImage("src/test/roborazzi/gallery-overlays-phone-light.png")
    }

    private fun settle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }
}

@Composable
private fun GalleryHost(darkTheme: Boolean, content: @Composable () -> Unit) {
    ShoppiTheme(darkTheme = darkTheme) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            content()
        }
    }
}

@Composable
private fun GalleryInputs() {
    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text = "Inputs", style = MaterialTheme.typography.titleLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShoppiButton(
                text = "Primary",
                onClick = {},
                leadingIcon = ShoppiIcons.Add,
                modifier = Modifier.weight(1f),
            )
            ShoppiButton(
                text = "Disabled",
                onClick = {},
                enabled = false,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShoppiOutlinedButton(text = "Outlined", onClick = {}, modifier = Modifier.weight(1f))
            ShoppiTextButton(text = "Text action", onClick = {}, modifier = Modifier.weight(1f))
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShoppiDestructiveButton(text = "Delete", onClick = {}, modifier = Modifier.weight(1f))
            ShoppiIconButton(icon = ShoppiIcons.Add, contentDescription = "Add item", onClick = {})
            ShoppiIconButton(
                icon = ShoppiIcons.Add,
                contentDescription = "Add disabled",
                onClick = {},
                enabled = false,
            )
        }
        ShoppiTextField(
            value = "Sample name",
            onValueChange = {},
            label = "Name",
            modifier = Modifier.fillMaxWidth(),
        )
        ShoppiTextField(
            value = "",
            onValueChange = {},
            label = "Name (error)",
            modifier = Modifier.fillMaxWidth(),
            isError = true,
            supportingText = "Sample error: name is required",
            placeholder = "Enter name",
        )
        ShoppiPasswordField(
            value = "example123x",
            onValueChange = {},
            label = "Password",
            modifier = Modifier.fillMaxWidth(),
        )
        ShoppiSearchField(
            value = "rice",
            onValueChange = {},
            placeholder = "Search items",
            modifier = Modifier.fillMaxWidth(),
        )
        ShoppiDropdownField(
            value = "Groceries",
            onSelect = {},
            options = listOf("Groceries", "Electronics", "Pharmacy"),
            optionLabel = { it },
            label = "Category",
            modifier = Modifier.fillMaxWidth(),
        )
        ShoppiCheckboxRow(text = "Checkbox on", checked = true, onCheckedChange = {})
        ShoppiCheckboxRow(text = "Checkbox off", checked = false, onCheckedChange = {})
        ShoppiSwitchRow(text = "Switch on", checked = true, onCheckedChange = {})
        ShoppiSwitchRow(text = "Switch off", checked = false, onCheckedChange = {})
    }
}

@Composable
private fun GalleryDisplay() {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = "Display", style = MaterialTheme.typography.titleLarge)
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Column(
                modifier = Modifier.weight(1.15f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ShoppiCard(modifier = Modifier.weight(1f)) {
                        Text(text = "Plain card", modifier = Modifier.padding(16.dp))
                    }
                    ShoppiCard(
                        onClick = {},
                        selected = false,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(text = "Clickable card", modifier = Modifier.padding(16.dp))
                    }
                    ShoppiCard(
                        onClick = {},
                        selected = true,
                        modifier = Modifier.weight(1f),
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(text = "Selected card", modifier = Modifier.weight(1f))
                            Icon(
                                imageVector = ShoppiIcons.Check,
                                contentDescription = null,
                                modifier = Modifier.size(24.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShoppiBadge(text = "Neutral", tone = ShoppiBadgeTone.Neutral)
                    ShoppiBadge(
                        text = "In stock",
                        tone = ShoppiBadgeTone.Success,
                        leadingIcon = ShoppiIcons.Check,
                    )
                    ShoppiBadge(text = "Low stock", tone = ShoppiBadgeTone.Warning)
                    ShoppiBadge(text = "Out of stock", tone = ShoppiBadgeTone.Error)
                    ShoppiBadge(text = "Synced", tone = ShoppiBadgeTone.Info)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ShoppiChip(label = "Selected chip", selected = true, onClick = {})
                    ShoppiChip(label = "Unselected chip", selected = false, onClick = {})
                }
                ShoppiTabRow(
                    tabs = listOf("Sales", "Purchases", "Stock"),
                    selectedIndex = 0,
                    onSelect = {},
                )
                ShoppiSectionHeader(title = "Recent sales", actionText = "See all")
                ShoppiListItem(
                    title = "Rice 5kg",
                    supportingText = "Grocery",
                    leadingIcon = ShoppiIcons.Inventory2,
                    trailingText = "Rs 450",
                    onClick = {},
                )
                ShoppiListItem(
                    title = "Wireless keyboard",
                    supportingText = "Electronics",
                    leadingIcon = ShoppiIcons.Inventory2,
                    trailingText = "Rs 1,299",
                )
                ShoppiPaginationFooter(state = ShoppiPaginationState.Loading)
                ShoppiPaginationFooter(
                    state = ShoppiPaginationState.Error(message = "Could not load more"),
                )
                ShoppiPaginationFooter(state = ShoppiPaginationState.EndReached)
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ShoppiEmptyState(
                    title = "No items yet",
                    message = "Items you add will appear here.",
                    icon = ShoppiIcons.Inventory2,
                    actionText = "Add item",
                )
                ShoppiErrorState(
                    title = "Could not load",
                    message = "Check your connection and try again.",
                    onRetry = {},
                    icon = ShoppiIcons.Error,
                )
                ShoppiLoadingState(message = "Loading sales")
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ShoppiSkeleton(modifier = Modifier.weight(1f).height(56.dp))
                    ShoppiSkeleton(modifier = Modifier.weight(1f).height(56.dp))
                }
            }
        }
    }
}

@Composable
private fun GalleryOverlays() {
    // Real popups are composed (destructive confirm dialog over the
    // compact adaptive sheet) and both capture under Robolectric.
    // The snackbar specimen rides inside the sheet specimen so all
    // three overlays stay legible in a single frame; a snackbar in
    // the underlying window would sit dimmed under the dialog scrim
    // and covered by the sheet.
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text = "Overlays", style = MaterialTheme.typography.titleLarge)
            ShoppiButton(text = "Show confirmation dialog", onClick = {}, modifier = Modifier.fillMaxWidth())
            ShoppiDestructiveButton(
                text = "Show destructive dialog",
                onClick = {},
                modifier = Modifier.fillMaxWidth(),
            )
            ShoppiOutlinedButton(text = "Show sheet", onClick = {}, modifier = Modifier.fillMaxWidth())
        }
        ShoppiAdaptiveSheet(onDismiss = {}) {
            Text(text = "Sheet body", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(12.dp))
            ShoppiSnackbar(text = "Item saved", actionLabel = "Undo")
        }
        ShoppiConfirmDialog(
            title = "Delete item?",
            message = "This sample item will be removed.",
            confirmText = "Delete",
            onConfirm = {},
            onDismiss = {},
            destructive = true,
        )
    }
}
