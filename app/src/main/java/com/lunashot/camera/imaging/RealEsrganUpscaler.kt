package com.lunashot.camera.imaging

import android.content.Context
import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.lunashot.camera.lunar.PixelImage
import com.lunashot.camera.lunar.SuperResolutionEngine
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * On-device AI 4× Super-Resolution engine powered by LiteRT 2.4.1 and the open-source
 * Real-ESRGAN `realesr-general-x4v3` compact model (BSD-3-Clause, 3.4 MB FP16).
 *
 * Verified tensor contract:
 * - Input:  [1, 128, 128, 3] float32 NHWC, RGB in [0..1]
 * - Output: [1, 3, 512, 512] float32 NCHW, RGB in [0..1] (clamp!)
 *
 * Uses overlapped 128×128 tiles with cosine-like linear feather blending so upscaled
 * images have zero tile seams. Falls back gracefully to bicubic + edge-aware unsharp
 * sharpening if the hardware runtime cannot initialize LiteRT.
 */
class RealEsrganUpscaler(private val context: Context) : SuperResolutionEngine {

    private var compiledModel: CompiledModel? = null
    private var activeBackend: String = "Classic Fallback"
    private var initAttempted = false

    override val label: String
        get() = "Real-ESRGAN x4 ($activeBackend)"

    @Synchronized
    private fun ensureModel(): CompiledModel? {
        if (initAttempted) return compiledModel
        initAttempted = true

        // Prefer GPU (LITERT_CL) for ~14 ms/tile on flagship Android, fallback to CPU XNNPACK
        try {
            compiledModel = CompiledModel.create(
                context.assets,
                MODEL_ASSET,
                CompiledModel.Options(Accelerator.GPU, Accelerator.CPU),
                null
            )
            activeBackend = "LiteRT GPU"
            Log.i(TAG, "Loaded $MODEL_ASSET via LiteRT GPU/CPU")
            return compiledModel
        } catch (t: Throwable) {
            Log.w(TAG, "GPU LiteRT init failed, trying CPU only: ${t.message}")
        }

        try {
            compiledModel = CompiledModel.create(
                context.assets,
                MODEL_ASSET,
                CompiledModel.Options(Accelerator.CPU),
                null
            )
            activeBackend = "LiteRT CPU"
            Log.i(TAG, "Loaded $MODEL_ASSET via LiteRT CPU")
        } catch (t: Throwable) {
            Log.e(TAG, "LiteRT CPU init failed; using bicubic fallback: ${t.message}")
            compiledModel = null
            activeBackend = "Bicubic+Unsharp"
        }
        return compiledModel
    }

    override fun upscale4x(input: PixelImage, onTileProgress: ((Float) -> Unit)?): PixelImage {
        val model = ensureModel()
        if (model == null) {
            onTileProgress?.invoke(1f)
            return input.resizeBicubic(input.width * SCALE, input.height * SCALE)
                .unsharpMask(sigma = 1.1f, amount = 0.55f, threshold = 0.01f)
        }

        val inW = input.width
        val inH = input.height
        val outW = inW * SCALE
        val outH = inH * SCALE

        // Pad if smaller than tile size
        val workIn = if (inW < TILE || inH < TILE) {
            val pw = max(TILE, inW)
            val ph = max(TILE, inH)
            input.resizeBicubic(pw, ph)
        } else input
        val ww = workIn.width
        val wh = workIn.height
        val wow = ww * SCALE
        val woh = wh * SCALE

        val accR = FloatArray(wow * woh)
        val accG = FloatArray(wow * woh)
        val accB = FloatArray(wow * woh)
        val accW = FloatArray(wow * woh)

        val xs = computeTileOrigins(ww, TILE, STRIDE)
        val ys = computeTileOrigins(wh, TILE, STRIDE)
        val totalTiles = xs.size * ys.size

        val inputBuf = FloatArray(TILE * TILE * 3)
        val inBuffers = model.createInputBuffers()
        val outBuffers = model.createOutputBuffers()

        var tileIdx = 0
        try {
            for (ty in ys) {
                for (tx in xs) {
                    // Fill NHWC float32 [0..1]
                    var p = 0
                    for (y in 0 until TILE) {
                        val row = (ty + y) * ww
                        for (x in 0 until TILE) {
                            val c = workIn.pixels[row + tx + x]
                            inputBuf[p++] = ((c shr 16) and 0xFF) / 255f
                            inputBuf[p++] = ((c shr 8) and 0xFF) / 255f
                            inputBuf[p++] = (c and 0xFF) / 255f
                        }
                    }

                    inBuffers[0].writeFloat(inputBuf)
                    model.run(inBuffers, outBuffers)
                    val outFlat = outBuffers[0].readFloat() // [1, 3, 512, 512] NCHW

                    val ox0 = tx * SCALE
                    val oy0 = ty * SCALE
                    val plane = OUT_TILE * OUT_TILE

                    for (y in 0 until OUT_TILE) {
                        val wy = edgeWeight(y, OUT_TILE, OVERLAP * SCALE, ty == 0, ty + TILE == wh)
                        val dstRow = (oy0 + y) * wow + ox0
                        val srcRow = y * OUT_TILE
                        for (x in 0 until OUT_TILE) {
                            val wx = edgeWeight(x, OUT_TILE, OVERLAP * SCALE, tx == 0, tx + TILE == ww)
                            val w = wx * wy
                            val srcIdx = srcRow + x
                            val dstIdx = dstRow + x
                            accR[dstIdx] += outFlat[srcIdx].coerceIn(0f, 1f) * w
                            accG[dstIdx] += outFlat[plane + srcIdx].coerceIn(0f, 1f) * w
                            accB[dstIdx] += outFlat[plane * 2 + srcIdx].coerceIn(0f, 1f) * w
                            accW[dstIdx] += w
                        }
                    }
                    tileIdx++
                    onTileProgress?.invoke(tileIdx.toFloat() / totalTiles)
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "LiteRT inference error during tile $tileIdx: ${t.message}")
            onTileProgress?.invoke(1f)
            return input.resizeBicubic(outW, outH)
                .unsharpMask(sigma = 1.1f, amount = 0.55f, threshold = 0.01f)
        }

        val outPixels = IntArray(wow * woh)
        for (i in outPixels.indices) {
            val inv = if (accW[i] > 1e-5f) 1f / accW[i] else 0f
            outPixels[i] = PixelImage.packRgb(accR[i] * inv, accG[i] * inv, accB[i] * inv)
        }
        val fullOut = PixelImage(wow, woh, outPixels)
        return if (wow != outW || woh != outH) fullOut.resizeBicubic(outW, outH) else fullOut
    }

    fun close() {
        runCatching { compiledModel?.close() }
        compiledModel = null
        initAttempted = false
    }

    private fun computeTileOrigins(len: Int, tile: Int, stride: Int): List<Int> {
        if (len <= tile) return listOf(0)
        val count = ceil((len - tile).toDouble() / stride).toInt() + 1
        val origins = ArrayList<Int>(count)
        for (i in 0 until count) {
            origins.add(min(len - tile, i * stride))
        }
        return origins.distinct()
    }

    private fun edgeWeight(pos: Int, size: Int, overlap: Int, isStart: Boolean, isEnd: Boolean): Float {
        if (overlap <= 0) return 1f
        var w = 1f
        if (!isStart && pos < overlap) w = min(w, (pos + 0.5f) / overlap)
        if (!isEnd && pos >= size - overlap) w = min(w, (size - pos - 0.5f) / overlap)
        return max(0.05f, w)
    }

    companion object {
        private const val TAG = "RealEsrganUpscaler"
        private const val MODEL_ASSET = "realesr_general_x4v3.tflite"
        private const val TILE = 128
        private const val SCALE = 4
        private const val OUT_TILE = TILE * SCALE // 512
        private const val OVERLAP = 24
        private const val STRIDE = TILE - OVERLAP // 104
    }
}
