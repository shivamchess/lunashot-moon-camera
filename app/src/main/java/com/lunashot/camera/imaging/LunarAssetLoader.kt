package com.lunashot.camera.imaging

import android.content.Context
import android.graphics.BitmapFactory
import com.lunashot.camera.lunar.LunarAtlas
import com.lunashot.camera.lunar.LunarCraterRestorer
import com.lunashot.camera.lunar.PixelImage

object LunarAssetLoader {
    @Volatile
    private var cachedAtlas: LunarAtlas? = null

    @Volatile
    private var cachedRestorer: LunarCraterRestorer? = null

    fun getAtlas(context: Context): LunarAtlas {
        cachedAtlas?.let { return it }
        synchronized(this) {
            cachedAtlas?.let { return it }
            val opts = BitmapFactory.Options().apply {
                inScaled = false
                inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
            }
            val albedoBmp = context.assets.open("moon_near_albedo.jpg").use {
                BitmapFactory.decodeStream(it, null, opts)
                    ?: error("Failed to decode moon_near_albedo.jpg")
            }
            val normalBmp = context.assets.open("moon_near_normal.webp").use {
                BitmapFactory.decodeStream(it, null, opts)
                    ?: error("Failed to decode moon_near_normal.webp")
            }
            val atlas = LunarAtlas(
                albedo = BitmapConverter.bitmapToPixelImage(albedoBmp),
                normalMap = BitmapConverter.bitmapToPixelImage(normalBmp),
                lonHalfDeg = 105f
            )
            albedoBmp.recycle()
            normalBmp.recycle()
            cachedAtlas = atlas
            return atlas
        }
    }

    fun getRestorer(context: Context): LunarCraterRestorer {
        cachedRestorer?.let { return it }
        synchronized(this) {
            cachedRestorer?.let { return it }
            val r = LunarCraterRestorer(getAtlas(context))
            cachedRestorer = r
            return r
        }
    }

    fun loadDemoMoon(context: Context): PixelImage {
        val bmp = context.assets.open("demo_moon_blurry.jpg").use {
            BitmapFactory.decodeStream(it)
                ?: error("Failed to decode demo_moon_blurry.jpg")
        }
        val img = BitmapConverter.bitmapToPixelImage(bmp)
        bmp.recycle()
        return img
    }
}
