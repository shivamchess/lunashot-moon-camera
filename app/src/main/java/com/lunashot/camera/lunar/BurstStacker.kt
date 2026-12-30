package com.lunashot.camera.lunar

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class StackResult(
    val image: PixelImage,
    val framesUsed: Int,
    val framesRejected: Int,
    val meanShiftPx: Float
)

/**
 * Lucky-imaging multi-frame alignment & sigma-clipped stacking engine.
 * Eliminates high-ISO sensor grain and mild atmospheric shimmer before crater restoration.
 */
object BurstStacker {

    fun stack(
        frames: List<PixelImage>,
        centerX: Float? = null,
        centerY: Float? = null,
        radiusPx: Float? = null,
        maxSearchShiftPx: Int = 18
    ): StackResult {
        require(frames.isNotEmpty()) { "BurstStacker needs at least 1 frame" }
        if (frames.size == 1) return StackResult(frames[0], 1, 0, 0f)

        val w = frames[0].width
        val h = frames[0].height
        val compatible = frames.filter { it.width == w && it.height == h }
        if (compatible.size == 1) return StackResult(compatible[0], 1, frames.size - 1, 0f)

        val cx = centerX ?: (w * 0.5f)
        val cy = centerY ?: (h * 0.5f)
        val r = radiusPx ?: (min(w, h) * 0.35f)

        // 1. Rank frames by sharpness inside the lunar disc region
        val scored = compatible.mapIndexed { idx, img ->
            val sharpness = img.computeSharpness(cx, cy, r)
            Triple(idx, img, sharpness)
        }.sortedByDescending { it.third }

        val bestSharpness = scored[0].third.coerceAtLeast(1e-3f)
        val ref = scored[0].second
        val refLuma = ref.toLumaArray()

        // Define compact template window centered on the Moon
        val winHalf = min(max(24, (r * 0.85f).roundToInt()), min(w, h) / 2 - maxSearchShiftPx - 2)
        if (winHalf < 12) {
            return StackResult(ref, 1, compatible.size - 1, 0f)
        }
        val tx0 = (cx - winHalf).roundToInt().coerceIn(maxSearchShiftPx + 1, w - winHalf * 2 - maxSearchShiftPx - 1)
        val ty0 = (cy - winHalf).roundToInt().coerceIn(maxSearchShiftPx + 1, h - winHalf * 2 - maxSearchShiftPx - 1)
        val tw = winHalf * 2
        val th = winHalf * 2

        val aligned = ArrayList<Pair<PixelImage, Float>>() // image + weight
        val shifts = ArrayList<Pair<Float, Float>>()
        aligned.add(ref to 1.0f)
        shifts.add(0f to 0f)
        var rejected = 0

        for (i in 1 until scored.size) {
            val (_, img, sharpness) = scored[i]
            // Reject heavily motion-blurred frames
            if (sharpness < bestSharpness * 0.52f) {
                rejected++
                continue
            }
            val luma = img.toLumaArray()
            val (dx, dy, corr) = findBestShift(refLuma, luma, w, h, tx0, ty0, tw, th, maxSearchShiftPx)
            if (corr < 0.72f) {
                rejected++
                continue
            }
            val weight = (sharpness / bestSharpness).coerceIn(0.45f, 1.0f)
            aligned.add(shiftImageBilinear(img, -dx, -dy) to weight)
            shifts.add(dx to dy)
        }

        if (aligned.size == 1) {
            return StackResult(ref, 1, rejected, 0f)
        }

        // 2. Sigma-clipped weighted mean per channel (suppresses cosmic rays / hot pixels / transient specs)
        val n = aligned.size
        val out = IntArray(w * h)
        val rs = FloatArray(n)
        val gs = FloatArray(n)
        val bs = FloatArray(n)
        val ws = FloatArray(n) { aligned[it].second }

        for (p in 0 until w * h) {
            var mr = 0f; var mg = 0f; var mb = 0f; var wSum = 0f
            for (k in 0 until n) {
                val c = aligned[k].first.pixels[p]
                val rVal = ((c shr 16) and 0xFF) / 255f
                val gVal = ((c shr 8) and 0xFF) / 255f
                val bVal = (c and 0xFF) / 255f
                rs[k] = rVal; gs[k] = gVal; bs[k] = bVal
                val wk = ws[k]
                mr += rVal * wk; mg += gVal * wk; mb += bVal * wk
                wSum += wk
            }
            mr /= wSum; mg /= wSum; mb /= wSum

            if (n >= 3) {
                var fr = 0f; var fg = 0f; var fb = 0f; var fw = 0f
                for (k in 0 until n) {
                    val dr = abs(rs[k] - mr)
                    val dg = abs(gs[k] - mg)
                    val db = abs(bs[k] - mb)
                    // Reject outlier pixel deviating strongly from weighted mean
                    if (dr + dg + db < 0.24f) {
                        val wk = ws[k]
                        fr += rs[k] * wk; fg += gs[k] * wk; fb += bs[k] * wk
                        fw += wk
                    }
                }
                if (fw > 0f) {
                    mr = fr / fw; mg = fg / fw; mb = fb / fw
                }
            }
            out[p] = PixelImage.packRgb(mr, mg, mb)
        }

        val meanShift = shifts.drop(1).map { sqrt(it.first * it.first + it.second * it.second) }.average().toFloat()
        return StackResult(PixelImage(w, h, out), aligned.size, rejected, meanShift)
    }

    private data class ShiftEstimate(val dx: Float, val dy: Float, val corr: Float)

    /**
     * Coarse-to-fine Normalized Cross-Correlation (NCC) shift search with sub-pixel refinement.
     */
    private fun findBestShift(
        ref: FloatArray,
        mov: FloatArray,
        w: Int,
        h: Int,
        tx0: Int,
        ty0: Int,
        tw: Int,
        th: Int,
        maxShift: Int
    ): ShiftEstimate {
        // Subsample template stride=2 for speed on mobile CPU
        val step = 2
        var bestDx = 0
        var bestDy = 0
        var bestScore = -1f

        val coarseStep = if (maxShift >= 8) 2 else 1
        for (dy in -maxShift..maxShift step coarseStep) {
            for (dx in -maxShift..maxShift step coarseStep) {
                val c = computeZncc(ref, mov, w, h, tx0, ty0, tw, th, dx, dy, step)
                if (c > bestScore) {
                    bestScore = c
                    bestDx = dx
                    bestDy = dy
                }
            }
        }

        // Fine 1-px integer neighborhood
        var fineDx = bestDx
        var fineDy = bestDy
        var fineScore = bestScore
        for (dy in (bestDy - coarseStep)..(bestDy + coarseStep)) {
            for (dx in (bestDx - coarseStep)..(bestDx + coarseStep)) {
                if (abs(dx) > maxShift || abs(dy) > maxShift) continue
                val c = computeZncc(ref, mov, w, h, tx0, ty0, tw, th, dx, dy, step)
                if (c > fineScore) {
                    fineScore = c
                    fineDx = dx
                    fineDy = dy
                }
            }
        }

        // Sub-pixel parabolic refinement along X and Y independently
        val cxL = computeZncc(ref, mov, w, h, tx0, ty0, tw, th, fineDx - 1, fineDy, step)
        val cxR = computeZncc(ref, mov, w, h, tx0, ty0, tw, th, fineDx + 1, fineDy, step)
        val denomX = (cxL - 2f * fineScore + cxR)
        val subX = if (abs(denomX) > 1e-4f) (0.5f * (cxL - cxR) / denomX).coerceIn(-0.5f, 0.5f) else 0f

        val cyU = computeZncc(ref, mov, w, h, tx0, ty0, tw, th, fineDx, fineDy - 1, step)
        val cyD = computeZncc(ref, mov, w, h, tx0, ty0, tw, th, fineDx, fineDy + 1, step)
        val denomY = (cyU - 2f * fineScore + cyD)
        val subY = if (abs(denomY) > 1e-4f) (0.5f * (cyU - cyD) / denomY).coerceIn(-0.5f, 0.5f) else 0f

        return ShiftEstimate(fineDx + subX, fineDy + subY, fineScore)
    }

    private fun computeZncc(
        ref: FloatArray,
        mov: FloatArray,
        w: Int,
        h: Int,
        tx0: Int,
        ty0: Int,
        tw: Int,
        th: Int,
        dx: Int,
        dy: Int,
        step: Int
    ): Float {
        var sr = 0.0; var sm = 0.0
        var count = 0
        var y = ty0
        val yMax = ty0 + th
        val xMax = tx0 + tw
        while (y < yMax) {
            val my = y + dy
            if (my in 0 until h) {
                var x = tx0
                while (x < xMax) {
                    val mx = x + dx
                    if (mx in 0 until w) {
                        sr += ref[y * w + x]
                        sm += mov[my * w + mx]
                        count++
                    }
                    x += step
                }
            }
            y += step
        }
        if (count < 16) return -1f
        val mr = sr / count
        val mm = sm / count
        var num = 0.0; var dr = 0.0; var dm = 0.0
        y = ty0
        while (y < yMax) {
            val my = y + dy
            if (my in 0 until h) {
                var x = tx0
                while (x < xMax) {
                    val mx = x + dx
                    if (mx in 0 until w) {
                        val a = ref[y * w + x] - mr
                        val b = mov[my * w + mx] - mm
                        num += a * b
                        dr += a * a
                        dm += b * b
                    }
                    x += step
                }
            }
            y += step
        }
        val den = sqrt(dr * dm)
        return if (den > 1e-6) (num / den).toFloat() else -1f
    }

    private fun shiftImageBilinear(src: PixelImage, shiftX: Float, shiftY: Float): PixelImage {
        val out = IntArray(src.width * src.height)
        val rgb = FloatArray(3)
        for (y in 0 until src.height) {
            val row = y * src.width
            val sy = y - shiftY
            for (x in 0 until src.width) {
                src.sampleBilinearRgb(x - shiftX, sy, rgb)
                out[row + x] = PixelImage.packRgb(rgb[0], rgb[1], rgb[2])
            }
        }
        return PixelImage(src.width, src.height, out)
    }
}
