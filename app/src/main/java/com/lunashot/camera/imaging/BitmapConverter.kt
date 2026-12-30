package com.lunashot.camera.imaging

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.camera.core.ImageProxy
import androidx.exifinterface.media.ExifInterface
import com.lunashot.camera.lunar.PixelImage
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object BitmapConverter {

    fun bitmapToPixelImage(bitmap: Bitmap): PixelImage {
        val w = bitmap.width
        val h = bitmap.height
        val safe = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
        val pixels = IntArray(w * h)
        safe.getPixels(pixels, 0, w, 0, 0, w, h)
        if (safe !== bitmap) safe.recycle()
        return PixelImage(w, h, pixels)
    }

    fun pixelImageToBitmap(image: PixelImage): Bitmap {
        val bmp = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        bmp.setPixels(image.pixels, 0, image.width, 0, 0, image.width, image.height)
        return bmp
    }

    /**
     * Converts a CameraX ImageProxy (JPEG or YUV_420_888) to an upright PixelImage.
     */
    fun imageProxyToPixelImage(proxy: ImageProxy, maxDim: Int = 1920): PixelImage {
        val rotDeg = proxy.imageInfo.rotationDegrees
        val bmp = if (proxy.planes.size == 1) {
            val buf = proxy.planes[0].buffer
            val bytes = ByteArray(buf.remaining())
            buf.get(bytes)
            decodeSampled(bytes, maxDim)
        } else {
            proxy.toBitmap()
        }
        val upright = if (rotDeg != 0) {
            val mat = Matrix().apply { postRotate(rotDeg.toFloat()) }
            val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, mat, true)
            if (r !== bmp) bmp.recycle()
            r
        } else bmp

        val scaled = scaleDownIfNeeded(upright, maxDim)
        val out = bitmapToPixelImage(scaled)
        if (scaled !== upright) scaled.recycle()
        upright.recycle()
        return out
    }

    /**
     * Extracts downsampled upright luma FloatArray directly from CameraX YUV ImageAnalysis frame.
     * Avoids full Bitmap allocation for <8 ms real-time moon detection!
     */
    data class LumaFrame(val luma: FloatArray, val width: Int, val height: Int)

    fun extractUprightLuma(proxy: ImageProxy, maxDim: Int = 240): LumaFrame {
        val yPlane = proxy.planes[0]
        val yBuf = yPlane.buffer
        val rowStride = yPlane.rowStride
        val pxStride = yPlane.pixelStride
        val srcW = proxy.width
        val srcH = proxy.height
        val rot = (proxy.imageInfo.rotationDegrees % 360 + 360) % 360

        val scale = min(1f, maxDim.toFloat() / max(srcW, srcH))
        val sampleW = max(24, (srcW * scale).roundToInt())
        val sampleH = max(24, (srcH * scale).roundToInt())
        val outW = if (rot == 90 || rot == 270) sampleH else sampleW
        val outH = if (rot == 90 || rot == 270) sampleW else sampleH
        val luma = FloatArray(outW * outH)

        for (sy in 0 until sampleH) {
            val origY = min(srcH - 1, (sy * srcH) / sampleH)
            val rowBase = origY * rowStride
            for (sx in 0 until sampleW) {
                val origX = min(srcW - 1, (sx * srcW) / sampleW)
                val pos = rowBase + origX * pxStride
                val v = if (pos < yBuf.limit()) (yBuf.get(pos).toInt() and 0xFF) / 255f else 0f
                val (dx, dy) = when (rot) {
                    90 -> (sampleH - 1 - sy) to sx
                    180 -> (sampleW - 1 - sx) to (sampleH - 1 - sy)
                    270 -> sy to (sampleW - 1 - sx)
                    else -> sx to sy
                }
                luma[dy * outW + dx] = v
            }
        }
        return LumaFrame(luma, outW, outH)
    }

    fun loadFromUri(context: Context, uri: Uri, maxDim: Int = 1800): PixelImage? {
        val resolver = context.contentResolver
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        val bmp = decodeSampled(bytes, maxDim)
        val orientation = runCatching {
            ExifInterface(bytes.inputStream()).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val rotDeg = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        val upright = if (rotDeg != 0f) {
            val m = Matrix().apply { postRotate(rotDeg) }
            val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (r !== bmp) bmp.recycle()
            r
        } else bmp

        val out = bitmapToPixelImage(upright)
        upright.recycle()
        return out
    }

    private fun decodeSampled(bytes: ByteArray, maxDim: Int): Bitmap {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        var sample = 1
        while (max(opts.outWidth / sample, opts.outHeight / sample) > maxDim * 2) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            ?: throw IllegalArgumentException("Unable to decode image bytes")
        val scaled = scaleDownIfNeeded(decoded, maxDim)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    private fun scaleDownIfNeeded(bmp: Bitmap, maxDim: Int): Bitmap {
        val longest = max(bmp.width, bmp.height)
        if (longest <= maxDim) return bmp
        val s = maxDim.toFloat() / longest
        val nw = max(1, (bmp.width * s).roundToInt())
        val nh = max(1, (bmp.height * s).roundToInt())
        return Bitmap.createScaledBitmap(bmp, nw, nh, true)
    }
}
