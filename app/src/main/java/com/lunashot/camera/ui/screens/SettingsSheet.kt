package com.lunashot.camera.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lunashot.camera.model.GridMode
import com.lunashot.camera.model.ProSettings
import com.lunashot.camera.ui.theme.LunaColors
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    settings: ProSettings,
    onSettingsChange: (ProSettings) -> Unit,
    onOpenDemoLab: () -> Unit,
    onImportPhoto: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = LunaColors.SurfaceDark,
        contentColor = LunaColors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Camera & Moon AI Settings",
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = LunaColors.TextPrimary
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        onOpenDemoLab()
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LunaColors.CameraYellow,
                        contentColor = Color.Black
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Demo Moon Lab", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = {
                        onImportPhoto()
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Import Photo", color = LunaColors.TextPrimary, fontSize = 12.sp)
                }
            }

            HorizontalDivider(color = LunaColors.Hairline)

            SettingSwitchRow(
                title = "Auto Moon Detection",
                subtitle = "Lock onto full, gibbous, quarter & crescent moons in live preview",
                checked = settings.autoMoonDetection,
                onCheckedChange = { onSettingsChange(settings.copy(autoMoonDetection = it)) }
            )

            SettingSwitchRow(
                title = "Auto Moon Exposure Drop",
                subtitle = "Lower EV when blown out so lunar maria & craters appear",
                checked = settings.autoMoonExposure,
                onCheckedChange = { onSettingsChange(settings.copy(autoMoonExposure = it)) }
            )

            SettingSwitchRow(
                title = "Live Crater Preview",
                subtitle = "Blend aligned NASA LROC/LOLA craters live inside lock brackets while zooming (full AI 4× runs on shutter)",
                checked = settings.liveMoonPreview,
                onCheckedChange = { onSettingsChange(settings.copy(liveMoonPreview = it)) }
            )

            // Crater Restoration Strength slider
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Real Crater Detail Strength", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "${(settings.craterStrength * 100).roundToInt()}%",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = LunaColors.CameraYellow
                    )
                }
                Text(
                    "Blends aligned NASA LROC + LOLA craters while keeping real clouds & tint",
                    fontSize = 11.sp,
                    color = LunaColors.TextMuted
                )
                Slider(
                    value = settings.craterStrength,
                    onValueChange = { onSettingsChange(settings.copy(craterStrength = it)) },
                    valueRange = 0f..1f,
                    colors = SliderDefaults.colors(
                        thumbColor = LunaColors.CameraYellow,
                        activeTrackColor = LunaColors.CameraYellow,
                        inactiveTrackColor = Color(0x33FFFFFF)
                    )
                )
            }

            SettingSwitchRow(
                title = "AI 4× Super-Resolution",
                subtitle = "On-device Real-ESRGAN general-x4v3 (LiteRT GPU/CPU)",
                checked = settings.aiUpscaleEnabled,
                onCheckedChange = { onSettingsChange(settings.copy(aiUpscaleEnabled = it)) }
            )

            SettingSwitchRow(
                title = "Save Original Copy",
                subtitle = "Keep untouched raw capture for Before / After comparison",
                checked = settings.saveOriginalCopy,
                onCheckedChange = { onSettingsChange(settings.copy(saveOriginalCopy = it)) }
            )

            SettingSwitchRow(
                title = "Lunar Watermark",
                subtitle = "Stamp phase & NASA restoration tag on enhanced image",
                checked = settings.watermarkEnabled,
                onCheckedChange = { onSettingsChange(settings.copy(watermarkEnabled = it)) }
            )

            SettingSwitchRow(
                title = "Horizon Level Line",
                subtitle = "Subtle yellow balance line at center of viewfinder",
                checked = settings.showLevelHorizon,
                onCheckedChange = { onSettingsChange(settings.copy(showLevelHorizon = it)) }
            )

            // Burst stacking count selector
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Burst Stack Frames (Lucky Imaging)", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 3, 5, 7).forEach { count ->
                        val active = settings.burstFrameCount == count
                        Text(
                            text = if (count == 1) "1 (Off)" else "$count×",
                            fontSize = 12.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = if (active) Color.Black else LunaColors.TextPrimary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) LunaColors.CameraYellow else LunaColors.SurfaceElevated)
                                .clickable { onSettingsChange(settings.copy(burstFrameCount = count)) }
                                .padding(horizontal = 14.dp, vertical = 7.dp)
                        )
                    }
                }
            }

            // Grid selector
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Viewfinder Grid", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GridMode.entries.forEach { gm ->
                        val active = settings.gridMode == gm
                        Text(
                            text = gm.label,
                            fontSize = 12.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = if (active) Color.Black else LunaColors.TextPrimary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) LunaColors.CameraYellow else LunaColors.SurfaceElevated)
                                .clickable { onSettingsChange(settings.copy(gridMode = gm)) }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        )
                    }
                }
            }

            HorizontalDivider(color = LunaColors.Hairline)
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "100% offline · No internet permission required.\nLunar Surface Data: NASA Scientific Visualization Studio CGI Moon Kit (LROC & LOLA).\nAI Upscaler: Real-ESRGAN realesr-general-x4v3 (BSD-3-Clause) via Google LiteRT.",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = LunaColors.TextMuted
            )
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = LunaColors.TextPrimary)
            Text(text = subtitle, fontSize = 11.sp, color = LunaColors.TextMuted)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black,
                checkedTrackColor = LunaColors.CameraYellow
            )
        )
    }
}
