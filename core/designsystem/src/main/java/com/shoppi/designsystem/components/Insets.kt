package com.shoppi.designsystem.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * D5 insets primitives. One DS-owned place decides how chrome (status bar,
 * navigation bar, IME) is consumed so screens and overlays cannot drift.
 *
 * [shoppiScreenInsets] is for a full screen or an overlay panel whose bottom
 * content must stay reachable while the keyboard is up. [shoppiListImePadding]
 * is the lighter, IME-only variant for scrollable lists and text fields,
 * where lifting for status/navigation bars is the screen's job.
 * [shoppiBottomInsets] lifts bottom-anchored overlays (FAB, bulk bar) above
 * the navigation bar / IME without adding status-bar padding that would shift
 * them away from the bottom edge.
 */
@Composable
fun Modifier.shoppiScreenInsets(): Modifier = this
    .windowInsetsPadding(WindowInsets.statusBars)
    .navigationBarsPadding()
    .imePadding()

/** IME-only padding for scrollable lists and text-entry surfaces. */
fun Modifier.shoppiListImePadding(): Modifier = this.imePadding()

/** Bottom-only chrome padding for overlays anchored to the bottom edge. */
fun Modifier.shoppiBottomInsets(): Modifier = this.navigationBarsPadding().imePadding()
