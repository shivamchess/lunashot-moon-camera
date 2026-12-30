package com.lunashot.camera.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lunashot.camera.ui.theme.LunaColors
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

private val ZOOM_PRESETS = listOf(0.6f, 1f, 3f, 10f, 30f, 100f)

/**
 * Authentic Samsung Galaxy One UI zoom selector pills (`0.6x · 1x · 3x · 10x · 30x · 100x`)
 * paired with a logarithmic horizontal precision ruler dial that expands when dragged.
 */
@Composable
fun ZoomControl(
    zoomRatio: Float,
    onZoomChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    var expandedRuler by remember { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Expandable logarithmic Space Zoom ruler
        AnimatedVisibility(
            visible = expandedRuler,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            ZoomRulerDial(
                zoomRatio = zoomRatio,
                onZoomChange = onZoomChange,
                modifier = Modifier
                    .fillMaxWidth(0.88f)
                    .height(42.dp)
            )
        }

        // Preset zoom pill strip
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0x990D0F14))
                .border(0.75.dp, Color(0x28FFFFFF), RoundedCornerShape(22.dp))
                .pointerInput(zoomRatio) {
                    detectHorizontalDragGestures(
                        onDragStart = { expandedRuler = true },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val minLn = ln(0.6f)
                            val maxLn = ln(100f)
                            val currentLn = ln(zoomRatio.coerceIn(0.6f, 100f))
                            val nextLn = (currentLn - dragAmount * 0.0085f).coerceIn(minLn, maxLn)
                            onZoomChange(exp(nextLn))
                        }
                    )
                }
                .padding(horizontal = 4.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val activePreset = ZOOM_PRESETS.minByOrNull { abs(ln(it) - ln(zoomRatio.coerceAtLeast(0.6f))) } ?: 1f

            ZOOM_PRESETS.forEach { preset ->
                val isSelected = preset == activePreset
                val label = when {
                    isSelected && abs(zoomRatio - preset) > preset * 0.08f ->
                        if (zoomRatio < 10f) String.format("%.1f×", zoomRatio) else "${zoomRatio.roundToInt()}×"
                    preset < 1f -> ".6"
                    isSelected -> "${preset.toInt()}×"
                    else -> preset.toInt().toString()
                }
                Box(
                    modifier = Modifier
                        .size(if (isSelected) 38.dp else 32.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) Color(0xCC242832) else Color.Transparent)
                        .then(
                            if (isSelected) Modifier.border(1.dp, Color(0x66FFD60A), CircleShape)
                            else Modifier
                        )
                        .clickable {
                            if (isSelected) expandedRuler = !expandedRuler
                            else onZoomChange(preset)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = if (isSelected) LunaColors.CameraYellow else LunaColors.TextPrimary,
                        fontSize = if (isSelected) 11.sp else 11.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun ZoomRulerDial(
    zoomRatio: Float,
    onZoomChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val minLn = ln(0.6f)
    val maxLn = ln(100f)

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xAA0A0C10))
            .pointerInput(zoomRatio) {
                detectHorizontalDragGestures { change, dragAmount ->
                    change.consume()
                    val cur = ln(zoomRatio.coerceIn(0.6f, 100f))
                    val next = (cur - dragAmount * 0.008f).coerceIn(minLn, maxLn)
                    onZoomChange(exp(next))
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(34.dp)) {
            val midX = size.width / 2f
            val curLn = ln(zoomRatio.coerceIn(0.6f, 100f))
            val pxPerUnit = size.width / 3.2f
            val ticks = 48
            for (i in 0..ticks) {
                val tLn = minLn + (maxLn - minLn) * (i.toFloat() / ticks)
                val x = midX + (tLn - curLn) * pxPerUnit
                if (x < 8f || x > size.width - 8f) continue
                val isMajor = i % 6 == 0
                val h = if (isMajor) 16.dp.toPx() else 8.dp.toPx()
                val alpha = (1f - abs(x - midX) / midX).coerceIn(0.18f, 1f)
                drawLine(
                    color = Color.White.copy(alpha = alpha * if (isMajor) 0.9f else 0.45f),
                    start = Offset(x, size.height / 2f - h / 2f),
                    end = Offset(x, size.height / 2f + h / 2f),
                    strokeWidth = if (isMajor) 2.2f else 1.2f
                )
            }
            // Center yellow indicator needle
            drawLine(
                color = LunaColors.CameraYellow,
                start = Offset(midX, 2f),
                end = Offset(midX, size.height - 2f),
                strokeWidth = 3f
            )
        }
    }
}
