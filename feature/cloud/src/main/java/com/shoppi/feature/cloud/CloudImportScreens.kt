package com.shoppi.feature.cloud

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.shoppi.data.auth.PasswordHasher
import com.shoppi.data.clock.Clock
import com.shoppi.data.cloud.CloudAuthRepository
import com.shoppi.data.cloud.CloudCounts
import com.shoppi.data.cloud.CloudDownloader
import com.shoppi.data.cloud.CloudImportRepository
import com.shoppi.data.cloud.ImportTarget
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiLinearProgress
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiPasswordField
import com.shoppi.designsystem.components.shoppiHeading
import com.shoppi.designsystem.components.shoppiPoliteLiveRegion

/**
 * The seams :app composes into this module. A CompositionLocal keeps
 * [CloudFlowHost] at the exact R-PF2 shape (target, onFinished, onDismiss)
 * without a feature-to-app dependency; Task 7 supplies SETTINGS_REPLACE
 * through the same host.
 */
data class CloudFlowDependencies(
    val authRepository: CloudAuthRepository,
    val downloader: CloudDownloader,
    val importRepository: CloudImportRepository,
    val passwordHasher: PasswordHasher,
    val clock: Clock,
    // M22 T8: :app owns the Context needed by Credential Manager and passes
    // the BuildConfig Web Client ID; a blank ID means no Google button.
    val googleIdTokenProvider: GoogleIdTokenProvider = object : GoogleIdTokenProvider {
        override suspend fun requestIdToken(uiContext: GoogleSignInUiContext): String? = null
    },
    val googleWebClientId: String = "",
) {
    fun createViewModel(target: ImportTarget): CloudViewModel = CloudViewModel(
        target = target,
        authRepository = authRepository,
        downloader = downloader,
        importRepository = importRepository,
        passwordHasher = passwordHasher,
        clock = clock,
        googleIdTokenProvider = googleIdTokenProvider,
        googleAvailable = googleWebClientId.isNotBlank(),
    )
}

val LocalCloudFlowDependencies = compositionLocalOf<CloudFlowDependencies> {
    error("CloudFlowDependencies must be supplied by :app before CloudFlowHost is composed")
}

/** Convenience provider for :app (mirrors its manual graph composition). */
@Composable
fun ProvideCloudFlowDependencies(
    dependencies: CloudFlowDependencies,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalCloudFlowDependencies provides dependencies, content = content)
}

/**
 * R-PF2 reusable host. [onDismiss] is the cancel/back path (Task 7 closes its
 * sheet; at first run :app returns to mode choice). [onChooseLocal] is the
 * first-run "This tablet only" escape; it defaults to [onDismiss] so Task 7's
 * three-argument call stays valid and never renders a mode choice card.
 */
@Composable
fun CloudFlowHost(
    target: ImportTarget,
    onFinished: (signingUserId: String) -> Unit,
    onDismiss: () -> Unit,
    onChooseLocal: () -> Unit = onDismiss,
    modifier: Modifier = Modifier,
) {
    val dependencies = LocalCloudFlowDependencies.current
    val viewModel: CloudViewModel = viewModel(
        key = "cloud-flow-" + target.name,
        factory = viewModelFactory {
            initializer { dependencies.createViewModel(target) }
        },
    )
    CloudFlowRoute(
        viewModel = viewModel,
        target = target,
        onFinished = onFinished,
        onDismiss = onDismiss,
        onChooseLocal = onChooseLocal,
        modifier = modifier,
    )
}

/** Stateless route: every screen below is driven by [viewModel.uiState]. */
@Composable
fun CloudFlowRoute(
    viewModel: CloudViewModel,
    target: ImportTarget,
    onFinished: (String) -> Unit,
    onDismiss: () -> Unit,
    onChooseLocal: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(viewModel) {
        viewModel.nav.collect { nav ->
            when (nav) {
                CloudNav.ChooseLocal -> onChooseLocal()
                CloudNav.CancelToModeChoice -> onDismiss()
                is CloudNav.Finished -> onFinished(nav.signingUserId)
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        when (state.step) {
            CloudStep.ModeChoice -> ModeChoiceScreen(
                onLocal = { viewModel.onEvent(CloudEvent.ChooseLocal) },
                onCloud = { viewModel.onEvent(CloudEvent.ChooseCloud) },
            )

            CloudStep.SignIn, CloudStep.Detecting ->
                CloudSignInScreen(
                    state = state.copy(loading = state.loading || state.step == CloudStep.Detecting),
                    onEvent = viewModel::onEvent,
                )

            CloudStep.NoProfile -> CloudStatusScreen(
                title = "No store assigned",
                body = "No store assigned to this account. Ask your administrator.",
                containerTag = "cloudNoProfile",
                localEscape = true,
                onLocal = { viewModel.onEvent(CloudEvent.ChooseLocal) },
            )

            CloudStep.InventorBlocked -> CloudStatusScreen(
                title = "Admin sign-in required",
                body = "Ask a store admin to sign in on this tablet first.",
                containerTag = "cloudInventorBlocked",
                localEscape = true,
                onLocal = { viewModel.onEvent(CloudEvent.ChooseLocal) },
            )

            CloudStep.MaintenanceBlocked -> CloudStatusScreen(
                title = "Shoppi is under maintenance",
                body = "Cloud sign-in is unavailable right now. You can keep working on this tablet.",
                containerTag = "cloudMaintenanceBlocked",
                localEscape = true,
                onLocal = { viewModel.onEvent(CloudEvent.ChooseLocal) },
            )

            CloudStep.BlockedChoice -> CloudStatusScreen(
                title = "Keep this tablet's store",
                body = state.message.orEmpty(),
                containerTag = "cloudBlockedChoice",
                localEscape = true,
                onLocal = { viewModel.onEvent(CloudEvent.ChooseLocal) },
            )

            CloudStep.ReplaceConfirm -> ReplaceConfirmScreen(onEvent = viewModel::onEvent)

            CloudStep.DataFound -> DataFoundScreen(state = state, onEvent = viewModel::onEvent)

            CloudStep.UnlockSetup -> UnlockSetupScreen(state = state, onEvent = viewModel::onEvent)

            CloudStep.Downloading -> DownloadingScreen(state = state)

            CloudStep.Importing -> CenteredProgress("Importing your store…", "cloudImportProgress")

            CloudStep.Done -> CloudStatusScreen(
                title = "Store downloaded",
                body = "Sign in with your new local password.",
                containerTag = "cloudDone",
                localEscape = false,
                onLocal = {},
            )

            CloudStep.Relinked -> CloudStatusScreen(
                title = "Store reconnected",
                body = "Your cloud account is linked again. Sign in with your local password.",
                containerTag = "cloudRelinked",
                localEscape = false,
                onLocal = {},
            )

            CloudStep.Failed -> CloudStatusScreen(
                title = "Could not download the store",
                body = state.message.orEmpty(),
                containerTag = "cloudFailed",
                primaryText = if (state.canRetry) "Try again" else null,
                onPrimary = { viewModel.onEvent(CloudEvent.Retry) },
                localEscape = true,
                onLocal = { viewModel.onEvent(CloudEvent.ChooseLocal) },
            )

            CloudStep.Offline -> CloudStatusScreen(
                title = "No connection",
                body = "Your store could not be reached. Check your connection and try again.",
                containerTag = "cloudOfflineMessage",
                primaryText = "Try again",
                onPrimary = { viewModel.onEvent(CloudEvent.Retry) },
                localEscape = true,
                onLocal = { viewModel.onEvent(CloudEvent.ChooseLocal) },
            )
        }
    }
}

/** Detection result before any local write (spec §6.4). */
@Composable
private fun DataFoundScreen(state: CloudUiState, onEvent: (CloudEvent) -> Unit) {
    CenteredCard {
        Text(
            text = "Data found on the cloud",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.testTag("dataFoundTitle").shoppiHeading(),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = state.companyName,
            style = MaterialTheme.typography.titleMedium,
        )
        state.counts?.let { counts ->
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = countsText(counts),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("dataFoundCounts"),
            )
        }
        if (state.suspended) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "This store is suspended or archived on Shoppi Cloud. Your copy can be " +
                    "downloaded and keeps working offline on this tablet; new edits stay on " +
                    "the tablet and uploads are paused until the store is active again.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        ShoppiButton(
            text = "Download to this tablet",
            onClick = { onEvent(CloudEvent.ConfirmDownload) },
            modifier = Modifier.fillMaxWidth().testTag("downloadButton"),
        )
        Spacer(modifier = Modifier.height(8.dp))
        ShoppiOutlinedButton(
            text = "Cancel",
            onClick = { onEvent(CloudEvent.CancelToModeChoice) },
            modifier = Modifier.fillMaxWidth().testTag("dataFoundCancelButton"),
        )
    }
}

/** SETTINGS_REPLACE only: explicit consent before any local replacement. */
@Composable
private fun ReplaceConfirmScreen(onEvent: (CloudEvent) -> Unit) {
    CenteredCard {
        Text(
            text = "Replace this tablet's shop setup?",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.testTag("replaceConfirmTitle").shoppiHeading(),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "The current local company, users and settings on this tablet will be replaced " +
                "by the cloud store. There are no items or invoices on this tablet to lose.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("replaceConfirmBody"),
        )
        Spacer(modifier = Modifier.height(16.dp))
        ShoppiButton(
            text = "Replace and continue",
            onClick = { onEvent(CloudEvent.ConfirmReplace) },
            modifier = Modifier.fillMaxWidth().testTag("replaceConfirmButton"),
        )
        Spacer(modifier = Modifier.height(8.dp))
        ShoppiOutlinedButton(
            text = "Cancel",
            onClick = { onEvent(CloudEvent.CancelToModeChoice) },
            modifier = Modifier.fillMaxWidth().testTag("replaceCancelButton"),
        )
    }
}

/** Unlock password is chosen BEFORE download/mapping/import (spec §6.5). */
@Composable
private fun UnlockSetupScreen(state: CloudUiState, onEvent: (CloudEvent) -> Unit) {
    CenteredCard {
        Text(
            text = "Set your unlock password",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.shoppiHeading(),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "This password unlocks the store on this tablet. It never leaves your device.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(8.dp))
        ShoppiPasswordField(
            value = state.unlockPassword,
            onValueChange = { onEvent(CloudEvent.UnlockPasswordChanged(it)) },
            label = "Unlock password",
            placeholder = "At least 8 characters",
            modifier = Modifier.fillMaxWidth().testTag("unlockPasswordField"),
        )
        ShoppiPasswordField(
            value = state.unlockConfirm,
            onValueChange = { onEvent(CloudEvent.UnlockConfirmChanged(it)) },
            label = "Confirm password",
            placeholder = "Confirm password",
            modifier = Modifier.fillMaxWidth().testTag("unlockConfirmField"),
        )
        state.error?.let { error ->
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("unlockError").shoppiPoliteLiveRegion(),
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        ShoppiButton(
            text = "Download and import",
            onClick = { onEvent(CloudEvent.SubmitUnlockAndImport) },
            modifier = Modifier.fillMaxWidth().testTag("unlockSubmitButton"),
        )
    }
}

@Composable
internal fun DownloadingScreen(state: CloudUiState) {
    val progress = state.progress
    val total = progress?.total
    CenteredCard {
        Text(
            text = "Downloading your store",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.shoppiHeading(),
        )
        Spacer(modifier = Modifier.height(12.dp))
        val message = if (progress != null && total != null) {
            "${progress.entityKind}: ${progress.downloaded} / $total"
        } else {
            "Preparing your store…"
        }
        val progressModifier = Modifier.fillMaxWidth().testTag("cloudDownloadProgress")
        if (progress != null && total != null && total > 0) {
            ShoppiLinearProgress(
                progress = { (progress.downloaded.toFloat() / total).coerceIn(0f, 1f) },
                modifier = progressModifier,
                message = message,
            )
        } else {
            ShoppiLoadingState(modifier = progressModifier, message = message)
        }
    }
}

/** One shared status layout for every blocking/terminal step: no per-screen variants. */
@Composable
private fun CloudStatusScreen(
    title: String,
    body: String,
    containerTag: String,
    primaryText: String? = null,
    onPrimary: () -> Unit = {},
    localEscape: Boolean,
    onLocal: () -> Unit,
) {
    CenteredCard(modifier = Modifier.testTag(containerTag)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.shoppiHeading(),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Start,
            modifier = Modifier.shoppiPoliteLiveRegion(),
        )
        Spacer(modifier = Modifier.height(16.dp))
        if (primaryText != null) {
            ShoppiButton(
                text = primaryText,
                onClick = onPrimary,
                modifier = Modifier.fillMaxWidth().testTag("cloudRetryButton"),
            )
        }
        if (localEscape) {
            Spacer(modifier = Modifier.height(8.dp))
            ShoppiOutlinedButton(
                text = "Continue on this tablet",
                onClick = onLocal,
                modifier = Modifier.fillMaxWidth().testTag("localEscapeButton"),
            )
        }
    }
}

@Composable
private fun CenteredProgress(text: String, tag: String) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        ShoppiLoadingState(modifier = Modifier.testTag(tag), message = text)
    }
}

@Composable
private fun CenteredCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScopeOfCard.() -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxSize().imePadding().padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        ShoppiCard(modifier = modifier.widthIn(max = 480.dp).fillMaxWidth()) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    }
}

// Alias keeps the private card content scope readable without exposing a DS type.
private typealias ColumnScopeOfCard = androidx.compose.foundation.layout.ColumnScope

internal fun countsText(counts: CloudCounts): String = listOf(
    Triple(counts.items, "item", "items"),
    Triple(counts.parties, "party", "parties"),
    Triple(counts.invoices, "invoice", "invoices"),
    Triple(counts.vouchers, "voucher", "vouchers"),
    Triple(counts.purchaseOrders, "purchase order", "purchase orders"),
    Triple(counts.movements, "movement", "movements"),
).joinToString(" · ") { (count, singular, plural) ->
    "$count ${if (count == 1) singular else plural}"
}
