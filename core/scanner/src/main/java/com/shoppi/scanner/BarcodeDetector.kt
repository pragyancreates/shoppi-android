package com.shoppi.scanner

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.annotation.OptIn
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val TAG = "MlKitBarcodeDetector"

/**
 * Barcode detection seam: live frames as a flow, plus a still-image path
 * for photo decode. Sheets dedupe/pause on detections; implementations
 * emit raw detector strings per analyzed frame (empty lists allowed).
 */
interface BarcodeDetector {
    val detections: Flow<List<String>>

    /** All detected strings in detector order for [bitmap]. */
    suspend fun detectBitmap(bitmap: Bitmap): List<String>

    suspend fun setTorch(enabled: Boolean) {}

    fun close() {}
}

/**
 * Production [BarcodeDetector]: bundled ML Kit barcode scanning (default
 * options, all formats — spec Dv5) over a CameraX Preview+ImageAnalysis
 * bind. Bundled variant only (`com.google.mlkit:barcode-scanning`); the
 * Play-Services (`-gms`) artifact is never declared directly.
 */
class MlKitBarcodeDetector private constructor(
    private val scanner: BarcodeScanner,
    private val executor: ExecutorService,
) : BarcodeDetector {

    // Conflated buffer: a slow collector drops stale frames, never queues.
    private val frameFlow = MutableSharedFlow<List<String>>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )
    override val detections: Flow<List<String>> = frameFlow

    private val closed = AtomicBoolean(false)

    @Volatile
    private var camera: Camera? = null

    @Volatile
    private var cameraProvider: ProcessCameraProvider? = null

    override suspend fun detectBitmap(bitmap: Bitmap): List<String> {
        val input = InputImage.fromBitmap(bitmap, 0)
        return suspendCancellableCoroutine { continuation ->
            scanner.process(input)
                .addOnSuccessListener { barcodes ->
                    if (continuation.isActive) {
                        continuation.resume(barcodes.mapNotNull { it.rawValue })
                    }
                }
                .addOnFailureListener { error ->
                    if (continuation.isActive) {
                        continuation.resumeWithException(error)
                    }
                }
        }
    }

    override suspend fun setTorch(enabled: Boolean) {
        val control = camera?.cameraControl ?: return
        // No camera bound (still-only detector) or no torch unit: no-op.
        try {
            suspendCancellableCoroutine<Unit> { continuation ->
                control.enableTorch(enabled).addListener(
                    { if (continuation.isActive) continuation.resume(Unit) },
                    executor,
                )
            }
        } catch (e: Exception) {
            // Torch toggle is best-effort; the sheet owns its UI state.
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // Unbind first so no new frames arrive after the scanner closes.
        try {
            cameraProvider?.unbindAll()
        } catch (e: Exception) {
            // Provider already released.
        }
        try {
            scanner.close()
        } catch (e: Exception) {
            // Already closed/released.
        }
        camera = null
        cameraProvider = null
        executor.shutdown()
    }

    @OptIn(markerClass = [ExperimentalGetImage::class])
    private fun analyzeFrame(imageProxy: ImageProxy) {
        try {
            val mediaImage = imageProxy.image
            if (mediaImage == null || closed.get()) {
                imageProxy.close()
                return
            }
            val input = InputImage.fromMediaImage(
                mediaImage,
                imageProxy.imageInfo.rotationDegrees,
            )
            scanner.process(input)
                .addOnSuccessListener { barcodes ->
                    if (!closed.get()) {
                        frameFlow.tryEmit(barcodes.mapNotNull { it.rawValue })
                    }
                }
                .addOnCompleteListener { imageProxy.close() }
        } catch (e: Exception) {
            // Synchronous failure (e.g. scanner closed underneath us):
            // the async completion listener never attaches, so close
            // here or STRATEGY_KEEP_ONLY_LATEST stalls on this frame.
            imageProxy.close()
        }
    }

    private fun bindCamera(
        context: Context,
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        onBindFailure: () -> Unit,
    ) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            if (closed.get()) return@addListener
            val provider = runCatching { providerFuture.get() }
                .onFailure { error -> Log.w(TAG, "Camera provider unavailable", error) }
                .getOrNull() ?: run {
                    onBindFailure()
                    return@addListener
                }
            cameraProvider = provider
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = previewView.surfaceProvider
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { useCase ->
                    useCase.setAnalyzer(executor) { imageProxy ->
                        analyzeFrame(imageProxy)
                    }
                }
            // CameraX 1.7 has no DEFAULT_CAMERA selector; back-preferred
            // bind with front fallback emulates it (front-only devices).
            camera = runCatching {
                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis,
                )
            }.recoverCatching {
                Log.w(TAG, "Back camera bind failed; falling back to front camera", it)
                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    preview,
                    analysis,
                )
            }.onFailure { error -> Log.w(TAG, "Failed to bind camera to lifecycle", error) }
                .getOrNull()
            if (camera == null) onBindFailure()
        }, ContextCompat.getMainExecutor(context))
    }

    companion object {
        /** Live detector: binds CameraX Preview+ImageAnalysis to [lifecycleOwner]. */
        fun create(
            context: Context,
            lifecycleOwner: LifecycleOwner,
            previewView: PreviewView,
            onBindFailure: () -> Unit = {},
        ): MlKitBarcodeDetector = stillDetector().also {
            it.bindCamera(context, lifecycleOwner, previewView, onBindFailure)
        }

        /** Still-only detector (photo decode / tests): no camera is bound. */
        fun createStill(context: Context): MlKitBarcodeDetector = stillDetector()

        private fun stillDetector(): MlKitBarcodeDetector = MlKitBarcodeDetector(
            scanner = BarcodeScanning.getClient(BarcodeScannerOptions.Builder().build()),
            executor = Executors.newSingleThreadExecutor(),
        )
    }
}
