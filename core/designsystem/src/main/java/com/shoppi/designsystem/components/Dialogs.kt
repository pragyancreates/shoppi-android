package com.shoppi.designsystem.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shoppi.designsystem.theme.ShoppiLayout
import com.shoppi.designsystem.theme.ShoppiSpacing

// Matches the shell medium breakpoint (ShoppiShell.kt).
private val MediumBreakpoint = 600.dp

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
 * Confirmation dialog (web alert-dialog.tsx / dialog.tsx parity).
 *
 * Button contract: the confirm button invokes [onConfirm] then
 * [onDismiss]; the dismiss button, scrim tap and back press invoke
 * [onDismiss] only. Each callback fires exactly once per press.
 * Hiding the dialog is caller-side - typically in [onDismiss]; this
 * component does not auto-dismiss beyond calling the callbacks.
 * [destructive] only restyles the confirm button (same callbacks).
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
    AlertDialog(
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
        dismissButton = {
            ShoppiTextButton(text = dismissText, onClick = onDismiss)
        },
        shape = MaterialTheme.shapes.large,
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
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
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
                            },
                    )
                    Surface(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(ShoppiLayout.sideSheetWidth)
                            .fillMaxHeight(),
                        color = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        // M21 T4 (21.4 IME insets): the side panel
                        // is a Dialog window, so — unlike the compact
                        // ModalBottomSheet branch (M3 handles insets
                        // there) — pad by the IME inset so
                        // bottom-pinned form actions (save rows) stay
                        // reachable while typing. Zero inset in normal
                        // rendering, so this is a no-op then.
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .imePadding()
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
        modifier = modifier,
        action = actionLabel?.let { label ->
            {
                TextButton(
                    onClick = onAction,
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