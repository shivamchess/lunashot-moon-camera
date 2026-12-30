package com.lunashot.camera.lunar

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

data class EphemerisSnapshot(
    val ageDays: Double,
    val phaseAngleDeg: Float,       // 0 = Full, +90 = Waxing First Quarter (lit right), -90 = Waning Last Quarter (lit left), ±180 = New
    val illuminationFraction: Float,
    val isWaxing: Boolean,
    val phaseName: String,
    val librationLonDeg: Float,
    val librationLatDeg: Float
)

/**
 * Offline astronomical Moon ephemeris based on Jean Meeus ("Astronomical Algorithms", ch. 47/48).
 * Accurate to within ~1° for phase angle and ~1% illumination without network access.
 */
object LunarEphemeris {

    private const val SYNODIC_MONTH = 29.530588853

    fun compute(epochMillis: Long): EphemerisSnapshot {
        val jd = epochMillis / 86_400_000.0 + 2_440_587.5
        val t = (jd - 2_451_545.0) / 36_525.0

        // Mean elongation of the Moon (degrees)
        val d = norm360(
            297.8501921 + 445_267.1114034 * t - 0.0018819 * t * t +
                t * t * t / 545_868.0 - t * t * t * t / 113_065_000.0
        )
        // Sun's mean anomaly (degrees)
        val m = norm360(357.5291092 + 35_999.0502909 * t - 0.0001536 * t * t)
        // Moon's mean anomaly (degrees)
        val mPrime = norm360(134.9633964 + 477_198.8675055 * t + 0.0087414 * t * t)
        // Moon's argument of latitude (degrees)
        val f = norm360(93.2720950 + 483_202.0175233 * t - 0.0036539 * t * t)

        // Phase angle i (0 = Full Moon, 180 = New Moon)
        val dr = d.toRad()
        val mr = m.toRad()
        val mpr = mPrime.toRad()
        val i = (180.0 - d -
            6.289 * sin(mpr) +
            2.100 * sin(mr) -
            1.274 * sin(2.0 * dr - mpr) -
            0.658 * sin(2.0 * dr) -
            0.214 * sin(2.0 * mpr) -
            0.110 * sin(dr)).coerceIn(0.0, 180.0)

        val illumination = ((1.0 + cos(i.toRad())) * 0.5).toFloat().coerceIn(0f, 1f)

        // Signed elongation: D in (0, 180) is waxing (right half lit in Northern Hemisphere)
        val isWaxing = d < 180.0
        val signedPhaseDeg = (if (isWaxing) i else -i).toFloat()

        // Approximate Moon age in days from mean elongation
        val ageDays = (d / 360.0) * SYNODIC_MONTH

        // Approximate optical libration in longitude & latitude (good enough for subtle limb match)
        val libLon = (6.289 * sin(mpr)).toFloat().coerceIn(-7.5f, 7.5f)
        val libLat = (6.68 * sin(f.toRad())).toFloat().coerceIn(-6.7f, 6.7f)

        val phaseName = when {
            illumination < 0.03f -> "New Moon"
            illumination > 0.97f -> "Full Moon"
            isWaxing && illumination < 0.45f -> "Waxing Crescent"
            isWaxing && illumination < 0.55f -> "First Quarter"
            isWaxing -> "Waxing Gibbous"
            !isWaxing && illumination > 0.55f -> "Waning Gibbous"
            !isWaxing && illumination > 0.45f -> "Last Quarter"
            else -> "Waning Crescent"
        }

        return EphemerisSnapshot(
            ageDays = ageDays,
            phaseAngleDeg = signedPhaseDeg,
            illuminationFraction = illumination,
            isWaxing = isWaxing,
            phaseName = phaseName,
            librationLonDeg = libLon,
            librationLatDeg = libLat
        )
    }

    /**
     * Approximate phase angle from an illuminated fraction [0..1] and side (+1 = lit right, -1 = lit left).
     */
    fun phaseAngleFromIllumination(illum: Float, litRight: Boolean): Float {
        val k = illum.coerceIn(0.01f, 0.999f).toDouble()
        val cosI = (2.0 * k - 1.0).coerceIn(-1.0, 1.0)
        val iDeg = Math.toDegrees(kotlin.math.acos(cosI))
        return (if (litRight) iDeg else -iDeg).toFloat()
    }

    fun normalizeAngle180(deg: Float): Float {
        var a = deg % 360f
        if (a > 180f) a -= 360f
        if (a < -180f) a += 360f
        return a
    }

    private fun norm360(deg: Double): Double {
        var r = deg - floor(deg / 360.0) * 360.0
        if (r < 0) r += 360.0
        return r
    }

    private fun Double.toRad(): Double = this * PI / 180.0
}
