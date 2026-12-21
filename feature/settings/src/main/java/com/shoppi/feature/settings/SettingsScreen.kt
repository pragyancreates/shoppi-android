package com.shoppi.feature.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiEmptyState
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiSnackbar
import com.shoppi.designsystem.components.ShoppiTabRow
import com.shoppi.designsystem.components.shoppiListImePadding
import com.shoppi.designsystem.theme.ShoppiMotion
import com.shoppi.feature.settings.sections.CategoriesSection
import com.shoppi.database.entity.CompanyCustomPresetEntity
import com.shoppi.feature.settings.sections.PresetsSection
import com.shoppi.feature.settings.sections.ReorderDefaultsSection
import com.shoppi.feature.settings.sections.ShopOwnerSection
import com.shoppi.feature.settings.sections.SystemSection
import com.shoppi.feature.settings.sections.UsersSection

/** Web settings-mode save toast (CompanyDetailsForm mode="settings"). */
internal const val SHOP_DETAILS_SAVED_MESSAGE = "Shop details saved."

/**
 * Stateful settings route. [onSignOut] is consumed by the System section
 * (M7 T6) and wired in T7; the T3 scaffold keeps the pinned signature.
 */
@Composable
fun SettingsRoute(
    viewModel: SettingsViewModel,
    onSignOut: () -> Unit,
    /** M22 Task 7: opens the Settings-hosted SETTINGS_REPLACE cloud flow. */
    onCloudSignIn: () -> Unit = {},
    // Custom-preset editor host callbacks (M8 Task 12): the Presets
    // section's Create/Edit/Restore entries land here; the app shell
    // owns the editor sheet because :feature:settings must not
    // depend on :feature:catalog. Defaults keep preview/test hosts.
    onCreateCustomPreset: () -> Unit = {},
    onEditCustomPreset: (CompanyCustomPresetEntity) -> Unit = {},
    onRestoreCustomPreset: (CompanyCustomPresetEntity) -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // region UsersSystem (Task 6): emit the one-shot sign-out event only
    // after the System confirm; locking/forgetting the remembered user
    // is wired by the caller (T7), not by the section.
    LaunchedEffect(state.signOutRequested) {
        if (state.signOutRequested) {
            onSignOut()
            viewModel.onEvent(SettingsEvent.SignOutConsumed)
        }
    }
    // endregion UsersSystem (Task 6)
    // region ShoppiCloud (M22 T7): one-shot host entry, consumed immediately.
    LaunchedEffect(state.cloudSignInRequested) {
        if (state.cloudSignInRequested) {
            onCloudSignIn()
            viewModel.onEvent(SettingsEvent.CloudSignInConsumed)
        }
    }
    // endregion ShoppiCloud (M22 T7)
    SettingsScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onCreateCustomPreset = onCreateCustomPreset,
        onEditCustomPreset = onEditCustomPreset,
        onRestoreCustomPreset = onRestoreCustomPreset,
    )
}

/**
 * Stateless settings screen: top title "Settings" and subtitle mirror the
 * web route (app.settings.tsx:78-81); tabs mirror web order minus WhatsApp.
 * Non-ShopOwner sections are honest title placeholders until their tasks
 * (T4-T6) land the real sections.
 *
 * D7 visual layer: ready content is centred with a tablet max width and the
 * title/tab strip stays fixed while the active section scrolls in its own
 * viewport (one scroll state). Section swaps use `ShoppiMotion` specs; the
 * save snackbar is a polite live region. All event/state logic is unchanged.
 */
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    onCreateCustomPreset: () -> Unit = {},
    onEditCustomPreset: (CompanyCustomPresetEntity) -> Unit = {},
    onRestoreCustomPreset: (CompanyCustomPresetEntity) -> Unit = {},
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        when (state.access) {
            SettingsAccess.Loading -> {
                ShoppiLoadingState(
                    message = "Loading settings…",
                    modifier = Modifier
                        .align(Alignment.Center)
                        .testTag("settingsLoading"),
                )
            }

            SettingsAccess.Restricted -> RestrictedContent(
                modifier = Modifier.align(Alignment.TopCenter),
            )

            SettingsAccess.NoCompany -> {
                ShoppiEmptyState(
                    title = "No store details yet",
                    message = "Store details are not set up on this device yet.",
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .testTag("settingsNoCompany"),
                )
            }

            SettingsAccess.Ready -> ReadyContent(
                state = state,
                onEvent = onEvent,
                onCreateCustomPreset = onCreateCustomPreset,
                onEditCustomPreset = onEditCustomPreset,
                onRestoreCustomPreset = onRestoreCustomPreset,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun RestrictedContent(modifier: Modifier = Modifier) {
    // Mirrors the web access-restricted page (app.settings.tsx:56-74),
// Admin identity is intentionally not hard-coded in this screen.
    // Android has no single hard-coded admin name to print.
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 48.dp)
            .testTag("settingsRestricted"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(
            imageVector = ShoppiIcons.Lock,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.error,
        )
        Text(
            text = "Access Restricted",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Text(
            text = "The Settings tab is restricted to Store Admins. " +
                "As an Inventor, you have full access to Invoicing, Stock Catalog, " +
                "Customers, and Daybook.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ReadyContent(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    onCreateCustomPreset: () -> Unit = {},
    onEditCustomPreset: (CompanyCustomPresetEntity) -> Unit = {},
    onRestoreCustomPreset: (CompanyCustomPresetEntity) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    // AnimatedContent's transitionSpec is not composable; read the
    // ShoppiMotion tokens here and lift the specs into the lambda.
    val sectionEnterSpec = ShoppiMotion.defaultEffects<Float>()
    val sectionExitSpec = ShoppiMotion.fastEffects<Float>()

    LaunchedEffect(state.saveState) {
        if (state.saveState == SettingsSaveState.Saved) {
            snackbarHostState.showSnackbar(SHOP_DETAILS_SAVED_MESSAGE)
            onEvent(SettingsEvent.SaveMessageConsumed)
        }
    }

    Box(modifier = modifier) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .widthIn(max = 840.dp)
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(horizontal = 24.dp, vertical = 16.dp)
                .testTag("settingsContent"),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("settingsTitle"),
                )
                Text(
                    text = "System configuration and management",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            ShoppiTabRow(
                tabs = SettingsTab.entries.map { it.label },
                selectedIndex = state.activeTab.ordinal,
                onSelect = { index ->
                    onEvent(SettingsEvent.TabSelected(SettingsTab.entries[index]))
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settingsTabRow"),
                scrollable = true,
            )

            Spacer(modifier = Modifier.height(16.dp))

            // One scroll state for the active section: the title/tab strip
            // above stays put and sections cannot fight a nested scroller.
            Box(modifier = Modifier.weight(1f)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .shoppiListImePadding(),
                ) {
                    AnimatedContent(
                        targetState = state.activeTab,
                        transitionSpec = {
                            // Fade-only: no default library spring size
                            // animation outside ShoppiMotion gating.
                            (fadeIn(sectionEnterSpec) togetherWith fadeOut(sectionExitSpec)) using null
                        },
                        label = "settingsSection",
                    ) { tab ->
                        when (tab) {
                            SettingsTab.ShopOwner -> ShopOwnerSection(state = state, onEvent = onEvent)
                            SettingsTab.Categories -> CategoriesSection(state = state, onEvent = onEvent)
                            SettingsTab.ReorderDefaults -> ReorderDefaultsSection(state = state, onEvent = onEvent)
                            SettingsTab.Presets -> PresetsSection(
                                state = state,
                                onEvent = onEvent,
                                onCreateCustomPreset = onCreateCustomPreset,
                                onEditCustomPreset = onEditCustomPreset,
                                onRestoreCustomPreset = onRestoreCustomPreset,
                            )
                            // region UsersSystem (Task 6)
                            SettingsTab.Users -> UsersSection(state = state, onEvent = onEvent)
                            SettingsTab.System -> SystemSection(state = state, onEvent = onEvent)
                            // endregion UsersSystem (Task 6)
                            else -> PlaceholderSection(tab = tab)
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) { snackbarData ->
            ShoppiSnackbar(text = snackbarData.visuals.message)
        }
    }
}

@Composable
private fun PlaceholderSection(tab: SettingsTab) {
    ShoppiCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settingsPlaceholder"),
    ) {
        Text(
            text = tab.label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(16.dp),
        )
    }
}
