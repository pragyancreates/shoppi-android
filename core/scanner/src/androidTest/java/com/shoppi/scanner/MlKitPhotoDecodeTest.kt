package com.shoppi.scanner

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.shoppi.model.catalog.Code128B
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * Still-photo path only (no camera bind): ML Kit bundled detection over
 * bitmaps rendered in-test from [Code128B] modules — no binary fixtures.
 * The rotated variant runs through [preparePhotoBitmap], the exact bitmap
 * preparation [decodePhoto] applies after its resolver guard (bounds,
 * downsample to <=1600px, EXIF orientation), so the 90-degree case pins
 * the orientation handling on device.
 */
@RunWith(AndroidJUnit4::class)
class MlKitPhotoDecodeTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun singleOpenEnforcesActualBytesAndCleansUpOnCancellation() = runBlocking {
        val dir = File(context.cacheDir, "stage-test").apply { mkdirs() }
        var opens = 0
        var captured: Bitmap? = null
        val detector = object : BarcodeDetector {
            override val detections = kotlinx.coroutines.flow.emptyFlow<List<String>>()
            override suspend fun detectBitmap(bitmap: Bitmap): List<String> {
                captured = bitmap
                throw kotlinx.coroutines.CancellationException("cancel")
            }
        }
        val bytes = ByteArray(10 * 1024 * 1024 + 1)
        val png = java.io.ByteArrayOutputStream()
        renderBarcode("M17TEST123").compress(Bitmap.CompressFormat.PNG, 100, png)
        png.toByteArray().copyInto(bytes)
        assertThat(decodePhoto(dir, detector) { opens++; bytes.inputStream() })
            .isEqualTo(PhotoDecodeOutcome.Rejected(ScannerCopy.photoSize))
        assertThat(opens).isEqualTo(1)
        try {
            decodePhoto(dir, detector) { opens++; bytes.inputStream(0, bytes.size - 1) }
            error("Cancellation swallowed")
        } catch (_: kotlinx.coroutines.CancellationException) {
            assertThat(captured!!.isRecycled).isTrue()
        }
        assertThat(opens).isEqualTo(2)
        assertThat(dir.listFiles()!!.size).isEqualTo(0)
    }

    @Test
    fun detectBitmap_readsRenderedCode128() = runBlocking {
        val detector = MlKitBarcodeDetector.createStill(context)
        try {
            val results = detector.detectBitmap(renderBarcode("M17TEST123"))
            assertThat(results).contains("M17TEST123")
        } finally {
            detector.close()
        }
    }

    @Test
    fun photoPreparation_appliesExifRotation90ThenDetects() = runBlocking {
        // Stored pixels are the upright barcode turned 90 degrees CCW;
        // EXIF ORIENTATION_ROTATE_90 means "rotate 90 CW to display",
        // so preparation must rotate them back to upright.
        val upright = renderBarcode("M17TEST123")
        val stored = Bitmap.createBitmap(
            upright, 0, 0, upright.width, upright.height,
            Matrix().apply { postRotate(270f) }, true,
        )
        val file = File(context.cacheDir, "m17-rotated.jpg")
        FileOutputStream(file).use { stored.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(file.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }

        val prepared = preparePhotoBitmap { file.inputStream() }
        assertThat(prepared).isNotNull()
        val bitmap = prepared!!
        // Rotated back to the upright landscape shape.
        assertThat(bitmap.width).isGreaterThan(bitmap.height)

        val detector = MlKitBarcodeDetector.createStill(context)
        try {
            assertThat(detector.detectBitmap(bitmap)).contains("M17TEST123")
        } finally {
            detector.close()
        }
    }

    private fun renderBarcode(value: String): Bitmap {
        val modules = Code128B.encode(value)
        val modulePx = 6
        val heightPx = 300
        val bitmap = Bitmap.createBitmap(modules.size * modulePx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply { color = Color.BLACK }
        modules.forEachIndexed { index, isBar ->
            if (isBar) {
                val left = index * modulePx.toFloat()
                canvas.drawRect(left, 0f, left + modulePx, heightPx.toFloat(), paint)
            }
        }
        return bitmap
    }
}
