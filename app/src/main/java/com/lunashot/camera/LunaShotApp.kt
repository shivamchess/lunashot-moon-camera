package com.lunashot.camera

import android.app.Application
import com.lunashot.camera.imaging.LunarAssetLoader
import com.lunashot.camera.imaging.RealEsrganUpscaler
import com.lunashot.camera.lunar.MoonPipeline
import com.lunashot.camera.model.SettingsRepository

class LunaShotApp : Application() {
    lateinit var settingsRepository: SettingsRepository
        private set

    val upscaler by lazy { RealEsrganUpscaler(this) }

    val moonPipeline: MoonPipeline by lazy {
        MoonPipeline(
            restorer = LunarAssetLoader.getRestorer(this),
            upscaler = upscaler
        )
    }

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(this)
    }

    override fun onTerminate() {
        super.onTerminate()
        upscaler.close()
    }
}
