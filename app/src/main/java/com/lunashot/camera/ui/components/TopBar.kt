package com.lunashot.camera.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lunashot.camera.model.AspectRatioOption
import com.lunashot.camera.model.FlashMode
import com.lunashot.camera.model.TimerOption
import com.lunashot.camera.ui.theme.LunaColors

@Composable
fun CameraTopBar(
    flashMode: FlashMode,
    timerOption: TimerOption,
    aspectRatio: AspectRatioOption,
    autoMoonEnabled: Boolean,
    demoLabActive: Boolean,
    onSettingsClick: () -> Unit,
    onFlashClick: () -> Unit,
    onTimerClick: () -> Unit,
    onAspectClick: () -> Unit,
    onAutoMoonToggle: () -> Unit,
    onImportPhotoClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xD9000000))
            .statusBarsPadding()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onSettingsClick, modifier = Modifier.size(40.dp)) {
            Icon(
                imageVector = Icons.Rounded.Settings,
                contentDescription = "Camera Settings",
                tint = LunaColors.TextPrimary,
                modifier = Modifier.size(22.dp)
            )
        }

        IconButton(onClick = onFlashClick, modifier = Modifier.size(40.dp)) {
            val icon = when (flashMode) {
                FlashMode.OFF -> Icons.Rounded.FlashOff
                FlashMode.AUTO -> Icons.Rounded.FlashAuto
                FlashMode.ON -> Icons.Rounded.FlashOn
                FlashMode.TORCH -> Icons.Rounded.FlashlightOn
            }
            Icon(
                imageVector = icon,
                contentDescription = "Flash ${flashMode.label}",
                tint = if (flashMode == FlashMode.OFF) LunaColors.TextPrimary else LunaColors.CameraYellow,
                modifier = Modifier.size(22.dp)
            )
        }

        // Timer button with compact label badge
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .clickable(onClick = onTimerClick)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Timer,
                    contentDescription = "Timer ${timerOption.label}",
                    tint = if (timerOption == TimerOption.OFF) LunaColors.TextPrimary else LunaColors.CameraYellow,
                    modifier = Modifier.size(20.dp)
                )
                if (timerOption != TimerOption.OFF) {
                    Text(
                        text = timerOption.label,
                        color = LunaColors.CameraYellow,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Aspect Ratio pill (3:4 / 9:16 / 1:1 / FULL)
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = onAspectClick)
                .padding(horizontal = 8.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = aspectRatio.label,
                color = LunaColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.3.sp
            )
        }

        // Auto Moon AI crater toggle chip
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .background(if (autoMoonEnabled) Color(0x33FFD60A) else Color(0x22FFFFFF))
                .clickable(onClick = onAutoMoonToggle)
                .padding(horizontal = 8.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = "Moon AI",
                    tint = if (autoMoonEnabled) LunaColors.CameraYellow else LunaColors.TextMuted,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = if (demoLabActive) "LAB" else "AI",
                    color = if (autoMoonEnabled) LunaColors.CameraYellow else LunaColors.TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        IconButton(onClick = onImportPhotoClick, modifier = Modifier.size(40.dp)) {
            Icon(
                imageVector = Icons.Rounded.PhotoLibrary,
                contentDescription = "Import Moon Photo",
                tint = LunaColors.TextPrimary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
