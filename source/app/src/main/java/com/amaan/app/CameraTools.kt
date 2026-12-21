package com.amaan.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Captures one photo, front or back, and hands back a JPEG that always fits the relay's budget:
 * longest edge at most 1280 px and at most 500 KB. Nothing is kept: the file lives in the cache
 * directory only until the transport has sent it, and the caller deletes it.
 *
 * Android shows its own camera-in-use indicator, and GuardService also posts a visible
 * notification at the moment of capture, which is what Android 14 requires for a camera
 * foreground service. This object never hides the fact that a photo is being taken.
 */
object CameraTools {
    const val MAX_EDGE_PX = 1280
    const val MAX_BYTES = 500 * 1024
    private const val CAPTURE_TIMEOUT_MS = 30_000L

    /** Why the last capture failed, in words the phone and the parent can both read. */
    @Volatile
    var lastError: String = ""
        private set
    private val QUALITY_STEPS = intArrayOf(80, 70, 60, 50, 40, 30)

    suspend fun capture(ctx: Context, owner: LifecycleOwner, front: Boolean): File? {
        lastError = ""
        var raw = withTimeoutOrNull(CAPTURE_TIMEOUT_MS) { captureRaw(ctx, owner, front) }
        if (raw == null) {
            if (lastError.isBlank()) lastError = "الكاميرا ماردتش خلال ${CAPTURE_TIMEOUT_MS / 1000} ثانية"
            // A second attempt: the camera provider is sometimes still releasing the previous
            // session, and a fresh bind a moment later succeeds.
            delay(900)
            raw = withTimeoutOrNull(CAPTURE_TIMEOUT_MS) { captureRaw(ctx, owner, front) }
            if (raw == null && lastError.isBlank()) lastError = "المحاولة التانية فشلت كمان"
        }
        if (raw == null) return null
        return try {
            shrink(raw)
        } catch (e: Exception) {
            lastError = "ضغط الصورة فشل: ${e.message ?: e::class.java.simpleName}"
            null
        } finally {
            raw.delete()
        }
    }

    private suspend fun captureRaw(ctx: Context, owner: LifecycleOwner, front: Boolean): File? =
        suspendCancellableCoroutine { cont ->
            val providerFuture = ProcessCameraProvider.getInstance(ctx)
            providerFuture.addListener({
                try {
                    val provider = providerFuture.get()
                    val capture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .build()
                    val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                    provider.unbindAll()
                    provider.bindToLifecycle(owner, selector, capture)
                    val file = File(ctx.cacheDir, "amaan_raw_${System.currentTimeMillis()}.jpg")
                    val options = ImageCapture.OutputFileOptions.Builder(file).build()
                    capture.takePicture(options, ContextCompat.getMainExecutor(ctx), object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                            provider.unbindAll()
                            if (cont.isActive) cont.resume(file)
                        }

                        override fun onError(exc: ImageCaptureException) {
                            provider.unbindAll()
                            file.delete()
                            lastError = "التقاط الصورة فشل (${exc.imageCaptureError}): ${exc.message ?: ""}".trim()
                            if (cont.isActive) cont.resume(null)
                        }
                    })
                } catch (e: SecurityException) {
                    // Android 14+ refuses camera access when the service started in the background.
                    lastError = "أندرويد منع الكاميرا: ${e.message ?: "التطبيق في الخلفية"}"
                    if (cont.isActive) cont.resume(null)
                } catch (e: Exception) {
                    lastError = "فتح الكاميرا فشل: ${e.message ?: e::class.java.simpleName}"
                    if (cont.isActive) cont.resume(null)
                }
            }, ContextCompat.getMainExecutor(ctx))
        }

    /**
     * Re-encodes an existing JPEG to a smaller budget. Used when the relay still refuses a photo
     * that fits our ceiling (its own byte cap is lower), so a capture is never simply lost.
     */
    fun recompress(source: File, maxEdge: Int, maxBytes: Int): File? = try {
        shrink(source, maxEdge, maxBytes)
    } catch (e: Exception) {
        null
    }

    /** Decodes, scales to the longest edge budget, then walks the quality steps until it fits. */
    private fun shrink(raw: File, maxEdge: Int = MAX_EDGE_PX, maxBytes: Int = MAX_BYTES): File? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(raw.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val longEdge = max(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (longEdge / (sample * 2) >= maxEdge) sample *= 2

        val decoded = BitmapFactory.decodeFile(raw.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null

        var scaled = scaleToBudget(decoded, maxEdge = maxEdge)
        var out = File(raw.parentFile, "amaan_${System.currentTimeMillis()}.jpg")
        for (attempt in 0..3) {
            for (quality in QUALITY_STEPS) {
                out.outputStream().use { stream -> scaled.compress(Bitmap.CompressFormat.JPEG, quality, stream) }
                if (out.length() <= maxBytes) {
                    if (scaled !== decoded) scaled.recycle()
                    decoded.recycle()
                    return out
                }
            }
            // Still too big after the lowest quality: step the resolution down and try again.
            val smaller = scaleToBudget(scaled, factor = 0.8f, maxEdge = maxEdge)
            if (smaller !== scaled) scaled.recycle()
            scaled = smaller
        }
        out.delete()
        decoded.recycle()
        return null
    }

    private fun scaleToBudget(source: Bitmap, factor: Float = 1f, maxEdge: Int = MAX_EDGE_PX): Bitmap {
        val longEdge = max(source.width, source.height).toFloat()
        val scale = (maxEdge / longEdge) * factor
        if (scale >= 1f) return source
        val width = (source.width * scale).roundToInt().coerceAtLeast(1)
        val height = (source.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, width, height, true)
    }
}
