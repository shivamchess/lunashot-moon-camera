package com.lunashot.camera.model

import com.lunashot.camera.lunar.MoonDetection

enum class CameraMode(val label: String) {
    PRO("PRO"),
    NIGHT("NIGHT"),
    PHOTO("PHOTO"),
    MOON("MOON"),
    LAB("DEMO LAB")
}

enum class AspectRatioOption(val label: String, val ratio: Float) {
    RATIO_3_4("3:4", 3f / 4f),
    RATIO_9_16("9:16", 9f / 16f),
    RATIO_1_1("1:1", 1f),
    FULL("FULL", 0f)
}

enum class FlashMode(val label: String) {
    OFF("Off"),
    AUTO("Auto"),
    ON("On"),
    TORCH("Torch")
}

enum class TimerOption(val seconds: Int, val label: String) {
    OFF(0, "Off"),
    THREE(3, "3s"),
    FIVE(5, "5s"),
    TEN(10, "10s")
}

enum class GridMode(val label: String) {
    OFF("Off"),
    RULE_OF_THIRDS("3×3"),
    CROSSHAIR("Moon Crosshair")
}

data class ProSettings(
    val autoMoonDetection: Boolean = true,
    val autoMoonExposure: Boolean = true,
    val liveMoonPreview: Boolean = true,
    val craterStrength: Float = 0.85f,
    val aiUpscaleEnabled: Boolean = true,
    val saveOriginalCopy: Boolean = true,
    val watermarkEnabled: Boolean = false,
    val gridMode: GridMode = GridMode.RULE_OF_THIRDS,
    val showLevelHorizon: Boolean = true,
    val burstFrameCount: Int = 5,
    val manualIso: Int = 100,
    val manualShutterLabel: String = "1/250",
    val manualShutterNs: Long = 4_000_000L,
    val evCompensation: Int = 0, // exposure steps (-6..+6)
    val whiteBalanceLabel: String = "AUTO"
)

data class MoonTelemetry(
    val detection: MoonDetection,
    val phaseName: String,
    val illuminationPercent: Int,
    val matchedPhaseDeg: Float,
    val matchedRotationDeg: Float,
    val registrationCorrelation: Float,
    val sharpnessBefore: Float,
    val sharpnessAfter: Float,
    val stackedFrames: Int,
    val aiUpscalerLabel: String,
    val processingTimeMs: Long,
    val craterRestored: Boolean
)

data class CapturedPhoto(
    val id: String,
    val enhancedPath: String,
    val originalPath: String?,
    val timestampMs: Long,
    val zoomRatio: Float,
    val mode: CameraMode,
    val telemetry: MoonTelemetry?,
    val width: Int,
    val height: Int
)

data class PipelineProgress(
    val stage: String,
    val progress: Float // 0f..1f
)
