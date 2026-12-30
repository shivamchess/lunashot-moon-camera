package com.lunashot.camera.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Photo
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.lunashot.camera.model.CameraMode
import com.lunashot.camera.ui.theme.LunaColors

@Composable
fun ShutterBar(
    currentMode: CameraMode,
    isProcessing: Boolean,
    isRecording: Boolean,
    thumbnail: ImageBitmap?,
    onGalleryClick: () -> Unit,
    onShutterClick: () -> Unit,
    onFlipCameraClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shutterScale by animateFloatAsState(
        targetValue = if (isProcessing) 0.90f else 1f,
        label = "shutterScale"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 36.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Gallery thumbnail ring
        Box(
            modifier = Modifier
                .size(50.dp)
                .clip(CircleShape)
                .background(LunaColors.SurfaceElevated)
                .border(1.5.dp, Color(0x66FFFFFF), CircleShape)
                .clickable(onClick = onGalleryClick),
            contentAlignment = Alignment.Center
        ) {
            if (thumbnail != null) {
                Image(
                    bitmap = thumbnail,
                    contentDescription = "Latest photo",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Photo,
                    contentDescription = "Gallery",
                    tint = LunaColors.TextSecondary,
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        // Iconic Android native shutter button (outer ring + tactile core / Moon badge / Record square)
        Box(
            modifier = Modifier
                .size(78.dp)
                .scale(shutterScale)
                .clip(CircleShape)
                .border(
                    width = 3.5.dp,
                    color = if (currentMode == CameraMode.MOON) LunaColors.CameraYellow else Color.White,
                    shape = CircleShape
                )
                .clickable(enabled = !isProcessing, onClick = onShutterClick),
            contentAlignment = Alignment.Center
        ) {
            if (isProcessing) {
                CircularProgressIndicator(
                    color = LunaColors.CameraYellow,
                    trackColor = Color(0x33FFFFFF),
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(60.dp)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(62.dp)
                        .clip(CircleShape)
                        .background(Color.White),
                    contentAlignment = Alignment.Center
                ) {
                    if (currentMode == CameraMode.MOON || currentMode == CameraMode.NIGHT || currentMode == CameraMode.LAB) {
                        Icon(
                            imageVector = Icons.Rounded.NightsStay,
                            contentDescription = "Capture Moon",
                            tint = Color(0xFF151820),
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }
        }

        // Switch camera button
        Box(
            modifier = Modifier
                .size(50.dp)
                .clip(CircleShape)
                .background(Color(0x55222630))
                .clickable(onClick = onFlipCameraClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Cameraswitch,
                contentDescription = "Switch camera",
                tint = LunaColors.TextPrimary,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}
