package com.shoppi.designsystem.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * D9 pins for the shared document preview. The zoom arithmetic lives in pure
 * top-level functions so it is testable on the JVM without a Compose host;
 * the composable itself is wired/pinned in :app (D9RolloutWiringTest +
 * DocumentPreviewLayoutTest).
 */
class DocumentPreviewTest {

    @Test
    fun zoom_isClampedToFitWidthRange() {
        assertThat(clampDocumentZoom(0.25f)).isEqualTo(ShoppiDocumentZoom.MIN_ZOOM)
        assertThat(clampDocumentZoom(0.99f)).isEqualTo(ShoppiDocumentZoom.MIN_ZOOM)
        assertThat(clampDocumentZoom(1f)).isEqualTo(1f)
        assertThat(clampDocumentZoom(2.5f)).isEqualTo(2.5f)
        assertThat(clampDocumentZoom(4f)).isEqualTo(ShoppiDocumentZoom.MAX_ZOOM)
        assertThat(clampDocumentZoom(9f)).isEqualTo(ShoppiDocumentZoom.MAX_ZOOM)
        assertThat(clampDocumentZoom(-1f)).isEqualTo(ShoppiDocumentZoom.MIN_ZOOM)
    }

    @Test
    fun reset_returnsToFitWidth() {
        assertThat(resetDocumentZoom()).isEqualTo(1f)
        assertThat(clampDocumentZoom(resetDocumentZoom())).isEqualTo(ShoppiDocumentZoom.MIN_ZOOM)
    }

    @Test
    fun fitScale_fillsPhoneWidthWithoutZeroOrInfinity() {
        val fit = documentFitScale(phoneWidth, a4Width)
        assertThat(abs(fit - 328f / 595.28f)).isLessThan(0.001f)
        assertThat(documentFitScale(a4Width, a4Width)).isEqualTo(1f)
        assertThat(documentFitScale(Dp.Infinity, a4Width)).isEqualTo(1f)
        assertThat(documentFitScale(0.dp, a4Width)).isEqualTo(1f)
        assertThat(documentFitScale(phoneWidth, 0.dp)).isEqualTo(1f)
    }

    @Test
    fun effectiveScale_isFitTimesClampedZoom() {
        val fit = documentFitScale(phoneWidth, a4Width)
        assertThat(documentEffectiveScale(fit, 1f)).isWithin(0.001f).of(fit)
        assertThat(documentEffectiveScale(fit, 4f)).isWithin(0.001f).of(fit * 4f)
        // A zoom below fit still cannot shrink past fit.
        assertThat(documentEffectiveScale(fit, 0.5f)).isWithin(0.001f).of(fit)
    }

    @Test
    fun textIsReadableAt328dpAfterModestZoom() {
        val fit = documentFitScale(phoneWidth, a4Width)
        val bodySp = 12f
        // At fit width a 12sp body is ~6.6sp on screen; a 2x zoom (well
        // inside the 4x clamp) makes it >= 12sp, i.e. genuinely readable.
        // The text itself is laid out at its real 12sp, fontScale respected;
        // only the layer transform changes its footprint.
        assertThat(documentReadableTextSp(bodySp, documentEffectiveScale(fit, 1f)))
            .isLessThan(12f)
        assertThat(documentReadableTextSp(bodySp, documentEffectiveScale(fit, 2f)))
            .isAtLeast(12f)
        assertThat(documentReadableTextSp(bodySp, documentEffectiveScale(fit, 4f)))
            .isAtLeast(24f)
    }

    @Test
    fun pan_isClampedToScaledContentBounds() {
        val width = Dp(200f)
        val height = Dp(400f)
        assertThat(clampDocumentPan(Offset(80f, 60f), width, height))
            .isEqualTo(Offset.Zero)
        assertThat(clampDocumentPan(Offset(-800f, -900f), width, height))
            .isEqualTo(Offset(-200f, -400f))
        assertThat(clampDocumentPan(Offset(-120f, -250f), width, height))
            .isEqualTo(Offset(-120f, -250f))
        // Non-positive/infinite content never produces a NaN or wild bound.
        assertThat(clampDocumentPan(Offset(5f, -5f), 0.dp, Dp.Infinity))
            .isEqualTo(Offset.Zero)
    }

    @Test
    fun paperAndInk_keepOriginalPrintArgbValues() {
        assertThat(DocumentPreviewPaperColor.toArgb()).isEqualTo(0xFFFFFFFF.toInt())
        assertThat(DocumentPreviewInkColor.toArgb()).isEqualTo(0xFF000000.toInt())
    }

    @Test
    fun preview_isWhitePaperTransformOnlyAndNeverCallsRenderer() {
        val src = documentPreviewSource().readText()
        // Paper is white in BOTH schemes (literal, never scheme-driven).
        assertThat(src).contains("color = DocumentPreviewPaperColor")
        assertThat(src).contains("contentColor = DocumentPreviewInkColor")
        // Fit/zoom are a UI-layer transform; gestures + explicit reset.
        assertThat(src).contains("graphicsLayer")
        assertThat(src).contains("transformable")
        assertThat(src).contains("detectTapGestures(onDoubleTap")
        assertThat(src).contains("Reset zoom")
        // No renderer / print metric is inside the preview component.
        assertThat(src).doesNotContain("PdfRenderer")
        assertThat(src).doesNotContain("writePdfTo")
        assertThat(src).doesNotContain("ptSp(5")
    }

    private fun documentPreviewSource(): File = locate("components/DocumentPreview.kt")

    private fun locate(relative: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        for (i in 0 until 8) {
            val current = dir ?: break
            val base = File(current, "core/designsystem/src/main/java/com/shoppi/designsystem")
            val candidate = File(base, relative)
            if (candidate.isFile) return candidate
            val direct = File(current, "src/main/java/com/shoppi/designsystem/$relative")
            if (direct.isFile) return direct
            dir = current.parentFile
        }
        error("Cannot locate $relative from ${System.getProperty("user.dir") ?: "."}")
    }

    private companion object {
        val phoneWidth = Dp(328f)
        val a4Width = Dp(595.28f)
    }
}
