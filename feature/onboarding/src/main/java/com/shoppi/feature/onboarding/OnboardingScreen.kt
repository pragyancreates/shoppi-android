package com.shoppi.feature.onboarding

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll

import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.shoppi.data.backup.MAX_BACKUP_DATABASE_BYTES
import com.shoppi.designsystem.components.ShoppiAlertDialog
import com.shoppi.designsystem.components.shoppiHeading
import com.shoppi.designsystem.components.ShoppiAuthScaffold
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiDropdownMenu
import com.shoppi.designsystem.components.ShoppiDropdownMenuItem
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiPasswordField
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.components.shoppiListImePadding
import com.shoppi.designsystem.theme.ShoppiMotion
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.gst.IndianStates
import com.shoppi.model.gst.ShopType
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Stateful onboarding route.
 *
 * [onFinished] receives the user id recorded by a successful finish
 * ([OnboardingUiState.finishedUserId]) so the caller can remember it
 * for biometric quick-unlock on the first login. This supersedes the
 * Task 3 () -> Unit interface per the final-review fix: the bare
 * callback dropped the finished user id, so first-login biometric
 * silently no-opped until a password login remembered it. If the id
 * is unexpectedly null at Done, [onFinished] is not invoked with a
 * bogus id.
 */
@Composable
fun OnboardingRoute(
    viewModel: OnboardingViewModel,
    onFinished: (userId: String) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    OnboardingScreen(
        state = state,
        onEvent = { event ->
            if (event == OnboardingEvent.DoneSignInPressed) {
                state.finishedUserId?.let { userId -> onFinished(userId) }
            } else {
                viewModel.onEvent(event)
            }
        },
        restoreMaxBytes = viewModel.restoreMaxBytes,
    )
}

@Composable
fun OnboardingScreen(
    state: OnboardingUiState,
    onEvent: (OnboardingEvent) -> Unit,
    restoreMaxBytes: Long = MAX_BACKUP_DATABASE_BYTES,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Specs are read in composable scope; AnimatedContent's transitionSpec
    // lambda is not composable, so hoist the ShoppiMotion tokens here.
    val stepEnterSpec = ShoppiMotion.defaultEffects<Float>()
    val stepExitSpec = ShoppiMotion.fastEffects<Float>()

    // Synchronous latch closes the click -> recomposition gap; the VM's
    // restoreBusy flag is authoritative once composition catches up.
    var restorePickLatch by remember { mutableStateOf(false) }
    LaunchedEffect(state.restoreBusy) {
        if (!state.restoreBusy) restorePickLatch = false
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                var picked: File? = null
                try {
                    picked = withContext(Dispatchers.IO) {
                        copyUriToCacheTemp(context, uri, restoreMaxBytes)
                    }
                    onEvent(OnboardingEvent.RestoreFileChosen(picked))
                } catch (e: RestoreTooLargeException) {
                    deleteTempQuietly(picked)
                    onEvent(OnboardingEvent.RestoreFileTooLarge)
                } catch (e: CancellationException) {
                    // The copy may have completed before withContext itself
                    // was cancelled; the helper's finally only covers work
                    // inside it, so remove any returned temp here too.
                    deleteTempQuietly(picked)
                    onEvent(OnboardingEvent.RestorePickCancelled)
                    throw e
                } catch (e: Exception) {
                    deleteTempQuietly(picked)
                    onEvent(OnboardingEvent.RestoreCopyFailed)
                }
            }
        } else {
            onEvent(OnboardingEvent.RestorePickCancelled)
        }
    }

    // Consume system/predictive Back only when the VM would actually step
    // back. Root steps, a finishing wizard, and showing dialogs leave it to
    // the system / the dialog's own BackHandler (which takes precedence).
    BackHandler(enabled = state.canGoBack()) {
        onEvent(OnboardingEvent.BackPressed)
    }
    if (state.step == OnboardingStep.AdminAccount) {
        // Keep the account form in the auth scaffold, not in nested scroll containers.
        ShoppiAuthScaffold(
            headerTitle = "Shoppi",
            maxContentWidth = 520.dp,
            footer = { BackContinueButtons(onEvent) },
        ) {
            OnboardingProgress(step = OnboardingStep.AdminAccount)
            AdminAccountStep(state, onEvent)
        }
        RestoreDialogs(state = state, onEvent = onEvent)
        return
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .shoppiListImePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Shoppi",
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(modifier = Modifier.height(16.dp))
            AnimatedContent(
                targetState = state.step,
                transitionSpec = {
                    // Fade-only: no default library spring size animation
                    // outside ShoppiMotion / reduced-motion gating.
                    (fadeIn(stepEnterSpec) togetherWith fadeOut(stepExitSpec)) using null
                },
                label = "onboardingProgress",
            ) { step ->
                if (step != OnboardingStep.Done) {
                    OnboardingProgress(step = step)
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
            ShoppiCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(24.dp)) {
                    AnimatedContent(
                        targetState = state.step,
                        transitionSpec = {
                            // Use only the shared fade, without a default size animation.
                            (fadeIn(stepEnterSpec) togetherWith fadeOut(stepExitSpec)) using null
                        },
                        label = "onboardingStep",
                    ) { step ->
                        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            when (step) {
                                OnboardingStep.Welcome -> WelcomeStep(
                                    state = state,
                                    onEvent = onEvent,
                                    onRestoreClicked = {
                                        if (restorePickLatch || state.restoreBusy ||
                                            state.restoreState !is OnboardingRestoreState.Idle
                                        ) return@WelcomeStep
                                        restorePickLatch = true
                                        onEvent(OnboardingEvent.RestoreBackupClicked)
                                        try {
                                            openDocumentLauncher.launch(arrayOf("application/zip", "*/*"))
                                        } catch (e: Exception) {
                                            // Terminal launch failure: do not leave the
                                            // Restore button latched/busy forever.
                                            restorePickLatch = false
                                            onEvent(OnboardingEvent.RestorePickCancelled)
                                        }
                                    },
                                )
                                OnboardingStep.StoreDetails -> StoreDetailsStep(state, onEvent)
                                OnboardingStep.AdminAccount -> Unit // Hosted above with the shared footer.
                                OnboardingStep.ProductTypes -> ProductTypesStep(state, onEvent)
                                OnboardingStep.Review -> ReviewStep(state, onEvent)
                                OnboardingStep.Done -> DoneStep(state, onEvent)
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Local setup. Your shop data stays on this device.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        RestoreDialogs(state = state, onEvent = onEvent)
    }
}

@Composable
private fun OnboardingProgress(step: OnboardingStep) {
    val steps = listOf(
        OnboardingStep.Welcome to "Welcome",
        OnboardingStep.StoreDetails to "Store details",
        OnboardingStep.AdminAccount to "Your account",
        OnboardingStep.ProductTypes to "Product types",
        OnboardingStep.Review to "Review",
    )
    val currentIndex = steps.indexOfFirst { it.first == step }.coerceAtLeast(0)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("onboardingProgress")
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            steps.forEachIndexed { index, _ ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(6.dp)
                        .background(
                            if (index <= currentIndex) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            shape = MaterialTheme.shapes.small,
                        ),
                )
            }
        }
        Text(
            text = "Step " + (currentIndex + 1) + " of " + steps.size + ": " + steps[currentIndex].second,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.shoppiHeading(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun WelcomeStep(
    state: OnboardingUiState,
    onEvent: (OnboardingEvent) -> Unit,
    onRestoreClicked: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Welcome to Shoppi",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.shoppiHeading(),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Set up your store in two minutes. You can skip any step and start billing later.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Set up happens on this device. Your shop data stays on this device.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ValueLine("Your invoice header, ready to print.")
            ValueLine("Product types for what you sell.")
            ValueLine("GSTIN is optional.")
        }
        ShoppiButton(
            text = "Get started",
            onClick = { onEvent(OnboardingEvent.ContinuePressed) },
            modifier = Modifier.fillMaxWidth().testTag("getStartedButton"),
        )
        ShoppiOutlinedButton(
            text = "Restore from backup",
            onClick = onRestoreClicked,
            enabled = state.restoreState is OnboardingRestoreState.Idle && !state.restoreBusy,
            modifier = Modifier.fillMaxWidth().testTag("onboardingRestoreButton"),
        )
        state.restoreMessage?.let { message ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("onboardingRestoreMessage")
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                ShoppiIconButton(
                    icon = ShoppiIcons.Close,
                    contentDescription = "Dismiss restore message",
                    onClick = { onEvent(OnboardingEvent.RestoreMessageDismissed) },
                )
            }
        }
    }
}

/**
 * First-run restore dialogs (M20 T6), mirroring the Settings System
 * backup dialogs: DS password field, plain confirm copy (no live
 * company exists pre-onboarding), non-cancellable working dialog.
 */
@Composable
private fun RestoreDialogs(
    state: OnboardingUiState,
    onEvent: (OnboardingEvent) -> Unit,
) {
    when (val restoreState = state.restoreState) {
        is OnboardingRestoreState.Passphrase -> {
            var passphrase by remember { mutableStateOf("") }
            ShoppiAlertDialog(
                onDismissRequest = { onEvent(OnboardingEvent.RestoreDismissed) },
                modifier = Modifier.testTag("onboardingRestorePassphraseDialog"),
                title = { Text(text = "Restore backup") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "Enter the passphrase for this backup.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ShoppiPasswordField(
                            value = passphrase,
                            onValueChange = { passphrase = it },
                            label = "Passphrase",
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("onboardingRestorePassphraseField"),
                            isError = restoreState.error != null,
                        )
                        restoreState.error?.let { error ->
                            Text(
                                text = error,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier
                                    .testTag("onboardingRestoreError")
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }
                },
                confirmButton = {
                    ShoppiButton(
                        text = "Continue",
                        onClick = {
                            onEvent(OnboardingEvent.RestorePassphraseConfirmed(passphrase))
                        },
                        modifier = Modifier
                            .testTag("onboardingRestorePassphraseConfirmButton"),
                    )
                },
                dismissButton = {
                    ShoppiTextButton(
                        text = "Cancel",
                        onClick = { onEvent(OnboardingEvent.RestoreDismissed) },
                    )
                },
            )
        }

        is OnboardingRestoreState.Confirm -> {
            ShoppiAlertDialog(
                onDismissRequest = { onEvent(OnboardingEvent.RestoreDismissed) },
                modifier = Modifier.testTag("onboardingRestoreConfirmDialog"),
                title = { Text(text = "Restore this backup?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "This will restore the backup from " +
                                restoreState.verified.companyName +
                                " (" +
                                restoreDateLabel(restoreState.verified.createdAtEpochMillis) +
                                ").",
                        )
                        restoreState.error?.let { error ->
                            Text(
                                text = error,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier
                                    .testTag("onboardingRestoreConfirmError")
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }
                },
                confirmButton = {
                    ShoppiButton(
                        text = "Restore backup",
                        onClick = { onEvent(OnboardingEvent.RestoreInstallConfirmed) },
                        modifier = Modifier.testTag("onboardingRestoreInstallButton"),
                    )
                },
                dismissButton = {
                    ShoppiTextButton(
                        text = "Cancel",
                        onClick = { onEvent(OnboardingEvent.RestoreDismissed) },
                    )
                },
            )
        }

        is OnboardingRestoreState.Working -> {
            ShoppiAlertDialog(
                onDismissRequest = {},
                modifier = Modifier.testTag("onboardingRestoreWorkingDialog"),
                title = { Text(text = "Restoring backup") },
                text = {
                    ShoppiLoadingState(message = "Restoring your backup…")
                },
                confirmButton = {},
            )
        }

        is OnboardingRestoreState.Idle -> Unit
    }
}

/** Picked file exceeded the shared backup-domain bound while streaming. */
private class RestoreTooLargeException : IOException(ONBOARDING_RESTORE_TOO_LARGE_MESSAGE)

/**
 * Stream-copy a picked Uri to a cacheDir temp on the caller thread (IO).
 * Stops at the shared backup-domain bound and deletes the partial temp on
 * failure AND cancellation via `finally`.
 */
private fun copyUriToCacheTemp(
    context: Context,
    uri: Uri,
    maxBytes: Long = MAX_BACKUP_DATABASE_BYTES,
): File {
    val dest = File(context.cacheDir, "shoppi-backup-pick-" + UUID.randomUUID() + ".zip")
    var completed = false
    try {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("No input stream for picked backup")
        input.use { stream ->
            dest.outputStream().use { out ->
                val buffer = ByteArray(8 * 1024)
                var copied = 0L
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    copied += read
                    if (copied > maxBytes) throw RestoreTooLargeException()
                    out.write(buffer, 0, read)
                }
            }
        }
        completed = true
    } finally {
        if (!completed) dest.delete()
    }
    return dest
}

/** Best-effort cleanup of a temp whose hand-off did not complete. */
private fun deleteTempQuietly(file: File?) {
    if (file == null) return
    try {
        file.delete()
    } catch (_: Exception) {
        // Best-effort; never fail the flow on temp cleanup.
    }
}

/** Backup identifying date (yyyy-MM-dd in the device zone). */
private fun restoreDateLabel(createdAtEpochMillis: Long): String =
    Instant.ofEpochMilli(createdAtEpochMillis)
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT))

@Composable
private fun ValueLine(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(
            imageVector = ShoppiIcons.Check,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun StoreDetailsStep(
    state: OnboardingUiState,
    onEvent: (OnboardingEvent) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Store details",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.shoppiHeading(),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "These appear on your invoices. You can change them later in Settings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LabeledTextField(
            label = "Store Name *",
            value = state.companyName,
            onValueChange = { onEvent(storeChangedEvent(state, name = it)) },
            modifier = Modifier.fillMaxWidth().testTag("companyNameField"),
            error = state.fieldErrors["companyName"],
            placeholder = "M/S MAHANTA ELECTRONICS & APPLIANCES",
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Next,
        )
        LabeledTextField(
            label = "GSTIN / UIN (optional)",
            value = state.gstin,
            onValueChange = { onEvent(storeChangedEvent(state, gstin = it.uppercase(Locale.ROOT))) },
            modifier = Modifier.fillMaxWidth().testTag("gstinField"),
            error = state.fieldErrors["gstin"],
            placeholder = "18ABCDE1235B1Z6",
            hint = "Leave blank if you are not registered. Blank prints no GSTIN line.",
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Next,
        )
        LabeledTextField(
            label = "Phone",
            value = state.phone,
            onValueChange = { onEvent(storeChangedEvent(state, phone = it)) },
            modifier = Modifier.fillMaxWidth().testTag("phoneField"),
            error = state.fieldErrors["phone"],
            placeholder = "+91 98765 43210",
            keyboardType = KeyboardType.Phone,
            imeAction = ImeAction.Next,
        )
        LabeledTextField(
            label = "Address line 1",
            value = state.addressLine1,
            onValueChange = { onEvent(storeChangedEvent(state, addressLine1 = it)) },
            modifier = Modifier.fillMaxWidth().testTag("addressLine1Field"),
            placeholder = "BOKO, VILL. DAKUWAPARA",
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Next,
        )
        LabeledTextField(
            label = "Address line 2",
            value = state.addressLine2,
            onValueChange = { onEvent(storeChangedEvent(state, addressLine2 = it)) },
            modifier = Modifier.fillMaxWidth().testTag("addressLine2Field"),
            placeholder = "Shop / building",
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Next,
        )
        LabeledTextField(
            label = "City / District",
            value = state.city,
            onValueChange = { onEvent(storeChangedEvent(state, city = it)) },
            modifier = Modifier.fillMaxWidth().testTag("cityField"),
            placeholder = "KAMRUP",
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Next,
        )
        LabeledTextField(
            label = "Pincode",
            value = state.pincode,
            onValueChange = {
                onEvent(storeChangedEvent(state, pincode = it.filter { c -> c.isDigit() }.take(6)))
            },
            modifier = Modifier.fillMaxWidth().testTag("pincodeField"),
            error = state.fieldErrors["pincode"],
            placeholder = "781123",
            keyboardType = KeyboardType.Number,
            imeAction = ImeAction.Next,
        )
        StateFields(state, onEvent)
        LabeledTextField(
            label = "E-mail",
            value = state.email,
            onValueChange = { onEvent(storeChangedEvent(state, email = it)) },
            modifier = Modifier.fillMaxWidth().testTag("emailField"),
            error = state.fieldErrors["email"],
            placeholder = "store@example.com",
            keyboardType = KeyboardType.Email,
            imeAction = ImeAction.Next,
        )
        LabeledTextField(
            label = "Invoice prefix",
            value = state.invoicePrefix,
            onValueChange = {
                onEvent(storeChangedEvent(state, invoicePrefix = it.uppercase(Locale.ROOT)))
            },
            modifier = Modifier.fillMaxWidth().testTag("invoicePrefixField"),
            error = state.fieldErrors["invoicePrefix"],
            placeholder = "MEA",
            hint = "1–6 letters/digits. Numbers print as PREFIX/YYYYMMDD/NNN.",
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Done,
        )
        SellerHeaderPreview(state)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShoppiTextButton(
                text = "Back",
                onClick = { onEvent(OnboardingEvent.BackPressed) },
                modifier = Modifier.testTag("backButton"),
            )
            Spacer(modifier = Modifier.weight(1f))
            ShoppiButton(
                text = "Save & continue",
                onClick = { onEvent(OnboardingEvent.ContinuePressed) },
                modifier = Modifier.testTag("continueButton"),
            )
        }
    }
}

@Composable
private fun StateFields(
    state: OnboardingUiState,
    onEvent: (OnboardingEvent) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val canonical = IndianStates.codeForState(state.state) != null
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(modifier = Modifier.fillMaxWidth()) {
            ShoppiTextField(
                value = state.state,
                onValueChange = { onEvent(storeChangedEvent(state, state = it)) },
                label = "State",
                modifier = Modifier.fillMaxWidth().testTag("stateField"),
                placeholder = "Select state",
                trailingIcon = {
                    ShoppiIconButton(
                        icon = ShoppiIcons.ExpandMore,
                        contentDescription = "Select state",
                        onClick = { expanded = true },
                        modifier = Modifier.testTag("stateDropdownButton"),
                    )
                },
            )
            ShoppiDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                IndianStates.all.forEach { option ->
                    ShoppiDropdownMenuItem(
                        text = { Text(option.name) },
                        onClick = {
                            onEvent(
                                storeChangedEvent(
                                    state,
                                    state = option.name,
                                    stateCode = option.code,
                                ),
                            )
                            expanded = false
                        },
                    )
                }
            }
        }
        LabeledTextField(
            label = "State code",
            value = state.stateCode,
            onValueChange = {
                onEvent(
                    storeChangedEvent(
                        state,
                        stateCode = it.filter { c -> c.isDigit() }.take(2),
                    ),
                )
            },
            modifier = Modifier.fillMaxWidth().testTag("stateCodeField"),
            placeholder = if (canonical) "Auto" else "18",
            hint = if (canonical) "Filled from State." else null,
            keyboardType = KeyboardType.Number,
            imeAction = ImeAction.Next,
            readOnly = canonical,
        )
    }
}

@Composable
private fun SellerHeaderPreview(state: OnboardingUiState) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().testTag("sellerPreview"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Live invoice header preview",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val storeName = state.companyName.trim()
            Text(
                text = storeName.ifBlank { "Your store name" }.uppercase(Locale.ROOT),
                style = MaterialTheme.typography.titleSmall,
                color = if (storeName.isEmpty()) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier.testTag("sellerPreviewName"),
            )
            val address = formatPreviewAddress(state)
            if (address.isNotEmpty()) {
                Text(
                    text = address,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            val gstin = state.gstin.trim().uppercase(Locale.ROOT)
            if (gstin.isNotEmpty()) {
                Text(
                    text = "GSTIN/UIN: " + gstin,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

private fun formatPreviewAddress(state: OnboardingUiState): String {
    val parts = mutableListOf<String>()
    fun push(raw: String) {
        val part = raw.trim()
        if (part.isEmpty()) return
        val needle = part.lowercase(Locale.ROOT)
        if (parts.any { it.lowercase(Locale.ROOT) == needle }) return
        parts += part
    }
    push(state.addressLine1)
    push(state.addressLine2)
    push(state.city)
    val stateName = state.state.trim()
    val pincode = state.pincode.trim()
    if (stateName.isNotEmpty() && pincode.isNotEmpty() && parts.isEmpty()) {
        parts += stateName + " - " + pincode
    } else {
        push(stateName)
        push(pincode)
    }
    return parts.joinToString(", ")
}

@Composable
private fun AdminAccountStep(
    state: OnboardingUiState,
    onEvent: (OnboardingEvent) -> Unit,
) {
    // Keep the five full-size inputs readable above the shared footer on a
    // standard tablet height; the form still scrolls at compact heights.
    Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Your account",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.shoppiHeading(),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "This is the account that logs in after onboarding.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LabeledTextField(
            label = "Display name",
            value = state.adminDisplayName,
            onValueChange = { onEvent(adminChangedEvent(state, displayName = it)) },
            modifier = Modifier.fillMaxWidth().testTag("adminDisplayNameField"),
            error = state.fieldErrors["adminDisplayName"],
            placeholder = "Your name",
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Next,
        )
        LabeledTextField(
            label = "Username",
            value = state.adminUsername,
            onValueChange = { onEvent(adminChangedEvent(state, username = it)) },
            modifier = Modifier.fillMaxWidth().testTag("adminUsernameField"),
            error = state.fieldErrors["adminUsername"],
            placeholder = "username",
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Next,
        )
        LabeledTextField(
            label = "E-mail",
            value = state.adminEmail,
            onValueChange = { onEvent(adminChangedEvent(state, email = it)) },
            modifier = Modifier.fillMaxWidth().testTag("adminEmailField"),
            error = state.fieldErrors["adminEmail"],
            placeholder = "you@example.com",
            keyboardType = KeyboardType.Email,
            imeAction = ImeAction.Next,
        )
        LabeledTextField(
            label = "Password",
            value = state.adminPassword,
            onValueChange = { onEvent(adminChangedEvent(state, password = it)) },
            modifier = Modifier.fillMaxWidth().testTag("adminPasswordField"),
            error = state.fieldErrors["adminPassword"],
            placeholder = "Password",
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Next,
            isPassword = true,
        )
        LabeledTextField(
            label = "Confirm password",
            value = state.adminPasswordConfirm,
            onValueChange = { onEvent(adminChangedEvent(state, confirmPassword = it)) },
            modifier = Modifier.fillMaxWidth().testTag("adminPasswordConfirmField"),
            error = state.fieldErrors["adminPasswordConfirm"],
            placeholder = "Confirm password",
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Done,
            isPassword = true,
        )
    }
}

@Composable
private fun ProductTypesStep(
    state: OnboardingUiState,
    onEvent: (OnboardingEvent) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "What do you sell?",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.shoppiHeading(),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "We will set up the product types you sell. You can change this later.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ShopType.entries.forEach { shopType ->
            val selected = state.shopType == shopType
            ShoppiCard(
                onClick = { onEvent(OnboardingEvent.ShopTypeSelected(shopType)) },
                selected = selected,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("shopTypeCard:" + shopType.storageValue),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = shopType.label,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = shopTypeDescription(shopType),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (selected) {
                        Icon(
                            imageVector = ShoppiIcons.Check,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
        if (state.shopType == ShopType.MIXED) {
            Text(
                text = "Your catalog will start empty. You can add product types later.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        BackContinueButtons(onEvent)
    }
}

private fun shopTypeDescription(shopType: ShopType): String = when (shopType) {
    ShopType.ELECTRONICS -> "Appliances, Mobile, Electrical"
    ShopType.GROCERY -> "Daily staples and kirana"
    ShopType.PHARMACY -> "Medicines and health"
    ShopType.STATIONERY -> "School and office supplies"
    ShopType.MIXED -> "Start with none"
}

@Composable
private fun ReviewStep(
    state: OnboardingUiState,
    onEvent: (OnboardingEvent) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Check your setup",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.shoppiHeading(),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "One last look before we finish.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.finishError != null) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.10f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.20f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("finishError")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Text(
                    text = state.finishError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
        ShoppiCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(vertical = 4.dp)) {
                val address = formatPreviewAddress(state)
                val storeValue = listOf(
                    state.companyName.trim().ifBlank { "Your store" },
                    state.gstin.trim().ifBlank { "Not registered" },
                    state.phone.trim(),
                ).filter { it.isNotEmpty() }.joinToString(" · ")
                SummaryRow("Store", storeValue)
                SummaryRow("Phone", state.phone.trim().ifBlank { "—" })
                SummaryRow("E-mail", state.email.trim().ifBlank { "—" })
                val prefix = state.invoicePrefix.ifBlank { "INV" }
                SummaryRow(
                    "Invoice header",
                    address.ifBlank { "No address" } + " · Prefix " + prefix,
                )
                SummaryRow(
                    "Admin",
                    listOf(
                        state.adminDisplayName.trim(),
                        state.adminUsername.trim(),
                        state.adminEmail.trim(),
                    ).filter { it.isNotEmpty() }.joinToString(" · ").ifBlank { "—" },
                )
                SummaryRow("Product types", state.shopType.label)
            }
        }
        val warnings = buildList {
            if (state.gstin.isBlank()) {
                add("Your invoices will print without a GSTIN line.")
            }
            if (formatPreviewAddress(state).isBlank()) {
                add("Your invoices will print only the store name.")
            }
        }
        if (warnings.isNotEmpty()) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth().testTag("reviewWarnings"),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    warnings.forEach { warning ->
                        Text(
                            text = "• " + warning,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShoppiTextButton(
                text = "Back",
                onClick = { onEvent(OnboardingEvent.BackPressed) },
                enabled = !state.loading,
                modifier = Modifier.testTag("backButton"),
            )
            Spacer(modifier = Modifier.weight(1f))
            ShoppiButton(
                text = if (state.loading) "Finishing…" else "Finish setup",
                onClick = { onEvent(OnboardingEvent.FinishPressed) },
                enabled = !state.loading,
                modifier = Modifier.testTag("finishButton"),
            )
        }
    }
}

@Composable
private fun DoneStep(
    state: OnboardingUiState,
    onEvent: (OnboardingEvent) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = ShoppiIcons.Check,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = "You are ready.",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.shoppiHeading(),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        ShoppiCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(vertical = 4.dp)) {
                SummaryRow("Store", state.companyName.trim().ifBlank { "—" })
                val address = formatPreviewAddress(state)
                val gstin = state.gstin.trim()
                val invoiceHeader = state.companyName.trim().ifBlank { "Your store" } +
                    " · " + address.ifBlank { "No address" } +
                    " · " + gstin.ifBlank { "No GSTIN" }
                SummaryRow("Invoice header", invoiceHeader)
                SummaryRow("Product types", state.shopType.label)
            }
        }
        ShoppiButton(
            text = "Sign in",
            onClick = { onEvent(OnboardingEvent.DoneSignInPressed) },
            modifier = Modifier.fillMaxWidth().testTag("doneSignInButton"),
        )
    }
}

@Composable
private fun SummaryRow(label: String, value: String) {
    Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun BackContinueButtons(onEvent: (OnboardingEvent) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ShoppiTextButton(
            text = "Back",
            onClick = { onEvent(OnboardingEvent.BackPressed) },
            modifier = Modifier.testTag("backButton"),
        )
        Spacer(modifier = Modifier.weight(1f))
        ShoppiButton(
            text = "Continue",
            onClick = { onEvent(OnboardingEvent.ContinuePressed) },
            modifier = Modifier.testTag("continueButton"),
        )
    }
}

@Composable
private fun LabeledTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    error: String? = null,
    placeholder: String = "",
    hint: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    isPassword: Boolean = false,
    readOnly: Boolean = false,
) {
    val keyboardOptions = KeyboardOptions(
        keyboardType = keyboardType,
        imeAction = imeAction,
    )
    if (isPassword) {
        ShoppiPasswordField(
            value = value,
            onValueChange = onValueChange,
            label = label,
            modifier = modifier.fillMaxWidth(),
            readOnly = readOnly,
            isError = error != null,
            supportingText = error ?: hint,
            keyboardOptions = keyboardOptions,
            placeholder = placeholder.ifEmpty { null },
        )
    } else {
        ShoppiTextField(
            value = value,
            onValueChange = onValueChange,
            label = label,
            modifier = modifier.fillMaxWidth(),
            isError = error != null,
            supportingText = error ?: hint,
            readOnly = readOnly,
            keyboardOptions = keyboardOptions,
            placeholder = placeholder.ifEmpty { null },
        )
    }
}

private fun storeChangedEvent(
    current: OnboardingUiState,
    name: String = current.companyName,
    gstin: String = current.gstin,
    phone: String = current.phone,
    email: String = current.email,
    addressLine1: String = current.addressLine1,
    addressLine2: String = current.addressLine2,
    city: String = current.city,
    state: String = current.state,
    stateCode: String = current.stateCode,
    pincode: String = current.pincode,
    invoicePrefix: String = current.invoicePrefix,
): OnboardingEvent.StoreDetailsChanged = OnboardingEvent.StoreDetailsChanged(
    name = name,
    gstin = gstin,
    phone = phone,
    email = email,
    addressLine1 = addressLine1,
    addressLine2 = addressLine2,
    city = city,
    state = state,
    stateCode = stateCode,
    pincode = pincode,
    invoicePrefix = invoicePrefix,
)

private fun adminChangedEvent(
    state: OnboardingUiState,
    displayName: String = state.adminDisplayName,
    username: String = state.adminUsername,
    email: String = state.adminEmail,
    password: String = state.adminPassword,
    confirmPassword: String = state.adminPasswordConfirm,
): OnboardingEvent.AdminAccountChanged = OnboardingEvent.AdminAccountChanged(
    displayName = displayName,
    username = username,
    email = email,
    password = password,
    confirmPassword = confirmPassword,
)
