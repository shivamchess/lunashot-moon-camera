package com.lunashot.camera.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lunashot.camera.LunaShotApp
import com.lunashot.camera.camera.CameraController
import com.lunashot.camera.imaging.BitmapConverter
import com.lunashot.camera.imaging.LunarAssetLoader
import com.lunashot.camera.imaging.MediaStoreSaver
import com.lunashot.camera.lunar.LunarEphemeris
import com.lunashot.camera.lunar.MoonDetection
import com.lunashot.camera.lunar.MoonDetector
import com.lunashot.camera.lunar.PixelImage
import com.lunashot.camera.model.AspectRatioOption
import com.lunashot.camera.model.CameraMode
import com.lunashot.camera.model.CapturedPhoto
import com.lunashot.camera.model.FlashMode
import com.lunashot.camera.model.PipelineProgress
import com.lunashot.camera.model.ProSettings
import com.lunashot.camera.model.TimerOption
import com.lunashot.camera.ui.components.CameraTopBar
import com.lunashot.camera.ui.components.GridAndHorizonOverlay
import com.lunashot.camera.ui.components.MiniHistogram
import com.lunashot.camera.ui.components.ModeCarousel
import com.lunashot.camera.ui.components.MoonLockOverlay
import com.lunashot.camera.ui.components.MoonStatusChip
import com.lunashot.camera.ui.components.ProControlsStrip
import com.lunashot.camera.ui.components.ProcessingOverlayPill
import com.lunashot.camera.ui.components.ShutterBar
import com.lunashot.camera.ui.components.SpaceZoomMinimap
import com.lunashot.camera.ui.components.TapFocusReticle
import com.lunashot.camera.ui.components.ZoomControl
import com.lunashot.camera.ui.theme.LunaColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
fun CameraScreen() {
    val context = LocalContext.current
    val app = context.applicationContext as LunaShotApp
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }

    var settings by remember { mutableStateOf(app.settingsRepository.load()) }
    var currentMode by remember { mutableStateOf(if (hasCameraPermission) CameraMode.MOON else CameraMode.LAB) }
    var flashMode by remember { mutableStateOf(FlashMode.OFF) }
    var timerOption by remember { mutableStateOf(TimerOption.OFF) }
    var aspectRatio by remember { mutableStateOf(AspectRatioOption.RATIO_3_4) }
    var zoomRatio by remember { mutableFloatStateOf(1f) }
    var lensFacing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }

    var showSettings by remember { mutableStateOf(false) }
    var reviewPhoto by remember { mutableStateOf<CapturedPhoto?>(null) }
    var latestPhoto by remember { mutableStateOf<CapturedPhoto?>(null) }
    var latestThumb by remember { mutableStateOf<ImageBitmap?>(null) }

    var moonDetection by remember { mutableStateOf(MoonDetection.none("Initializing")) }
    var analysisW by remember { mutableIntStateOf(220) }
    var analysisH by remember { mutableIntStateOf(293) }
    var histogram by remember { mutableStateOf(FloatArray(28)) }

    var progress by remember { mutableStateOf<PipelineProgress?>(null) }
    var countdownSeconds by remember { mutableIntStateOf(0) }
    var shutterFlash by remember { mutableStateOf(false) }
    var focusTapPos by remember { mutableStateOf<Offset?>(null) }
    var statusToast by remember { mutableStateOf<String?>(null) }
    var tiltDeg by remember { mutableFloatStateOf(0f) }

    // Preload recent thumbnail & ephemeris label
    val ephemeris = remember { LunarEphemeris.compute(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        val recent = withContext(Dispatchers.IO) { MediaStoreSaver.loadRecentCaptures(context) }
        latestPhoto = recent.firstOrNull()
        latestPhoto?.let { p ->
            latestThumb = withContext(Dispatchers.IO) {
                runCatching { BitmapFactory.decodeFile(p.enhancedPath)?.asImageBitmap() }.getOrNull()
            }
        }
    }

    // Horizon tilt accelerometer
    DisposableEffect(Unit) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val accel = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                val v = event?.values ?: return
                val deg = Math.toDegrees(atan2(v[0].toDouble(), v[1].toDouble())).toFloat()
                tiltDeg = deg
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (accel != null) sm.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI)
        onDispose { sm?.unregisterListener(listener) }
    }

    // Live NASA crater preview overlay state (runs fast & cool while zooming; full AI 4× runs on shutter!)
    var liveMatch by remember { mutableStateOf<com.lunashot.camera.lunar.LivePreviewMatch?>(null) }
    var liveRenderedKey by remember { mutableStateOf<String?>(null) }
    var livePreviewBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

    // Re-render lightweight 224×224 transparent crater disc only when angle/phase changes noticeably
    LaunchedEffect(liveMatch, settings.liveMoonPreview) {
        val m = liveMatch
        if (!settings.liveMoonPreview || m == null) {
            if (!settings.liveMoonPreview) {
                livePreviewBitmap = null
                liveRenderedKey = null
            }
            return@LaunchedEffect
        }
        val phaseQ = (m.phaseDeg / 3f).roundToInt() * 3
        val rotQ = (m.rotDeg / 3f).roundToInt() * 3
        val key = "${phaseQ}_${rotQ}"
        if (key == liveRenderedKey && livePreviewBitmap != null) return@LaunchedEffect
        val rendered = withContext(Dispatchers.Default) {
            val restorer = LunarAssetLoader.getRestorer(context)
            restorer.renderLivePreviewDisc(
                size = 224,
                phaseDeg = m.phaseDeg,
                rotDeg = m.rotDeg,
                libLonDeg = ephemeris.librationLonDeg,
                libLatDeg = ephemeris.librationLatDeg
            )
        }
        livePreviewBitmap = BitmapConverter.pixelImageToBitmap(rendered).asImageBitmap()
        liveRenderedKey = key
    }

    // Load Demo Moon image lazily for LAB mode & compute fast live crater preview lock
    var demoMoonPixel by remember { mutableStateOf<PixelImage?>(null) }
    var demoMoonBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(currentMode, zoomRatio, settings.liveMoonPreview) {
        if (currentMode == CameraMode.LAB) {
            if (demoMoonPixel == null) {
                val loaded = withContext(Dispatchers.IO) { LunarAssetLoader.loadDemoMoon(context) }
                demoMoonPixel = loaded
                demoMoonBitmap = BitmapConverter.pixelImageToBitmap(loaded).asImageBitmap()
            }
            val fullDemo = demoMoonPixel ?: return@LaunchedEffect
            val cropView = cropForZoom(fullDemo, zoomRatio.coerceIn(1f, 30f))
            val det = withContext(Dispatchers.Default) { MoonDetector.detect(cropView) }
            moonDetection = det
            analysisW = cropView.width
            analysisH = cropView.height
            histogram = cropView.lumaHistogram(28)
            if (settings.liveMoonPreview && det.detected) {
                if (liveMatch == null) {
                    val fast = withContext(Dispatchers.Default) {
                        val restorer = LunarAssetLoader.getRestorer(context)
                        restorer.matchLiveOrientationFast(
                            cropView.toLumaArray(),
                            cropView.width,
                            cropView.height,
                            det,
                            ephemerisHint = null
                        )
                    }
                    liveMatch = fast
                }
            } else {
                liveMatch = null
            }
        }
    }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    val cameraController = remember {
        CameraController(
            context = context,
            restorerProvider = { runCatching { LunarAssetLoader.getRestorer(context) }.getOrNull() },
            onMoonUpdate = { det, w, h ->
                if (currentMode != CameraMode.LAB) {
                    moonDetection = det
                    analysisW = w
                    analysisH = h
                }
            },
            onLiveMatchUpdate = { match ->
                if (currentMode != CameraMode.LAB) {
                    liveMatch = match
                }
            },
            onHistogramUpdate = { hist -> histogram = hist },
            onError = { msg -> statusToast = msg }
        )
    }

    DisposableEffect(Unit) {
        onDispose { cameraController.release() }
    }

    // Bind camera whenever permission/lens/mode allows
    LaunchedEffect(hasCameraPermission, lensFacing, currentMode) {
        if (hasCameraPermission && currentMode != CameraMode.LAB) {
            cameraController.bind(lifecycleOwner, previewView, lensFacing, flashMode, currentMode, settings)
        }
    }

    LaunchedEffect(settings, currentMode) {
        app.settingsRepository.save(settings)
        if (hasCameraPermission && currentMode != CameraMode.LAB) {
            cameraController.updateSettings(currentMode, settings)
        }
    }

    LaunchedEffect(zoomRatio) {
        if (hasCameraPermission && currentMode != CameraMode.LAB) {
            cameraController.setZoomRatio(zoomRatio)
        }
    }

    LaunchedEffect(flashMode) {
        if (hasCameraPermission && currentMode != CameraMode.LAB) {
            cameraController.setFlashMode(flashMode)
        }
    }

    // Auto-clear transient focus reticle & toast
    LaunchedEffect(focusTapPos) {
        if (focusTapPos != null) { delay(1800); focusTapPos = null }
    }
    LaunchedEffect(statusToast) {
        if (statusToast != null) { delay(3200); statusToast = null }
    }

    // Helper: execute lunar enhancement & save
    fun runPipelineAndSave(frames: List<PixelImage>) {
        scope.launch {
            try {
                shutterFlash = true
                delay(70)
                shutterFlash = false
                val out = withContext(Dispatchers.Default) {
                    app.moonPipeline.processCapture(
                        frames = frames,
                        settings = settings,
                        zoomRatio = zoomRatio,
                        onProgress = { p -> progress = p }
                    )
                }
                progress = PipelineProgress("Saving to Pictures/LunaShot…", 0.96f)
                val saved = withContext(Dispatchers.IO) {
                    MediaStoreSaver.saveCapture(
                        context = context,
                        enhanced = out.enhanced,
                        original = out.original,
                        saveOriginal = settings.saveOriginalCopy,
                        watermark = settings.watermarkEnabled,
                        zoomRatio = zoomRatio,
                        mode = currentMode,
                        telemetry = out.telemetry
                    )
                }
                latestPhoto = saved
                latestThumb = BitmapConverter.pixelImageToBitmap(out.enhanced).asImageBitmap()
                progress = null
                reviewPhoto = saved
            } catch (t: Throwable) {
                progress = null
                statusToast = "Capture failed: ${t.message}"
            }
        }
    }

    // Gallery photo picker -> enhance ANY existing moon photo!
    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                progress = PipelineProgress("Loading gallery photo…", 0.05f)
                val img = withContext(Dispatchers.IO) { BitmapConverter.loadFromUri(context, uri, maxDim = 1800) }
                if (img != null) {
                    runPipelineAndSave(listOf(img))
                } else {
                    progress = null
                    statusToast = "Could not open selected image"
                }
            }
        }
    }

    // Permission launcher
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (granted) currentMode = CameraMode.MOON
        else {
            currentMode = CameraMode.LAB
            statusToast = "Camera denied — opened Demo Moon Lab"
        }
    }

    fun triggerShutter() {
        if (progress != null || countdownSeconds > 0) return
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        scope.launch {
            if (timerOption.seconds > 0) {
                for (s in timerOption.seconds downTo 1) {
                    countdownSeconds = s
                    delay(1000)
                }
                countdownSeconds = 0
            }
            if (currentMode == CameraMode.LAB) {
                val base = demoMoonPixel ?: withContext(Dispatchers.IO) { LunarAssetLoader.loadDemoMoon(context) }
                val zoomedFrame = cropForZoom(base, zoomRatio.coerceIn(1f, 30f))
                runPipelineAndSave(listOf(zoomedFrame))
            } else if (hasCameraPermission) {
                val burstCount = when {
                    currentMode == CameraMode.NIGHT -> max(5, settings.burstFrameCount)
                    currentMode == CameraMode.MOON || moonDetection.detected -> settings.burstFrameCount
                    else -> 1
                }
                progress = PipelineProgress("Capturing $burstCount frame${if (burstCount > 1) "s" else ""}…", 0.04f)
                try {
                    val frames = cameraController.captureBurst(burstCount)
                    runPipelineAndSave(frames)
                } catch (t: Throwable) {
                    progress = null
                    statusToast = "Camera capture error: ${t.message}"
                }
            } else {
                permissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    // Show Review Screen if open
    val activeReview = reviewPhoto
    if (activeReview != null) {
        GalleryReviewScreen(
            photo = activeReview,
            onBack = { reviewPhoto = null },
            onImportAnother = {
                reviewPhoto = null
                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        )
        return
    }

    val isDemoLab = currentMode == CameraMode.LAB
    val activeDemoZoomBmp = remember(demoMoonPixel, zoomRatio, isDemoLab) {
        if (isDemoLab && demoMoonPixel != null) {
            BitmapConverter.pixelImageToBitmap(cropForZoom(demoMoonPixel!!, zoomRatio.coerceIn(1f, 30f))).asImageBitmap()
        } else null
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LunaColors.Black),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CameraTopBar(
            flashMode = flashMode,
            timerOption = timerOption,
            aspectRatio = aspectRatio,
            autoMoonEnabled = settings.autoMoonDetection,
            demoLabActive = isDemoLab,
            onSettingsClick = { showSettings = true },
            onFlashClick = {
                val next = (flashMode.ordinal + 1) % FlashMode.entries.size
                flashMode = FlashMode.entries[next]
            },
            onTimerClick = {
                val next = (timerOption.ordinal + 1) % TimerOption.entries.size
                timerOption = TimerOption.entries[next]
            },
            onAspectClick = {
                val next = (aspectRatio.ordinal + 1) % AspectRatioOption.entries.size
                aspectRatio = AspectRatioOption.entries[next]
            },
            onAutoMoonToggle = {
                settings = settings.copy(autoMoonDetection = !settings.autoMoonDetection)
            },
            onImportPhotoClick = {
                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        )

        // Central rounded native camera viewfinder
        val vfModifier = Modifier
            .fillMaxWidth()
            .then(
                if (aspectRatio == AspectRatioOption.FULL) Modifier.weight(1f)
                else Modifier.weight(1f).padding(vertical = 4.dp)
            )
            .clip(RoundedCornerShape(if (aspectRatio == AspectRatioOption.FULL) 0.dp else 18.dp))
            .background(Color(0xFF040507))

        Box(
            modifier = vfModifier
                .pointerInput(isDemoLab, hasCameraPermission) {
                    detectTapGestures { offset ->
                        focusTapPos = offset
                        if (hasCameraPermission && !isDemoLab) {
                            cameraController.tapToFocus(previewView, offset.x, offset.y)
                        }
                    }
                }
                .pointerInput(zoomRatio) {
                    detectTransformGestures { _, _, zoom, _ ->
                        if (zoom != 1f) {
                            zoomRatio = (zoomRatio * zoom).coerceIn(0.6f, 100f)
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            if (isDemoLab) {
                if (activeDemoZoomBmp != null) {
                    Image(
                        bitmap = activeDemoZoomBmp,
                        contentDescription = "Demo blurry moon viewfinder",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Text(
                    text = "DEMO LAB · Tap shutter to detect & restore real NASA craters",
                    color = LunaColors.MoonSilver,
                    fontSize = 10.sp,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xAA0A0C12))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            } else if (hasCameraPermission) {
                AndroidView(
                    factory = { previewView },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                // Permission prompt inside dark viewfinder
                Column(
                    modifier = Modifier.padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = "LunaShot Moon Camera",
                        color = LunaColors.TextPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Runs 100% offline with zero internet permission. Allow camera access to shoot the night sky, or try Demo Moon Lab now.",
                        color = LunaColors.TextSecondary,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center
                    )
                    Button(
                        onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                        colors = ButtonDefaults.buttonColors(containerColor = LunaColors.CameraYellow, contentColor = Color.Black)
                    ) {
                        Text("Allow Camera", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(onClick = { currentMode = CameraMode.LAB }) {
                        Text("Try Demo Moon Lab", color = Color.White)
                    }
                }
            }

            // Rule-of-thirds / horizon line
            GridAndHorizonOverlay(
                gridMode = settings.gridMode,
                showHorizon = settings.showLevelHorizon,
                tiltDeg = tiltDeg
            )

            // Live Moon Detection Lock brackets + optional real-time NASA crater preview while zooming
            if (settings.autoMoonDetection) {
                val targetLiveAlpha = when {
                    !settings.liveMoonPreview || !moonDetection.detected || livePreviewBitmap == null -> 0f
                    zoomRatio >= 3f -> 0.88f
                    else -> 0.72f
                }
                val animatedLiveAlpha by androidx.compose.animation.core.animateFloatAsState(
                    targetValue = targetLiveAlpha,
                    animationSpec = tween(260),
                    label = "liveCraterAlpha"
                )
                MoonLockOverlay(
                    detection = moonDetection,
                    frameW = analysisW,
                    frameH = analysisH,
                    livePreviewBitmap = if (settings.liveMoonPreview) livePreviewBitmap else null,
                    livePreviewAlpha = animatedLiveAlpha
                )
            }

            // Moon status pill top-center with 1-tap LIVE crater preview toggle
            MoonStatusChip(
                detected = settings.autoMoonDetection && moonDetection.detected,
                phaseLabel = ephemeris.phaseName,
                illuminationPct = (moonDetection.estimatedIllumination * 100f).roundToInt().coerceIn(5, 100),
                confidence = moonDetection.confidence,
                isBlownOut = moonDetection.isBlownOut,
                livePreviewActive = settings.liveMoonPreview && livePreviewBitmap != null,
                onToggleLivePreview = {
                    settings = settings.copy(liveMoonPreview = !settings.liveMoonPreview)
                },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = if (isDemoLab) 42.dp else 14.dp)
            )

            // Samsung Space Zoom corner minimap when >= 10x
            SpaceZoomMinimap(
                zoomRatio = zoomRatio,
                previewImage = if (isDemoLab) demoMoonBitmap else null,
                moonDetected = moonDetection.detected,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
            )

            // Pro live luma histogram
            if (currentMode == CameraMode.PRO) {
                MiniHistogram(
                    bins = histogram,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                )
            }

            // Tap-to-focus reticle
            TapFocusReticle(position = focusTapPos)

            // Countdown numeral
            if (countdownSeconds > 0) {
                Text(
                    text = countdownSeconds.toString(),
                    color = Color.White,
                    fontSize = 84.sp,
                    fontWeight = FontWeight.Light
                )
            }

            // Processing progress overlay
            ProcessingOverlayPill(
                progress = progress,
                modifier = Modifier.align(Alignment.Center)
            )

            // Transient toast
            androidx.compose.animation.AnimatedVisibility(
                visible = statusToast != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp)
            ) {
                statusToast?.let { msg ->
                    Text(
                        text = msg,
                        color = Color.White,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xDD171A22))
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
            }

            // Shutter flash blink
            androidx.compose.animation.AnimatedVisibility(
                visible = shutterFlash,
                enter = fadeIn(tween(30)),
                exit = fadeOut(tween(110))
            ) {
                Box(modifier = Modifier.fillMaxSize().background(Color(0xAAFFFFFF)))
            }

            // Bottom Zoom selector floating inside viewfinder just like One UI / Pixel Camera
            ZoomControl(
                zoomRatio = zoomRatio,
                onZoomChange = { zoomRatio = it },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp)
            )
        }

        // Pro manual controls strip (ISO, Shutter, EV, WB)
        AnimatedVisibility(visible = currentMode == CameraMode.PRO) {
            ProControlsStrip(
                settings = settings,
                onSettingsChange = { settings = it }
            )
        }

        // Scrollable native mode carousel (PRO · NIGHT · PHOTO · MOON · DEMO LAB)
        ModeCarousel(
            currentMode = currentMode,
            onModeSelected = { next ->
                currentMode = next
                if (next == CameraMode.MOON && zoomRatio < 3f) zoomRatio = 10f
                if (next == CameraMode.LAB && zoomRatio > 3f) zoomRatio = 1f
            }
        )

        // Bottom Shutter Bar
        ShutterBar(
            currentMode = currentMode,
            isProcessing = progress != null,
            isRecording = false,
            thumbnail = latestThumb,
            onGalleryClick = {
                latestPhoto?.let { reviewPhoto = it }
                    ?: photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onShutterClick = { triggerShutter() },
            onFlipCameraClick = {
                if (!isDemoLab) {
                    lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                        CameraSelector.LENS_FACING_FRONT
                    } else CameraSelector.LENS_FACING_BACK
                }
            }
        )
    }

    if (showSettings) {
        SettingsSheet(
            settings = settings,
            onSettingsChange = { settings = it },
            onOpenDemoLab = {
                currentMode = CameraMode.LAB
                zoomRatio = 1f
            },
            onImportPhoto = {
                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onDismiss = { showSettings = false }
        )
    }
}

private fun cropForZoom(src: PixelImage, zoom: Float): PixelImage {
    val factor = zoom.coerceIn(1f, 8f) // cap demo zoom crop reasonably so moon stays framed
    if (factor <= 1.05f) return src
    val cw = max(160, (src.width / factor).roundToInt())
    val ch = max(213, (src.height / factor).roundToInt())
    val x0 = (src.width - cw) / 2
    val y0 = ((src.height - ch) * 0.44f).roundToInt().coerceIn(0, src.height - ch)
    return src.crop(x0, y0, cw, ch).resizeBilinear(src.width / 2, src.height / 2)
}
