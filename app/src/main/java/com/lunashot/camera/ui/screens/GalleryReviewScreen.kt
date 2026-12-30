package com.lunashot.camera.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lunashot.camera.model.CapturedPhoto
import com.lunashot.camera.ui.theme.LunaColors
import kotlin.math.roundToInt

/**
 * Full-screen capture review with interactive draggable Before/After split-curtain comparison,
 * pinch-to-zoom crater inspection, and real NASA registration / sharpness telemetry.
 */
@Composable
fun GalleryReviewScreen(
    photo: CapturedPhoto,
    onBack: () -> Unit,
    onImportAnother: () -> Unit
) {
    val enhancedBmp = remember(photo.enhancedPath) {
        runCatching { BitmapFactory.decodeFile(photo.enhancedPath)?.asImageBitmap() }.getOrNull()
    }
    val originalBmp = remember(photo.originalPath) {
        photo.originalPath?.let { p ->
            runCatching { BitmapFactory.decodeFile(p)?.asImageBitmap() }.getOrNull()
        }
    }

    var compareEnabled by remember { mutableStateOf(originalBmp != null) }
    var splitFraction by remember { mutableFloatStateOf(0.5f) }
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LunaColors.Black)
    ) {
        // Top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Text(
                text = if (photo.telemetry?.craterRestored == true) {
                    "${photo.telemetry.phaseName} · ${photo.telemetry.illuminationPercent}%"
                } else {
                    "Capture Review"
                },
                color = LunaColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (originalBmp != null) {
                    IconButton(onClick = { compareEnabled = !compareEnabled }) {
                        Icon(
                            imageVector = Icons.Rounded.Compare,
                            contentDescription = "Toggle Before/After",
                            tint = if (compareEnabled) LunaColors.CameraYellow else Color.White
                        )
                    }
                }
                IconButton(onClick = onImportAnother) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = "Import photo", tint = Color.White)
                }
            }
        }

        // Main image viewport with interactive split curtain & pinch zoom
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clipToBounds()
                .background(Color(0xFF050608))
                .pointerInput(compareEnabled) {
                    if (compareEnabled) {
                        detectHorizontalDragGestures { change, drag ->
                            change.consume()
                            splitFraction = (splitFraction + drag / size.width.toFloat()).coerceIn(0.05f, 0.95f)
                        }
                    } else {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val next = (zoomScale * zoom).coerceIn(1f, 6f)
                            zoomScale = next
                            if (next > 1f) {
                                panX += pan.x
                                panY += pan.y
                            } else {
                                panX = 0f; panY = 0f
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            if (enhancedBmp != null && compareEnabled && originalBmp != null) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val imgRatio = enhancedBmp.width.toFloat() / enhancedBmp.height.toFloat()
                    val viewRatio = size.width / size.height
                    val drawW: Float
                    val drawH: Float
                    if (imgRatio > viewRatio) {
                        drawW = size.width
                        drawH = size.width / imgRatio
                    } else {
                        drawH = size.height
                        drawW = size.height * imgRatio
                    }
                    val left = ((size.width - drawW) / 2f).roundToInt()
                    val top = ((size.height - drawH) / 2f).roundToInt()
                    val dstSize = IntSize(drawW.roundToInt(), drawH.roundToInt())
                    val splitX = size.width * splitFraction

                    // Left half: ORIGINAL
                    clipRect(left = 0f, top = 0f, right = splitX, bottom = size.height) {
                        drawImage(originalBmp, dstOffset = IntOffset(left, top), dstSize = dstSize)
                    }
                    // Right half: ENHANCED (NASA Real Craters + AI Upscaled)
                    clipRect(left = splitX, top = 0f, right = size.width, bottom = size.height) {
                        drawImage(enhancedBmp, dstOffset = IntOffset(left, top), dstSize = dstSize)
                    }

                    // Split divider line & yellow handle knob
                    drawLine(
                        color = LunaColors.CameraYellow,
                        start = Offset(splitX, top.toFloat()),
                        end = Offset(splitX, (top + drawH)),
                        strokeWidth = 3f
                    )
                    drawCircle(
                        color = Color.Black,
                        radius = 20f,
                        center = Offset(splitX, size.height / 2f)
                    )
                    drawCircle(
                        color = LunaColors.CameraYellow,
                        radius = 18f,
                        center = Offset(splitX, size.height / 2f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(3f)
                    )
                }

                // Floating labels
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "ORIGINAL",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xAA000000))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                    Text(
                        "ENHANCED",
                        color = LunaColors.CameraYellow,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xAA000000))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            } else if (enhancedBmp != null) {
                Image(
                    bitmap = enhancedBmp,
                    contentDescription = "Enhanced Moon Photo",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = zoomScale,
                            scaleY = zoomScale,
                            translationX = panX,
                            translationY = panY
                        )
                )
            } else {
                Text("Image unavailable", color = LunaColors.TextMuted)
            }
        }

        // Bottom telemetry strip
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(LunaColors.SurfaceDark)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val t = photo.telemetry
            if (t != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = if (t.craterRestored) LunaColors.CameraYellow else LunaColors.TextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = if (t.craterRestored) {
                            "Real NASA LROC/LOLA Craters Restored · ${t.aiUpscalerLabel}"
                        } else {
                            "Processed · ${t.aiUpscalerLabel}"
                        },
                        color = if (t.craterRestored) LunaColors.CameraYellow else LunaColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TelemetryStat("MATCH", if (t.craterRestored) "${(t.registrationCorrelation * 100).roundToInt()}%" else "—")
                    TelemetryStat("ROTATION", if (t.craterRestored) "${t.matchedRotationDeg.roundToInt()}°" else "—")
                    TelemetryStat(
                        "SHARPNESS",
                        "${t.sharpnessBefore.roundToInt()} → ${t.sharpnessAfter.roundToInt()}"
                    )
                    TelemetryStat("STACK", "${t.stackedFrames}f")
                    TelemetryStat("TIME", "${t.processingTimeMs} ms")
                }
            } else {
                Text(
                    text = "Saved to Pictures/LunaShot · Tap compare icon above to inspect craters",
                    color = LunaColors.TextSecondary,
                    fontSize = 12.sp
                )
            }

            if (originalBmp != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (compareEnabled) "Drag slider line · Tap to zoom" else "Pinch to zoom · Tap Compare for split view",
                        color = LunaColors.TextMuted,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .weight(1f)
                            .align(Alignment.CenterVertically)
                    )
                    Text(
                        text = if (compareEnabled) "ZOOM MODE" else "COMPARE",
                        color = Color.Black,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(LunaColors.CameraYellow)
                            .clickable {
                                compareEnabled = !compareEnabled
                                if (compareEnabled) { zoomScale = 1f; panX = 0f; panY = 0f }
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun TelemetryStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = label, color = LunaColors.TextMuted, fontSize = 9.sp, letterSpacing = 0.6.sp)
        Text(text = value, color = LunaColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}
