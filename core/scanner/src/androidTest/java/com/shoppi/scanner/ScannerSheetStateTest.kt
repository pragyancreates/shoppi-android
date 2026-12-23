package com.shoppi.scanner

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.common.truth.Truth.assertThat
import com.shoppi.designsystem.theme.ShoppiTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device sheet-state pins (Task 3, brief Step 6): fake detector + fake
 * camera-access provider drive every permission state through the
 * seam — no real camera bind, no system permission dialog (the
 * NOT_REQUESTED case asserts visibility only and never taps Continue).
 */
@RunWith(AndroidJUnit4::class)
class ScannerSheetStateTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private class FakeBarcodeDetector : BarcodeDetector {
        val flow = MutableSharedFlow<List<String>>(
            replay = 0,
            extraBufferCapacity = 8,
        )
        override val detections: Flow<List<String>> = flow

        val torchCalls = mutableListOf<Boolean>()
        var analyzing = false
        override fun setAnalysisActive(active: Boolean) { analyzing = active }

        override suspend fun detectBitmap(bitmap: Bitmap): List<String> = listOf("PHOTO-1")

        override suspend fun setTorch(enabled: Boolean) {
            torchCalls += enabled
        }

        fun emit(code: String) {
            flow.tryEmit(listOf(code))
        }
    }

    private fun grantedProvider() = CameraAccessProvider { CameraAccessState.GRANTED }

    @Test
    fun deniedPermanent_showsOpenSettings_andFallbackKeepsPickerAndManualEntry() {
        val fake = FakeBarcodeDetector()
        composeRule.setContent {
            ShoppiTheme {
                SerialScanSheet(
                    lineSerials = listOf("SN-0"),
                    quantityText = "3",
                    onSerialsChange = {},
                    onUseModel = { SerialModelResult(SerialModelKind.NO_MATCH) },
                    onDismiss = {},
                    detector = fake,
                    cameraAccessProvider = CameraAccessProvider {
                        CameraAccessState.DENIED_PERMANENT
                    },
                )
            }
        }

        composeRule.onNodeWithTag("scannerOpenSettings").assertIsDisplayed()
        composeRule.onNodeWithTag("scannerPhotoFallback").performClick()
        composeRule.onNodeWithTag("scannerModePhoto").assertIsSelected()
        composeRule.onNodeWithTag("scannerPhotoPick").assertIsDisplayed()
        composeRule.onNodeWithTag("scannerManualField").assertExists()
        composeRule.onNodeWithTag("scannerPreviewPlaceholder").assertDoesNotExist()
    }

    @Test
    fun unavailable_showsNoCameraState() {
        val fake = FakeBarcodeDetector()
        composeRule.setContent {
            ShoppiTheme {
                SerialScanSheet(
                    lineSerials = emptyList(),
                    quantityText = "2",
                    onSerialsChange = {},
                    onUseModel = { SerialModelResult(SerialModelKind.NO_MATCH) },
                    onDismiss = {},
                    detector = fake,
                    cameraAccessProvider = CameraAccessProvider {
                        CameraAccessState.UNAVAILABLE
                    },
                )
            }
        }

        composeRule.onNodeWithTag("scannerNoCamera").assertIsDisplayed()
    }

    @Test
    fun notRequested_showsRationale_visibleOnly() {
        val fake = FakeBarcodeDetector()
        composeRule.setContent {
            ShoppiTheme {
                SerialScanSheet(
                    lineSerials = emptyList(),
                    quantityText = "2",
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

        composeRule.onNodeWithTag("scannerPermissionRationale").assertIsDisplayed()
        composeRule.onNodeWithTag("scannerPermissionContinue").assertIsDisplayed()
    }

    @Test
    fun grantedSerialSheet_emitCode_confirmCard_useAsSerialWritesBack() {
        val fake = FakeBarcodeDetector()
        val writes = mutableListOf<List<String>>()
        composeRule.setContent {
            ShoppiTheme {
                var held by remember { mutableStateOf(listOf("SN-0")) }
                SerialScanSheet(
                    lineSerials = held,
                    quantityText = "3",
                    onSerialsChange = { serials ->
                        writes += serials
                        held = serials
                    },
                    onUseModel = { SerialModelResult(SerialModelKind.NO_MATCH) },
                    onDismiss = {},
                    detector = fake,
                    cameraAccessProvider = grantedProvider(),
                )
            }
        }

        composeRule.onNodeWithTag("scannerPreviewPlaceholder").assertIsDisplayed()
        composeRule.runOnIdle { fake.emit("SN-42") }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("scannerUseAsSerial")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("scannerDetectedValue").assertTextContains("SN-42")
        composeRule.runOnIdle { assertThat(fake.analyzing).isFalse() }
        composeRule.mainClock.advanceTimeBy(30_000)
        composeRule.runOnIdle { fake.emit("STALE") }
        composeRule.onNodeWithTag("scannerDetectedValue").assertTextContains("SN-42")

        composeRule.onNodeWithTag("scannerUseAsSerial").performClick()

        assertThat(writes).containsExactly(listOf("SN-0", "SN-42")).inOrder()
        composeRule.runOnIdle { assertThat(fake.analyzing).isTrue() }
    }

    @Test
    fun grantedSerialSheet_torchTap_recordsFakeCall() {
        val fake = FakeBarcodeDetector()
        composeRule.setContent {
            ShoppiTheme {
                SerialScanSheet(
                    lineSerials = emptyList(),
                    quantityText = "2",
                    onSerialsChange = {},
                    onUseModel = { SerialModelResult(SerialModelKind.NO_MATCH) },
                    onDismiss = {},
                    detector = fake,
                    cameraAccessProvider = grantedProvider(),
                )
            }
        }

        composeRule.onNodeWithTag("scannerTorchButton").assertIsDisplayed()
        composeRule.onNodeWithTag("scannerTorchButton").performClick()
        composeRule.waitForIdle()

        assertThat(fake.torchCalls).containsExactly(true).inOrder()
    }

    @Test
    fun grantedSerialSheet_manualAdd_writesBackThroughDecidePath() {
        val fake = FakeBarcodeDetector()
        val writes = mutableListOf<List<String>>()
        composeRule.setContent {
            ShoppiTheme {
                var held by remember { mutableStateOf(listOf("SN-0")) }
                SerialScanSheet(
                    lineSerials = held,
                    quantityText = "3",
                    onSerialsChange = { serials ->
                        writes += serials
                        held = serials
                    },
                    onUseModel = { SerialModelResult(SerialModelKind.NO_MATCH) },
                    onDismiss = {},
                    detector = fake,
                    cameraAccessProvider = grantedProvider(),
                )
            }
        }

        composeRule.onNodeWithTag("scannerModePhoto").performClick()
        composeRule.onNodeWithTag("scannerManualField").assertIsDisplayed()
        composeRule.onNodeWithTag("scannerManualField").performTextInput("SN-77")
        composeRule.onNodeWithTag("scannerManualAdd")
            .performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertThat(writes).containsExactly(listOf("SN-0", "SN-77")).inOrder()
    }

    @Test
    fun singleShot_firstCodeWins_exactlyOnce() {
        val fake = FakeBarcodeDetector()
        val codes = mutableListOf<String>()
        composeRule.setContent {
            ShoppiTheme {
                SingleShotScannerSheet(
                    onCode = { codes += it },
                    onDismiss = {},
                    detector = fake,
                    cameraAccessProvider = grantedProvider(),
                )
            }
        }

        composeRule.onNodeWithTag("scannerPreviewPlaceholder").assertIsDisplayed()
        composeRule.runOnIdle {
            fake.emit("CODE-1")
            fake.emit("CODE-2")
        }
        composeRule.waitForIdle()

        assertThat(codes).containsExactly("CODE-1").inOrder()
    }

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private class MutableCameraAccessProvider(
        initial: CameraAccessState,
    ) : CameraAccessProvider {
        @Volatile var state: CameraAccessState = initial
        override fun currentState(): CameraAccessState = state
    }

    @Test
    fun blockedSheet_refreshesPermissionOnResume_afterGrantInSettings() {
        val fake = FakeBarcodeDetector()
        val provider = MutableCameraAccessProvider(CameraAccessState.DENIED_PERMANENT)
        var registry: LifecycleRegistry? = null
        composeRule.setContent {
            ShoppiTheme {
                val owner = remember { TestLifecycleOwner() }
                registry = owner.registry
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    SerialScanSheet(
                        lineSerials = emptyList(),
                        quantityText = "2",
                        onSerialsChange = {},
                        onUseModel = { SerialModelResult(SerialModelKind.NO_MATCH) },
                        onDismiss = {},
                        detector = fake,
                        cameraAccessProvider = provider,
                    )
                }
            }
        }

        composeRule.onNodeWithTag("scannerOpenSettings").assertIsDisplayed()

        composeRule.runOnIdle {
            provider.state = CameraAccessState.GRANTED
            registry!!.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("scannerOpenSettings").assertDoesNotExist()
        composeRule.onNodeWithTag("scannerPreviewPlaceholder").assertIsDisplayed()
    }
}
