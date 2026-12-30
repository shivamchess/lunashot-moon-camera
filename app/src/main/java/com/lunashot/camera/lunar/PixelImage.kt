package com.lunashot.camera.lunar

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure-Kotlin ARGB image container shared between Android runtime and JVM unit tests.
 * Pixels are packed as 0xAARRGGBB.
 */
class PixelImage(
    val width: Int,
    val height: Int,
    val pixels: IntArray = IntArray(width * height)
) {
    init {
        require(width > 0 && height > 0) { "Invalid PixelImage dimensions: ${width}x$height" }
        require(pixels.size == width * height) { "Pixel array size mismatch" }
    }

    fun clone(): PixelImage = PixelImage(width, height, pixels.copyOf())

    fun getPixel(x: Int, y: Int): Int {
        val cx = x.coerceIn(0, width - 1)
        val cy = y.coerceIn(0, height - 1)
        return pixels[cy * width + cx]
    }

    fun setPixel(x: Int, y: Int, argb: Int) {
        if (x in 0 until width && y in 0 until height) {
            pixels[y * width + x] = argb
        }
    }

    fun lumaAt(x: Int, y: Int): Float {
        val c = getPixel(x, y)
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        return (0.299f * r + 0.587f * g + 0.114f * b) / 255f
    }

    fun toLumaArray(): FloatArray {
        val out = FloatArray(width * height)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            out[i] = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        }
        return out
    }

    fun crop(x0: Int, y0: Int, cropW: Int, cropH: Int, padColor: Int = 0xFF000000.toInt()): PixelImage {
        val out = IntArray(cropW * cropH) { padColor }
        for (dy in 0 until cropH) {
            val sy = y0 + dy
            if (sy < 0 || sy >= height) continue
            val dstRow = dy * cropW
            val srcRow = sy * width
            for (dx in 0 until cropW) {
                val sx = x0 + dx
                if (sx < 0 || sx >= width) continue
                out[dstRow + dx] = pixels[srcRow + sx]
            }
        }
        return PixelImage(cropW, cropH, out)
    }

    fun sampleBilinearRgb(fx: Float, fy: Float, outRgb: FloatArray) {
        val x = fx.coerceIn(0f, (width - 1).toFloat())
        val y = fy.coerceIn(0f, (height - 1).toFloat())
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val x1 = min(x0 + 1, width - 1)
        val y1 = min(y0 + 1, height - 1)
        val tx = x - x0
        val ty = y - y0

        val c00 = pixels[y0 * width + x0]
        val c10 = pixels[y0 * width + x1]
        val c01 = pixels[y1 * width + x0]
        val c11 = pixels[y1 * width + x1]

        val w00 = (1f - tx) * (1f - ty)
        val w10 = tx * (1f - ty)
        val w01 = (1f - tx) * ty
        val w11 = tx * ty

        outRgb[0] = (
            ((c00 shr 16) and 0xFF) * w00 +
                ((c10 shr 16) and 0xFF) * w10 +
                ((c01 shr 16) and 0xFF) * w01 +
                ((c11 shr 16) and 0xFF) * w11
            ) / 255f
        outRgb[1] = (
            ((c00 shr 8) and 0xFF) * w00 +
                ((c10 shr 8) and 0xFF) * w10 +
                ((c01 shr 8) and 0xFF) * w01 +
                ((c11 shr 8) and 0xFF) * w11
            ) / 255f
        outRgb[2] = (
            (c00 and 0xFF) * w00 +
                (c10 and 0xFF) * w10 +
                (c01 and 0xFF) * w01 +
                (c11 and 0xFF) * w11
            ) / 255f
    }

    fun resizeBilinear(newW: Int, newH: Int): PixelImage {
        val out = IntArray(newW * newH)
        val rgb = FloatArray(3)
        val sx = if (newW > 1) (width - 1).toFloat() / (newW - 1) else 0f
        val sy = if (newH > 1) (height - 1).toFloat() / (newH - 1) else 0f
        for (y in 0 until newH) {
            val fy = y * sy
            val row = y * newW
            for (x in 0 until newW) {
                sampleBilinearRgb(x * sx, fy, rgb)
                out[row + x] = packRgb(rgb[0], rgb[1], rgb[2])
            }
        }
        return PixelImage(newW, newH, out)
    }

    fun resizeBicubic(newW: Int, newH: Int): PixelImage {
        val out = IntArray(newW * newH)
        val sx = if (newW > 1) (width - 1).toFloat() / (newW - 1) else 0f
        val sy = if (newH > 1) (height - 1).toFloat() / (newH - 1) else 0f

        for (y in 0 until newH) {
            val fy = y * sy
            val iy = floor(fy).toInt()
            val ty = fy - iy
            val wy0 = cubicWeight(-1f - ty)
            val wy1 = cubicWeight(0f - ty)
            val wy2 = cubicWeight(1f - ty)
            val wy3 = cubicWeight(2f - ty)
            val ys = intArrayOf(
                (iy - 1).coerceIn(0, height - 1),
                iy.coerceIn(0, height - 1),
                (iy + 1).coerceIn(0, height - 1),
                (iy + 2).coerceIn(0, height - 1)
            )
            val wy = floatArrayOf(wy0, wy1, wy2, wy3)
            val dstRow = y * newW

            for (x in 0 until newW) {
                val fx = x * sx
                val ix = floor(fx).toInt()
                val tx = fx - ix
                val wx = floatArrayOf(
                    cubicWeight(-1f - tx),
                    cubicWeight(0f - tx),
                    cubicWeight(1f - tx),
                    cubicWeight(2f - tx)
                )
                val xs = intArrayOf(
                    (ix - 1).coerceIn(0, width - 1),
                    ix.coerceIn(0, width - 1),
                    (ix + 1).coerceIn(0, width - 1),
                    (ix + 2).coerceIn(0, width - 1)
                )
                var r = 0f
                var g = 0f
                var b = 0f
                for (ky in 0..3) {
                    val srcRow = ys[ky] * width
                    val wRow = wy[ky]
                    for (kx in 0..3) {
                        val w = wRow * wx[kx]
                        val c = pixels[srcRow + xs[kx]]
                        r += ((c shr 16) and 0xFF) * w
                        g += ((c shr 8) and 0xFF) * w
                        b += (c and 0xFF) * w
                    }
                }
                out[dstRow + x] = packRgb(r / 255f, g / 255f, b / 255f)
            }
        }
        return PixelImage(newW, newH, out)
    }

    /**
     * Separable Gaussian blur for RGB channels, returning a new PixelImage.
     */
    fun gaussianBlur(sigma: Float): PixelImage {
        if (sigma <= 0.1f) return clone()
        val radius = max(1, ceil(2.5f * sigma).toInt())
        val kernel = FloatArray(radius * 2 + 1)
        var sum = 0f
        val denom = 2f * sigma * sigma
        for (i in -radius..radius) {
            val v = exp(-(i * i) / denom)
            kernel[i + radius] = v
            sum += v
        }
        for (i in kernel.indices) kernel[i] /= sum

        val tmpR = FloatArray(width * height)
        val tmpG = FloatArray(width * height)
        val tmpB = FloatArray(width * height)

        // Horizontal pass
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                var r = 0f; var g = 0f; var b = 0f
                for (k in -radius..radius) {
                    val sx = (x + k).coerceIn(0, width - 1)
                    val c = pixels[row + sx]
                    val w = kernel[k + radius]
                    r += ((c shr 16) and 0xFF) * w
                    g += ((c shr 8) and 0xFF) * w
                    b += (c and 0xFF) * w
                }
                tmpR[row + x] = r
                tmpG[row + x] = g
                tmpB[row + x] = b
            }
        }

        // Vertical pass
        val out = IntArray(width * height)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                var r = 0f; var g = 0f; var b = 0f
                for (k in -radius..radius) {
                    val sy = (y + k).coerceIn(0, height - 1)
                    val idx = sy * width + x
                    val w = kernel[k + radius]
                    r += tmpR[idx] * w
                    g += tmpG[idx] * w
                    b += tmpB[idx] * w
                }
                out[row + x] = packRgb(r / 255f, g / 255f, b / 255f)
            }
        }
        return PixelImage(width, height, out)
    }

    fun unsharpMask(sigma: Float = 1.2f, amount: Float = 0.65f, threshold: Float = 0.015f): PixelImage {
        val blur = gaussianBlur(sigma)
        val out = IntArray(width * height)
        for (i in pixels.indices) {
            val o = pixels[i]
            val b = blur.pixels[i]
            val or = ((o shr 16) and 0xFF) / 255f
            val og = ((o shr 8) and 0xFF) / 255f
            val ob = (o and 0xFF) / 255f
            val dr = or - ((b shr 16) and 0xFF) / 255f
            val dg = og - ((b shr 8) and 0xFF) / 255f
            val db = ob - (b and 0xFF) / 255f
            val mag = (abs(dr) + abs(dg) + abs(db)) / 3f
            if (mag < threshold) {
                out[i] = o
            } else {
                out[i] = packRgb(or + dr * amount, og + dg * amount, ob + db * amount)
            }
        }
        return PixelImage(width, height, out)
    }

    /**
     * Variance of 3x3 Laplacian response inside an optional circular mask.
     * Higher value = sharper real craters and edges.
     */
    fun computeSharpness(cx: Float = width / 2f, cy: Float = height / 2f, radius: Float = min(width, height) * 0.45f): Float {
        val luma = toLumaArray()
        val r2Max = radius * radius
        var sum = 0.0
        var sumSq = 0.0
        var count = 0
        for (y in 1 until height - 1) {
            val dy = y - cy
            val dy2 = dy * dy
            if (dy2 > r2Max) continue
            val row = y * width
            for (x in 1 until width - 1) {
                val dx = x - cx
                if (dx * dx + dy2 > r2Max) continue
                val lap = (
                    luma[row + x - 1] + luma[row + x + 1] +
                        luma[row - width + x] + luma[row + width + x] -
                        4f * luma[row + x]
                    ).toDouble()
                sum += lap
                sumSq += lap * lap
                count++
            }
        }
        if (count < 16) return 0f
        val mean = sum / count
        val variance = max(0.0, sumSq / count - mean * mean)
        return (sqrt(variance) * 1000.0).toFloat()
    }

    /**
     * Computes a 16-bin luma histogram normalized to [0..1] for Pro UI overlay.
     */
    fun lumaHistogram(bins: Int = 32): FloatArray {
        val counts = FloatArray(bins)
        val step = max(1, (width * height) / 4096)
        var maxCount = 1f
        var i = 0
        while (i < pixels.size) {
            val c = pixels[i]
            val l = (0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)) / 255f
            val idx = (l * (bins - 1)).toInt().coerceIn(0, bins - 1)
            counts[idx] += 1f
            if (counts[idx] > maxCount) maxCount = counts[idx]
            i += step
        }
        for (b in counts.indices) counts[b] /= maxCount
        return counts
    }

    companion object {
        fun packRgb(r: Float, g: Float, b: Float, a: Int = 255): Int {
            val ri = (r.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val gi = (g.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
            val bi = (b.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
            return (a shl 24) or (ri shl 16) or (gi shl 8) or bi
        }

        /** Catmull-Rom cubic kernel (a = -0.5) */
        private fun cubicWeight(x: Float): Float {
            val ax = abs(x)
            return when {
                ax < 1f -> (1.5f * ax - 2.5f) * ax * ax + 1f
                ax < 2f -> ((-0.5f * ax + 2.5f) * ax - 4f) * ax + 2f
                else -> 0f
            }
        }
    }
}

fun blurFloat2D(src: FloatArray, width: Int, height: Int, sigma: Float): FloatArray {
    if (sigma <= 0.1f) return src.copyOf()
    val radius = max(1, ceil(2.5f * sigma).toInt())
    val kernel = FloatArray(radius * 2 + 1)
    var sum = 0f
    val denom = 2f * sigma * sigma
    for (i in -radius..radius) {
        val v = exp(-(i * i) / denom)
        kernel[i + radius] = v
        sum += v
    }
    for (i in kernel.indices) kernel[i] /= sum

    val tmp = FloatArray(width * height)
    for (y in 0 until height) {
        val row = y * width
        for (x in 0 until width) {
            var acc = 0f
            for (k in -radius..radius) {
                val sx = (x + k).coerceIn(0, width - 1)
                acc += src[row + sx] * kernel[k + radius]
            }
            tmp[row + x] = acc
        }
    }
    val out = FloatArray(width * height)
    for (y in 0 until height) {
        val row = y * width
        for (x in 0 until width) {
            var acc = 0f
            for (k in -radius..radius) {
                val sy = (y + k).coerceIn(0, height - 1)
                acc += tmp[sy * width + x] * kernel[k + radius]
            }
            out[row + x] = acc
        }
    }
    return out
}
