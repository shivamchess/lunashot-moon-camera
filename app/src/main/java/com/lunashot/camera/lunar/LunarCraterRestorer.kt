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

data class LivePreviewMatch(
    val phaseDeg: Float,
    val rotDeg: Float,
    val correlation: Float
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

    // Small fast lookup caches for auto-alignment search & smooth live viewfinder preview
    private val searchAlbedo = atlas.albedo.resizeBilinear(210, 180)
    private val liveAlbedo = atlas.albedo.resizeBilinear(420, 360)
    private val liveNormal = atlas.normalMap.resizeBilinear(420, 360)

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

        // Safety gate: if correlation is extraordinarily low (<0.32), this was likely a non-moon object
        // (e.g. bright lamp/balloon) — do NOT blindly stamp craters onto a non-moon!
        if (bestCorr < 0.32f) {
            return CraterRestoreResult(
                fullImage, matchedPhase, matchedRot, cx, cy, r, bestCorr, false
            )
        }

        onProgress?.invoke("Synthesizing NASA LROC crater relief…", 0.55f)

        // 2. Fine center/radius adjustment at higher resolution (optional tiny 1px-level refinement)
        val refinedCx = localCx + alignResult.dx * (1f / alignScale)
        val refinedCy = localCy + alignResult.dy * (1f / alignScale)
        val refinedR = r * alignResult.radiusScale

        // 3. Render real high-res NASA LROC + LOLA moon disc into patch space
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
        val targetR = refinedR * rScale

        val nasaRender = renderMoonSphere(
            size = renderSize,
            cx = targetCx,
            cy = targetCy,
            radius = targetR,
            phaseDeg = matchedPhase,
            rotDeg = matchedRot,
            libLonDeg = libLon,
            libLatDeg = libLat,
            albedoTex = atlas.albedo,
            normalTex = atlas.normalMap,
            reliefBoost = 1.08f
        )

        onProgress?.invoke("Blending real craters & atmosphere…", 0.78f)

        // 4. Match atmospheric color tint & brightness (keeps silver/golden/harvest/blood moons authentic!)
        val tint = estimateAtmosphericTint(targetPatch, nasaRender, targetCx, targetCy, targetR)

        // 5. Tight local blur for foreground occlusion guard (preserves thin tree branches & clouds!)
        val origBlur = targetPatch.gaussianBlur(max(1.2f, targetR * 0.012f))
        val nasaBlur = nasaRender.gaussianBlur(max(1.2f, targetR * 0.012f))

        // Extract clean real-photo sky color median around perimeter to prevent halo ringing
        val blendedPatch = IntArray(renderSize * renderSize)
        val innerEdge = targetR * 0.955f
        val outerEdge = targetR * 1.015f
        val glowEdge = targetR * 1.24f

        for (y in 0 until renderSize) {
            val dy = y - targetCy
            val row = y * renderSize
            for (x in 0 until renderSize) {
                val dx = x - targetCx
                val dist = hypot(dx, dy)
                val idx = row + x
                val oCol = targetPatch.pixels[idx]
                val oR = ((oCol shr 16) and 0xFF) / 255f
                val oG = ((oCol shr 8) and 0xFF) / 255f
                val oB = (oCol and 0xFF) / 255f

                if (dist > glowEdge) {
                    blendedPatch[idx] = oCol
                    continue
                }

                // Tinted NASA real-crater pixel
                val nCol = nasaRender.pixels[idx]
                val nR = (((nCol shr 16) and 0xFF) / 255f) * tint.gainR
                val nG = (((nCol shr 8) and 0xFF) / 255f) * tint.gainG
                val nB = ((nCol and 0xFF) / 255f) * tint.gainB

                // Slight high-frequency micro-contrast enhancement from NASA over real low-frequency lighting
                val obCol = origBlur.pixels[idx]
                val nbCol = nasaBlur.pixels[idx]
                val obLuma = lumaOf(obCol)
                val nbLuma = lumaOf(nbCol) * tint.gainLuma

                // Smooth occlusion guard: preserves real dark tree branches, powerlines, and dense clouds
                // without creating a hard bright/dark notch right along the lunar terminator curve.
                val occWeight = if (nbLuma > 0.06f && dist < targetR * 0.97f) {
                    val ratio = obLuma / nbLuma.coerceAtLeast(0.05f)
                    when {
                        ratio < 0.28f -> 0.0f // solid dark tree branch / thick cloud!
                        ratio < 0.58f -> (ratio - 0.28f) / 0.30f
                        else -> 1.0f
                    }
                } else {
                    1.0f
                }

                // Radial mask: crisp full restoration inside disc, smooth cosine feather across limb
                val discMask = when {
                    dist <= innerEdge -> 1.0f
                    dist < outerEdge -> {
                        val t = (dist - innerEdge) / (outerEdge - innerEdge)
                        0.5f * (1f + cos(t * PI.toFloat()))
                    }
                    else -> 0.0f
                }

                // Blend strength scales with correlation confidence & user slider
                val confWeight = ((bestCorr - 0.30f) / 0.45f).coerceIn(0.45f, 1.0f)
                val blendW = (clampedStrength * confWeight * discMask * occWeight).coerceIn(0f, 1f)

                if (dist <= outerEdge) {
                    // Preserve real unlit night sky under darkened crescent half gently
                    val outR = oR * (1f - blendW) + nR.coerceIn(0f, 1f) * blendW
                    val outG = oG * (1f - blendW) + nG.coerceIn(0f, 1f) * blendW
                    val outB = oB * (1f - blendW) + nB.coerceIn(0f, 1f) * blendW
                    blendedPatch[idx] = PixelImage.packRgb(outR, outG, outB)
                } else {
                    // Mildly suppress excessive blurred halo glow just outside the sharpened limb
                    // so the crisp cratered rim floats cleanly against the dark night sky!
                    val gt = (dist - outerEdge) / (glowEdge - outerEdge)
                    val suppress = (1f - gt) * clampedStrength * 0.42f * (1f - tint.cloudiness)
                    val k = (1f - suppress).coerceIn(0.55f, 1f)
                    blendedPatch[idx] = PixelImage.packRgb(oR * k, oG * k, oB * k)
                }
            }
        }

        val patchResult = PixelImage(renderSize, renderSize, blendedPatch)

        // Composite back onto full image canvas (if upscaling crop, match down or return upscaled full image when small)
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
            matchedPhaseDeg = matchedPhase,
            matchedRotationDeg = LunarEphemeris.normalizeAngle180(matchedRot),
            matchedCenterX = patchX0 + refinedCx,
            matchedCenterY = patchY0 + refinedCy,
            matchedRadiusPx = refinedR,
            correlation = bestCorr,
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
        val lsx = sin(pa).toFloat()
        val lsy = 0f
        val lsz = cos(pa).toFloat()
        val lxr = cr * lsx - sr * lsy
        val lyr = sr * lsx + cr * lsy
        val lzm0 = -slon * lxr + clon * lsz
        val lx = clon * lxr + slon * lsz
        val ly = clat * lyr - slat * lzm0
        val lz = slat * lyr + clat * lzm0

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

    /**
     * Lightweight real-time orientation/phase matcher (~15-25 ms on mobile CPU) for Live Crater Preview.
     * Runs throttled inside CameraX ImageAnalysis so the live viewfinder stays smooth and cool.
     */
    fun matchLiveOrientationFast(
        luma: FloatArray,
        width: Int,
        height: Int,
        detection: MoonDetection,
        ephemerisHint: EphemerisSnapshot? = null
    ): LivePreviewMatch? {
        if (!detection.detected || detection.radiusPx < 4f) return null
        val libLon = ephemerisHint?.librationLonDeg ?: 0f
        val libLat = ephemerisHint?.librationLatDeg ?: 0f

        val margin = 1.18f
        val halfPatch = max(12, (detection.radiusPx * margin).roundToInt())
        val x0 = (detection.centerX - halfPatch).roundToInt()
        val y0 = (detection.centerY - halfPatch).roundToInt()
        val patchSize = halfPatch * 2

        val alignSize = 44
        val patchLuma = FloatArray(alignSize * alignSize)
        val mask = BooleanArray(alignSize * alignSize)
        val scale = patchSize.toFloat() / alignSize
        val cx = (detection.centerX - x0) / scale
        val cy = (detection.centerY - y0) / scale
        val r = detection.radiusPx / scale
        val r2Max = (r * 1.04f) * (r * 1.04f)

        for (ay in 0 until alignSize) {
            val sy = (y0 + ay * scale).roundToInt()
            val dy = ay - cy
            for (ax in 0 until alignSize) {
                val sx = (x0 + ax * scale).roundToInt()
                val idx = ay * alignSize + ax
                patchLuma[idx] = if (sx in 0 until width && sy in 0 until height) luma[sy * width + sx] else 0f
                val dx = ax - cx
                if (dx * dx + dy * dy <= r2Max) mask[idx] = true
            }
        }

        val estAbsPhase = abs(LunarEphemeris.phaseAngleFromIllumination(detection.estimatedIllumination, true))
        val candidatePhases = LinkedHashSet<Float>()
        ephemerisHint?.let { candidatePhases.add(it.phaseAngleDeg.coerceIn(-150f, 150f)) }
        candidatePhases.add(estAbsPhase.coerceIn(0f, 150f))
        candidatePhases.add((-estAbsPhase).coerceIn(-150f, 0f))
        if (detection.estimatedIllumination > 0.85f) candidatePhases.add(0f)

        val renderBuf = FloatArray(alignSize * alignSize)
        var bestPhase = ephemerisHint?.phaseAngleDeg ?: estAbsPhase
        var bestRot = 0f
        var bestCorr = -1f

        for (phase in candidatePhases) {
            for (rot in 0 until 360 step 24) {
                renderLumaFast(renderBuf, alignSize, cx, cy, r, phase, rot.toFloat(), libLon, libLat)
                val corr = maskedZncc(patchLuma, renderBuf, mask)
                if (corr > bestCorr) {
                    bestCorr = corr
                    bestPhase = phase
                    bestRot = rot.toFloat()
                }
            }
        }

        val seedRot = bestRot
        for (dr in intArrayOf(-16, -8, 8, 16)) {
            val rDeg = seedRot + dr
            renderLumaFast(renderBuf, alignSize, cx, cy, r, bestPhase, rDeg, libLon, libLat)
            val corr = maskedZncc(patchLuma, renderBuf, mask)
            if (corr > bestCorr) {
                bestCorr = corr
                bestRot = rDeg
            }
        }

        return if (bestCorr >= 0.40f) {
            LivePreviewMatch(
                phaseDeg = bestPhase,
                rotDeg = LunarEphemeris.normalizeAngle180(bestRot),
                correlation = bestCorr
            )
        } else null
    }

    /**
     * Renders a lightweight transparent-background NASA LROC/LOLA Moon disc for live viewfinder blending.
     * Alpha is 0 outside the lunar limb and feathers smoothly across [0.94R..1.00R].
     */
    fun renderLivePreviewDisc(
        size: Int = 224,
        phaseDeg: Float,
        rotDeg: Float,
        libLonDeg: Float = 0f,
        libLatDeg: Float = 0f
    ): PixelImage {
        val radius = size * LIVE_DISC_RADIUS_FRAC
        val cx = (size - 1) * 0.5f
        val cy = (size - 1) * 0.5f
        val base = renderMoonSphere(
            size = size,
            cx = cx,
            cy = cy,
            radius = radius,
            phaseDeg = phaseDeg,
            rotDeg = rotDeg,
            libLonDeg = libLonDeg,
            libLatDeg = libLatDeg,
            albedoTex = liveAlbedo,
            normalTex = liveNormal,
            reliefBoost = 1.10f
        )
        val innerR = 0.93f
        val out = IntArray(size * size)
        for (py in 0 until size) {
            val y = -(py - cy) / radius
            val y2 = y * y
            val row = py * size
            for (px in 0 until size) {
                val x = (px - cx) / radius
                val r = sqrt(x * x + y2)
                if (r >= 1.0f) {
                    out[row + px] = 0x00000000
                } else {
                    val alphaF = if (r <= innerR) 1f else {
                        val t = (r - innerR) / (1f - innerR)
                        0.5f * (1f + cos(t * PI.toFloat()))
                    }
                    val a = (alphaF * 255f).roundToInt().coerceIn(0, 255)
                    out[row + px] = (a shl 24) or (base.pixels[row + px] and 0x00FFFFFF)
                }
            }
        }
        return PixelImage(size, size, out)
    }

    private fun toneMap(v: Float): Float {
        val c = (v / (v * 0.35f + 0.72f)).coerceIn(0f, 1f)
        return c.toDouble().pow(1.0 / 1.9).toFloat()
    }

    companion object {
        const val LIVE_DISC_RADIUS_FRAC = 0.49f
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

        // Micro shift & conservative scale fit (avoid shrinking radius on blurred limbs!)
        val baseCorr = bestCorr
        for (dy in -2..2 step 1) {
            for (dx in -2..2 step 1) {
                renderLumaFast(renderBuf, size, cx + dx, cy + dy, radius, bestPhase, bestRot, libLon, libLat)
                val corr = maskedZncc(targetLuma, renderBuf, mask)
                if (corr > bestCorr) {
                    bestCorr = corr
                    bestDx = dx.toFloat()
                    bestDy = dy.toFloat()
                }
            }
        }
        val lockedDx = bestDx
        val lockedDy = bestDy
        for (rs in floatArrayOf(0.97f, 1.03f)) {
            renderLumaFast(renderBuf, size, cx + lockedDx, cy + lockedDy, radius * rs, bestPhase, bestRot, libLon, libLat)
            val corr = maskedZncc(targetLuma, renderBuf, mask)
            if (corr > baseCorr + 0.015f && corr > bestCorr + 0.010f) {
                bestCorr = corr
                bestRScale = rs
            }
        }

        return AlignMatch(bestPhase, bestRot, bestDx, bestDy, bestRScale, bestCorr)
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
        val lsx = sin(pa).toFloat()
        val lsz = cos(pa).toFloat()
        val lxr = cr * lsx
        val lyr = sr * lsx
        val lzm0 = -slon * lxr + clon * lsz
        val lx = clon * lxr + slon * lsz
        val ly = clat * lyr - slat * lzm0
        val lz = slat * lyr + clat * lzm0

        for (py in 0 until size) {
            val y = -(py - cy) / radius
            val y2 = y * y
            val row = py * size
            for (px in 0 until size) {
                val x = (px - cx) / radius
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

    private data class ColorTint(val gainR: Float, val gainG: Float, val gainB: Float, val gainLuma: Float, val cloudiness: Float)

    private fun estimateAtmosphericTint(
        realImg: PixelImage,
        nasaImg: PixelImage,
        cx: Float,
        cy: Float,
        radius: Float
    ): ColorTint {
        var rr = 0.0; var rg = 0.0; var rb = 0.0
        var nr = 0.0; var ng = 0.0; var nb = 0.0
        var count = 0
        var darkCloudCount = 0
        val r2 = (radius * 0.90f) * (radius * 0.90f)
        val step = max(1, (radius / 30f).toInt())

        var y = max(0, (cy - radius).toInt())
        val yEnd = min(realImg.height - 1, (cy + radius).toInt())
        val xStart = max(0, (cx - radius).toInt())
        val xEnd = min(realImg.width - 1, (cx + radius).toInt())

        while (y <= yEnd) {
            val dy = y - cy
            var x = xStart
            while (x <= xEnd) {
                val dx = x - cx
                if (dx * dx + dy * dy <= r2) {
                    val nc = nasaImg.pixels[y * nasaImg.width + x]
                    val nL = lumaOf(nc)
                    if (nL > 0.25f) {
                        val oc = realImg.pixels[y * realImg.width + x]
                        val oL = lumaOf(oc)
                        if (oL < nL * 0.48f) {
                            darkCloudCount++
                        } else {
                            rr += ((oc shr 16) and 0xFF) / 255.0
                            rg += ((oc shr 8) and 0xFF) / 255.0
                            rb += (oc and 0xFF) / 255.0
                            nr += ((nc shr 16) and 0xFF) / 255.0
                            ng += ((nc shr 8) and 0xFF) / 255.0
                            nb += (nc and 0xFF) / 255.0
                            count++
                        }
                    }
                }
                x += step
            }
            y += step
        }

        if (count < 24 || nr < 1.0) return ColorTint(1f, 1f, 1f, 1f, 0f)
        val rawGainR = (rr / nr).toFloat()
        val rawGainG = (rg / ng).toFloat()
        val rawGainB = (rb / nb).toFloat()
        val baseLuma = ((0.299f * rawGainR + 0.587f * rawGainG + 0.114f * rawGainB)).coerceIn(0.68f, 1.32f)

        // Preserve chromaticity ratio (amber/gold/blood moon!) while preventing blown-out white clipping
        val gR = (rawGainR).coerceIn(baseLuma * 0.65f, baseLuma * 1.48f).coerceIn(0.55f, 1.38f)
        val gG = (rawGainG).coerceIn(baseLuma * 0.65f, baseLuma * 1.35f).coerceIn(0.55f, 1.30f)
        val gB = (rawGainB).coerceIn(baseLuma * 0.52f, baseLuma * 1.32f).coerceIn(0.45f, 1.28f)
        val cloudiness = (darkCloudCount.toFloat() / max(1, count + darkCloudCount)).coerceIn(0f, 1f)
        return ColorTint(gR, gG, gB, baseLuma, cloudiness)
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

    private fun lumaOf(c: Int): Float =
        (0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)) / 255f
}
