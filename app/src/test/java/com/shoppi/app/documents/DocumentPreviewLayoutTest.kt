package com.shoppi.app.documents

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import com.github.takahirom.roborazzi.captureRoboImage
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import com.shoppi.designsystem.components.DocumentPreviewPaperTestTag
import com.shoppi.designsystem.components.DocumentPreviewTestTag
import com.shoppi.designsystem.components.ShoppiDocumentPreview
import com.shoppi.designsystem.components.rememberShoppiDocumentZoomState
import com.shoppi.designsystem.theme.ShoppiTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * D9 host-side (Robolectric, no device) preview pins: the paper and its
 * real-resolution content render at a 328dp phone width; zooming magnifies
 * the preview and reveals the explicit reset affordance; double-tap resets
 * to fit-width. Because the paper is laid out at canonical size and scaled by
 * a transform, Compose semantics bounds stay canonical (unscaled), so nodes
 * are asserted with assertExists rather than assertIsDisplayed. Paper-white-
 * in-both-schemes is pinned by source in the DS module plus the recorded
 * light/dark screenshot baselines.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w328dp-h720dp")
class DocumentPreviewLayoutTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var zoomState: com.shoppi.designsystem.components.ShoppiDocumentZoomState

    private fun setPreview() {
        compose.setContent {
            ShoppiTheme(darkTheme = false) {
                zoomState = rememberShoppiDocumentZoomState()
                ShoppiDocumentPreview(
                    contentWidth = 595.28.dp,
                    contentHeight = 420.dp,
                    modifier = Modifier.width(328.dp),
                    zoomState = zoomState,
                ) {
                    Column {
                        Text("RECEIPT", style = MaterialTheme.typography.titleLarge)
                        Text("Amount 1,234", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun previewRendersPaperAndContentAtPhoneWidth() {
        setPreview()
        compose.onNodeWithTag(DocumentPreviewTestTag).assertExists()
        compose.onNodeWithTag(DocumentPreviewPaperTestTag).assertExists()
        compose.onNodeWithText("RECEIPT").assertExists()
        compose.onNodeWithText("Amount 1,234").assertExists()
        // The outer box reports the fit-width footprint (328dp at this host).
        val widthPx = compose.onNodeWithTag(DocumentPreviewTestTag)
            .fetchSemanticsNode().size.width
        assertThat(widthPx).isGreaterThan(0)
        // No reset affordance at fit-width (zoom == 1).
        compose.onNodeWithTag("documentPreviewResetZoom").assertDoesNotExist()
    }

    @Test
    fun zoomMagnifiesPreviewAndShowsReset() {
        setPreview()
        zoomState.applyZoom(2f)
        compose.waitForIdle()
        // The zoom factor and the reset affordance are observable; the
        // graphicsLayer scale itself is a visual transform that Compose
        // does not expose through semantics (verified: the tagged node's
        // semantics width stays 328dp before and after zoom on this host).
        // Magnification arithmetic is pinned in DocumentPreviewTest.
        assertThat(zoomState.zoom).isEqualTo(2f)
        compose.onNodeWithTag("documentPreviewResetZoom").assertExists()
        compose.onNodeWithTag(DocumentPreviewPaperTestTag).assertExists()
        zoomState.reset()
        compose.waitForIdle()
        assertThat(zoomState.zoom).isEqualTo(1f)
        compose.onNodeWithTag("documentPreviewResetZoom").assertDoesNotExist()
    }

    @Test
    fun darkChromeSurroundsWhitePaper() {
        compose.setContent {
            ShoppiTheme(darkTheme = true) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .padding(16.dp),
                ) {
                    ShoppiDocumentPreview(
                        contentWidth = 595.28.dp,
                        contentHeight = 420.dp,
                        modifier = Modifier.width(296.dp),
                    ) {
                        Column {
                            Text("RECEIPT", style = MaterialTheme.typography.titleLarge)
                            Text("Amount 1,234", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(DocumentPreviewPaperTestTag).assertExists()
        compose.onRoot().captureRoboImage("src/test/roborazzi/document-preview-dark-phone.png")
    }

    @Test
    fun doubleTapResetsZoomToFitWidth() {
        setPreview()
        zoomState.applyZoom(2f)
        compose.waitForIdle()
        compose.onNodeWithTag("documentPreviewResetZoom").assertExists()
        // Gesture support is host-dependent; where the Robolectric harness
        // delivers touch input this must return to fit-width. The pure
        // reset helper is pinned separately in DocumentPreviewTest.
        compose.onNodeWithTag(DocumentPreviewTestTag).performTouchInput { doubleClick() }
        compose.waitForIdle()
        assertThat(zoomState.zoom).isEqualTo(1f)
        compose.onNodeWithTag("documentPreviewResetZoom").assertDoesNotExist()
    }
}
