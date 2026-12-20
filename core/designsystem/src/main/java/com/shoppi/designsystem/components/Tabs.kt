package com.shoppi.designsystem.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.PrimaryScrollableTabRow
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
 * [scrollable] requests the scrollable tab-row variant explicitly for
 * strips that can overflow their width (e.g. the six Settings tabs).
 * The pre-existing rendering already uses PrimaryScrollableTabRow, so
 * the default (`scrollable = false`) keeps that exact rendering and
 * current callers/baselines render byte-identically; `true` pins the
 * same scrollable variant at the call site.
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
