package com.lunashot.camera.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lunashot.camera.model.ProSettings
import com.lunashot.camera.ui.theme.LunaColors

private val ISO_OPTIONS = listOf(50, 100, 200, 400, 800)
private val SHUTTER_OPTIONS = listOf(
    "1/1000" to 1_000_000L,
    "1/500" to 2_000_000L,
    "1/250" to 4_000_000L,
    "1/125" to 8_000_000L,
    "1/60" to 16_666_667L
)
private val EV_OPTIONS = listOf(-4, -2, 0, 2)
private val WB_OPTIONS = listOf("AUTO", "4000K", "5200K", "6500K")

@Composable
fun ProControlsStrip(
    settings: ProSettings,
    onSettingsChange: (ProSettings) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xBB0C0E13))
            .border(0.75.dp, Color(0x28FFFFFF), RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        ProChip("ISO", settings.manualIso.toString()) {
            val nextIdx = (ISO_OPTIONS.indexOf(settings.manualIso) + 1) % ISO_OPTIONS.size
            onSettingsChange(settings.copy(manualIso = ISO_OPTIONS[nextIdx]))
        }
        ProChip("SPEED", settings.manualShutterLabel) {
            val curIdx = SHUTTER_OPTIONS.indexOfFirst { it.first == settings.manualShutterLabel }.coerceAtLeast(0)
            val next = SHUTTER_OPTIONS[(curIdx + 1) % SHUTTER_OPTIONS.size]
            onSettingsChange(settings.copy(manualShutterLabel = next.first, manualShutterNs = next.second))
        }
        ProChip("EV", if (settings.evCompensation > 0) "+${settings.evCompensation}" else "${settings.evCompensation}") {
            val nextIdx = (EV_OPTIONS.indexOf(settings.evCompensation).let { if (it < 0) 2 else it } + 1) % EV_OPTIONS.size
            onSettingsChange(settings.copy(evCompensation = EV_OPTIONS[nextIdx]))
        }
        ProChip("WB", settings.whiteBalanceLabel) {
            val nextIdx = (WB_OPTIONS.indexOf(settings.whiteBalanceLabel).coerceAtLeast(0) + 1) % WB_OPTIONS.size
            onSettingsChange(settings.copy(whiteBalanceLabel = WB_OPTIONS[nextIdx]))
        }
    }
}

@Composable
private fun ProChip(
    label: String,
    value: String,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = label,
            color = LunaColors.TextMuted,
            fontSize = 9.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.7.sp
        )
        Text(
            text = value,
            color = LunaColors.CameraYellow,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
