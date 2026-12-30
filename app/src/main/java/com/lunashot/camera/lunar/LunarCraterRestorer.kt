package com.lunashot.camera.lunar

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Loaded NASA SVS CGI Moon Kit (SVS 4720) near-side textures:
 * - albedo: LROC color mosaic covering lon [-105°, +105°], lat [-90°, +90°], north-up, east-right
 * - normalMap: LOLA high-res DEM tangent-space normal map (east, north, up) mapped to [0..1]
 */
class LunarAtlas(
    val albedo: PixelImage,
    val normalMap: PixelImage,
    val lonHalfDeg: Float = 105f
)

data class CraterRestoreResult(
    val image: PixelImage,
    val matchedPhaseDeg: Float,
    val matchedRotationDeg: Float,
    val matchedCenterX: Float,
    val matchedCenterY: Float,
    val matchedRadiusPx: Float,
    val correlation: Float,
    val craterApplied: Boolean
)

/**
 * Physically accurate 3D Moon renderer and frequency-separated real-crater restoration engine.
 *
 * Unlike generative models that hallucinate fake craters, this aligns the real NASA LROC + LOLA
 * lunar sphere to the captured photo's exact phase angle, roll rotation, center, radius, and
 * atmospheric color tint, then restores real craters, Tycho/Copernicus ejecta rays, and grazing-
 * angle terminator relief while preserving clouds, trees, and night-sky stars.
 */
class LunarCraterRestorer(private val atlas: LunarAtlas) {

    // Small fast lookup cache for auto-alignment search
    private val searchAlbedo = atlas.albedo.resizeBilinear(210, 180)

    /**
     * Restores real lunar craters inside the detected moon region of [fullImage].
     *
     * @param fullImage original or burst-stacked image
     * @param detection detected moon disc coordinates
     * @param strength 0f (no NASA detail) .. 1f (full Samsung-like crisp real craters)
     * @param ephemerisHint optional astronomical phase/libration hint for the capture timestamp
     * @param srUpscaler optional super-resolution upscaler run on the restored moon crop for crisp 4x detail
     * @param onProgress optional callback receiving (stageLabel, 0..1)
     */
    fun restore(
        fullImage: PixelImage,
        detection: MoonDetection,
        strength: Float = 0.85f,
        ephemerisHint: EphemerisSnapshot? = null,
        cropUpscaleFactor: Float = 1.0f,
        onProgress: ((String, Float) -> Unit)? = null
    ): CraterRestoreResult {
        val clampedStrength = strength.coerceIn(0f, 1f)
        if (!detection.detected || clampedStrength <= 0.01f) {
            return CraterRestoreResult(
                fullImage, 0f, 0f, detection.centerX, detection.centerY,
                detection.radiusPx, 0f, false
            )
        }

        val cx = detection.centerX
        val cy = detection.centerY
        val r = detection.radiusPx
        val libLon = ephemerisHint?.librationLonDeg ?: 0f
        val libLat = ephemerisHint?.librationLatDeg ?: 0f

        onProgress?.invoke("Matching lunar phase & orientation…", 0.25f)

        // Extract square patch centered on Moon with slight margin for sky/glow & sub-pixel shift refinement
        val marginFactor = 1.38f
        val halfPatch = max(32, (r * marginFactor).roundToInt())
        val patchX0 = (cx - halfPatch).roundToInt()
        val patchY0 = (cy - halfPatch).roundToInt()
        val patchSize = halfPatch * 2

        val origPatch = fullImage.crop(patchX0, patchY0, patchSize, patchSize, padColor = 0xFF020306.toInt())
        val localCx = cx - patchX0
        val localCy = cy - patchY0

        // 1. Auto-register phase angle & roll rotation via ZNCC on a fast 72x72 grayscale thumbnail
        val alignSize = 72
        val alignThumb = origPatch.resizeBilinear(alignSize, alignSize)
        val alignLuma = alignThumb.toLumaArray()
        val alignScale = alignSize.toFloat() / patchSize
        val alignCx = localCx * alignScale
        val alignCy = localCy * alignScale
        val alignR = r * alignScale

        // Build circular mask covering interior + outer limb rim for crisp orientation matching
        val mask = BooleanArray(alignSize * alignSize)
        val r2Max = (alignR * 1.05f) * (alignR * 1.05f)
        for (y in 0 until alignSize) {
            val dy = y - alignCy
            for (x in 0 until alignSize) {
                val dx = x - alignCx
                if (dx * dx + dy * dy <= r2Max) mask[y * alignSize + x] = true
            }
        }

        val alignResult = findBestPhaseAndRotation(
            alignLuma, mask, alignSize, alignCx, alignCy, alignR,
            detection, ephemerisHint, libLon, libLat
        )

        val matchedPhase = alignResult.phaseDeg
        val matchedRot = alignResult.rotDeg
        val bestCorr = alignResult.correlation

        // Strict safety gate: never fuse NASA lunar craters onto non-moon scenes, walls, lamps, or poorly aligned optics
        if (bestCorr < 0.70f) {
            return CraterRestoreResult(
                fullImage, matchedPhase, matchedRot, cx, cy, r, bestCorr, false
            )
        }

        onProgress?.invoke("Refining sub-pixel elliptical alignment…", 0.45f)

        // 2. Stage-2 high-res (128x128) elliptical refinement: handles slight lens/refraction ovality
        // and tightens center/phase/roll alignment down to <1-2 px!
        val refineSize = 128
        val refineThumb = origPatch.resizeBilinear(refineSize, refineSize)
        val refineLuma = refineThumb.toLumaArray()
        val refineScale = refineSize.toFloat() / patchSize
        val refined = refineElliptical(
            targetLuma = refineLuma,
            size = refineSize,
            cxInit = (localCx + alignResult.dx / alignScale) * refineScale,
            cyInit = (localCy + alignResult.dy / alignScale) * refineScale,
            rInit = r * refineScale,
            phaseInit = matchedPhase,
            rotInit = matchedRot,
            libLon = libLon,
            libLat = libLat
        )

        val finalPhase = refined.phaseDeg
        val finalRot = refined.rotDeg
        val finalCorr = max(bestCorr, refined.correlation)
        val refinedCx = refined.cx / refineScale
        val refinedCy = refined.cy / refineScale
        val refinedRx = refined.rx / refineScale
        val refinedRy = refined.ry / refineScale
        val refinedR = (refinedRx + refinedRy) * 0.5f

        onProgress?.invoke("Fusing real NASA crater micro-detail…", 0.68f)

        // 3. Render aligned real NASA LROC + LOLA height relief into patch space (exact elliptical fit!)
        val renderSize = if (cropUpscaleFactor > 1.0f) {
            min(1280, (patchSize * cropUpscaleFactor).roundToInt())
        } else {
            patchSize
        }
        val targetPatch = if (renderSize != patchSize) {
            origPatch.resizeBicubic(renderSize, renderSize)
        } else {
            origPatch
        }
        val rScale = renderSize.toFloat() / patchSize
        val targetCx = refinedCx * rScale
        val targetCy = refinedCy * rScale
        val targetRx = refinedRx * rScale
        val targetRy = refinedRy * rScale
        val minR = min(targetRx, targetRy)

        val nasaDisc = renderEllipsoidLumaAndMu0(
            size = renderSize,
            cx = targetCx,
            cy = targetCy,
            radiusX = targetRx,
            radiusY = targetRy,
            phaseDeg = finalPhase,
            rotDeg = finalRot,
            libLonDeg = libLon,
            libLatDeg = libLat,
            reliefBoost = 1.12f
        )

        onProgress?.invoke("Preserving real lighting & atmosphere…", 0.84f)

        // 4. TRUE Frequency-Separated Detail Transfer (NO image pasting!):
        // Keep 100% of the real photo's low-frequency shading, colors, sky, oval rim, terminator, and
        // foreground trees/clouds. Multiply in only the aligned high-frequency lunar crater ratio!
        val origLuma = targetPatch.toLumaArray()
        val sigmaFine = max(1.4f, minR * 0.014f)
        val sigmaLf = max(3.5f, minR * 0.060f)
        val origBlurLuma = blurFloat2D(origLuma, renderSize, renderSize, sigmaFine)
        val nasaFineLuma = blurFloat2D(nasaDisc.luma, renderSize, renderSize, sigmaFine)
        val nasaLowLuma = blurFloat2D(nasaDisc.luma, renderSize, renderSize, sigmaLf)

        // Adapt detail strength automatically: strong on soft/blurry phone shots, gentle on already-sharp optics!
        var origHpSumSq = 0.0; var origHpN = 0
        var nasaHpSumSq = 0.0; var nasaHpN = 0
        for (y in 0 until renderSize step 2) {
            val ny = (y - targetCy) / targetRy
            val row = y * renderSize
            for (x in 0 until renderSize step 2) {
                val nx = (x - targetCx) / targetRx
                if (nx * nx + ny * ny > 0.81f) continue
                val idx = row + x
                if (origBlurLuma[idx] > 0.25f) {
                    val d = origLuma[idx] - origBlurLuma[idx]
                    origHpSumSq += d * d
                    origHpN++
                }
                if (nasaDisc.luma[idx] > 0.25f) {
                    val d = nasaDisc.luma[idx] - nasaFineLuma[idx]
                    nasaHpSumSq += d * d
                    nasaHpN++
                }
            }
        }
        val origHpStd = if (origHpN > 16) sqrt(origHpSumSq / origHpN).toFloat() else 0f
        val nasaHpStd = if (nasaHpN > 16) sqrt(nasaHpSumSq / nasaHpN).toFloat() else 0.05f
        val blurNeed = (1f - (origHpStd / max(1e-3f, nasaHpStd)) * 0.58f).coerceIn(0.24f, 0.96f)
        val confWeight = ((finalCorr - 0.55f) / 0.35f).coerceIn(0.55f, 1.0f)

        val fusedPixels = IntArray(renderSize * renderSize)
        val wMap = FloatArray(renderSize * renderSize)

        for (y in 0 until renderSize) {
            val ny = (y - targetCy) / targetRy
            val ny2 = ny * ny
            val row = y * renderSize
            for (x in 0 until renderSize) {
                val nx = (x - targetCx) / targetRx
                val idx = row + x
                val oCol = targetPatch.pixels[idx]
                val edist = sqrt(nx * nx + ny2)
                if (edist >= 1.0f) {
                    fusedPixels[idx] = oCol
                    continue
                }

                val limbW = ((0.996f - edist) / 0.045f).coerceIn(0f, 1f)
                val skyW = ((origBlurLuma[idx] - 0.08f) / 0.14f).coerceIn(0f, 1f)
                val termW = ((nasaDisc.mu0[idx] - 0.03f) / 0.14f).coerceIn(0f, 1f)
                val w = (clampedStrength * confWeight * blurNeed * limbW * skyW * termW).coerceIn(0f, 1f)
                if (w <= 0.001f) {
                    fusedPixels[idx] = oCol
                    continue
                }
                wMap[idx] = w

                val detail = (nasaDisc.luma[idx] / max(0.035f, nasaLowLuma[idx])).coerceIn(0.46f, 1.62f)
                val factor = 1f + (detail - 1f) * w

                val oR = ((oCol shr 16) and 0xFF) / 255f
                val oG = ((oCol shr 8) and 0xFF) / 255f
                val oB = (oCol and 0xFF) / 255f
                fusedPixels[idx] = PixelImage.packRgb(
                    (oR * factor).coerceIn(0f, 1f),
                    (oG * factor).coerceIn(0f, 1f),
                    (oB * factor).coerceIn(0f, 1f)
                )
            }
        }

        // Mild natural micro-sharpen inside the masked lit region (no dark ring, no sky noise!)
        val fusedImg = PixelImage(renderSize, renderSize, fusedPixels)
        val fusedBlur = fusedImg.gaussianBlur(1.05f)
        val sharpenAmt = 0.32f * blurNeed
        for (idx in fusedPixels.indices) {
            val w = wMap[idx]
            if (w <= 0.001f) continue
            val fc = fusedPixels[idx]
            val bc = fusedBlur.pixels[idx]
            val k = sharpenAmt * w
            val rF = ((fc shr 16) and 0xFF) / 255f
            val gF = ((fc shr 8) and 0xFF) / 255f
            val bF = (fc and 0xFF) / 255f
            val rB = ((bc shr 16) and 0xFF) / 255f
            val gB = ((bc shr 8) and 0xFF) / 255f
            val bB = (bc and 0xFF) / 255f
            fusedPixels[idx] = PixelImage.packRgb(
                (rF + (rF - rB) * k).coerceIn(0f, 1f),
                (gF + (gF - gB) * k).coerceIn(0f, 1f),
                (bF + (bF - bB) * k).coerceIn(0f, 1f)
            )
        }

        val patchResult = PixelImage(renderSize, renderSize, fusedPixels)

        // Composite back onto full image canvas
        val outCanvas = if (renderSize == patchSize) {
            val copy = fullImage.clone()
            for (dy in 0 until patchSize) {
                val sy = patchY0 + dy
                if (sy !in 0 until copy.height) continue
                for (dx in 0 until patchSize) {
                    val sx = patchX0 + dx
                    if (sx !in 0 until copy.width) continue
                    copy.pixels[sy * copy.width + sx] = patchResult.pixels[dy * patchSize + dx]
                }
            }
            copy
        } else {
            val downPatch = patchResult.resizeBicubic(patchSize, patchSize)
            val copy = fullImage.clone()
            for (dy in 0 until patchSize) {
                val sy = patchY0 + dy
                if (sy !in 0 until copy.height) continue
                for (dx in 0 until patchSize) {
                    val sx = patchX0 + dx
                    if (sx !in 0 until copy.width) continue
                    copy.pixels[sy * copy.width + sx] = downPatch.pixels[dy * patchSize + dx]
                }
            }
            copy
        }

        return CraterRestoreResult(
            image = outCanvas,
            matchedPhaseDeg = finalPhase,
            matchedRotationDeg = LunarEphemeris.normalizeAngle180(finalRot),
            matchedCenterX = patchX0 + refinedCx,
            matchedCenterY = patchY0 + refinedCy,
            matchedRadiusPx = refinedR,
            correlation = finalCorr,
            craterApplied = true
        )
    }

    /**
     * Renders a crisp standalone real NASA LROC/LOLA 3D Moon sphere — used both internally
     * for restoration and in unit tests / UI phase previews.
     */
    fun renderMoonSphere(
        size: Int,
        cx: Float = (size - 1) * 0.5f,
        cy: Float = (size - 1) * 0.5f,
        radius: Float = size * 0.44f,
        phaseDeg: Float,
        rotDeg: Float = 0f,
        libLonDeg: Float = 0f,
        libLatDeg: Float = 0f,
        albedoTex: PixelImage = atlas.albedo,
        normalTex: PixelImage = atlas.normalMap,
        reliefBoost: Float = 1.0f
    ): PixelImage {
        val out = IntArray(size * size)
        val tw = albedoTex.width
        val th = albedoTex.height
        val lonHalf = atlas.lonHalfDeg

        val cr = cos(Math.toRadians(rotDeg.toDouble())).toFloat()
        val sr = sin(Math.toRadians(rotDeg.toDouble())).toFloat()
        val clon = cos(Math.toRadians(libLonDeg.toDouble())).toFloat()
        val slon = sin(Math.toRadians(libLonDeg.toDouble())).toFloat()
        val clat = cos(Math.toRadians(libLatDeg.toDouble())).toFloat()
        val slat = sin(Math.toRadians(libLatDeg.toDouble())).toFloat()

        val pa = Math.toRadians(phaseDeg.toDouble())
        // Sun direction lives directly in Moon body-fixed frame (xm, ym, zm):
        // rotating both (x,y) and (lx,ly) by rotDeg previously cancelled out the terminator tilt!
        val lx = sin(pa).toFloat()
        val ly = 0f
        val lz = cos(pa).toFloat()

        val albRgb = FloatArray(3)
        val normRgb = FloatArray(3)
        val edgeWidth = 1.6f / max(1f, radius)

        for (py in 0 until size) {
            val y = -(py - cy) / radius
            val y2 = y * y
            val row = py * size
            for (px in 0 until size) {
                val x = (px - cx) / radius
                val r2 = x * x + y2
                if (r2 >= 1.0f + edgeWidth * 2f) {
                    out[row + px] = 0xFF030407.toInt()
                    continue
                }
                val r = sqrt(r2)
                val edge = ((1f - r) / edgeWidth).coerceIn(0f, 1f)
                val z = sqrt(max(0f, 1f - r2))

                // Roll rotation + libration into Moon body-fixed frame
                val xr = cr * x - sr * y
                val yr = sr * x + cr * y
                val xm = clon * xr + slon * z
                val zm0 = -slon * xr + clon * z
                val ym = clat * yr - slat * zm0
                val zm = slat * yr + clat * zm0

                val latRad = asin(ym.coerceIn(-1f, 1f).toDouble())
                val lonRad = atan2(xm.toDouble(), zm.toDouble())
                val latDeg = Math.toDegrees(latRad).toFloat()
                val lonDeg = Math.toDegrees(lonRad).toFloat()

                val u = ((lonDeg + lonHalf) / (2f * lonHalf)) * (tw - 1)
                val v = ((90f - latDeg) / 180f) * (th - 1)
                albedoTex.sampleBilinearRgb(u, v, albRgb)
                normalTex.sampleBilinearRgb(u, v, normRgb)

                // Decode tangent normal (east, north, up) and gently fade extreme slope near limb
                val limbFade = ((zm - 0.08f) / 0.22f).coerceIn(0f, 1f)
                val ntx = (normRgb[0] * 2f - 1f) * limbFade * reliefBoost
                val nty = (normRgb[1] * 2f - 1f) * limbFade * reliefBoost
                val ntz = (normRgb[2] * 2f - 1f) * limbFade + (1f - limbFade)

                val sinLon = sin(lonRad).toFloat()
                val cosLon = cos(lonRad).toFloat()
                val sinLat = sin(latRad).toFloat()
                val cosLat = cos(latRad).toFloat()

                val ex = cosLon; val ey = 0f; val ez = -sinLon
                val nxv = -sinLat * sinLon; val nyv = cosLat; val nzv = -sinLat * cosLon

                var wnx = ntx * ex + nty * nxv + ntz * xm
                var wny = ntx * ey + nty * nyv + ntz * ym
                var wnz = ntx * ez + nty * nzv + ntz * zm
                val invLen = 1f / max(1e-5f, sqrt(wnx * wnx + wny * wny + wnz * wnz))
                wnx *= invLen; wny *= invLen; wnz *= invLen

                val mu0Macro = xm * lx + ym * ly + zm * lz
                val mu0 = max(0f, wnx * lx + wny * ly + wnz * lz)
                val muView = max(0.14f, zm)

                // Lommel-Seeliger regolith reflectance law
                val ls = ((2f * mu0) / (mu0 + 0.90f * muView + 1e-4f)).coerceIn(0f, 1.65f)
                val macroGate = ((mu0Macro + 0.025f) / 0.075f).coerceIn(0f, 1f)
                val shade = ls * macroGate * 1.08f
                val earthshine = (1f - macroGate) * 0.012f

                val aR = albRgb[0].toDouble().pow(1.8).toFloat()
                val aG = albRgb[1].toDouble().pow(1.8).toFloat()
                val aB = albRgb[2].toDouble().pow(1.8).toFloat()

                val lR = toneMap(aR * shade + aR * earthshine * 0.85f)
                val lG = toneMap(aG * shade + aG * earthshine * 0.92f)
                val lB = toneMap(aB * shade + aB * earthshine * 1.15f)

                val skyR = 0.012f; val skyG = 0.016f; val skyB = 0.028f
                out[row + px] = PixelImage.packRgb(
                    lR * edge + skyR * (1f - edge),
                    lG * edge + skyG * (1f - edge),
                    lB * edge + skyB * (1f - edge)
                )
            }
        }
        return PixelImage(size, size, out)
    }

    private fun toneMap(v: Float): Float {
        val c = (v / (v * 0.35f + 0.72f)).coerceIn(0f, 1f)
        return c.toDouble().pow(1.0 / 1.9).toFloat()
    }

    private data class AlignMatch(
        val phaseDeg: Float,
        val rotDeg: Float,
        val dx: Float,
        val dy: Float,
        val radiusScale: Float,
        val correlation: Float
    )

    private fun findBestPhaseAndRotation(
        targetLuma: FloatArray,
        mask: BooleanArray,
        size: Int,
        cx: Float,
        cy: Float,
        radius: Float,
        detection: MoonDetection,
        ephemerisHint: EphemerisSnapshot?,
        libLon: Float,
        libLat: Float
    ): AlignMatch {
        // Broad coarse phase bracket covering full, gibbous, quarter, and crescent phases!
        val estAbsPhase = abs(LunarEphemeris.phaseAngleFromIllumination(detection.estimatedIllumination, true))
        val candidatePhases = LinkedHashSet<Float>()
        candidatePhases.add(estAbsPhase.coerceIn(0f, 155f))
        candidatePhases.add((-estAbsPhase).coerceIn(-155f, 0f))
        for (p in floatArrayOf(0f, 28f, -28f, 52f, -52f, 82f, -82f, 110f, -110f)) {
            candidatePhases.add(p)
        }
        ephemerisHint?.let {
            candidatePhases.add(it.phaseAngleDeg.coerceIn(-155f, 155f))
        }

        // Coarse search: rotate around full 360° in 20° steps to catch ANY camera roll or hemisphere!
        var bestPhase = ephemerisHint?.phaseAngleDeg ?: 0f
        var bestRot = 0f
        var bestCorr = -1f
        val renderBuf = FloatArray(size * size)

        for (phase in candidatePhases) {
            for (rot in 0 until 360 step 20) {
                renderLumaFast(renderBuf, size, cx, cy, radius, phase, rot.toFloat(), libLon, libLat)
                val corr = maskedZncc(targetLuma, renderBuf, mask)
                if (corr > bestCorr) {
                    bestCorr = corr
                    bestPhase = phase
                    bestRot = rot.toFloat()
                }
            }
        }

        // Medium refinement: phase ±20° step 5°, rotation ±16° step 4°
        val seedPhase = bestPhase
        val seedRot = bestRot
        for (dp in -20..20 step 5) {
            val p = (seedPhase + dp).coerceIn(-160f, 160f)
            for (dr in -16..16 step 4) {
                val rDeg = seedRot + dr
                renderLumaFast(renderBuf, size, cx, cy, radius, p, rDeg, libLon, libLat)
                val corr = maskedZncc(targetLuma, renderBuf, mask)
                if (corr > bestCorr) {
                    bestCorr = corr
                    bestPhase = p
                    bestRot = rDeg
                }
            }
        }

        // Fine refinement: 2° rotation + 3° phase
        var bestDx = 0f
        var bestDy = 0f
        var bestRScale = 1f
        val fPhase = bestPhase
        val fRot = bestRot
        for (dp in intArrayOf(-3, 0, 3)) {
            val p = (fPhase + dp).coerceIn(-160f, 160f)
            for (dr in intArrayOf(-3, -1, 0, 1, 3)) {
                val rDeg = fRot + dr
                renderLumaFast(renderBuf, size, cx, cy, radius, p, rDeg, libLon, libLat)
                val corr = maskedZncc(targetLuma, renderBuf, mask)
                if (corr > bestCorr) {
                    bestCorr = corr
                    bestPhase = p
                    bestRot = rDeg
                }
            }
        }

        // Micro shift & conservative scale fit (avoid shrinking radius on soft/slightly oval limbs!)
        val baseCorr = bestCorr
        for (dy in -2..2 step 1) {
            for (dx in -2..2 step 1) {
                renderLumaFast(renderBuf, size, cx + dx, cy + dy, radius, bestPhase, bestRot, libLon, libLat)
                val corr = maskedZncc(targetLuma, renderBuf, mask)
                if (corr > bestCorr + 0.004f) {
                    bestCorr = corr
                    bestDx = dx.toFloat()
                    bestDy = dy.toFloat()
                }
            }
        }
        val lockedDx = bestDx
        val lockedDy = bestDy
        for (rs in floatArrayOf(0.99f, 1.02f, 1.04f)) {
            renderLumaFast(renderBuf, size, cx + lockedDx, cy + lockedDy, radius * rs, bestPhase, bestRot, libLon, libLat)
            val corr = maskedZncc(targetLuma, renderBuf, mask)
            if (corr > baseCorr + 0.012f && corr > bestCorr + 0.008f) {
                bestCorr = corr
                bestRScale = rs
            }
        }

        return AlignMatch(bestPhase, bestRot, bestDx, bestDy, bestRScale, bestCorr)
    }

    private data class RenderedDisc(val luma: FloatArray, val mu0: FloatArray)

    private data class EllipticalMatch(
        val cx: Float,
        val cy: Float,
        val rx: Float,
        val ry: Float,
        val phaseDeg: Float,
        val rotDeg: Float,
        val correlation: Float
    )

    /**
     * Stage-2 high-res (128x128) coordinate-descent refinement fitting center, elliptical radii (rx, ry),
     * phase angle, and roll rotation to handle lens distortion and atmospheric refraction near the horizon.
     */
    private fun refineElliptical(
        targetLuma: FloatArray,
        size: Int,
        cxInit: Float,
        cyInit: Float,
        rInit: Float,
        phaseInit: Float,
        rotInit: Float,
        libLon: Float,
        libLat: Float
    ): EllipticalMatch {
        val mask = BooleanArray(size * size)
        val r2Max = (rInit * 1.10f) * (rInit * 1.10f)
        for (y in 0 until size) {
            val dy = y - cyInit
            val row = y * size
            for (x in 0 until size) {
                val dx = x - cxInit
                if (dx * dx + dy * dy <= r2Max) mask[row + x] = true
            }
        }
        val buf = FloatArray(size * size)
        var bestCx = cxInit
        var bestCy = cyInit
        var bestRx = rInit
        var bestRy = rInit
        var bestPhase = phaseInit
        var bestRot = rotInit

        renderLumaFast(buf, size, bestCx, bestCy, bestRx, bestRy, bestPhase, bestRot, libLon, libLat)
        var bestCorr = maskedZncc(targetLuma, buf, mask)

        // 1. Center shift (±3 px on 128x128)
        for (dy in -3..3 step 1) {
            for (dx in -3..3 step 1) {
                renderLumaFast(buf, size, cxInit + dx, cyInit + dy, bestRx, bestRy, bestPhase, bestRot, libLon, libLat)
                val c = maskedZncc(targetLuma, buf, mask)
                if (c > bestCorr) { bestCorr = c; bestCx = cxInit + dx; bestCy = cyInit + dy }
            }
        }

        // 2. Elliptical scale fit (handles horizon refraction & tilted afocal eyepieces!)
        val cCx = bestCx; val cCy = bestCy
        for (sx in floatArrayOf(0.94f, 0.96f, 0.98f, 1.00f, 1.02f, 1.04f, 1.06f)) {
            val rx = rInit * sx
            renderLumaFast(buf, size, cCx, cCy, rx, bestRy, bestPhase, bestRot, libLon, libLat)
            val c = maskedZncc(targetLuma, buf, mask)
            if (c > bestCorr) { bestCorr = c; bestRx = rx }
        }
        for (sy in floatArrayOf(0.94f, 0.96f, 0.98f, 1.00f, 1.02f, 1.04f, 1.06f)) {
            val ry = rInit * sy
            renderLumaFast(buf, size, cCx, cCy, bestRx, ry, bestPhase, bestRot, libLon, libLat)
            val c = maskedZncc(targetLuma, buf, mask)
            if (c > bestCorr) { bestCorr = c; bestRy = ry }
        }

        // 3. Fine phase (±10° step 2°) and roll (±6° step 2°)
        val pSeed = bestPhase; val rSeed = bestRot
        for (dp in -10..10 step 2) {
            val p = (pSeed + dp).coerceIn(-160f, 160f)
            renderLumaFast(buf, size, cCx, cCy, bestRx, bestRy, p, bestRot, libLon, libLat)
            val c = maskedZncc(targetLuma, buf, mask)
            if (c > bestCorr) { bestCorr = c; bestPhase = p }
        }
        for (dr in -6..6 step 2) {
            val rt = rSeed + dr
            renderLumaFast(buf, size, cCx, cCy, bestRx, bestRy, bestPhase, rt, libLon, libLat)
            val c = maskedZncc(targetLuma, buf, mask)
            if (c > bestCorr) { bestCorr = c; bestRot = rt }
        }

        // 4. Sub-pixel center nudge (±0.5 px)
        val nCx = bestCx; val nCy = bestCy
        for (dy in floatArrayOf(-0.5f, 0f, 0.5f)) {
            for (dx in floatArrayOf(-0.5f, 0f, 0.5f)) {
                renderLumaFast(buf, size, nCx + dx, nCy + dy, bestRx, bestRy, bestPhase, bestRot, libLon, libLat)
                val c = maskedZncc(targetLuma, buf, mask)
                if (c > bestCorr) { bestCorr = c; bestCx = nCx + dx; bestCy = nCy + dy }
            }
        }

        return EllipticalMatch(bestCx, bestCy, bestRx, bestRy, bestPhase, bestRot, bestCorr)
    }

    /** Renders high-resolution NASA LROC+LOLA luminance and macro sun incidence for detail fusion. */
    private fun renderEllipsoidLumaAndMu0(
        size: Int,
        cx: Float,
        cy: Float,
        radiusX: Float,
        radiusY: Float,
        phaseDeg: Float,
        rotDeg: Float,
        libLonDeg: Float,
        libLatDeg: Float,
        reliefBoost: Float
    ): RenderedDisc {
        val luma = FloatArray(size * size)
        val mu0Out = FloatArray(size * size)
        val tw = atlas.albedo.width
        val th = atlas.albedo.height
        val lonHalf = atlas.lonHalfDeg
        val cr = cos(Math.toRadians(rotDeg.toDouble())).toFloat()
        val sr = sin(Math.toRadians(rotDeg.toDouble())).toFloat()
        val clon = cos(Math.toRadians(libLonDeg.toDouble())).toFloat()
        val slon = sin(Math.toRadians(libLonDeg.toDouble())).toFloat()
        val clat = cos(Math.toRadians(libLatDeg.toDouble())).toFloat()
        val slat = sin(Math.toRadians(libLatDeg.toDouble())).toFloat()
        val pa = Math.toRadians(phaseDeg.toDouble())
        val lx = sin(pa).toFloat()
        val ly = 0f
        val lz = cos(pa).toFloat()

        val albRgb = FloatArray(3)
        val normRgb = FloatArray(3)

        for (py in 0 until size) {
            val y = -(py - cy) / radiusY
            val y2 = y * y
            val row = py * size
            for (px in 0 until size) {
                val x = (px - cx) / radiusX
                val r2 = x * x + y2
                if (r2 >= 1f) continue

                val z = sqrt(1f - r2)
                val xr = cr * x - sr * y
                val yr = sr * x + cr * y
                val xm = clon * xr + slon * z
                val zm0 = -slon * xr + clon * z
                val ym = clat * yr - slat * zm0
                val zm = slat * yr + clat * zm0

                val latRad = asin(ym.coerceIn(-1f, 1f).toDouble())
                val lonRad = atan2(xm.toDouble(), zm.toDouble())
                val latDeg = Math.toDegrees(latRad).toFloat()
                val lonDeg = Math.toDegrees(lonRad).toFloat()
                val u = ((lonDeg + lonHalf) / (2f * lonHalf)) * (tw - 1)
                val v = ((90f - latDeg) / 180f) * (th - 1)

                atlas.albedo.sampleBilinearRgb(u, v, albRgb)
                atlas.normalMap.sampleBilinearRgb(u, v, normRgb)

                val limbFade = ((zm - 0.08f) / 0.22f).coerceIn(0f, 1f)
                val ntx = (normRgb[0] * 2f - 1f) * limbFade * reliefBoost
                val nty = (normRgb[1] * 2f - 1f) * limbFade * reliefBoost
                val ntz = (normRgb[2] * 2f - 1f) * limbFade + (1f - limbFade)

                val sinLon = sin(lonRad).toFloat(); val cosLon = cos(lonRad).toFloat()
                val sinLat = sin(latRad).toFloat(); val cosLat = cos(latRad).toFloat()
                val ex = cosLon; val ey = 0f; val ez = -sinLon
                val nxv = -sinLat * sinLon; val nyv = cosLat; val nzv = -sinLat * cosLon

                var wnx = ntx * ex + nty * nxv + ntz * xm
                var wny = ntx * ey + nty * nyv + ntz * ym
                var wnz = ntx * ez + nty * nzv + ntz * zm
                val invLen = 1f / max(1e-5f, sqrt(wnx * wnx + wny * wny + wnz * wnz))
                wnx *= invLen; wny *= invLen; wnz *= invLen

                val mu0Macro = xm * lx + ym * ly + zm * lz
                val mu0 = max(0f, wnx * lx + wny * ly + wnz * lz)
                val ls = ((2f * mu0) / (mu0 + 0.90f * max(0.14f, zm) + 1e-4f)).coerceIn(0f, 1.65f)
                val gate = ((mu0Macro + 0.025f) / 0.075f).coerceIn(0f, 1f)
                val shade = ls * gate * 1.08f

                val aR = albRgb[0].toDouble().pow(1.8).toFloat()
                val aG = albRgb[1].toDouble().pow(1.8).toFloat()
                val aB = albRgb[2].toDouble().pow(1.8).toFloat()
                val lR = toneMap(aR * shade)
                val lG = toneMap(aG * shade)
                val lB = toneMap(aB * shade)
                luma[row + px] = 0.299f * lR + 0.587f * lG + 0.114f * lB
                mu0Out[row + px] = mu0Macro.coerceIn(0f, 1f)
            }
        }
        return RenderedDisc(luma, mu0Out)
    }

    /** Ultra-fast grayscale lunar disc renderer for ZNCC alignment search. */
    private fun renderLumaFast(
        out: FloatArray,
        size: Int,
        cx: Float,
        cy: Float,
        radius: Float,
        phaseDeg: Float,
        rotDeg: Float,
        libLonDeg: Float,
        libLatDeg: Float
    ) = renderLumaFast(out, size, cx, cy, radius, radius, phaseDeg, rotDeg, libLonDeg, libLatDeg)

    private fun renderLumaFast(
        out: FloatArray,
        size: Int,
        cx: Float,
        cy: Float,
        radiusX: Float,
        radiusY: Float,
        phaseDeg: Float,
        rotDeg: Float,
        libLonDeg: Float,
        libLatDeg: Float
    ) {
        val tw = searchAlbedo.width
        val th = searchAlbedo.height
        val lonHalf = atlas.lonHalfDeg
        val cr = cos(Math.toRadians(rotDeg.toDouble())).toFloat()
        val sr = sin(Math.toRadians(rotDeg.toDouble())).toFloat()
        val clon = cos(Math.toRadians(libLonDeg.toDouble())).toFloat()
        val slon = sin(Math.toRadians(libLonDeg.toDouble())).toFloat()
        val clat = cos(Math.toRadians(libLatDeg.toDouble())).toFloat()
        val slat = sin(Math.toRadians(libLatDeg.toDouble())).toFloat()
        val pa = Math.toRadians(phaseDeg.toDouble())
        val lx = sin(pa).toFloat()
        val ly = 0f
        val lz = cos(pa).toFloat()

        for (py in 0 until size) {
            val y = -(py - cy) / radiusY
            val y2 = y * y
            val row = py * size
            for (px in 0 until size) {
                val x = (px - cx) / radiusX
                val r2 = x * x + y2
                if (r2 >= 1f) {
                    out[row + px] = 0f
                    continue
                }
                val z = sqrt(1f - r2)
                val xr = cr * x - sr * y
                val yr = sr * x + cr * y
                val xm = clon * xr + slon * z
                val zm0 = -slon * xr + clon * z
                val ym = clat * yr - slat * zm0
                val zm = slat * yr + clat * zm0

                val latDeg = Math.toDegrees(asin(ym.coerceIn(-1f, 1f).toDouble())).toFloat()
                val lonDeg = Math.toDegrees(atan2(xm.toDouble(), zm.toDouble())).toFloat()
                val ui = (((lonDeg + lonHalf) / (2f * lonHalf)) * (tw - 1)).roundToInt().coerceIn(0, tw - 1)
                val vi = (((90f - latDeg) / 180f) * (th - 1)).roundToInt().coerceIn(0, th - 1)
                val c = searchAlbedo.pixels[vi * tw + ui]
                val alb = (0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)) / 255f

                val mu0 = xm * lx + ym * ly + zm * lz
                val gate = ((mu0 + 0.025f) / 0.075f).coerceIn(0f, 1f)
                val ls = ((2f * max(0f, mu0)) / (max(0f, mu0) + 0.90f * max(0.14f, zm) + 1e-4f)).coerceIn(0f, 1.65f)
                val albLin = alb.toDouble().pow(1.8).toFloat()
                val lit = albLin * ls * gate * 1.08f
                out[row + px] = toneMap(lit)
            }
        }
    }

    private fun maskedZncc(a: FloatArray, b: FloatArray, mask: BooleanArray): Float {
        var sa = 0.0; var sb = 0.0; var n = 0
        for (i in mask.indices) {
            if (mask[i]) { sa += a[i]; sb += b[i]; n++ }
        }
        if (n < 32) return -1f
        val ma = sa / n; val mb = sb / n
        var num = 0.0; var da = 0.0; var db = 0.0
        for (i in mask.indices) {
            if (!mask[i]) continue
            val x = a[i] - ma
            val y = b[i] - mb
            num += x * y
            da += x * x
            db += y * y
        }
        val den = sqrt(da * db)
        return if (den > 1e-6) (num / den).toFloat() else -1f
    }
}
