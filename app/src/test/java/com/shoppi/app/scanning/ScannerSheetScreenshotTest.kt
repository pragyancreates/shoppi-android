package com.shoppi.app.scanning

import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.shoppi.designsystem.theme.ShoppiTheme
import com.shoppi.scanner.BarcodeDetector
import com.shoppi.scanner.CameraAccessProvider
import com.shoppi.scanner.CameraAccessState
import com.shoppi.scanner.SerialModelKind
import com.shoppi.scanner.SerialModelResult
import com.shoppi.scanner.SerialScanSheet
import com.shoppi.scanner.SingleShotScannerSheet
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Scanner sheet Roborazzi baselines (M17 Task 3): fake-detector
 * placeholder surface only (no live preview), phone size — the
 * existing `:app` Roborazzi harness (NATIVE graphics,
 * `captureRoboImage`, baselines under `src/test/roborazzi/`,
 * PurchaseOrderDocumentScreenshotTest precedent). The scanner
 * module has no Robolectric, so baselines live in `:app`.
 *
 * Record with `-Proborazzi.test.record=true` (quoted in
 * PowerShell); verify with `:app:verifyRoborazziDebug`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp")
class ScannerSheetScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    private class FakeBarcodeDetector : BarcodeDetector {
        // Replay 1: a code emitted before composition lands in the
        // sheet's collector as soon as it subscribes (confirm state).
        val flow = MutableSharedFlow<List<String>>(
            replay = 1,
            extraBufferCapacity = 8,
        )
        override val detections: Flow<List<String>> = flow

        override suspend fun detectBitmap(bitmap: Bitmap): List<String> = listOf("PHOTO-1")
    }

    @Test
    fun serialSheetConfirmCardPhone() {
        val fake = FakeBarcodeDetector()
        fake.flow.tryEmit(listOf("SN-DETECTED-42"))
        compose.setContent {
            ShoppiTheme(darkTheme = false) {
                SerialScanSheet(
                    lineSerials = listOf("SN-001"),
                    quantityText = "3",
                    onSerialsChange = {},
                    onUseModel = { SerialModelResult(SerialModelKind.NO_MATCH) },
                    onDismiss = {},
                    detector = fake,
                    cameraAccessProvider = CameraAccessProvider {
                        CameraAccessState.GRANTED
                    },
                )
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("scannerDetectedValue")
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/scanner-serial-confirm-phone.png")
    }

    @Test
    fun serialSheetPermissionRationalePhone() {
        val fake = FakeBarcodeDetector()
        compose.setContent {
            ShoppiTheme(darkTheme = false) {
                SerialScanSheet(
                    lineSerials = listOf("SN-001"),
                    quantityText = "3",
                    onSerialsChange = {},
                    onUseModel = { SerialModelResult(SerialModelKind.NO_MATCH) },
                    onDismiss = {},
                    detector = fake,
                    cameraAccessProvider = CameraAccessProvider {
                        CameraAccessState.NOT_REQUESTED
                    },
                )
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("scannerPermissionRationale")
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(
            "src/test/roborazzi/scanner-permission-rationale-phone.png",
        )
    }

    @Test
    fun singleShotCameraPhone() {
        val fake = FakeBarcodeDetector()
        compose.setContent {
            ShoppiTheme(darkTheme = false) {
                SingleShotScannerSheet(
                    onCode = {},
                    onDismiss = {},
                    detector = fake,
                    cameraAccessProvider = CameraAccessProvider {
                        CameraAccessState.GRANTED
                    },
                )
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("scannerPreviewPlaceholder")
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/roborazzi/scanner-single-camera-phone.png")
    }
}
