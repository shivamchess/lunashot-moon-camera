package com.lunashot.camera.lunar

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class MoonDetection(
    val detected: Boolean,
    val confidence: Float,
    val centerX: Float,           // in original image pixels
    val centerY: Float,           // in original image pixels
    val radiusPx: Float,          // full lunar disc radius in original image pixels
    val estimatedIllumination: Float,
    val estimatedTerminatorAngleDeg: Float,
    val isBlownOut: Boolean,
    val litRightLikely: Boolean,
    val skyLuma: Float,
    val moonPeakLuma: Float,
    val interiorTextureStd: Float,
    val reason: String
) {
    val left: Float get() = centerX - radiusPx
    val top: Float get() = centerY - radiusPx
    val right: Float get() = centerX + radiusPx
    val bottom: Float get() = centerY + radiusPx

    companion object {
        fun none(reason: String, skyLuma: Float = 0f, peakLuma: Float = 0f) = MoonDetection(
            detected = false,
            confidence = 0f,
            centerX = 0f,
            centerY = 0f,
            radiusPx = 0f,
            estimatedIllumination = 0f,
            estimatedTerminatorAngleDeg = 0f,
            isBlownOut = false,
            litRightLikely = true,
            skyLuma = skyLuma,
            moonPeakLuma = peakLuma,
            interiorTextureStd = 0f,
            reason = reason
        )
    }
}

/**
 * Automatic multi-phase Moon detector.
 *
 * Works on live CameraX Y-plane grayscale buffers (<10 ms per frame) and full-res PixelImage photos.
 * Supports Full, Gibbous, Quarter, and Crescent moons while rejecting:
 * - Daylight / flat bright sky / indoor walls
 * - Tiny pinpoint stars or distant LED streetlights
 * - Irregular bright clouds
 * - Pure flat uniform white lamps (when large enough to expect lunar maria texture)
 */
object MoonDetector {

    fun detect(image: PixelImage, maxAnalysisDim: Int = 260): MoonDetection {
        val scale = min(1f, maxAnalysisDim.toFloat() / max(image.width, image.height))
        val aw = max(32, (image.width * scale).roundToInt())
        val ah = max(32, (image.height * scale).roundToInt())
        val luma = FloatArray(aw * ah)
        val sx = image.width.toFloat() / aw
        val sy = image.height.toFloat() / ah

        for (y in 0 until ah) {
            val origY = min(image.height - 1, (y * sy).toInt())
            val srcRow = origY * image.width
            val dstRow = y * aw
            for (x in 0 until aw) {
                val origX = min(image.width - 1, (x * sx).toInt())
                val c = image.pixels[srcRow + origX]
                luma[dstRow + x] = (
                    0.299f * ((c shr 16) and 0xFF) +
                        0.587f * ((c shr 8) and 0xFF) +
                        0.114f * (c and 0xFF)
                    ) / 255f
            }
        }
        val det = detectFromLuma(luma, aw, ah, image.width, image.height)
        if (!det.detected) return det

        // Reject brightly colored indoor walls, cyan/blue paint, green LEDs, or magenta lamps.
        // Real Moon is silver/white/cream/warm-amber/harvest-red (G stays near or between R and B).
        var sumR = 0.0; var sumG = 0.0; var sumB = 0.0; var cnt = 0
        val rMax = det.radiusPx * 0.85f
        val r2Max = rMax * rMax
        val step = max(1, (det.radiusPx / 18f).toInt())
        var y = max(0, (det.centerY - rMax).toInt())
        val yEnd = min(image.height - 1, (det.centerY + rMax).toInt())
        val xStart = max(0, (det.centerX - rMax).toInt())
        val xEnd = min(image.width - 1, (det.centerX + rMax).toInt())
        while (y <= yEnd) {
            val dy = y - det.centerY
            var x = xStart
            while (x <= xEnd) {
                val dx = x - det.centerX
                if (dx * dx + dy * dy <= r2Max) {
                    val c = image.getPixel(x, y)
                    val rr = ((c shr 16) and 0xFF) / 255.0
                    val gg = ((c shr 8) and 0xFF) / 255.0
                    val bb = (c and 0xFF) / 255.0
                    val lum = 0.299 * rr + 0.587 * gg + 0.114 * bb
                    if (lum > 0.25) {
                        sumR += rr; sumG += gg; sumB += bb; cnt++
                    }
                }
                x += step
            }
            y += step
        }
        if (cnt >= 16) {
            val mr = (sumR / cnt).toFloat()
            val mg = (sumG / cnt).toFloat()
            val mb = (sumB / cnt).toFloat()
            val stronglyBlue = mb > mr * 1.24f && mb > mg * 1.12f
            val stronglyGreen = mg > mr * 1.20f && mg > mb * 1.20f
            val stronglyMagenta = mr > mg * 1.32f && mb > mg * 1.25f
            if (stronglyBlue || stronglyGreen || stronglyMagenta) {
                return MoonDetection.none("Non-lunar color cast", det.skyLuma, det.moonPeakLuma)
            }
        }
        return det
    }

    fun detectFromLuma(
        luma: FloatArray,
        aw: Int,
        ah: Int,
        origW: Int = aw,
        origH: Int = ah
    ): MoonDetection {
        if (aw < 24 || ah < 24) return MoonDetection.none("Frame too small")

        // 1. Estimate dark-sky statistics via fast histogram (256 bins) + border pixels
        // Using border/p15 handles tight 30x-100x zoom shots where the Moon fills >50% of the frame!
        val hist = IntArray(256)
        for (v in luma) {
            hist[(v * 255f).toInt().coerceIn(0, 255)]++
        }
        val total = luma.size
        val p15 = percentileFromHist(hist, total, 0.15f)
        val borderLuma = estimateBorderMedian(luma, aw, ah)
        val skyMedian = min(p15, borderLuma)
        val p90 = percentileFromHist(hist, total, 0.90f)
        val p995 = percentileFromHist(hist, total, 0.995f)
        val peak = percentileFromHist(hist, total, 0.9995f)

        // Reject bright daylight or flat white indoor frames (border + dark tail both bright!)
        if (borderLuma > 0.42f && p15 > 0.36f) {
            return MoonDetection.none("Sky/background too bright (${(skyMedian * 100).toInt()}%)", skyMedian, peak)
        }
        if (skyMedian > 0.38f) {
            return MoonDetection.none("Sky/background too bright (${(skyMedian * 100).toInt()}%)", skyMedian, peak)
        }
        val contrast = peak - skyMedian
        if (contrast < 0.25f || p995 - skyMedian < 0.14f) {
            return MoonDetection.none("No high-contrast celestial object", skyMedian, peak)
        }
        // Reject frames where nearly the entire sky including border is flat-bright
        if (p90 > 0.65f && borderLuma > 0.32f) {
            return MoonDetection.none("Broad bright region (cloud/wall)", skyMedian, peak)
        }

        // Smooth slightly to kill hot pixels/stars before connected-component search
        val primary = detectWithSmoothedMask(luma, aw, ah, origW, origH, skyMedian, peak, contrast, sigma = 1.0f)
        if (primary != null) return primary

        // Fallback pass: gently bridge thin dark tree branches or powerlines crossing the Moon disc
        val bridged = detectWithSmoothedMask(luma, aw, ah, origW, origH, skyMedian, peak, contrast, sigma = 6.2f)
        return bridged ?: MoonDetection.none("No moon disc found", skyMedian, peak)
    }

    private fun detectWithSmoothedMask(
        luma: FloatArray,
        aw: Int,
        ah: Int,
        origW: Int,
        origH: Int,
        skyMedian: Float,
        peak: Float,
        contrast: Float,
        sigma: Float
    ): MoonDetection? {
        val smooth = blurFloat2D(luma, aw, ah, sigma)

        // Adaptive threshold catching lit lunar maria without swallowing dim twilight glow
        val threshold = (skyMedian + max(0.14f, contrast * if (sigma > 2f) 0.18f else 0.28f)).coerceIn(0.11f, 0.72f)
        val visited = BooleanArray(aw * ah)
        val queue = IntArray(aw * ah)
        val minArea = max(48, (min(aw, ah) * min(aw, ah) * 0.0012f).toInt())
        val maxArea = (aw * ah * 0.72f).toInt()

        var best: MoonDetection? = null
        var bestScore = 0f

        for (start in smooth.indices) {
            if (visited[start] || smooth[start] < threshold) continue
            // BFS flood fill
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            var minX = aw; var maxX = 0; var minY = ah; var maxY = 0
            var sumX = 0.0; var sumY = 0.0; var sumW = 0.0
            var saturatedCount = 0
            val compPixels = ArrayList<Int>(256)

            while (head < tail) {
                val idx = queue[head++]
                val py = idx / aw
                val px = idx % aw
                val w = (smooth[idx] - threshold + 0.05f).toDouble()
                sumX += px * w
                sumY += py * w
                sumW += w
                if (smooth[idx] > 0.96f) saturatedCount++
                if (px < minX) minX = px
                if (px > maxX) maxX = px
                if (py < minY) minY = py
                if (py > maxY) maxY = py
                compPixels.add(idx)

                // 4-neighbors (fast & clean)
                if (px > 0) {
                    val n = idx - 1
                    if (!visited[n] && smooth[n] >= threshold) { visited[n] = true; queue[tail++] = n }
                }
                if (px < aw - 1) {
                    val n = idx + 1
                    if (!visited[n] && smooth[n] >= threshold) { visited[n] = true; queue[tail++] = n }
                }
                if (py > 0) {
                    val n = idx - aw
                    if (!visited[n] && smooth[n] >= threshold) { visited[n] = true; queue[tail++] = n }
                }
                if (py < ah - 1) {
                    val n = idx + aw
                    if (!visited[n] && smooth[n] >= threshold) { visited[n] = true; queue[tail++] = n }
                }
            }

            val area = compPixels.size
            if (area < minArea || area > maxArea) continue

            val bw = (maxX - minX + 1).toFloat()
            val bh = (maxY - minY + 1).toFloat()
            val maxSpan = max(bw, bh)
            val minSpan = min(bw, bh)
            // Aspect ratio can go down to ~0.16 for very thin crescents!
            // Check each span against its OWN frame axis so tight portrait half-moons aren't rejected.
            val spanCap = if (sigma > 2f) 0.98f else 0.96f
            if (minSpan < 5f || bw > aw * spanCap || bh > ah * spanCap) continue
            val aspect = minSpan / maxSpan
            if (aspect < 0.16f) continue

            // Reject walls, ceilings, windows, and doorways heavily clipped by the frame edges
            val touchesLeft = minX <= 1
            val touchesRight = maxX >= aw - 2
            val touchesTop = minY <= 1
            val touchesBottom = maxY >= ah - 2
            val edgesTouched = (if (touchesLeft) 1 else 0) + (if (touchesRight) 1 else 0) +
                (if (touchesTop) 1 else 0) + (if (touchesBottom) 1 else 0)
            if (edgesTouched >= 2) continue

            // Extract boundary pixels of the component and measure how much hugs the frame border
            val boundaryX = ArrayList<Float>(128)
            val boundaryY = ArrayList<Float>(128)
            var borderBoundaryCount = 0
            for (idx in compPixels) {
                val py = idx / aw
                val px = idx % aw
                val onEdge = px == 0 || px == aw - 1 || py == 0 || py == ah - 1
                val isBorder = onEdge ||
                    smooth[idx - 1] < threshold || smooth[idx + 1] < threshold ||
                    smooth[idx - aw] < threshold || smooth[idx + aw] < threshold
                if (isBorder) {
                    boundaryX.add(px.toFloat())
                    boundaryY.add(py.toFloat())
                    if (onEdge) borderBoundaryCount++
                }
            }
            if (boundaryX.size < 16) continue
            val borderPixelRatio = borderBoundaryCount.toFloat() / boundaryX.size
            if (borderPixelRatio > 0.12f) continue

            // Outer-arc circle fit! For gibbous/quarter/crescent, the concave terminator sits inside
            // the enclosing sphere; fitting the outer arc recovers the TRUE lunar disc center & radius.
            val cx0 = (sumX / sumW).toFloat()
            val cy0 = (sumY / sumW).toFloat()
            val circle = fitOuterArcCircle(boundaryX, boundaryY, cx0, cy0, maxSpan * 0.5f, minX, maxX, minY, maxY, aspect)
                ?: continue

            val cx = circle.cx
            val cy = circle.cy
            val r = circle.radius
            if (r < 5.5f || r > min(aw, ah) * 0.51f) continue

            // Check fraction of boundary points that lie on the fitted circular outer arc
            var arcInliers = 0
            var totalErr = 0f
            var edgeInlierCount = 0
            val tol = max(1.6f, r * 0.10f)
            for (i in boundaryX.indices) {
                val d = hypot(boundaryX[i] - cx, boundaryY[i] - cy)
                val err = abs(d - r)
                if (err <= tol) {
                    arcInliers++
                    totalErr += err
                    edgeInlierCount++
                }
            }
            val arcFraction = arcInliers.toFloat() / boundaryX.size
            val meanArcErrRatio = if (edgeInlierCount > 0) (totalErr / edgeInlierCount) / r else 1f

            // Ensure bright pixels stay tightly inside the fitted circle (rejects jagged clouds & diagonal walls!)
            var outsideCount = 0
            for (idx in compPixels) {
                val py = idx / aw
                val px = idx % aw
                if (hypot(px - cx, py - cy) > r * 1.13f) outsideCount++
            }
            val outsideRatio = outsideCount.toFloat() / area
            val maxOutside = if (aspect >= 0.72f) 0.07f else 0.10f
            if (outsideRatio > maxOutside) continue

            // Estimate dark sky annulus surrounding the Moon disc (1.20R .. 1.58R)
            var skyRingSum = 0.0
            var skyRingSqSum = 0.0
            var skyRingCount = 0
            var skyRingDarkCount = 0
            val darkCutoff = max(0.24f, skyMedian + 0.18f)
            var moonSum = 0.0
            var moonSqSum = 0.0
            var moonCount = 0
            val rInner = r * 0.88f
            val rRing0 = r * 1.20f
            val rRing1 = r * 1.58f
            var litXSum = 0.0
            var litYSum = 0.0
            var litWeight = 0.0
            val xStart = max(0, (cx - rRing1).toInt())
            val xEnd = min(aw - 1, (cx + rRing1).toInt())
            val yStart = max(0, (cy - rRing1).toInt())
            val yEnd = min(ah - 1, (cy + rRing1).toInt())

            for (y in yStart..yEnd) {
                val dy = y - cy
                for (x in xStart..xEnd) {
                    val dx = x - cx
                    val d = hypot(dx, dy)
                    val v = luma[y * aw + x]
                    if (d in rRing0..rRing1) {
                        skyRingSum += v
                        skyRingSqSum += v * v
                        skyRingCount++
                        if (v <= darkCutoff) skyRingDarkCount++
                    } else if (d <= rInner && v >= threshold * 0.85f) {
                        moonSum += v
                        moonSqSum += v * v
                        moonCount++
                        val w = (v - skyMedian).coerceAtLeast(0f).toDouble()
                        litXSum += dx * w
                        litYSum += dy * w
                        litWeight += w
                    }
                }
            }

            if (moonCount < 18) continue
            val moonMean = (moonSum / moonCount).toFloat()
            val moonStd = sqrt(max(0.0, moonSqSum / moonCount - moonMean * moonMean)).toFloat()
            val skyRingMean = if (skyRingCount >= 12) (skyRingSum / skyRingCount).toFloat() else skyMedian
            val skyRingStd = if (skyRingCount >= 12) {
                sqrt(max(0.0, skyRingSqSum / skyRingCount - skyRingMean * skyRingMean)).toFloat()
            } else 0f
            val darkRingFrac = if (skyRingCount >= 12) skyRingDarkCount.toFloat() / skyRingCount else 1f
            val ringContrast = moonMean - skyRingMean

            // Clean partial-phase moons (half/gibbous/crescent) against pitch-black sky have
            // ~34-65% outer-arc boundary (the rest is the terminator chord) with razor-tight circle fit!
            val cleanPartialOnDarkSky = edgesTouched == 0 &&
                borderPixelRatio == 0f &&
                meanArcErrRatio <= 0.036f &&
                outsideRatio <= 0.03f &&
                darkRingFrac >= 0.85f &&
                skyRingMean <= 0.14f

            val minArcFraction = when {
                cleanPartialOnDarkSky -> 0.34f
                sigma > 2f -> 0.72f
                aspect >= 0.72f -> 0.58f
                else -> 0.36f
            }
            if (arcFraction < minArcFraction) continue
            val maxArcErr = when {
                sigma > 2f -> 0.060f
                aspect >= 0.72f -> 0.068f
                else -> 0.095f
            }
            if (meanArcErrRatio > maxArcErr) continue

            // Real Moon floats against either:
            // (a) predominantly dark night sky on ALL visible sides, OR
            // (b) razor-uniform twilight sky (rejects lit bedroom walls whose ringStd is large!)
            val darkSkyOk = ringContrast >= 0.22f && skyRingMean <= 0.28f && darkRingFrac >= 0.65f
            val uniformTwilightOk = edgesTouched == 0 &&
                borderPixelRatio == 0f &&
                ringContrast >= 0.36f &&
                skyRingMean <= 0.36f &&
                skyRingStd <= 0.050f &&
                arcFraction >= 0.85f &&
                meanArcErrRatio <= 0.048f &&
                outsideRatio <= 0.02f
            if (!darkSkyOk && !uniformTwilightOk) continue

            // Check fill fraction inside the fitted disc (estimated illumination!)
            val discArea = (PI * r * r).toFloat()
            val illumEst = (area.toFloat() / discArea).coerceIn(0.08f, 1.0f)

            // Reject bloated irregular clouds where fill > 1.20
            if (area.toFloat() / discArea > 1.20f) continue

            val satRatio = saturatedCount.toFloat() / area
            val isBlownOut = satRatio > 0.42f

            // Estimate terminator orientation from centroid offset of lit pixels relative to true circle center
            val offX = if (litWeight > 1e-4) (litXSum / litWeight).toFloat() else 0f
            val offY = if (litWeight > 1e-4) (litYSum / litWeight).toFloat() else 0f
            val termAngleDeg = if (hypot(offX, offY) > r * 0.04f) {
                Math.toDegrees(atan2(-offY.toDouble(), offX.toDouble())).toFloat()
            } else {
                0f
            }
            val litRight = offX >= -r * 0.02f

            // Multi-factor confidence score (rewards properly exposed real moons, not just clipped white discs)
            val contrastScore = ((ringContrast - 0.15f) / 0.24f).coerceIn(0f, 1f)
            val arcScore = if (cleanPartialOnDarkSky && illumEst < 0.82f) {
                ((arcFraction - 0.25f) / 0.35f).coerceIn(0.45f, 1f)
            } else {
                ((arcFraction - 0.36f) / 0.50f).coerceIn(0f, 1f)
            }
            val errScore = (1f - meanArcErrRatio / 0.10f).coerceIn(0f, 1f)
            val skyDarkScore = if (darkSkyOk) {
                ((1f - skyRingMean / 0.30f) * darkRingFrac).coerceIn(0f, 1f)
            } else {
                ((1f - skyRingStd / 0.08f) * 0.80f).coerceIn(0f, 0.80f)
            }
            val outsidePenalty = (1f - outsideRatio / 0.12f).coerceIn(0f, 1f)

            // Lunar maria texture score: a real exposed moon has non-trivial tonal variance (std > 0.035).
            val textureScore = when {
                moonStd >= 0.055f -> 1.0f
                moonStd >= 0.030f -> 0.55f + (moonStd - 0.030f) / 0.025f * 0.45f
                isBlownOut -> 0.65f
                else -> 0.18f
            }

            // Sharp outer boundary check: moon has crisp rim drop-off vs soft wall gradient
            var rimDropScore = 0.7f
            if (r >= 9f) {
                val innerSample = sampleRingPercentile(luma, aw, ah, cx, cy, r * 0.78f, 20, 0.80f)
                val outerSample = sampleRingPercentile(luma, aw, ah, cx, cy, r * 1.18f, 20, 0.50f)
                val drop = innerSample - outerSample
                rimDropScore = ((drop - 0.10f) / 0.36f).coerceIn(0f, 1f)
            }

            val sizeScore = ((r - 5f) / 14f).coerceIn(0.25f, 1f)

            var confidence = (
                0.24f * contrastScore +
                    0.20f * arcScore +
                    0.18f * errScore +
                    0.13f * skyDarkScore +
                    0.10f * textureScore +
                    0.08f * rimDropScore +
                    0.07f * outsidePenalty
                ) * (0.82f + 0.18f * sizeScore)

            if (r >= 14f && moonStd < 0.020f && !isBlownOut) {
                confidence *= 0.40f
            }

            val minConf = if (sigma > 2f) 0.80f else 0.76f
            if (confidence > bestScore && confidence >= minConf) {
                bestScore = confidence
                val scaleX = origW.toFloat() / aw
                val scaleY = origH.toFloat() / ah
                val scaleAvg = (scaleX + scaleY) * 0.5f
                best = MoonDetection(
                    detected = true,
                    confidence = confidence.coerceIn(0f, 0.99f),
                    centerX = cx * scaleX,
                    centerY = cy * scaleY,
                    radiusPx = r * scaleAvg,
                    estimatedIllumination = illumEst,
                    estimatedTerminatorAngleDeg = termAngleDeg,
                    isBlownOut = isBlownOut,
                    litRightLikely = litRight,
                    skyLuma = skyRingMean,
                    moonPeakLuma = peak,
                    interiorTextureStd = moonStd,
                    reason = if (isBlownOut) "Moon detected (high exposure — lowering EV)" else "Moon locked"
                )
            }
        }

        return best
    }

    private data class CircleFit(val cx: Float, val cy: Float, val radius: Float)

    /**
     * Fits the enclosing lunar sphere circle to the outer bright limb arc.
     * For full/gibbous discs this uses robust Kåsa fitting with iterative outlier trimming.
     * For quarter/crescent phases, searches symmetrically along the minor axis of the blob
     * because centroid vs bbox center can be nearly zero for a thin crescent!
     */
    private fun fitOuterArcCircle(
        bx: List<Float>,
        by: List<Float>,
        cx0: Float,
        cy0: Float,
        approxR: Float,
        minX: Int,
        maxX: Int,
        minY: Int,
        maxY: Int,
        aspect: Float
    ): CircleFit? {
        val bboxCx = (minX + maxX) * 0.5f
        val bboxCy = (minY + maxY) * 0.5f

        // Fast path for true full/near-full discs: verify Kåsa fit explains >=74% of the boundary.
        // Tilted half/gibbous moons can have a nearly square bbox (aspect ~0.96), so if Kåsa
        // leaves a large terminator mismatch we fall through to the 360° outer-arc search below.
        if (aspect >= 0.80f) {
            val fit = kasaFitRobust(bx, by, bboxCx, bboxCy, approxR)
            if (fit != null && fit.radius >= 5.5f) {
                val tolFull = max(1.6f, fit.radius * 0.10f)
                var inl = 0
                for (i in bx.indices) {
                    if (abs(hypot(bx[i] - fit.cx, by[i] - fit.cy) - fit.radius) <= tolFull) inl++
                }
                if (inl.toFloat() / bx.size >= 0.74f) return fit
            }
        }

        var bestFit: CircleFit? = null
        var bestScore = -1e9f
        val bw = (maxX - minX + 1).toFloat()
        val bh = (maxY - minY + 1).toFloat()
        val baseR = max(approxR, max(bw, bh) * 0.5f)
        val dists = FloatArray(bx.size)

        // Build candidate search axes:
        // - elongated blob (aspect < 0.80): symmetric minor-axis search + ±20° tilts
        // - near-square partial moon: full 360° sweep every 30° so ANY camera roll aligns!
        val axes = ArrayList<Pair<Float, Float>>(12)
        if (aspect >= 0.80f) {
            for (deg in 0 until 180 step 30) {
                val rad = Math.toRadians(deg.toDouble())
                axes.add(cos(rad).toFloat() to sin(rad).toFloat())
            }
        } else if (bw < bh * 0.92f) {
            axes.add(1f to 0f)
        } else if (bh < bw * 0.92f) {
            axes.add(0f to 1f)
        } else {
            val dirX = cx0 - bboxCx
            val dirY = cy0 - bboxCy
            val dirLen = hypot(dirX, dirY).coerceAtLeast(1e-3f)
            axes.add((dirX / dirLen) to (dirY / dirLen))
            axes.add(1f to 0f)
            axes.add(0f to 1f)
        }

        val maxStep = if (aspect >= 0.80f) 7 else 10
        val stepFrac = if (aspect >= 0.80f) 0.12f else 0.11f
        for ((nx, ny) in axes) {
            for (step in -maxStep..maxStep) {
                val shift = step * baseR * stepFrac
                val tx = bboxCx + nx * shift
                val ty = bboxCy + ny * shift
                var maxDist = 0f
                for (i in bx.indices) {
                    val d = hypot(bx[i] - tx, by[i] - ty)
                    dists[i] = d
                    if (d > maxDist) maxDist = d
                }
                val candR = maxDist
                if (candR < 5.5f || candR > baseR * 1.48f) continue

                val tol = max(1.8f, candR * 0.095f)
                var inliers = 0
                for (d in dists) {
                    if (abs(d - candR) <= tol) inliers++
                }
                val rPenalty = abs(candR - baseR) * 0.45f
                val score = inliers.toFloat() - rPenalty
                if (score > bestScore) {
                    bestScore = score
                    bestFit = CircleFit(tx, ty, candR)
                }
            }
        }

        val seed = bestFit ?: CircleFit(bboxCx, bboxCy, baseR)
        val tol = max(2.2f, seed.radius * 0.11f)
        val arcX = ArrayList<Float>()
        val arcY = ArrayList<Float>()
        for (i in bx.indices) {
            if (abs(hypot(bx[i] - seed.cx, by[i] - seed.cy) - seed.radius) <= tol) {
                arcX.add(bx[i])
                arcY.add(by[i])
            }
        }
        if (arcX.size >= 12) {
            val refined = kasaFit(arcX, arcY)
            if (refined != null && refined.radius in (baseR * 0.72f)..(baseR * 1.45f)) {
                return refined
            }
        }
        return seed
    }

    private fun kasaFitRobust(bx: List<Float>, by: List<Float>, cx0: Float, cy0: Float, r0: Float): CircleFit? {
        var inX = bx
        var inY = by
        var lastFit: CircleFit? = CircleFit(cx0, cy0, r0)
        repeat(2) {
            val fit = kasaFit(inX, inY) ?: return lastFit
            if (fit.radius <= 1f || !fit.radius.isFinite() || !fit.cx.isFinite() || !fit.cy.isFinite()) return lastFit
            lastFit = fit
            val tol = max(1.8f, fit.radius * 0.12f)
            val nextX = ArrayList<Float>(inX.size)
            val nextY = ArrayList<Float>(inY.size)
            for (i in inX.indices) {
                val d = hypot(inX[i] - fit.cx, inY[i] - fit.cy)
                if (d >= fit.radius - tol * 0.85f && d <= fit.radius + tol) {
                    nextX.add(inX[i])
                    nextY.add(inY[i])
                }
            }
            if (nextX.size < 12) return lastFit
            inX = nextX
            inY = nextY
        }
        return lastFit
    }

    private fun kasaFit(xs: List<Float>, ys: List<Float>): CircleFit? {
        val n = xs.size
        if (n < 6) return null
        var sx = 0.0; var sy = 0.0
        for (i in 0 until n) { sx += xs[i]; sy += ys[i] }
        val mx = sx / n; val my = sy / n

        var suu = 0.0; var suv = 0.0; var svv = 0.0
        var suuu = 0.0; var suvv = 0.0; var svvv = 0.0; var svuu = 0.0
        for (i in 0 until n) {
            val u = xs[i] - mx
            val v = ys[i] - my
            val uu = u * u
            val vv = v * v
            suu += uu; suv += u * v; svv += vv
            suuu += uu * u; suvv += u * vv
            svvv += vv * v; svuu += v * uu
        }
        val det = suu * svv - suv * suv
        if (abs(det) < 1e-6) return null
        val rhs1 = 0.5 * (suuu + suvv)
        val rhs2 = 0.5 * (svvv + svuu)
        val uc = (rhs1 * svv - rhs2 * suv) / det
        val vc = (suu * rhs2 - suv * rhs1) / det
        val r = sqrt(uc * uc + vc * vc + (suu + svv) / n)
        return CircleFit((uc + mx).toFloat(), (vc + my).toFloat(), r.toFloat())
    }

    private fun estimateBorderMedian(luma: FloatArray, w: Int, h: Int): Float {
        val samples = ArrayList<Float>((w + h) * 2)
        val stepX = max(1, w / 48)
        val stepY = max(1, h / 48)
        var x = 0
        while (x < w) {
            samples.add(luma[x])
            samples.add(luma[(h - 1) * w + x])
            x += stepX
        }
        var y = 0
        while (y < h) {
            samples.add(luma[y * w])
            samples.add(luma[y * w + (w - 1)])
            y += stepY
        }
        if (samples.isEmpty()) return 0f
        samples.sort()
        return samples[samples.size / 2]
    }

    private fun sampleRingPercentile(
        luma: FloatArray, w: Int, h: Int,
        cx: Float, cy: Float, radius: Float, samples: Int, p: Float
    ): Float {
        val vals = FloatArray(samples)
        for (i in 0 until samples) {
            val ang = (i.toDouble() / samples) * 2.0 * PI
            val px = (cx + cos(ang) * radius).roundToInt().coerceIn(0, w - 1)
            val py = (cy + sin(ang) * radius).roundToInt().coerceIn(0, h - 1)
            vals[i] = luma[py * w + px]
        }
        vals.sort()
        return vals[(samples * p).toInt().coerceIn(0, samples - 1)]
    }

    private fun percentileFromHist(hist: IntArray, total: Int, p: Float): Float {
        val target = (total * p).toInt().coerceIn(0, total - 1)
        var acc = 0
        for (i in hist.indices) {
            acc += hist[i]
            if (acc > target) return i / 255f
        }
        return 1f
    }
}

/**
 * Temporal hysteresis smoother so the viewfinder Moon Lock reticle glides smoothly without flickering.
 */
class MoonTracker {
    private var smoothed: MoonDetection? = null
    private var missCount = 0

    fun update(raw: MoonDetection): MoonDetection {
        if (raw.detected) {
            missCount = 0
            val prev = smoothed
            smoothed = if (prev == null || hypot(raw.centerX - prev.centerX, raw.centerY - prev.centerY) > raw.radiusPx * 1.4f) {
                raw
            } else {
                val a = 0.35f
                raw.copy(
                    centerX = prev.centerX + (raw.centerX - prev.centerX) * a,
                    centerY = prev.centerY + (raw.centerY - prev.centerY) * a,
                    radiusPx = prev.radiusPx + (raw.radiusPx - prev.radiusPx) * a,
                    confidence = prev.confidence + (raw.confidence - prev.confidence) * 0.4f
                )
            }
            return smoothed!!
        } else {
            missCount++
            if (missCount >= 4) {
                smoothed = null
                return raw
            }
            return smoothed ?: raw
        }
    }

    fun reset() {
        smoothed = null
        missCount = 0
    }
}
