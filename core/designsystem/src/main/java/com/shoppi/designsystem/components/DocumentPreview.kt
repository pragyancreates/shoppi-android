package com.shoppi.designsystem.components

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * D9 document-preview zoom contract.
 *
 * The zoom factor is **relative to the fit-width scale**: `1` shows the whole
 * paper inside the available width, `4` magnifies it fourfold. Pinch/pan is
 * handled by [transformable]; double-tap (and the explicit reset affordance)
 * returns to fit-width. All scale arithmetic lives in pure functions below so
 * it can be pinned by JVM unit tests without a Compose host.
 */
object ShoppiDocumentZoom {
    /** Fit-width is the smallest legal zoom; content never shrinks below it. */
    const val MIN_ZOOM = 1f
    /** Fourfold magnification is the largest legal zoom. */
    const val MAX_ZOOM = 4f
}

/** Clamps a (multiplicative) zoom into the 1..4 fit-width-relative range. */
fun clampDocumentZoom(zoom: Float): Float = zoom.coerceIn(
    ShoppiDocumentZoom.MIN_ZOOM,
    ShoppiDocumentZoom.MAX_ZOOM,
)

/** The zoom value a double-tap / reset affordance returns to. */
fun resetDocumentZoom(): Float = ShoppiDocumentZoom.MIN_ZOOM

/**
 * Scale that fits [paperWidth] into [containerWidth]. A non-positive or
 * infinite measurement yields `1` (render at natural size) so an unbounded
 * host never produces a zero/NaN layer transform.
 */
fun documentFitScale(containerWidth: Dp, paperWidth: Dp): Float {
    if (containerWidth <= 0.dp || paperWidth <= 0.dp ||
        containerWidth == Dp.Infinity || paperWidth == Dp.Infinity
    ) {
        return 1f
    }
    return (containerWidth / paperWidth).coerceAtLeast(0.01f)
}

/** The layer scale actually applied: fit-width scale times the clamped zoom. */
fun documentEffectiveScale(fitScale: Float, zoom: Float): Float =
    fitScale.coerceAtLeast(0.01f) * clampDocumentZoom(zoom)

/**
 * Effective on-screen text size (sp) after the preview transform. Used by the
 * readable-at-328dp pin: text is laid out at its real sp size (system
 * fontScale respected) and only the layer transform changes its footprint.
 */
fun documentReadableTextSp(baseFontSizeSp: Float, effectiveScale: Float): Float =
    baseFontSizeSp * effectiveScale.coerceAtLeast(0.01f)

/**
 * Keeps a pan translation inside the scaled content: both axes are clamped to
 * `[-scaledSize, 0]` so the paper can never be dragged entirely off-screen.
 * Pure helper (Task D10) so the bound is pinned by a JVM test without a host.
 */
fun clampDocumentPan(pan: Offset, scaledWidth: Dp, scaledHeight: Dp): Offset {
    val maxX = if (scaledWidth > 0.dp && scaledWidth != Dp.Infinity) {
        -scaledWidth.value
    } else {
        0f
    }
    val maxY = if (scaledHeight > 0.dp && scaledHeight != Dp.Infinity) {
        -scaledHeight.value
    } else {
        0f
    }
    return Offset(
        x = pan.x.coerceIn(maxX, 0f),
        y = pan.y.coerceIn(maxY, 0f),
    )
}

/** Canonical document metrics: 1 plan point = 1 dp / 1 sp of real text. */
data class ShoppiDocumentScale(
    val ptDp: (Float) -> Dp,
    val ptSp: (Float) -> androidx.compose.ui.unit.TextUnit,
)

/** Builds the canonical scale used by document sheets inside the preview. */
@Composable
fun rememberShoppiDocumentScale(): ShoppiDocumentScale = remember {
    ShoppiDocumentScale(
        ptDp = { value -> value.dp },
        ptSp = { value -> value.sp },
    )
}

const val DocumentPreviewResetTag = "documentPreviewResetZoom"
const val DocumentPreviewTestTag = "shoppiDocumentPreview"
const val DocumentPreviewPaperTestTag = "shoppiDocumentPreviewPaper"

// Print paper is not a scheme surface. These colors are invariant under UI theming.
internal val DocumentPreviewPaperColor = Color.White
internal val DocumentPreviewInkColor = Color.Black

/** Host-owned zoom/pan state so a test can drive zoom without gestures. */
class ShoppiDocumentZoomState internal constructor() {
    var zoom by mutableFloatStateOf(resetDocumentZoom())
        private set
    var pan by mutableStateOf(Offset.Zero)
        private set

    internal fun onTransform(zoomChange: Float, panChange: Offset) {
        zoom = clampDocumentZoom(zoom * zoomChange)
        pan += panChange
    }

    fun applyZoom(value: Float) {
        zoom = clampDocumentZoom(value)
    }

    fun reset() {
        zoom = resetDocumentZoom()
        pan = Offset.Zero
    }
}

@Composable
fun rememberShoppiDocumentZoomState(): ShoppiDocumentZoomState =
    remember { ShoppiDocumentZoomState() }

/**
 * Explicit reset affordance for a zoomed preview. Hosts with a scrolling
 * document place this in fixed chrome *outside* the scroll container so it
 * stays visible on multi-page documents (Task D10).
 */
@Composable
fun ShoppiDocumentResetButton(
    zoomState: ShoppiDocumentZoomState,
    modifier: Modifier = Modifier,
) {
    if (zoomState.zoom > ShoppiDocumentZoom.MIN_ZOOM + 0.01f) {
        ShoppiTextButton(
            text = "Reset zoom",
            onClick = { zoomState.reset() },
            modifier = modifier
                .shoppiMinTouchTarget()
                .testTag(DocumentPreviewResetTag),
        )
    }
}

/**
 * D9 zoomable/pannable paper preview shared by every document sheet.
 *
 * The paper Surface is **white in both color schemes** and its content is
 * "black ink" — neither is themed, so the on-screen preview and the printed
 * PDF keep the same paper/ink policy. Text is composed at real sp resolution
 * (the caller's [content] uses normal `sp` text); fitting the width and
 * zooming are a UI-layer transform only. No generated PDF/print metric is
 * involved: this composable never touches a renderer.
 *
 * [contentWidth] and [contentHeight] are the canonical (pre-transform) size
 * of the paper. The outer box reports the *scrolled* size so a host's
 * `verticalScroll` does not leave a blank area under a scaled-down page.
 *
 * Pinch and drag use M3's [transformable]; double-tap and an explicit reset
 * button both call [ShoppiDocumentZoomState.reset]. Gesture combination is
 * intentionally kept in one pointerInput (tap) alongside `transformable`
 * (pan/pinch) so the two do not consume each other's events.
 */
@Composable
fun ShoppiDocumentPreview(
    contentWidth: Dp,
    contentHeight: Dp,
    modifier: Modifier = Modifier,
    zoomState: ShoppiDocumentZoomState = rememberShoppiDocumentZoomState(),
    description: String = "Document preview",
    showResetChrome: Boolean = true,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier = modifier) {
        val fitScale = documentFitScale(maxWidth, contentWidth)
        val effective = documentEffectiveScale(fitScale, zoomState.zoom)
        val displayWidth = contentWidth * effective
        val displayHeight = contentHeight * effective

        val transformState = rememberTransformableState { zoomChange, panChange, _ ->
            zoomState.onTransform(zoomChange, panChange)
        }
        Box(
            modifier = Modifier
                .size(displayWidth, displayHeight)
                .clipToBounds()
                .testTag(DocumentPreviewTestTag)
                .semantics {
                    contentDescription =
                        "$description. Pinch to zoom, drag to pan, double-tap to reset."
                }
                .transformable(state = transformState)
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { zoomState.reset() })
                },
            contentAlignment = Alignment.TopStart,
        ) {
            Box(
                modifier = Modifier
                    // requiredSize ignores the host's max constraints so the
                    // paper always lays out at canonical size; the layer
                    // transform below is the only thing that scales it.
                    .requiredSize(contentWidth, contentHeight)
                    .scale(effective)
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(0f, 0f)
                        val clamped = clampDocumentPan(zoomState.pan, displayWidth, displayHeight)
                        translationX = clamped.x
                        translationY = clamped.y
                    },
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag(DocumentPreviewPaperTestTag),
                    color = DocumentPreviewPaperColor,
                    contentColor = DocumentPreviewInkColor,
                    shadowElevation = 1.dp,
                ) {
                    content()
                }
            }

            // Explicit reset affordance: honest fallback for hosts where the
            // double-tap gesture is unreliable. Scrolling hosts disable this
            // in-content copy and render it as fixed chrome instead (D10).
            if (showResetChrome) {
                ShoppiDocumentResetButton(
                    zoomState = zoomState,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                )
            }
        }
    }
}
