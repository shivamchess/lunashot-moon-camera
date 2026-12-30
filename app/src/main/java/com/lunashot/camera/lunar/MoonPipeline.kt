package com.lunashot.camera.lunar

import com.lunashot.camera.model.MoonTelemetry
import com.lunashot.camera.model.PipelineProgress
import com.lunashot.camera.model.ProSettings
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

interface SuperResolutionEngine {
    val label: String
    fun upscale4x(input: PixelImage, onTileProgress: ((Float) -> Unit)? = null): PixelImage
}

data class PipelineOutput(
    val enhanced: PixelImage,
    val original: PixelImage,
    val telemetry: MoonTelemetry
)

/**
 * Complete Samsung-Space-Zoom-style on-device lunar pipeline:
 * 1. Auto-detect Moon across frames
 * 2. Multi-frame burst lucky stacking (noise removal + signal boost)
 * 3. Real NASA LROC/LOLA 3D crater alignment & frequency-separated restoration
 * 4. Optional on-device AI 4× super-resolution (LiteRT Real-ESRGAN compact)
 * 5. Crisp unsharp micro-contrast finish
 */
class MoonPipeline(
    private val restorer: LunarCraterRestorer?,
    private val upscaler: SuperResolutionEngine?
) {
    fun processCapture(
        frames: List<PixelImage>,
        settings: ProSettings,
        zoomRatio: Float,
        captureTimestampMs: Long = System.currentTimeMillis(),
        onProgress: ((PipelineProgress) -> Unit)? = null
    ): PipelineOutput {
        require(frames.isNotEmpty()) { "At least one capture frame is required" }
        val startMs = System.currentTimeMillis()
        val primary = frames[0]

        onProgress?.invoke(PipelineProgress("Analyzing sky & detecting Moon…", 0.08f))
        val detection = MoonDetector.detect(primary)
        val ephemeris = LunarEphemeris.compute(captureTimestampMs)

        // Step 2: Lucky stacking if burst frames exist
        var working = primary
        var stackedFrames = 1
        if (frames.size > 1) {
            onProgress?.invoke(PipelineProgress("Aligning & stacking ${frames.size} frames…", 0.18f))
            val stackRes = BurstStacker.stack(
                frames,
                centerX = if (detection.detected) detection.centerX else null,
                centerY = if (detection.detected) detection.centerY else null,
                radiusPx = if (detection.detected) detection.radiusPx else null
            )
            working = stackRes.image
            stackedFrames = stackRes.framesUsed
        }

        val sharpnessBefore = if (detection.detected) {
            working.computeSharpness(detection.centerX, detection.centerY, detection.radiusPx * 0.92f)
        } else {
            working.computeSharpness()
        }

        var matchedPhase = ephemeris.phaseAngleDeg
        var matchedRot = 0f
        var corr = 0f
        var craterRestored = false
        var aiLabel = "Off"

        if (detection.detected && settings.autoMoonDetection && restorer != null) {
            // Re-run crater restoration directly on the stacked image
            val restoreRes = restorer.restore(
                fullImage = working,
                detection = detection,
                strength = settings.craterStrength,
                ephemerisHint = ephemeris,
                cropUpscaleFactor = 1.0f,
                onProgress = { msg, p -> onProgress?.invoke(PipelineProgress(msg, p)) }
            )
            working = restoreRes.image
            matchedPhase = restoreRes.matchedPhaseDeg
            matchedRot = restoreRes.matchedRotationDeg
            corr = restoreRes.correlation
            craterRestored = restoreRes.craterApplied

            // Step 4: Super-resolve the detected moon crop cleanly using Real-ESRGAN LiteRT x4
            // when enabled and moon crop benefits from enlargement
            if (settings.aiUpscaleEnabled && upscaler != null && restoreRes.craterApplied) {
                onProgress?.invoke(PipelineProgress("Upscaling craters (${upscaler.label})…", 0.84f))
                val cropHalf = max(64, (restoreRes.matchedRadiusPx * 1.40f).roundToInt())
                val x0 = (restoreRes.matchedCenterX - cropHalf).roundToInt()
                val y0 = (restoreRes.matchedCenterY - cropHalf).roundToInt()
                val cropSide = cropHalf * 2
                val moonCrop = working.crop(x0, y0, cropSide, cropSide, padColor = 0xFF020306.toInt())

                // Only shrink truly huge crops (>320px) so real NASA crater detail is preserved
                val targetIn = min(cropSide, 320).coerceAtLeast(128)
                val srInput = if (cropSide != targetIn) moonCrop.resizeBilinear(targetIn, targetIn) else moonCrop
                val srOutput = upscaler.upscale4x(srInput) { tp ->
                    onProgress?.invoke(PipelineProgress("AI super-resolution…", 0.84f + tp * 0.12f))
                }
                val fitted = srOutput.resizeBicubic(cropSide, cropSide)

                // Balance Real-ESRGAN edge crispness with exact NASA LROC/LOLA crater fidelity
                val aiWeight = if (cropSide <= 220) 0.50f else 0.35f
                val baseWeight = 1f - aiWeight
                val blended = working.clone()
                for (dy in 0 until cropSide) {
                    val sy = y0 + dy
                    if (sy !in 0 until blended.height) continue
                    for (dx in 0 until cropSide) {
                        val sx = x0 + dx
                        if (sx !in 0 until blended.width) continue
                        val base = working.pixels[sy * working.width + sx]
                        val up = fitted.pixels[dy * cropSide + dx]
                        val r = (((base shr 16) and 0xFF) * baseWeight + ((up shr 16) and 0xFF) * aiWeight) / 255f
                        val g = (((base shr 8) and 0xFF) * baseWeight + ((up shr 8) and 0xFF) * aiWeight) / 255f
                        val b = ((base and 0xFF) * baseWeight + (up and 0xFF) * aiWeight) / 255f
                        blended.pixels[sy * blended.width + sx] = PixelImage.packRgb(r, g, b)
                    }
                }
                working = blended
                aiLabel = upscaler.label
            }

            // Gentle crisp finishing pass
            working = working.unsharpMask(sigma = 0.9f, amount = 0.35f, threshold = 0.012f)
        } else if (settings.aiUpscaleEnabled && zoomRatio >= 5f && upscaler != null) {
            // General Samsung-style 5×–100× zoom AI enhancement (non-moon scenes!)
            onProgress?.invoke(PipelineProgress("Upscaling ${zoomRatio.roundToInt()}× zoom (${upscaler.label})…", 0.60f))
            val srInput = if (max(working.width, working.height) > 256) {
                val sc = 256f / max(working.width, working.height)
                working.resizeBilinear(
                    max(64, (working.width * sc).roundToInt()),
                    max(64, (working.height * sc).roundToInt())
                )
            } else working
            val up = upscaler.upscale4x(srInput)
            working = up.resizeBicubic(working.width, working.height)
            aiLabel = upscaler.label
        }

        val sharpnessAfter = if (detection.detected) {
            working.computeSharpness(detection.centerX, detection.centerY, detection.radiusPx * 0.92f)
        } else {
            working.computeSharpness()
        }

        val elapsed = System.currentTimeMillis() - startMs
        onProgress?.invoke(PipelineProgress("Done", 1.0f))

        val phaseName = if (craterRestored) {
            val illum = ((1.0 + kotlin.math.cos(Math.toRadians(matchedPhase.toDouble()))) * 50.0).roundToInt()
            when {
                illum > 96 -> "Full Moon"
                illum < 4 -> "New Moon"
                matchedPhase > 0 && illum < 45 -> "Waxing Crescent"
                matchedPhase > 0 && illum < 55 -> "First Quarter"
                matchedPhase > 0 -> "Waxing Gibbous"
                illum > 55 -> "Waning Gibbous"
                illum > 45 -> "Last Quarter"
                else -> "Waning Crescent"
            }
        } else {
            ephemeris.phaseName
        }

        val illumPct = if (craterRestored) {
            ((1.0 + kotlin.math.cos(Math.toRadians(matchedPhase.toDouble()))) * 50.0).roundToInt().coerceIn(0, 100)
        } else {
            (ephemeris.illuminationFraction * 100f).roundToInt()
        }

        return PipelineOutput(
            enhanced = working,
            original = primary,
            telemetry = MoonTelemetry(
                detection = detection,
                phaseName = phaseName,
                illuminationPercent = illumPct,
                matchedPhaseDeg = matchedPhase,
                matchedRotationDeg = matchedRot,
                registrationCorrelation = corr,
                sharpnessBefore = sharpnessBefore,
                sharpnessAfter = sharpnessAfter,
                stackedFrames = stackedFrames,
                aiUpscalerLabel = aiLabel,
                processingTimeMs = elapsed,
                craterRestored = craterRestored
            )
        )
    }
}
