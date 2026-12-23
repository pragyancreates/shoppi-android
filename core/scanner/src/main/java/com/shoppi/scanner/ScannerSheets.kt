package com.shoppi.scanner

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.shoppi.designsystem.components.ShoppiAdaptiveSheet
import com.shoppi.designsystem.components.ShoppiButton
import com.shoppi.designsystem.components.ShoppiCard
import com.shoppi.designsystem.components.ShoppiIconButton
import com.shoppi.designsystem.components.ShoppiIcons
import com.shoppi.designsystem.components.ShoppiLoadingState
import com.shoppi.designsystem.components.ShoppiOutlinedButton
import com.shoppi.designsystem.components.ShoppiTextButton
import com.shoppi.designsystem.components.ShoppiTextField
import com.shoppi.designsystem.theme.ShoppiMonoTextStyle
import com.shoppi.designsystem.theme.ShoppiSpacing
import com.shoppi.model.search.MAX_SERIAL_LENGTH
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive

// Internal copy finalized with the permission chrome (spec §6): the
// no-camera sentence is spec-pinned verbatim.
private const val NoCameraCopy = "No camera is available on this device."
private const val CameraBindFailedCopy = "Could not start the camera."
private const val RationaleTitleCopy = "Camera permission needed"
private const val RationaleBodyCopy =
    "Shoppi uses the camera to scan barcode and serial labels on this device."
private const val RationaleMiniCopy =
    "Camera is off. Photo and manual entry still work."
private const val PermanentCopy =
    "Camera access is blocked for Shoppi. Allow it in system settings to scan " +
        "with the camera, or use photo and manual entry."

private enum class ScannerMode { CAMERA, PHOTO }

/**
 * Single-shot scanner sheet (catalog, invoice code-entry, PO picker):
 * Camera | Photo modes; the first non-blank code (live frame or photo
 * decode) fires [onCode] exactly once with the trimmed value and the
 * host closes the sheet. Manual typing stays in the host field.
 *
 * A non-null [detector] is a test fake: the preview area renders the
 * `scannerPreviewPlaceholder` surface and no CameraX bind happens.
 * A null [detector] binds the production ML Kit/CameraX detector.
 */
@Composable
fun SingleShotScannerSheet(
    onCode: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    detector: BarcodeDetector? = null,
    cameraAccessProvider: CameraAccessProvider? = null,
    title: String = "Scan barcode",
) {
    val context = LocalContext.current
    val defaultProvider = remember(context) { AndroidCameraAccessProvider(context) }
    val permission = rememberScannerPermission(cameraAccessProvider ?: defaultProvider)

    var mode by rememberSaveable { mutableStateOf(ScannerMode.CAMERA) }
    var handled by remember { mutableStateOf(false) }
    var photoMessage by remember { mutableStateOf<String?>(null) }

    fun emitCode(code: String) {
        val trimmed = code.trim()
        if (trimmed.isEmpty() || handled) return
        handled = true
        onCode(trimmed)
    }

    ShoppiAdaptiveSheet(
        onDismiss = onDismiss,
        modifier = modifier.testTag("scannerSheet"),
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
        ) {
            ScannerSheetHeader(title = title, onDismiss = onDismiss)
            ScannerModeSegmented(
                mode = mode,
                onModeChange = { next ->
                    mode = next
                    photoMessage = null
                },
                photoLabel = "Photo",
            )
            photoMessage?.let { message ->
                ScannerMessageText(text = message, isError = true)
            }
            when (mode) {
                ScannerMode.CAMERA -> CameraModeContent(
                    detector = detector,
                    permission = permission,
                    onDetection = { emitCode(it) },
                    detectionActive = !handled,
                    photoActionLabel = "Use a photo instead",
                    onUsePhoto = { mode = ScannerMode.PHOTO },
                )
                ScannerMode.PHOTO -> PhotoPickContent(
                    detector = detector,
                    onDecoded = { text ->
                        photoMessage = null
                        emitCode(text)
                    },
                    onErrorMessage = { photoMessage = it },
                    onStartDecode = { photoMessage = null },
                )
            }
        }
    }
}

/**
 * Serial-session scanner sheet (invoice line), porting the web
 * `SerialScanDialog` + `ScanDeviceCamera` + `SerialPhotoUpload` flow
 * minus the phone-session mode (spec Dv1): title "Scan model or
 * serial", Camera | Photo & manual modes, confirm card on detection,
 * captured chips owned by the host via [onSerialsChange].
 */
@Composable
fun SerialScanSheet(
    lineSerials: List<String>,
    quantityText: String,
    onSerialsChange: (List<String>) -> Unit,
    onUseModel: (String) -> SerialModelResult,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    detector: BarcodeDetector? = null,
    cameraAccessProvider: CameraAccessProvider? = null,
) {
    val context = LocalContext.current
    val defaultProvider = remember(context) { AndroidCameraAccessProvider(context) }
    val permission = rememberScannerPermission(cameraAccessProvider ?: defaultProvider)

    val currentOnSerialsChange by rememberUpdatedState(onSerialsChange)
    val currentOnUseModel by rememberUpdatedState(onUseModel)
    val controller = remember {
        SerialScanController(
            onSerialsChange = { currentOnSerialsChange(it) },
            onUseModel = { currentOnUseModel(it) },
        )
    }
    SideEffect { controller.sync(lineSerials, quantityText) }

    var mode by rememberSaveable { mutableStateOf(ScannerMode.CAMERA) }
    var manualText by rememberSaveable { mutableStateOf("") }

    ShoppiAdaptiveSheet(
        onDismiss = onDismiss,
        modifier = modifier.testTag("scannerSheet"),
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
        ) {
            ScannerSheetHeader(title = "Scan model or serial", onDismiss = onDismiss)
            ScannerModeSegmented(
                mode = mode,
                onModeChange = { mode = it },
                photoLabel = "Photo & manual",
            )
            controller.modelOutcomeText?.let { text ->
                ScannerMessageText(text = text, isError = false)
            }
            controller.message?.let { message ->
                ScannerMessageText(text = message, isError = true)
            }
            when (mode) {
                ScannerMode.CAMERA -> {
                    val detected = controller.detectedValue
                    when {
                        permission.state == CameraAccessState.GRANTED &&
                            controller.atCap -> ScannerCapMessage()
                        else -> CameraModeContent(
                            detector = detector,
                            permission = permission,
                            onDetection = { controller.onDetection(it) },
                            detectionActive = !controller.atCap &&
                                controller.detectedValue == null,
                            photoActionLabel = "Use photo or manual entry",
                            onUsePhoto = { mode = ScannerMode.PHOTO },
                            // The live preview stays composed under the
                            // confirm card so the production detector is
                            // not disposed/recreated on every pause.
                            pausedContent = detected?.let { value ->
                                {
                                    ScannerConfirmCard(
                                        detectedValue = value,
                                        onUseAsSerial = { controller.useAsSerial() },
                                        onUseAsModel = { controller.useAsModel() },
                                        onScanAgain = { controller.scanAgain() },
                                    )
                                }
                            },
                        )
                    }
                }
                ScannerMode.PHOTO -> {
                    if (controller.atCap) {
                        ScannerCapMessage()
                    } else {
                        SerialPhotoManualContent(
                            detector = detector,
                            manualText = manualText,
                            onManualTextChange = { manualText = it },
                            onDecoded = { text ->
                                if (text.length > MAX_SERIAL_LENGTH) {
                                    controller.showMessage(ScannerCopy.photoTooLong)
                                } else {
                                    manualText = text
                                    controller.showMessage(null)
                                }
                            },
                            onErrorMessage = { controller.showMessage(it) },
                            onStartDecode = { controller.showMessage(null) },
                            onManualAdd = {
                                if (controller.addManual(manualText)) {
                                    manualText = ""
                                }
                            },
                        )
                    }
                }
            }
            ScannerCapturedChips(
                serials = lineSerials,
                onRemove = { controller.remove(it) },
            )
        }
    }
}

private data class ScannerPermissionUi(
    val state: CameraAccessState,
    val rationaleDismissed: Boolean,
    val onContinue: () -> Unit,
    val onNotNow: () -> Unit,
)

/**
 * Permission state for a sheet: read once from the provider, then the
 * sheet owns transitions (CameraAccess KDoc). After the sheet's own
 * system request returns denied without rationale, the state promotes
 * to DENIED_PERMANENT; with rationale it stays DENIED_SOFT. On lifecycle
 * resume (e.g. returning from Settings) the provider is re-read so a
 * grant takes effect without reopening the sheet; a non-granted read
 * never undoes the sheet's own permanent-denial promotion.
 */
@Composable
private fun rememberScannerPermission(provider: CameraAccessProvider): ScannerPermissionUi {
    var state by remember(provider) { mutableStateOf(provider.currentState()) }
    var rationaleDismissed by remember(provider) { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val refreshOnResume by rememberUpdatedState {
        val fresh = provider.currentState()
        state = refreshedPermissionState(current = state, fresh = fresh)
        rationaleDismissed = refreshedRationaleDismissed(
            dismissed = rationaleDismissed,
            fresh = fresh,
        )
    }
    DisposableEffect(provider, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshOnResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        state = when {
            granted -> CameraAccessState.GRANTED
            else -> when (provider.currentState()) {
                CameraAccessState.GRANTED -> CameraAccessState.GRANTED
                CameraAccessState.DENIED_SOFT -> CameraAccessState.DENIED_SOFT
                else -> CameraAccessState.DENIED_PERMANENT
            }
        }
        rationaleDismissed = refreshedRationaleDismissed(
            dismissed = rationaleDismissed,
            fresh = state,
        )
    }
    return ScannerPermissionUi(
        state = state,
        rationaleDismissed = rationaleDismissed,
        onContinue = { launcher.launch(Manifest.permission.CAMERA) },
        onNotNow = { rationaleDismissed = true },
    )
}

@Composable
private fun ScannerSheetHeader(title: String, onDismiss: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
    ) {
        Icon(
            imageVector = ShoppiIcons.QrCodeScanner,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f),
        )
        ShoppiIconButton(
            icon = ShoppiIcons.Close,
            contentDescription = "Close",
            onClick = onDismiss,
        )
    }
}

@Composable
private fun ScannerModeSegmented(
    mode: ScannerMode,
    onModeChange: (ScannerMode) -> Unit,
    photoLabel: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
    ) {
        val cameraModifier = Modifier.weight(1f).testTag("scannerModeCamera")
            .semantics { selected = mode == ScannerMode.CAMERA }
        if (mode == ScannerMode.CAMERA) {
            ShoppiButton(
                text = "Camera",
                onClick = { onModeChange(ScannerMode.CAMERA) },
                modifier = cameraModifier,
                leadingIcon = ShoppiIcons.Camera,
            )
        } else {
            ShoppiOutlinedButton(
                text = "Camera",
                onClick = { onModeChange(ScannerMode.CAMERA) },
                modifier = cameraModifier,
                leadingIcon = ShoppiIcons.Camera,
            )
        }
        val photoModifier = Modifier.weight(1f).testTag("scannerModePhoto")
            .semantics { selected = mode == ScannerMode.PHOTO }
        if (mode == ScannerMode.PHOTO) {
            ShoppiButton(
                text = photoLabel,
                onClick = { onModeChange(ScannerMode.PHOTO) },
                modifier = photoModifier,
                leadingIcon = ShoppiIcons.PhotoLibrary,
            )
        } else {
            ShoppiOutlinedButton(
                text = photoLabel,
                onClick = { onModeChange(ScannerMode.PHOTO) },
                modifier = photoModifier,
                leadingIcon = ShoppiIcons.PhotoLibrary,
            )
        }
    }
}

@Composable
private fun ScannerMessageText(text: String, isError: Boolean) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = Modifier
            .testTag("scannerMessage")
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun ScannerCapMessage() {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("scannerCapMessage")
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(
            text = ScannerCopy.capReached,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(ShoppiSpacing.medium),
        )
    }
}

@Composable
private fun CameraModeContent(
    detector: BarcodeDetector?,
    permission: ScannerPermissionUi,
    onDetection: (String) -> Unit,
    detectionActive: Boolean,
    photoActionLabel: String,
    onUsePhoto: () -> Unit,
    pausedContent: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    when (permission.state) {
        CameraAccessState.GRANTED -> LiveCameraPreview(
            detector = detector,
            onDetection = onDetection,
            detectionActive = detectionActive,
            pausedContent = pausedContent,
            photoActionLabel = photoActionLabel,
            onUsePhoto = onUsePhoto,
        )
        CameraAccessState.UNAVAILABLE -> Box(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("scannerNoCamera")
                .padding(ShoppiSpacing.large),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = NoCameraCopy,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        CameraAccessState.NOT_REQUESTED,
        CameraAccessState.DENIED_SOFT,
        -> if (permission.rationaleDismissed) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("scannerPermissionRationale"),
                verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
            ) {
                Text(
                    text = RationaleMiniCopy,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ShoppiButton(
                    text = "Continue",
                    onClick = permission.onContinue,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("scannerPermissionContinue"),
                )
            }
        } else {
            ShoppiCard(modifier = Modifier.testTag("scannerPermissionRationale")) {
                Column(
                    modifier = Modifier.padding(ShoppiSpacing.large),
                    verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
                ) {
                    Text(
                        text = RationaleTitleCopy,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = RationaleBodyCopy,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ShoppiButton(
                        text = "Continue",
                        onClick = permission.onContinue,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("scannerPermissionContinue"),
                    )
                    ShoppiTextButton(
                        text = "Not now",
                        onClick = permission.onNotNow,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        CameraAccessState.DENIED_PERMANENT -> Column(
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
        ) {
            Text(
                text = PermanentCopy,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            ShoppiOutlinedButton(
                text = "Open settings",
                onClick = {
                    try {
                        context.startActivity(
                            Intent(
                                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            ),
                        )
                    } catch (e: Exception) {
                        // Settings unavailable (rare OEM builds): stay on sheet.
                    }
                },
                modifier = Modifier.testTag("scannerOpenSettings"),
                leadingIcon = ShoppiIcons.Settings,
            )
        }
    }
    if (permission.state != CameraAccessState.GRANTED) {
        ScannerPhotoFallbackButton(photoActionLabel, onUsePhoto)
    }
}

@Composable
private fun ScannerPhotoFallbackButton(label: String, onClick: () -> Unit) {
    ShoppiOutlinedButton(
        text = label,
        onClick = onClick,
        leadingIcon = ShoppiIcons.PhotoLibrary,
        modifier = Modifier.fillMaxWidth().testTag("scannerPhotoFallback"),
    )
}

private val ScannerPreviewHeight = 240.dp

/**
 * Live camera surface. With an injected [detector] (tests, screenshot
 * surface) this is the `scannerPreviewPlaceholder` Box and no CameraX
 * bind happens; with null it binds the production detector to a
 * PreviewView for the sheet's lifecycle owner and closes it on dispose.
 * The torch button lives only here (live-camera state).
 */
@Composable
private fun LiveCameraPreview(
    detector: BarcodeDetector?,
    onDetection: (String) -> Unit,
    detectionActive: Boolean,
    photoActionLabel: String,
    onUsePhoto: () -> Unit,
    pausedContent: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var bindFailed by remember(detector, lifecycleOwner) { mutableStateOf(false) }

    val previewView = remember(detector) {
        if (detector == null) PreviewView(context) else null
    }
    val prodDetector = remember(detector, previewView, lifecycleOwner) {
        if (detector == null && previewView != null) {
            MlKitBarcodeDetector.create(context, lifecycleOwner, previewView) { bindFailed = true }
        } else {
            null
        }
    }
    DisposableEffect(prodDetector) {
        onDispose { prodDetector?.close() }
    }
    val effectiveDetector = detector ?: prodDetector
    val torchOn = prodDetector?.torchOn ?: false

    if (effectiveDetector != null) {
        androidx.compose.runtime.SideEffect {
            effectiveDetector.setAnalysisActive(detectionActive && !bindFailed)
            if (bindFailed) prodDetector?.close()
        }
        LaunchedEffect(effectiveDetector, detectionActive) {
            if (detectionActive) {
                effectiveDetector.detections.collect { codes ->
                    codes.firstOrNull { it.isNotBlank() }?.let(onDetection)
                }
            }
        }
    }

    if (bindFailed) {
        if (pausedContent != null) return pausedContent()
        ScannerMessageText(CameraBindFailedCopy, isError = true)
        ScannerPhotoFallbackButton(photoActionLabel, onUsePhoto)
        return
    }

    Column {
        PreviewSurface(
            previewView, effectiveDetector, pausedContent != null, torchOn,
            hasTorch = detector != null || prodDetector?.torchOn != null,
        )
        pausedContent?.invoke()
    }
}

@Composable
private fun PreviewSurface(
    previewView: PreviewView?,
    effectiveDetector: BarcodeDetector?,
    paused: Boolean,
    torchOn: Boolean,
    hasTorch: Boolean,
) {
    val scope = rememberCoroutineScope()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clipToBounds()
            .height(if (paused) 0.dp else ScannerPreviewHeight)
            .requiredHeight(ScannerPreviewHeight),
    ) {
        if (previewView != null) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("scannerPreviewPlaceholder")
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Camera preview",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (effectiveDetector != null && !paused && hasTorch) {
            ShoppiIconButton(
                icon = if (torchOn) ShoppiIcons.FlashlightOn else ShoppiIcons.FlashlightOff,
                contentDescription = if (torchOn) "Turn torch off" else "Turn torch on",
                onClick = {
                    scope.launch { effectiveDetector.setTorch(!torchOn) }
                },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(ShoppiSpacing.small)
                    .testTag("scannerTorchButton"),
            )
        }
    }
}

/** Still-image detector for photo decode: injected fake wins. */
@Composable
private fun rememberStillDetector(injected: BarcodeDetector?): BarcodeDetector {
    val context = LocalContext.current
    val still = remember(injected) {
        if (injected == null) MlKitBarcodeDetector.createStill(context) else null
    }
    DisposableEffect(still) {
        onDispose { still?.close() }
    }
    return injected ?: still!!
}

/** Main-thread confined. A cancelled ML task can still finish after its successor. */
internal class PhotoSelection(private val scope: kotlinx.coroutines.CoroutineScope) {
    private var job: kotlinx.coroutines.Job? = null

    fun cancel() = job?.cancel()

    fun start(decode: suspend () -> PhotoDecodeOutcome, publish: (PhotoDecodeOutcome) -> Unit) {
        cancel()
        job = scope.launch {
            val result = decode()
            coroutineContext.ensureActive()
            publish(result)
        }
    }
}

/**
 * "Choose a photo" affordance + decode plumbing shared by both sheets.
 * [onDecoded] receives the normalized decoded text; [onErrorMessage]
 * receives the web copy for NoBarcode/Rejected outcomes.
 */
@Composable
private fun PhotoPickContent(
    detector: BarcodeDetector?,
    onDecoded: (String) -> Unit,
    onErrorMessage: (String) -> Unit,
    onStartDecode: () -> Unit,
) {
    val context = LocalContext.current
    val stillDetector = rememberStillDetector(detector)
    val scope = rememberCoroutineScope()
    var decoding by remember { mutableStateOf(false) }
    val selection = remember(stillDetector) { PhotoSelection(scope) }
    DisposableEffect(selection) {
        onDispose { selection.cancel() }
    }
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            onStartDecode()
            decoding = true
            selection.start({ decodePhoto(uri, context, stillDetector) }) { outcome ->
                decoding = false
                when (outcome) {
                    is PhotoDecodeOutcome.Decoded -> onDecoded(outcome.text)
                    PhotoDecodeOutcome.NoBarcode -> onErrorMessage(ScannerCopy.photoNoBarcode)
                    is PhotoDecodeOutcome.Rejected -> onErrorMessage(outcome.message)
                }
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
        Text(
            text = "JPEG, PNG, or WebP · up to 10 MB",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ShoppiOutlinedButton(
            text = "Choose a photo",
            onClick = {
                selection.cancel()
                decoding = false
                try {
                    picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                } catch (_: ActivityNotFoundException) {
                    onErrorMessage("No photo picker is available on this device.")
                } catch (_: SecurityException) {
                    onErrorMessage("Could not open the photo picker.")
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("scannerPhotoPick"),
            leadingIcon = ShoppiIcons.PhotoLibrary,
        )
        if (decoding) {
            ShoppiLoadingState(message = "Reading photo…", modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun SerialPhotoManualContent(
    detector: BarcodeDetector?,
    manualText: String,
    onManualTextChange: (String) -> Unit,
    onDecoded: (String) -> Unit,
    onErrorMessage: (String) -> Unit,
    onStartDecode: () -> Unit,
    onManualAdd: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium)) {
        Text(
            text = "Upload a photo of the serial label. The image is decoded " +
                "on this device and never uploaded.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PhotoPickContent(
            detector = detector,
            onDecoded = onDecoded,
            onErrorMessage = onErrorMessage,
            onStartDecode = onStartDecode,
        )
        ShoppiTextField(
            value = manualText,
            onValueChange = onManualTextChange,
            label = "Serial number",
            modifier = Modifier
                .fillMaxWidth()
                .testTag("scannerManualField"),
            placeholder = "Detected or typed serial",
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onManualAdd() }),
        )
        ShoppiButton(
            text = "Add",
            onClick = onManualAdd,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("scannerManualAdd"),
            enabled = manualText.isNotBlank(),
        )
    }
}

@Composable
private fun ScannerConfirmCard(
    detectedValue: String,
    onUseAsSerial: () -> Unit,
    onUseAsModel: () -> Unit,
    onScanAgain: () -> Unit,
) {
    ShoppiCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(ShoppiSpacing.large),
            verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.medium),
        ) {
            Text(
                text = "Detected barcode",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = detectedValue,
                style = ShoppiMonoTextStyle,
                modifier = Modifier
                    .testTag("scannerDetectedValue")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            ShoppiButton(
                text = "Use as serial",
                onClick = onUseAsSerial,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("scannerUseAsSerial"),
            )
            ShoppiOutlinedButton(
                text = "Use as model",
                onClick = onUseAsModel,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("scannerUseAsModel"),
            )
            ShoppiOutlinedButton(
                text = "Scan again",
                onClick = onScanAgain,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("scannerScanAgain"),
            )
        }
    }
}

@Composable
private fun ScannerCapturedChips(
    serials: List<String>,
    onRemove: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(ShoppiSpacing.small)) {
        Text(
            text = "Captured serials",
            style = MaterialTheme.typography.titleSmall,
        )
        if (serials.isEmpty()) {
            Text(
                text = "No serials captured yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        serials.forEach { serial ->
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ShoppiSpacing.small),
                ) {
                    Text(
                        text = serial,
                        style = ShoppiMonoTextStyle,
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = ShoppiSpacing.medium),
                    )
                    ShoppiIconButton(
                        icon = ShoppiIcons.Close,
                        contentDescription = "Remove $serial",
                        onClick = { onRemove(serial) },
                        modifier = Modifier.testTag("scannerRemoveChip-$serial"),
                    )
                }
            }
        }
    }
}
