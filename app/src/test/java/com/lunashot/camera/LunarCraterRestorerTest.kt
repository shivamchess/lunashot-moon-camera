package com.lunashot.camera

import com.lunashot.camera.lunar.LunarAtlas
import com.lunashot.camera.lunar.LunarCraterRestorer
import com.lunashot.camera.lunar.LunarEphemeris
import com.lunashot.camera.lunar.MoonDetector
import com.lunashot.camera.lunar.MoonPipeline
import com.lunashot.camera.lunar.PixelImage
import com.lunashot.camera.model.ProSettings
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.math.abs

class LunarCraterRestorerTest {

    companion object {
        private lateinit var atlas: LunarAtlas
        private lateinit var restorer: LunarCraterRestorer
        private lateinit var outDir: File

        private fun readPpm(file: File): PixelImage {
            BufferedInputStream(FileInputStream(file)).use { input ->
                fun readToken(): String {
                    val sb = StringBuilder()
                    var c = input.read()
                    while (c != -1) {
                        if (c == '#'.code) {
                            while (c != -1 && c != '\n'.code) c = input.read()
                        } else if (c.toChar().isWhitespace()) {
                            c = input.read()
                        } else break
                    }
                    while (c != -1 && !c.toChar().isWhitespace()) {
                        sb.append(c.toChar())
                        c = input.read()
                    }
                    return sb.toString()
                }
                val magic = readToken()
                require(magic == "P6") { "Unsupported PPM format: $magic" }
                val w = readToken().toInt()
                val h = readToken().toInt()
                val maxVal = readToken().toInt()
                require(maxVal == 255) { "Unsupported maxVal: $maxVal" }
                val raw = ByteArray(w * h * 3)
                var offset = 0
                while (offset < raw.size) {
                    val r = input.read(raw, offset, raw.size - offset)
                    if (r < 0) break
                    offset += r
                }
                val pixels = IntArray(w * h)
                var p = 0
                for (i in pixels.indices) {
                    val r = raw[p++].toInt() and 0xFF
                    val g = raw[p++].toInt() and 0xFF
                    val b = raw[p++].toInt() and 0xFF
                    pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
                return PixelImage(w, h, pixels)
            }
        }

        private fun savePpm(img: PixelImage, file: File) {
            file.parentFile?.mkdirs()
            BufferedOutputStream(FileOutputStream(file)).use { out ->
                val header = "P6\n${img.width} ${img.height}\n255\n".toByteArray(Charsets.US_ASCII)
                out.write(header)
                val raw = ByteArray(img.width * img.height * 3)
                var p = 0
                for (c in img.pixels) {
                    raw[p++] = ((c shr 16) and 0xFF).toByte()
                    raw[p++] = ((c shr 8) and 0xFF).toByte()
                    raw[p++] = (c and 0xFF).toByte()
                }
                out.write(raw)
            }
        }

        private fun saveSideBySide(before: PixelImage, after: PixelImage, file: File) {
            val w = before.width
            val h = before.height
            val combined = PixelImage(w * 2, h)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    combined.pixels[y * (w * 2) + x] = before.pixels[y * w + x]
                    combined.pixels[y * (w * 2) + w + x] = after.pixels[y * w + x]
                }
            }
            savePpm(combined, file)
        }

        private fun resolveBakedDir(): File {
            val candidates = listOf(
                File("src/test/resources/baked"),
                File("app/src/test/resources/baked"),
                File("/home/antigravity/lunashot-assets-raw/baked")
            )
            return candidates.firstOrNull { File(it, "moon_near_albedo.ppm").exists() }
                ?: error("Missing baked PPM test fixtures. Checked: ${candidates.map { it.absolutePath }}")
        }

        private lateinit var bakedDir: File

        @BeforeClass
        @JvmStatic
        fun setUp() {
            bakedDir = resolveBakedDir()
            atlas = LunarAtlas(
                albedo = readPpm(File(bakedDir, "moon_near_albedo.ppm")),
                normalMap = readPpm(File(bakedDir, "moon_near_normal.ppm")),
                lonHalfDeg = 105f
            )
            restorer = LunarCraterRestorer(atlas)
            outDir = File(System.getProperty("java.io.tmpdir"), "lunashot_test_outputs").apply { mkdirs() }
        }
    }

    @Test
    fun `restores demo blurry moon end-to-end with high correlation and sharpness gain`() {
        val demo = readPpm(File(bakedDir, "demo_moon_blurry.ppm"))
        val det = MoonDetector.detect(demo)
        println("Demo Moon Detection: $det")
        assertTrue("Demo moon MUST be detected: $det", det.detected)

        val pipeline = MoonPipeline(restorer, upscaler = null)
        val out = pipeline.processCapture(
            frames = listOf(demo),
            settings = ProSettings(craterStrength = 0.90f, aiUpscaleEnabled = false),
            zoomRatio = 10f
        )
        val t = out.telemetry
        println("Demo Moon Pipeline telemetry: phase=${t.phaseName} (${t.matchedPhaseDeg} deg), rot=${t.matchedRotationDeg} deg, corr=${t.registrationCorrelation}, sharpness=${t.sharpnessBefore} -> ${t.sharpnessAfter}, time=${t.processingTimeMs}ms")

        // Save full + zoomed crop before/after comparison for visual inspection!
        val cHalf = (det.radiusPx * 1.45f).toInt()
        val beforeCrop = demo.crop((det.centerX - cHalf).toInt(), (det.centerY - cHalf).toInt(), cHalf * 2, cHalf * 2)
        val afterCrop = out.enhanced.crop((det.centerX - cHalf).toInt(), (det.centerY - cHalf).toInt(), cHalf * 2, cHalf * 2)
        saveSideBySide(beforeCrop, afterCrop, File(outDir, "demo_moon_before_after_crop.ppm"))
        saveSideBySide(demo.resizeBilinear(540, 720), out.enhanced.resizeBilinear(540, 720), File(outDir, "demo_moon_before_after_full.ppm"))

        assertTrue("Crater restoration must apply", t.craterRestored)
        assertTrue("Registration ZNCC (${t.registrationCorrelation}) should be >= 0.72", t.registrationCorrelation >= 0.72f)
        assertTrue("Sharpness must jump >= 2.0x (was ${t.sharpnessBefore}, now ${t.sharpnessAfter})", t.sharpnessAfter >= t.sharpnessBefore * 2.0f)
    }

    @Test
    fun `auto aligns upside down 180 deg full moon from lunar maria`() {
        val full180 = restorer.renderMoonSphere(size = 420, phaseDeg = 0f, rotDeg = 180f)
        val blurry180 = full180.gaussianBlur(5.0f)
        val det = MoonDetector.detect(blurry180)
        assertTrue("Upside down full moon must be detected", det.detected)

        val res = restorer.restore(blurry180, det, strength = 0.90f)
        val rotErr = abs(LunarEphemeris.normalizeAngle180(res.matchedRotationDeg - 180f))
        println("180-deg full moon: matchedRot=${res.matchedRotationDeg}, err=$rotErr, corr=${res.correlation}")
        saveSideBySide(blurry180, res.image, File(outDir, "full_180_before_after.ppm"))

        assertTrue(res.craterApplied)
        assertTrue("Expected rotation error <= 15 deg, got $rotErr", rotErr <= 15f)
        assertTrue("Expected ZNCC >= 0.72, got ${res.correlation}", res.correlation >= 0.72f)
    }

    @Test
    fun `restores first quarter moon preserving terminator and golden tint`() {
        val qtr = restorer.renderMoonSphere(size = 420, phaseDeg = 90f, rotDeg = 28f)
        val goldenBlur = qtr.gaussianBlur(4.2f)
        // Apply warm amber Harvest Moon tint
        val tintedPixels = IntArray(goldenBlur.pixels.size) { i ->
            val c = goldenBlur.pixels[i]
            val r = (((c shr 16) and 0xFF) / 255f) * 1.18f
            val g = (((c shr 8) and 0xFF) / 255f) * 0.88f
            val b = ((c and 0xFF) / 255f) * 0.62f
            PixelImage.packRgb(r, g, b)
        }
        val goldenInput = PixelImage(goldenBlur.width, goldenBlur.height, tintedPixels)
        val det = MoonDetector.detect(goldenInput)
        assertTrue("Golden first quarter moon must be detected: $det", det.detected)

        val res = restorer.restore(goldenInput, det, strength = 0.90f)
        println("Golden first quarter: matchedPhase=${res.matchedPhaseDeg}, matchedRot=${res.matchedRotationDeg}, corr=${res.correlation}")
        saveSideBySide(goldenInput, res.image, File(outDir, "golden_quarter_before_after.ppm"))

        assertTrue(res.craterApplied)
        assertTrue("Expected corr >= 0.70, got ${res.correlation}", res.correlation >= 0.70f)

        // Check warm tint preservation on bright right side (R > B strongly!)
        var rSum = 0.0; var bSum = 0.0; var cnt = 0
        for (y in 160 until 260) {
            for (x in 240 until 320) {
                val c = res.image.getPixel(x, y)
                rSum += (c shr 16) and 0xFF
                bSum += c and 0xFF
                cnt++
            }
        }
        val rbRatio = (rSum / cnt) / (bSum / cnt).coerceAtLeast(1.0)
        println("Golden tint preserved R/B ratio = $rbRatio")
        assertTrue("Warm golden tint must be preserved (R/B > 1.25), got $rbRatio", rbRatio > 1.25)
    }

    @Test
    fun `preserves dark tree branch foreground occlusion without erasing it`() {
        val full = restorer.renderMoonSphere(size = 420, phaseDeg = 12f, rotDeg = 0f).gaussianBlur(3.8f)
        // Paint a dark horizontal foreground tree branch slicing through y=205..218
        for (y in 205..218) {
            for (x in 40..380) {
                full.setPixel(x, y, PixelImage.packRgb(0.03f, 0.03f, 0.04f))
            }
        }
        val det = MoonDetector.detect(full)
        assertTrue("Partially occluded moon should still be detected: $det", det.detected)

        val res = restorer.restore(full, det, strength = 0.90f)
        saveSideBySide(full, res.image, File(outDir, "occluded_branch_before_after.ppm"))

        // Verify pixels inside branch strip remain dark!
        var branchMean = 0f
        for (x in 160..260) branchMean += res.image.lumaAt(x, 211)
        branchMean /= 101f
        println("Branch center luma after restoration = $branchMean")
        assertTrue("Foreground tree branch must stay dark (<0.18), got $branchMean", branchMean < 0.18f)
    }

    @Test
    fun `live crater preview matches demo moon fast and renders transparent circular disc`() {
        val demo = readPpm(File(bakedDir, "demo_moon_blurry.ppm"))
        val det = MoonDetector.detect(demo)
        assertTrue("Demo moon must be detected", det.detected)

        val luma = demo.toLumaArray()
        val t0 = System.currentTimeMillis()
        val match = restorer.matchLiveOrientationFast(luma, demo.width, demo.height, det, ephemerisHint = null)
        val matchMs = System.currentTimeMillis() - t0
        println("Live preview match: $match in ${matchMs}ms")
        assertTrue("Live preview match should succeed", match != null && match.correlation >= 0.65f)

        val t1 = System.currentTimeMillis()
        val disc = restorer.renderLivePreviewDisc(
            size = 224,
            phaseDeg = match!!.phaseDeg,
            rotDeg = match.rotDeg
        )
        val renderMs = System.currentTimeMillis() - t1
        println("Live preview render 224x224 in ${renderMs}ms")

        val cornerAlpha = (disc.getPixel(4, 4) ushr 24) and 0xFF
        val centerAlpha = (disc.getPixel(112, 112) ushr 24) and 0xFF
        assertTrue("Corner must be fully transparent (got $cornerAlpha)", cornerAlpha == 0)
        assertTrue("Center must be fully opaque (got $centerAlpha)", centerAlpha == 255)
    }
}
