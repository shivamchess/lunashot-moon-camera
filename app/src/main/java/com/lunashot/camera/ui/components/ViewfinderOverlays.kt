package com.lunashot.camera.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lunashot.camera.lunar.MoonDetection
import com.lunashot.camera.model.GridMode
import com.lunashot.camera.model.PipelineProgress
import com.lunashot.camera.ui.theme.LunaColors
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun GridAndHorizonOverlay(
    gridMode: GridMode,
    showHorizon: Boolean,
    tiltDeg: Float,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val lineColor = Color(0x40FFFFFF)

        when (gridMode) {
            GridMode.RULE_OF_THIRDS -> {
                drawLine(lineColor, Offset(w / 3f, 0f), Offset(w / 3f, h), strokeWidth = 1f)
                drawLine(lineColor, Offset(w * 2f / 3f, 0f), Offset(w * 2f / 3f, h), strokeWidth = 1f)
                drawLine(lineColor, Offset(0f, h / 3f), Offset(w, h / 3f), strokeWidth = 1f)
                drawLine(lineColor, Offset(0f, h * 2f / 3f), Offset(w, h * 2f / 3f), strokeWidth = 1f)
            }
            GridMode.CROSSHAIR -> {
                val cx = w / 2f
                val cy = h / 2f
                drawLine(lineColor, Offset(cx - 48f, cy), Offset(cx + 48f, cy), strokeWidth = 1.5f)
                drawLine(lineColor, Offset(cx, cy - 48f), Offset(cx, cy + 48f), strokeWidth = 1.5f)
                drawCircle(Color(0x35FFD60A), radius = minOf(w, h) * 0.28f, center = Offset(cx, cy), style = Stroke(1.5f))
            }
            GridMode.OFF -> Unit
        }

        if (showHorizon) {
            val cx = w / 2f
            val cy = h / 2f
            val isLevel = abs(tiltDeg) < 1.2f
            val color = if (isLevel) LunaColors.CameraYellow else Color(0x88FFFFFF)
            drawLine(color, Offset(cx - 56f, cy), Offset(cx - 20f, cy), strokeWidth = if (isLevel) 3f else 1.8f, cap = StrokeCap.Round)
            drawLine(color, Offset(cx + 20f, cy), Offset(cx + 56f, cy), strokeWidth = if (isLevel) 3f else 1.8f, cap = StrokeCap.Round)
        }
    }
}

@Composable
fun MoonLockOverlay(
    detection: MoonDetection,
    frameW: Int,
    frameH: Int,
    livePreviewBitmap: ImageBitmap? = null,
    livePreviewAlpha: Float = 0f,
    modifier: Modifier = Modifier
) {
    if (!detection.detected || frameW <= 0 || frameH <= 0) return
    val pulse = rememberInfiniteTransition(label = "moonLock")
    val alpha by pulse.animateFloat(
        initialValue = 0.65f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "bracketAlpha"
    )

    Canvas(modifier = modifier.fillMaxSize()) {
        val sx = size.width / frameW
        val sy = size.height / frameH
        val cx = detection.centerX * sx
        val cy = detection.centerY * sy
        val moonR = detection.radiusPx * ((sx + sy) * 0.5f)
        val r = (moonR * 1.18f).coerceIn(28f, minOf(size.width, size.height) * 0.48f)

        // Blend live aligned NASA LROC/LOLA crater disc directly inside the lock brackets
        if (livePreviewBitmap != null && livePreviewAlpha > 0.02f) {
            val drawSize = (moonR / com.lunashot.camera.lunar.LunarCraterRestorer.LIVE_DISC_RADIUS_FRAC)
                .roundToInt()
                .coerceIn(24, (minOf(size.width, size.height) * 1.2f).roundToInt())
            val dstLeft = (cx - drawSize / 2f).roundToInt()
            val dstTop = (cy - drawSize / 2f).roundToInt()
            drawImage(
                image = livePreviewBitmap,
                dstOffset = androidx.compose.ui.unit.IntOffset(dstLeft, dstTop),
                dstSize = androidx.compose.ui.unit.IntSize(drawSize, drawSize),
                alpha = livePreviewAlpha.coerceIn(0f, 1f)
            )
        }

        val cornerLen = (r * 0.34f).coerceIn(14f, 34f)
        val bracketColor = LunaColors.CameraYellow.copy(alpha = alpha)
        val stroke = 3.2f

        val l = cx - r
        val t = cy - r
        val ri = cx + r
        val b = cy + r

        // 4 sleek camera corner brackets (Samsung Space Zoom Moon lock aesthetic)
        drawLine(bracketColor, Offset(l, t), Offset(l + cornerLen, t), stroke, StrokeCap.Round)
        drawLine(bracketColor, Offset(l, t), Offset(l, t + cornerLen), stroke, StrokeCap.Round)
        drawLine(bracketColor, Offset(ri, t), Offset(ri - cornerLen, t), stroke, StrokeCap.Round)
        drawLine(bracketColor, Offset(ri, t), Offset(ri, t + cornerLen), stroke, StrokeCap.Round)
        drawLine(bracketColor, Offset(l, b), Offset(l + cornerLen, b), stroke, StrokeCap.Round)
        drawLine(bracketColor, Offset(l, b), Offset(l, b - cornerLen), stroke, StrokeCap.Round)
        drawLine(bracketColor, Offset(ri, b), Offset(ri - cornerLen, b), stroke, StrokeCap.Round)
        drawLine(bracketColor, Offset(ri, b), Offset(ri, b - cornerLen), stroke, StrokeCap.Round)

        // Subtle circular guide
        drawCircle(
            color = LunaColors.CameraYellow.copy(alpha = 0.22f),
            radius = r * 0.85f,
            center = Offset(cx, cy),
            style = Stroke(1.4f)
        )
    }
}

@Composable
fun MoonStatusChip(
    detected: Boolean,
    phaseLabel: String,
    illuminationPct: Int,
    confidence: Float,
    isBlownOut: Boolean,
    livePreviewActive: Boolean = false,
    onToggleLivePreview: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = detected,
        enter = fadeIn(tween(220)),
        exit = fadeOut(tween(180)),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xBB101218))
                .border(1.dp, LunaColors.CameraYellow.copy(alpha = 0.55f), RoundedCornerShape(18.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(LunaColors.CameraYellow)
            )
            Text(
                text = if (isBlownOut) "MOON · AUTO EV" else "MOON LOCKED · ${(confidence * 100).roundToInt()}%",
                color = LunaColors.CameraYellow,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.6.sp
            )
            Text(
                text = "$phaseLabel $illuminationPct%",
                color = LunaColors.TextSecondary,
                fontSize = 11.sp
            )
            if (onToggleLivePreview != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (livePreviewActive) LunaColors.CameraYellow else Color(0x33FFFFFF))
                        .clickable(onClick = onToggleLivePreview)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = if (livePreviewActive) "LIVE ON" else "LIVE OFF",
                        color = if (livePreviewActive) Color.Black else LunaColors.TextSecondary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.4.sp
                    )
                }
            }
        }
    }
}

/**
 * Samsung Galaxy Space Zoom corner minimap (appears when zoomed ≥ 10×).
 */
@Composable
fun SpaceZoomMinimap(
    zoomRatio: Float,
    previewImage: ImageBitmap?,
    moonDetected: Boolean,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = zoomRatio >= 10f,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .width(78.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xCC0B0D12))
                .border(1.dp, Color(0x66FFFFFF), RoundedCornerShape(10.dp))
                .padding(3.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(92.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color(0xFF06070B))
            ) {
                if (previewImage != null) {
                    Image(
                        bitmap = previewImage,
                        contentDescription = "Zoom minimap",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val frac = (1f / (zoomRatio / 3f)).coerceIn(0.12f, 0.72f)
                    val rw = size.width * frac
                    val rh = size.height * frac
                    val strokeColor = if (moonDetected) LunaColors.CameraYellow else Color.White
                    drawRect(
                        color = strokeColor,
                        topLeft = Offset((size.width - rw) / 2f, (size.height - rh) / 2f),
                        size = Size(rw, rh),
                        style = Stroke(width = 2.4f)
                    )
                }
            }
            Text(
                text = "Lock ${zoomRatio.roundToInt()}×",
                color = if (moonDetected) LunaColors.CameraYellow else LunaColors.TextSecondary,
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

@Composable
fun TapFocusReticle(
    position: Offset?,
    modifier: Modifier = Modifier
) {
    if (position == null) return
    Canvas(modifier = modifier.fillMaxSize()) {
        val r = 34f
        drawCircle(
            color = LunaColors.CameraYellow,
            radius = r,
            center = position,
            style = Stroke(width = 2.2f)
        )
        drawLine(LunaColors.CameraYellow, Offset(position.x, position.y - r), Offset(position.x, position.y - r + 8f), 2f)
        drawLine(LunaColors.CameraYellow, Offset(position.x, position.y + r), Offset(position.x, position.y + r - 8f), 2f)
        drawLine(LunaColors.CameraYellow, Offset(position.x - r, position.y), Offset(position.x - r + 8f, position.y), 2f)
        drawLine(LunaColors.CameraYellow, Offset(position.x + r, position.y), Offset(position.x + r - 8f, position.y), 2f)
    }
}

@Composable
fun MiniHistogram(
    bins: FloatArray,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(width = 96.dp, height = 42.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0x990D0F14))
            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp, vertical = 4.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (bins.isEmpty()) return@Canvas
            val bw = size.width / bins.size
            for (i in bins.indices) {
                val h = (bins[i].coerceIn(0f, 1f) * size.height)
                drawRect(
                    color = Color(0xCCFFFFFF),
                    topLeft = Offset(i * bw, size.height - h),
                    size = Size((bw - 1f).coerceAtLeast(1f), h)
                )
            }
        }
    }
}

@Composable
fun ProcessingOverlayPill(
    progress: PipelineProgress?,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = progress != null,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
    ) {
        if (progress != null) {
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xE613161E))
                    .border(1.dp, Color(0x55FFD60A), RoundedCornerShape(20.dp))
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = LunaColors.CameraYellow,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = progress.stage,
                        color = LunaColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                LinearProgressIndicator(
                    progress = { progress.progress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .width(210.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = LunaColors.CameraYellow,
                    trackColor = Color(0x33FFFFFF)
                )
            }
        }
    }
}
