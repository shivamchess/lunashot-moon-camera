package com.lunashot.camera.imaging

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.lunashot.camera.lunar.PixelImage
import com.lunashot.camera.model.CameraMode
import com.lunashot.camera.model.CapturedPhoto
import com.lunashot.camera.model.MoonTelemetry
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

object MediaStoreSaver {

    fun saveCapture(
        context: Context,
        enhanced: PixelImage,
        original: PixelImage,
        saveOriginal: Boolean,
        watermark: Boolean,
        zoomRatio: Float,
        mode: CameraMode,
        telemetry: MoonTelemetry?
    ): CapturedPhoto {
        val ts = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(ts))
        val captureDir = File(context.filesDir, "captures").apply { mkdirs() }

        val enhancedBmp = BitmapConverter.pixelImageToBitmap(enhanced)
        if (watermark && telemetry?.craterRestored == true) {
            drawWatermark(enhancedBmp, telemetry, zoomRatio)
        }

        val enhancedFile = File(captureDir, "LUNASHOT_${stamp}.jpg")
        FileOutputStream(enhancedFile).use { fos ->
            enhancedBmp.compress(Bitmap.CompressFormat.JPEG, 95, fos)
        }
        saveToGallery(context, enhancedBmp, "LUNASHOT_${stamp}.jpg")

        var origPath: String? = null
        if (saveOriginal) {
            val origBmp = BitmapConverter.pixelImageToBitmap(original)
            val origFile = File(captureDir, "LUNASHOT_${stamp}_orig.jpg")
            FileOutputStream(origFile).use { fos ->
                origBmp.compress(Bitmap.CompressFormat.JPEG, 92, fos)
            }
            origPath = origFile.absolutePath
            saveToGallery(context, origBmp, "LUNASHOT_${stamp}_orig.jpg")
            origBmp.recycle()
        }

        val w = enhancedBmp.width
        val h = enhancedBmp.height
        enhancedBmp.recycle()

        return CapturedPhoto(
            id = id,
            enhancedPath = enhancedFile.absolutePath,
            originalPath = origPath,
            timestampMs = ts,
            zoomRatio = zoomRatio,
            mode = mode,
            telemetry = telemetry,
            width = w,
            height = h
        )
    }

    fun loadRecentCaptures(context: Context): List<CapturedPhoto> {
        val captureDir = File(context.filesDir, "captures")
        if (!captureDir.exists()) return emptyList()
        return captureDir.listFiles { f -> f.name.endsWith(".jpg") && !f.name.endsWith("_orig.jpg") }
            ?.sortedByDescending { it.lastModified() }
            ?.take(20)
            ?.map { f ->
                val orig = File(f.absolutePath.removeSuffix(".jpg") + "_orig.jpg")
                CapturedPhoto(
                    id = f.nameWithoutExtension,
                    enhancedPath = f.absolutePath,
                    originalPath = if (orig.exists()) orig.absolutePath else null,
                    timestampMs = f.lastModified(),
                    zoomRatio = 10f,
                    mode = CameraMode.MOON,
                    telemetry = null,
                    width = 0,
                    height = 0
                )
            } ?: emptyList()
    }

    private fun drawWatermark(bmp: Bitmap, telemetry: MoonTelemetry, zoomRatio: Float) {
        val canvas = Canvas(bmp)
        val pad = bmp.width * 0.03f
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 255, 255, 255)
            textSize = (bmp.width * 0.025f).coerceAtLeast(18f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 210, 215, 225)
            textSize = (bmp.width * 0.019f).coerceAtLeast(14f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
        }
        canvas.drawText("LunaShot  ·  ${telemetry.phaseName} (${telemetry.illuminationPercent}%)", pad, bmp.height - pad * 1.4f, textPaint)
        canvas.drawText(
            "${zoomRatio.toInt()}× Space Zoom  ·  NASA LROC/LOLA Crater Restoration",
            pad,
            bmp.height - pad * 0.65f,
            subPaint
        )
    }

    private fun saveToGallery(context: Context, bmp: Bitmap, filename: String) {
        runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/LunaShot")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
            resolver.openOutputStream(uri)?.use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
        }
    }
}
