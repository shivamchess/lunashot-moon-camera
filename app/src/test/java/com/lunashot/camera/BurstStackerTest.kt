package com.lunashot.camera

import com.lunashot.camera.lunar.BurstStacker
import com.lunashot.camera.lunar.PixelImage
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class BurstStackerTest {

    private fun buildCleanDisc(w: Int = 200, h: Int = 200, cx: Float = 100f, cy: Float = 100f, r: Float = 55f): PixelImage {
        val img = PixelImage(w, h, IntArray(w * h) { PixelImage.packRgb(0.02f, 0.02f, 0.03f) })
        for (y in 0 until h) {
            for (x in 0 until w) {
                val dx = (x - cx) / r
                val dy = (y - cy) / r
                if (dx * dx + dy * dy <= 1f) {
                    val v = (0.55f + 0.25f * sin(dx * 7f) * sin(dy * 6f)).coerceIn(0.15f, 0.95f)
                    img.setPixel(x, y, PixelImage.packRgb(v, v, v))
                }
            }
        }
        return img
    }

    private fun addNoise(src: PixelImage, std: Float, seed: Int): PixelImage {
        val rng = Random(seed)
        val out = IntArray(src.pixels.size)
        for (i in out.indices) {
            val c = src.pixels[i]
            val n = ((rng.nextDouble() + rng.nextDouble() + rng.nextDouble() - 1.5) * 2.0 * std).toFloat()
            val r = ((c shr 16) and 0xFF) / 255f + n
            val g = ((c shr 8) and 0xFF) / 255f + n
            val b = (c and 0xFF) / 255f + n
            out[i] = PixelImage.packRgb(r, g, b)
        }
        return PixelImage(src.width, src.height, out)
    }

    private fun rmse(a: PixelImage, b: PixelImage): Float {
        var sum = 0.0
        for (i in a.pixels.indices) {
            val d = a.lumaAt(i % a.width, i / a.width) - b.lumaAt(i % b.width, i / b.width)
            sum += d * d
        }
        return sqrt(sum / a.pixels.size).toFloat()
    }

    @Test
    fun `aligns shifted noisy burst and lowers RMSE while rejecting blurry frame`() {
        val gt = buildCleanDisc(cx = 100f, cy = 100f)
        val f0 = addNoise(gt, 0.06f, 1)
        val f1 = addNoise(buildCleanDisc(cx = 104f, cy = 97f), 0.06f, 2)
        val f2 = addNoise(buildCleanDisc(cx = 96f, cy = 103f), 0.06f, 3)
        val f3 = addNoise(buildCleanDisc(cx = 102f, cy = 102f), 0.06f, 4)
        val blurry = buildCleanDisc(cx = 100f, cy = 100f).gaussianBlur(6.5f)

        val res = BurstStacker.stack(listOf(blurry, f0, f1, f2, f3), 100f, 100f, 55f)
        val singleErr = rmse(gt, f0)
        val stackedErr = rmse(gt, res.image)
        println("BurstStacker -> used=${res.framesUsed}, rejected=${res.framesRejected}, meanShift=${res.meanShiftPx}, singleRMSE=$singleErr, stackRMSE=$stackedErr")

        assertTrue("Expected at least 3 sharp aligned frames used, got ${res.framesUsed}", res.framesUsed >= 3)
        assertTrue("Blurry decoy should be rejected", res.framesRejected >= 1)
        assertTrue("Stacked RMSE ($stackedErr) must beat single frame RMSE ($singleErr)", stackedErr < singleErr * 0.85f)
    }
}
