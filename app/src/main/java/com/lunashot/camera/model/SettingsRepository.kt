package com.lunashot.camera.model

import android.content.Context

class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("lunashot_settings", Context.MODE_PRIVATE)

    fun load(): ProSettings = ProSettings(
        autoMoonDetection = prefs.getBoolean("auto_moon", true),
        autoMoonExposure = prefs.getBoolean("auto_moon_ev", true),
        liveMoonPreview = prefs.getBoolean("live_moon_preview", true),
        craterStrength = prefs.getFloat("crater_strength", 0.85f).coerceIn(0f, 1f),
        aiUpscaleEnabled = prefs.getBoolean("ai_upscale", true),
        saveOriginalCopy = prefs.getBoolean("save_original", true),
        watermarkEnabled = prefs.getBoolean("watermark", false),
        gridMode = GridMode.entries.getOrElse(prefs.getInt("grid_mode", GridMode.RULE_OF_THIRDS.ordinal)) {
            GridMode.RULE_OF_THIRDS
        },
        showLevelHorizon = prefs.getBoolean("level_horizon", true),
        burstFrameCount = prefs.getInt("burst_count", 5).coerceIn(1, 7)
    )

    fun save(settings: ProSettings) {
        prefs.edit()
            .putBoolean("auto_moon", settings.autoMoonDetection)
            .putBoolean("auto_moon_ev", settings.autoMoonExposure)
            .putBoolean("live_moon_preview", settings.liveMoonPreview)
            .putFloat("crater_strength", settings.craterStrength)
            .putBoolean("ai_upscale", settings.aiUpscaleEnabled)
            .putBoolean("save_original", settings.saveOriginalCopy)
            .putBoolean("watermark", settings.watermarkEnabled)
            .putInt("grid_mode", settings.gridMode.ordinal)
            .putBoolean("level_horizon", settings.showLevelHorizon)
            .putInt("burst_count", settings.burstFrameCount)
            .apply()
    }
}
