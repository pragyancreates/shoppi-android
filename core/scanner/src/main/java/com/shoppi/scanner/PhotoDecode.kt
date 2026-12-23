package com.shoppi.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.shoppi.model.search.MAX_SERIAL_LENGTH
import com.shoppi.model.search.normalizeSerial
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.Locale

/** Web-verbatim scanner copy. Parity: SerialPhotoUpload.tsx / scan.ts / useSerialScanSession.ts / ScanDeviceCamera.tsx (Shoppi v-1.01). */
object ScannerCopy {
    val overflow = "More serials were captured than this line allows. Increase the quantity or remove a serial before saving."
    val duplicate = "That serial number is already captured."
    val modelLength = "Model numbers must be 1-$MAX_SERIAL_LENGTH characters."
    val barcodeLength = "A barcode must be 1-$MAX_SERIAL_LENGTH characters."
    val capReached = "All serial numbers for this line are captured."
    val photoMime = "Use a JPEG, PNG, or WebP photo."
    val photoSize = "The photo must be 10 MB or smaller."
    val photoNoBarcode = "Could not read a barcode in this photo. Enter the serial manually below."
    val photoTooLong = "The decoded value is empty or longer than $MAX_SERIAL_LENGTH characters. Enter the serial manually below."
    val noQuantity = "Enter the quantity for this line before capturing serials."
}

private val ALLOWED_PHOTO_MIME_TYPES = setOf("image/jpeg", "image/png", "image/webp")
private const val MAX_PHOTO_SIZE_BYTES = 10L * 1024 * 1024
private const val MAX_PHOTO_LONG_EDGE_PX = 1600

/**
 * Pure web photo guards (SerialPhotoUpload.tsx:45-52): MIME allowlist
 * first, then the 10 MB cap. A null [sizeBytes] skips the size check
 * (resolver could not report a size); a null [mimeType] fails MIME.
 * Returns the user-facing copy, or null when the photo may proceed.
 */
fun photoGuardError(mimeType: String?, sizeBytes: Long?): String? {
    val mime = mimeType?.trim()?.lowercase(Locale.ROOT)
    if (mime == null || mime !in ALLOWED_PHOTO_MIME_TYPES) return ScannerCopy.photoMime
    if (sizeBytes != null && sizeBytes > MAX_PHOTO_SIZE_BYTES) return ScannerCopy.photoSize
    return null
}

sealed interface PhotoDecodeOutcome {
    data class Decoded(val text: String) : PhotoDecodeOutcome
    data class Rejected(val message: String) : PhotoDecodeOutcome
    data object NoBarcode : PhotoDecodeOutcome
}

/**
 * Guard a picked photo (MIME via resolver, size from actual bytes),
 * decode it downsampled with EXIF orientation applied, and return the
 * first detected value that is non-blank after [normalizeSerial].
 * Undecodable photos and empty-after-normalize results are [NoBarcode].
 */
suspend fun decodePhoto(
    uri: Uri,
    context: Context,
    detector: BarcodeDetector,
): PhotoDecodeOutcome = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val mimeType = try {
        resolver.getType(uri)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    photoGuardError(mimeType, null)?.let { copy ->
        return@withContext PhotoDecodeOutcome.Rejected(copy)
    }

    decodePhoto(context.cacheDir, detector) { resolver.openInputStream(uri) }
}

internal suspend fun decodePhoto(
    directory: File,
    detector: BarcodeDetector,
    open: () -> InputStream?,
): PhotoDecodeOutcome {
    return try {
        val file = File.createTempFile("scan-", ".tmp", directory)
        val bitmap = try {
            val input = open() ?: return PhotoDecodeOutcome.NoBarcode
            input.use {
                file.outputStream().use { out ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var remaining = MAX_PHOTO_SIZE_BYTES.toInt()
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer, 0, minOf(buffer.size, remaining + 1))
                        if (count < 0) break
                        if (count > remaining) return PhotoDecodeOutcome.Rejected(ScannerCopy.photoSize)
                        out.write(buffer, 0, count)
                        remaining -= count
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            preparePhotoBitmap { file.inputStream() } ?: return PhotoDecodeOutcome.NoBarcode
        } finally {
            file.delete()
        }
        detectAndRecycle(bitmap, detector)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        PhotoDecodeOutcome.NoBarcode
    }
}

private suspend fun detectAndRecycle(bitmap: Bitmap, detector: BarcodeDetector): PhotoDecodeOutcome =
    try {
        currentCoroutineContext().ensureActive()
        val text = detector.detectBitmap(bitmap)
            .firstNotNullOfOrNull { normalizeSerial(it).ifEmpty { null } }
        if (text == null) PhotoDecodeOutcome.NoBarcode else PhotoDecodeOutcome.Decoded(text)
    } finally {
        bitmap.recycle()
    }

/**
 * Decode [openStream] with bounds first, downsampled to a long edge of
 * at most [MAX_PHOTO_LONG_EDGE_PX], EXIF orientation applied. Returns
 * null for undecodable input. Internal so instrumented tests can pin
 * the orientation path directly; [decodePhoto] uses it unchanged.
 */
internal fun preparePhotoBitmap(openStream: () -> InputStream?): Bitmap? {
    val decoded = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openStream()?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        val longEdge = maxOf(bounds.outWidth, bounds.outHeight)
        while (longEdge / sampleSize > MAX_PHOTO_LONG_EDGE_PX) sampleSize *= 2

        val options = BitmapFactory.Options().also { it.inSampleSize = sampleSize }
        openStream()?.use { BitmapFactory.decodeStream(it, null, options) }
    } catch (_: java.io.IOException) {
        null
    } ?: return null

    val orientation = try {
        openStream()?.use { stream ->
            ExifInterface(stream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } ?: ExifInterface.ORIENTATION_NORMAL
    } catch (_: java.io.IOException) {
        ExifInterface.ORIENTATION_NORMAL
    } catch (e: Exception) {
        decoded.recycle()
        throw e
    }

    return applyOrientation(decoded, orientation)
}

private fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.postRotate(90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.postRotate(270f)
            matrix.postScale(-1f, 1f)
        }
        else -> return bitmap
    }
    val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    if (rotated !== bitmap) bitmap.recycle()
    return rotated
}
