package com.lunashot.camera

import com.lunashot.camera.lunar.MoonDetector
import com.lunashot.camera.lunar.MoonTracker
import com.lunashot.camera.lunar.PixelImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

class MoonDetectorTest {

    private fun makeNightSky(w: Int = 360, h: Int = 480, bg: Float = 0.02f): PixelImage {
        val pixels = IntArray(w * h) {
            PixelImage.packRgb(bg * 0.8f, bg * 0.9f, bg * 1.2f)
        }
        return PixelImage(w, h, pixels)
    }

    private fun drawSyntheticMoon(
        canvas: PixelImage,
        cx: Float,
        cy: Float,
        radius: Float,
        phase: String = "full",
        textured: Boolean = true,
        brightness: Float = 0.86f
    ) {
        val rng = Random(7)
        for (y in 0 until canvas.height) {
            for (x in 0 until canvas.width) {
                val dx = (x - cx) / radius
                val dy = (y - cy) / radius
                val d = hypot(dx, dy)
                if (d > 1f) continue

                val lit = when (phase) {
                    "full" -> true
                    "gibbous" -> dx > -0.35f * kotlin.math.sqrt(1f - dy * dy)
                    "quarter" -> dx >= 0f
                    "crescent" -> {
                        val termX = 0.45f * kotlin.math.sqrt(1f - dy * dy)
                        dx >= termX
                    }
                    else -> true
                }
                if (!lit) continue

                val tex = if (textured) {
                    val maria = 0.78f + 0.22f * sin(dx * 5.2f + dy * 2.1f) * sin(dy * 4.4f - dx * 1.7f)
                    val grain = (rng.nextFloat() - 0.5f) * 0.05f
                    (maria + grain).coerceIn(0.42f, 1.05f)
                } else 1.0f

                val v = (brightness * tex).coerceIn(0f, 1f)
                canvas.setPixel(x, y, PixelImage.packRgb(v, v * 0.98f, v * 0.94f))
            }
        }
    }

    @Test
    fun `detects full textured moon accurately`() {
        val img = makeNightSky()
        drawSyntheticMoon(img, 180f, 220f, 52f, phase = "full")
        val det = MoonDetector.detect(img)
        println("Full moon detection: $det")
        assertTrue(det.detected)
        assertTrue("Confidence ${det.confidence} should be >= 0.70", det.confidence >= 0.70f)
        assertEquals(180f, det.centerX, 6f)
        assertEquals(220f, det.centerY, 6f)
        assertEquals(52f, det.radiusPx, 6f)
    }

    @Test
    fun `detects first quarter moon and recovers true disc center`() {
        val img = makeNightSky()
        drawSyntheticMoon(img, 190f, 210f, 60f, phase = "quarter")
        val det = MoonDetector.detect(img)
        println("Quarter moon detection: $det")
        assertTrue("Quarter moon must be detected: $det", det.detected)
        assertEquals(190f, det.centerX, 12f)
        assertEquals(210f, det.centerY, 12f)
        assertEquals(60f, det.radiusPx, 12f)
        assertTrue("Quarter illumination ~0.5, got ${det.estimatedIllumination}", det.estimatedIllumination in 0.35f..0.72f)
    }

    @Test
    fun `detects waxing crescent moon`() {
        val img = makeNightSky()
        drawSyntheticMoon(img, 175f, 230f, 68f, phase = "crescent")
        val det = MoonDetector.detect(img)
        println("Crescent moon detection: $det")
        assertTrue("Crescent moon must be detected: $det", det.detected)
        assertTrue("Estimated illum should be < 0.55, got ${det.estimatedIllumination}", det.estimatedIllumination < 0.55f)
    }

    @Test
    fun `detects blown out white moon and flags auto EV drop`() {
        val img = makeNightSky()
        drawSyntheticMoon(img, 180f, 240f, 48f, phase = "full", textured = false, brightness = 0.99f)
        val det = MoonDetector.detect(img)
        println("Blown-out moon detection: $det")
        assertTrue("Should still detect blown-out moon so camera drops EV: $det", det.detected)
        assertTrue("Should flag isBlownOut", det.isBlownOut)
    }

    @Test
    fun `rejects flat daylight bright sky`() {
        val img = PixelImage(360, 480, IntArray(360 * 480) { PixelImage.packRgb(0.65f, 0.78f, 0.95f) })
        val det = MoonDetector.detect(img)
        assertFalse("Daylight sky must be rejected: $det", det.detected)
    }

    @Test
    fun `rejects empty starry night sky`() {
        val img = makeNightSky()
        // Tiny 2x2 star specks only
        for ((sx, sy) in listOf(40 to 60, 120 to 90, 290 to 140, 200 to 380, 90 to 310)) {
            img.setPixel(sx, sy, 0xFFFFFFFF.toInt())
            img.setPixel(sx + 1, sy, 0xFFDDDDDD.toInt())
        }
        val det = MoonDetector.detect(img)
        assertFalse("Empty starry sky must be rejected: $det", det.detected)
    }

    @Test
    fun `rejects flat untextured non-blown-out lamp circle`() {
        val img = makeNightSky(bg = 0.04f)
        drawSyntheticMoon(img, 180f, 240f, 48f, phase = "full", textured = false, brightness = 0.72f)
        val det = MoonDetector.detect(img)
        println("Flat lamp test -> $det")
        assertTrue("Flat un-textured lamp should either be rejected or have low confidence (<0.52)", !det.detected || det.confidence < 0.52f)
    }

    @Test
    fun `rejects jagged bright cloud blob`() {
        val img = makeNightSky(bg = 0.14f)
        for (y in 120 until 320) {
            for (x in 40 until 310) {
                val wave = sin(x * 0.06f) * 35f + sin(y * 0.08f) * 28f
                if (absDiff(y, 220f + wave) < 55f && x in 60..290) {
                    img.setPixel(x, y, PixelImage.packRgb(0.55f, 0.58f, 0.65f))
                }
            }
        }
        val det = MoonDetector.detect(img)
        println("Jagged cloud test -> $det")
        assertFalse("Jagged cloud patch must be rejected: $det", det.detected)
    }

    @Test
    fun `tracker applies hysteresis across brief missed frames`() {
        val img = makeNightSky()
        drawSyntheticMoon(img, 180f, 220f, 50f)
        val locked = MoonDetector.detect(img)
        val tracker = MoonTracker()
        assertTrue(tracker.update(locked).detected)
        val miss = MoonDetector.detect(makeNightSky())
        assertFalse(miss.detected)
        // Should hold lock for up to 3 dropped frames
        assertTrue(tracker.update(miss).detected)
        assertTrue(tracker.update(miss).detected)
        assertTrue(tracker.update(miss).detected)
        // Drop on 4th consecutive miss
        assertFalse(tracker.update(miss).detected)
    }

    private fun absDiff(a: Int, b: Float): Float = kotlin.math.abs(a - b)
}
