package com.shoppi.designsystem.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shoppi.designsystem.theme.ShoppiLayout
import com.shoppi.designsystem.theme.ShoppiShapes
import com.shoppi.designsystem.theme.ShoppiSheetShape
import com.shoppi.designsystem.theme.ShoppiSpacing

// Matches the shell medium breakpoint (ShoppiShell.kt).
private val MediumBreakpoint = 600.dp

// DS-owned 48dp minimum touch target, shared with the button family.
private val DialogButtonMinHeight = ShoppiSpacing.extraLarge * 2

// Test pin for the expanded-form scrim layer (device sheet tests).
private const val AdaptiveSheetScrimTestTag = "shoppi-adaptive-sheet-scrim"

// BOM 2026.12.00 deprecates rememberModalBottomSheetState in favor of
// a state-based sheet API, which is not drop-in for the current
// caller-owned-visibility contract. Migration trigger: adopt the
// non-deprecated state API when the DS sheet API is next revised;
// until then the deprecated call is contained privately here, at this
// single suppressed site, and never appears in a public signature.
@Suppress("DEPRECATION")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun rememberCompactSheetState() =
    rememberModalBottomSheetState(skipPartiallyExpanded = true)

/**
 * D5 base dialog wrapper (web alert-dialog.tsx / dialog.tsx parity).
 *
 * Mirrors the Material 3 dialog slot API so a rollout can swap a raw dialog
 * for this wrapper without reshaping call sites. DS differences from M3
 * defaults: [shape] defaults to [ShoppiShapes.large], the dialog root is a
 * polite live region so its content is announced, and every button slot is
 * held to the 48dp DS touch target. Colors remain scheme-driven (no explicit
 * color arguments are exposed), and motion stays M3-owned — the material3
 * 1.5.0 dialog API has no animation-spec parameter, so no custom spec is
 * injected and no raw `tween`/easing is introduced.
 */
@Composable
fun ShoppiAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    shape: Shape = ShoppiShapes.large,
    properties: DialogProperties = DialogProperties(),
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        confirmButton = { MinimumButtonBox(content = confirmButton) },
        dismissButton = dismissButton?.let { content -> { MinimumButtonBox(content = content) } },
        icon = icon,
        title = title,
        text = text,
        shape = shape,
        properties = properties,
    )
}

/**
 * D5 date-picker wrapper. Mirrors the Material 3 date-picker dialog API;
 * [shape] defaults to [ShoppiShapes.extraLarge] and the root is a polite live
 * region. Calendar colors stay on M3's scheme-driven defaults, and the same
 * no-custom-motion constraint as [ShoppiAlertDialog] applies.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShoppiDatePickerDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    properties: DialogProperties = DialogProperties(),
    content: @Composable ColumnScope.() -> Unit,
) {
    DatePickerDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = { MinimumButtonBox(content = confirmButton) },
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        dismissButton = dismissButton?.let { content -> { MinimumButtonBox(content = content) } },
        shape = ShoppiShapes.extraLarge,
        properties = properties,
        content = content,
    )
}

/**
 * Guarantees the DS 48dp target even if a caller passes a bare M3 button.
 * [Box] defaults to `propagateMinConstraints = false`, which would leave the
 * child clickable at M3's 40dp minimum; propagating the Box's min constraints
 * lifts the actual clickable, not just its wrapper.
 */
@Composable
private fun MinimumButtonBox(content: @Composable () -> Unit) {
    Box(
        propagateMinConstraints = true,
        modifier = Modifier.defaultMinSize(minHeight = DialogButtonMinHeight),
    ) {
        content()
    }
}

/**
 * Confirmation dialog (web alert-dialog.tsx / dialog.tsx parity).
 *
 * Button contract: the confirm button invokes [onConfirm] then
 * [onDismiss]; the dismiss button, scrim tap and back press invoke
 * [onDismiss] only. Each callback fires exactly once per press.
 * Hiding the dialog is caller-side - typically in [onDismiss]; this
 * component does not auto-dismiss beyond calling the callbacks.
 * [destructive] only restyles the confirm button (same callbacks).
 *
 * This public signature is unchanged by D5; the raw M3 dialog call that used
 * to live here now goes through [ShoppiAlertDialog].
 */
@Composable
fun ShoppiConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    dismissText: String = "Cancel",
    destructive: Boolean = false,
) {
    ShoppiAlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        title = { Text(text = title) },
        text = { Text(text = message) },
        confirmButton = {
            if (destructive) {
                ShoppiDestructiveButton(
                    text = confirmText,
                    onClick = {
                        onConfirm()
                        onDismiss()
                    },
                )
            } else {
                ShoppiButton(
                    text = confirmText,
                    onClick = {
                        onConfirm()
                        onDismiss()
                    },
                )
            }
        },
        dismissButton = { ShoppiTextButton(text = dismissText, onClick = onDismiss) },
    )
}

/**
 * Adaptive sheet (web sheet.tsx parity).
 *
 * Compact (< 600dp, matching the shell breakpoint): Material 3
 * ModalBottomSheet. Medium/expanded (>= 600dp): right-anchored side
 * panel of ShoppiLayout.sideSheetWidth, presented in a Dialog with
 * platform default width stripped and end-aligned. Both forms
 * dismiss on scrim tap and back press via [onDismiss].Visibility is
 * caller-owned: conditionally compose this when the sheet should show.
 *
 * D5 internal upgrade (public signature unchanged): both branches use
 * [ShoppiSheetShape] and [shoppiScreenInsets] (status bars + navigation bars
 * + IME, applied once — the compact branch disables M3's own content insets
 * to avoid doubling), and the expanded scrim is a labeled dismiss control.
 * Motion remains provider-owned: ModalBottomSheet and Dialog expose no
 * animation-spec parameter in material3 1.5.0, so there is no custom
 * enter/exit spec to inject here; this files' motion comes from the theme's
 * motion scheme and `ShoppiMotion` owns every explicit spec elsewhere.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShoppiAdaptiveSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(modifier = modifier) {
        if (maxWidth < MediumBreakpoint) {
            val sheetState = rememberCompactSheetState()
            ModalBottomSheet(
                onDismissRequest = onDismiss,
                sheetState = sheetState,
                shape = ShoppiSheetShape,
                // DS owns insets via shoppiScreenInsets below; disable M3's
                // content insets so bottom-pinned actions lift exactly once.
                contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .shoppiScreenInsets()
                        .padding(ShoppiSpacing.large),
                    content = content,
                )
            }
        } else {
            // Single-fire guard for scrim dismissal; remember drops
            // with the sheet's composition, so each sheet instance
            // gets a fresh guard.
            var scrimDismissFired by remember { mutableStateOf(false) }
            val scrimInteractionSource = remember { MutableInteractionSource() }
            Dialog(
                onDismissRequest = onDismiss,
                properties = DialogProperties(usePlatformDefaultWidth = false),
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    // Explicit scrim layer behind the panel: this
                    // content fills the Dialog window, so the Dialog's
                    // own outside-touch dismissal never counts scrim
                    // taps as "outside". Transparent - the Dialog
                    // window dim shows through.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            // Clickable area is only the strip beside
                            // the panel: panel touches never reach
                            // this scrim (no consume-all on the panel,
                            // which starved child clickables in every
                            // pass - M17 Task 4 tablet device pin).
                            .padding(end = ShoppiLayout.sideSheetWidth)
                            .testTag(AdaptiveSheetScrimTestTag)
                            .clickable(
                                interactionSource = scrimInteractionSource,
                                indication = null,
                            ) {
                                if (!scrimDismissFired) {
                                    scrimDismissFired = true
                                    onDismiss()
                                }
                            }
                            .semantics { contentDescription = "Dismiss sheet" },
                    )
                    Surface(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(ShoppiLayout.sideSheetWidth)
                            .fillMaxHeight(),
                        color = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        shape = ShoppiSheetShape,
                    ) {
                        // M21 T4 (21.4 IME insets): the side panel
                        // is a Dialog window, so — unlike the compact
                        // ModalBottomSheet branch — inset padding is
                        // applied here so bottom-pinned form actions
                        // (save rows) stay reachable while typing.
                        // D5: status bars + navigation bars join IME.
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .shoppiScreenInsets()
                                .padding(ShoppiSpacing.large),
                            content = content,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Visual snackbar content (web sonner.tsx toast parity). Host wiring
 * (SnackbarHostState, queueing, duration) is the caller's; this only
 * renders [text] with an optional action that invokes [onAction].
 */
@Composable
fun ShoppiSnackbar(
    text: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
) {
    Snackbar(
        modifier = modifier.shoppiPoliteLiveRegion(),
        action = actionLabel?.let { label ->
            {
                TextButton(
                    onClick = onAction,
                    modifier = Modifier.defaultMinSize(minHeight = DialogButtonMinHeight),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    ),
                ) {
                    Text(text = label)
                }
            }
        },
    ) {
        Text(text = text)
    }
}
