package com.shoppi.designsystem.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.shoppi.designsystem.theme.ShoppiSpacing

/**
 * Tab strip (web tabs.tsx / Radix Tabs parity): selection is hoisted -
 * caller owns [selectedIndex] and reacts in [onSelect]. Content panels
 * are caller-owned (no TabsContent wrapper on Android).
 *
 * [scrollable] selects the actual scrollable variant for strips that can
 * overflow their width (e.g. the six Settings tabs). The default path keeps
 * the pre-existing PrimaryScrollableTabRow rendering so current callers and
 * baselines stay intact; `true` pins the legacy ScrollableTabRow explicitly
 * (kept for its equal-width tabs; M3 1.5.0 marks it deprecated in favour of
 * the Primary/Secondary variants, hence the local suppression).
 */
@Composable
fun ShoppiTabRow(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    scrollable: Boolean = false,
) {
    if (scrollable) {
        @Suppress("DEPRECATION")
        ScrollableTabRow(
            selectedTabIndex = selectedIndex,
            modifier = modifier.fillMaxWidth(),
            edgePadding = ShoppiSpacing.extraSmall,
        ) {
            tabs.forEachIndexed { index, label ->
                Tab(
                    selected = index == selectedIndex,
                    onClick = { onSelect(index) },
                    text = { Text(text = label) },
                )
            }
        }
    } else {
        PrimaryScrollableTabRow(
            selectedTabIndex = selectedIndex,
            modifier = modifier.fillMaxWidth(),
            edgePadding = ShoppiSpacing.extraSmall,
        ) {
            tabs.forEachIndexed { index, label ->
                Tab(
                    selected = index == selectedIndex,
                    onClick = { onSelect(index) },
                    text = { Text(text = label) },
                )
            }
        }
    }
}
