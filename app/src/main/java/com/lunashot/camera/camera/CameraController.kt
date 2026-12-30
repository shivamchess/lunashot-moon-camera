package com.lunashot.camera.camera

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CaptureRequest
import android.util.Log
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.lunashot.camera.imaging.BitmapConverter
import com.lunashot.camera.lunar.LivePreviewMatch
import com.lunashot.camera.lunar.LunarCraterRestorer
import com.lunashot.camera.lunar.LunarEphemeris
import com.lunashot.camera.lunar.MoonDetection
import com.lunashot.camera.lunar.MoonDetector
import com.lunashot.camera.lunar.MoonTracker
import com.lunashot.camera.lunar.PixelImage
import com.lunashot.camera.model.CameraMode
import com.lunashot.camera.model.FlashMode
import com.lunashot.camera.model.ProSettings
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hardware camera controller wrapping CameraX 1.5.3 + Camera2 interop:
 * - Unified 0.6×–100× zoom (hardware optical/digital zoom + seamless software crop beyond maxZoomRatio)
 * - Real-time Y-plane Moon detection (<10 ms) with temporal hysteresis
 * - Automatic Moon EV drop to reveal lunar maria when blown out
 * - Rapid burst capture for lucky-imaging frame stacking
 * - Pro manual ISO / Shutter Speed / WB / EV controls
 */
class CameraController(
    private val context: Context,
    private val restorerProvider: () -> LunarCraterRestorer?,
    private val onMoonUpdate: (MoonDetection, Int, Int) -> Unit,
    private val onLiveMatchUpdate: (LivePreviewMatch?) -> Unit,
    private val onHistogramUpdate: (FloatArray) -> Unit,
    private val onError: (String) -> Unit
) {
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val tracker = MoonTracker()

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var previewUseCase: Preview? = null
    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null

    private var hwMinZoom: Float = 1f
    private var hwMaxZoom: Float = 8f
    private var requestedUnifiedZoom: Float = 1f
    private var lastAppliedAutoEv: Int = 0
    private var autoAnalysisFrameCounter = 0
    private var autoMoonEnabled = true
    private var autoEvEnabled = true
    private var livePreviewEnabled = true
    private var lastLiveMatch: LivePreviewMatch? = null
    private var currentMode = CameraMode.MOON

    val currentDigitalCropFactor: Float
        get() = (requestedUnifiedZoom / hwMaxZoom).coerceAtLeast(1f)

    fun bind(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        lensFacing: Int,
        flashMode: FlashMode,
        mode: CameraMode,
        settings: ProSettings
    ) {
        currentMode = mode
        autoMoonEnabled = settings.autoMoonDetection
        autoEvEnabled = settings.autoMoonExposure
        livePreviewEnabled = settings.liveMoonPreview

        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                provider.unbindAll()

                val selector = CameraSelector.Builder()
                    .requireLensFacing(lensFacing)
                    .build()

                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setFlashMode(mapFlash(flashMode))
                    .build()

                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { useCase ->
                        useCase.setAnalyzer(analysisExecutor) { proxy ->
                            analyzeFrame(proxy)
                        }
                    }

                val bound = provider.bindToLifecycle(lifecycleOwner, selector, preview, capture, analysis)
                camera = bound
                previewUseCase = preview
                imageCapture = capture
                imageAnalysis = analysis

                val zoomState = bound.cameraInfo.zoomState.value
                hwMinZoom = zoomState?.minZoomRatio ?: 0.6f
                hwMaxZoom = (zoomState?.maxZoomRatio ?: 8f).coerceAtLeast(1f)
                setZoomRatio(requestedUnifiedZoom)
                applyTorch(flashMode == FlashMode.TORCH)
                applyProControls(mode, settings)
            } catch (t: Throwable) {
                Log.e(TAG, "Camera bind failed", t)
                onError("Camera unavailable (${t.message ?: "no sensor"}). Try Demo Moon Lab.")
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun updateSettings(mode: CameraMode, settings: ProSettings) {
        currentMode = mode
        autoMoonEnabled = settings.autoMoonDetection
        autoEvEnabled = settings.autoMoonExposure
        livePreviewEnabled = settings.liveMoonPreview
        if (!livePreviewEnabled) {
            lastLiveMatch = null
            onLiveMatchUpdate(null)
        }
        applyProControls(mode, settings)
    }

    fun setZoomRatio(unifiedZoom: Float) {
        requestedUnifiedZoom = unifiedZoom.coerceIn(0.6f, 100f)
        val cam = camera ?: return
        val hwTarget = requestedUnifiedZoom.coerceIn(hwMinZoom, hwMaxZoom)
        runCatching { cam.cameraControl.setZoomRatio(hwTarget) }
    }

    fun setFlashMode(flashMode: FlashMode) {
        imageCapture?.flashMode = mapFlash(flashMode)
        applyTorch(flashMode == FlashMode.TORCH)
    }

    private fun applyTorch(enabled: Boolean) {
        val cam = camera ?: return
        if (cam.cameraInfo.hasFlashUnit()) {
            runCatching { cam.cameraControl.enableTorch(enabled) }
        }
    }

    fun tapToFocus(previewView: PreviewView, x: Float, y: Float) {
        val cam = camera ?: return
        val point = previewView.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(4, TimeUnit.SECONDS)
            .build()
        runCatching { cam.cameraControl.startFocusAndMetering(action) }
    }

    @SuppressLint("RestrictedApi")
    private fun applyProControls(mode: CameraMode, settings: ProSettings) {
        val cam = camera ?: return
        val expRange = cam.cameraInfo.exposureState.exposureCompensationRange

        if (mode == CameraMode.PRO) {
            val evTarget = settings.evCompensation.coerceIn(expRange.lower, expRange.upper)
            runCatching { cam.cameraControl.setExposureCompensationIndex(evTarget) }
            runCatching {
                val c2 = Camera2CameraControl.from(cam.cameraControl)
                val opts = CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                    .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, settings.manualIso)
                    .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, settings.manualShutterNs)
                    .build()
                c2.setCaptureRequestOptions(opts)
            }
        } else {
            runCatching {
                val c2 = Camera2CameraControl.from(cam.cameraControl)
                val opts = CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                    .build()
                c2.setCaptureRequestOptions(opts)
            }
            if (mode == CameraMode.MOON && lastAppliedAutoEv != 0) {
                runCatching { cam.cameraControl.setExposureCompensationIndex(lastAppliedAutoEv.coerceIn(expRange.lower, expRange.upper)) }
            } else {
                val evTarget = settings.evCompensation.coerceIn(expRange.lower, expRange.upper)
                runCatching { cam.cameraControl.setExposureCompensationIndex(evTarget) }
            }
        }
    }

    private fun analyzeFrame(proxy: ImageProxy) {
        try {
            autoAnalysisFrameCounter++
            // Analyze every 2nd frame for smooth ~15 Hz moon tracking with tiny battery impact
            if (autoAnalysisFrameCounter % 2 != 0) return

            val frame = BitmapConverter.extractUprightLuma(proxy, maxDim = 220)
            // Apply software digital crop window when zoomed past hardware maxZoomRatio
            val cropFactor = currentDigitalCropFactor
            val cropped = if (cropFactor > 1.05f) cropLumaCenter(frame.luma, frame.width, frame.height, cropFactor) else frame

            val raw = if (autoMoonEnabled) {
                MoonDetector.detectFromLuma(cropped.luma, cropped.width, cropped.height, cropped.width, cropped.height)
            } else {
                MoonDetection.none("Auto detection off")
            }
            val smoothed = tracker.update(raw)
            onMoonUpdate(smoothed, cropped.width, cropped.height)

            // Lightweight live NASA crater orientation lock (throttled: on lock + every ~1.5 s)
            if (livePreviewEnabled && smoothed.detected && !smoothed.isBlownOut) {
                if (lastLiveMatch == null || autoAnalysisFrameCounter % 24 == 0) {
                    val restorer = restorerProvider()
                    if (restorer != null) {
                        val ephemeris = LunarEphemeris.compute(System.currentTimeMillis())
                        val match = restorer.matchLiveOrientationFast(
                            luma = cropped.luma,
                            width = cropped.width,
                            height = cropped.height,
                            detection = smoothed,
                            ephemerisHint = ephemeris
                        )
                        lastLiveMatch = match
                        onLiveMatchUpdate(match)
                    }
                }
            } else if (lastLiveMatch != null) {
                lastLiveMatch = null
                onLiveMatchUpdate(null)
            }

            if (autoEvEnabled && currentMode != CameraMode.PRO) {
                adjustAutoMoonExposure(smoothed)
            }

            if (currentMode == CameraMode.PRO && autoAnalysisFrameCounter % 6 == 0) {
                onHistogramUpdate(computeFastHistogram(cropped.luma))
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Analysis error: ${t.message}")
        } finally {
            proxy.close()
        }
    }

    private fun adjustAutoMoonExposure(det: MoonDetection) {
        val cam = camera ?: return
        val range = cam.cameraInfo.exposureState.exposureCompensationRange
        if (range.lower >= range.upper) return
        val desired = when {
            det.detected && det.isBlownOut -> (range.lower + ((range.upper - range.lower) * 0.15f).roundToInt()).coerceIn(range.lower, range.upper)
            det.detected -> (range.lower + ((range.upper - range.lower) * 0.30f).roundToInt()).coerceIn(range.lower, 0)
            else -> 0
        }
        if (desired != lastAppliedAutoEv) {
            lastAppliedAutoEv = desired
            runCatching { cam.cameraControl.setExposureCompensationIndex(desired) }
        }
    }

    suspend fun captureBurst(frameCount: Int): List<PixelImage> {
        val cap = imageCapture ?: throw IllegalStateException("Camera capture not ready")
        val targetCount = frameCount.coerceIn(1, 7)
        val out = ArrayList<PixelImage>(targetCount)
        val cropFactor = currentDigitalCropFactor

        repeat(targetCount) {
            val frame = captureSingle(cap)
            val finalFrame = if (cropFactor > 1.05f) {
                val cw = max(128, (frame.width / cropFactor).roundToInt())
                val ch = max(128, (frame.height / cropFactor).roundToInt())
                val x0 = (frame.width - cw) / 2
                val y0 = (frame.height - ch) / 2
                frame.crop(x0, y0, cw, ch).resizeBicubic(min(1280, frame.width), min(1706, frame.height))
            } else {
                frame
            }
            out.add(finalFrame)
        }
        return out
    }

    private suspend fun captureSingle(cap: ImageCapture): PixelImage =
        suspendCancellableCoroutine { cont ->
            cap.takePicture(
                ContextCompat.getMainExecutor(context),
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        try {
                            val px = BitmapConverter.imageProxyToPixelImage(image, maxDim = 1600)
                            if (cont.isActive) cont.resume(px)
                        } catch (t: Throwable) {
                            if (cont.isActive) cont.resumeWithException(t)
                        } finally {
                            image.close()
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        if (cont.isActive) cont.resumeWithException(exception)
                    }
                }
            )
        }

    fun release() {
        runCatching { cameraProvider?.unbindAll() }
        analysisExecutor.shutdown()
    }

    private fun mapFlash(mode: FlashMode): Int = when (mode) {
        FlashMode.OFF, FlashMode.TORCH -> ImageCapture.FLASH_MODE_OFF
        FlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
        FlashMode.ON -> ImageCapture.FLASH_MODE_ON
    }

    private fun cropLumaCenter(src: FloatArray, w: Int, h: Int, factor: Float): BitmapConverter.LumaFrame {
        val cw = max(32, (w / factor).roundToInt())
        val ch = max(32, (h / factor).roundToInt())
        val x0 = (w - cw) / 2
        val y0 = (h - ch) / 2
        val dst = FloatArray(cw * ch)
        for (y in 0 until ch) {
            System.arraycopy(src, (y0 + y) * w + x0, dst, y * cw, cw)
        }
        return BitmapConverter.LumaFrame(dst, cw, ch)
    }

    private fun computeFastHistogram(luma: FloatArray, bins: Int = 28): FloatArray {
        val counts = FloatArray(bins)
        var maxC = 1f
        val step = max(1, luma.size / 1500)
        var i = 0
        while (i < luma.size) {
            val idx = (luma[i] * (bins - 1)).toInt().coerceIn(0, bins - 1)
            counts[idx] += 1f
            if (counts[idx] > maxC) maxC = counts[idx]
            i += step
        }
        for (b in counts.indices) counts[b] /= maxC
        return counts
    }

    companion object {
        private const val TAG = "CameraController"
    }
}
