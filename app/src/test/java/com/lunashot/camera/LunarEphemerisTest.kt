package com.lunashot.camera

import com.lunashot.camera.lunar.LunarEphemeris
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class LunarEphemerisTest {

    @Test
    fun `known full moon Dec 15 2024 is near 100 percent illuminated`() {
        val ts = Instant.parse("2024-12-15T09:02:00Z").toEpochMilli()
        val snap = LunarEphemeris.compute(ts)
        println("Dec 15 2024 Full Moon -> $snap")
        assertTrue("Expected illumination > 0.97, got ${snap.illuminationFraction}", snap.illuminationFraction > 0.97f)
        assertEquals("Full Moon", snap.phaseName)
    }

    @Test
    fun `known new moon Dec 30 2024 is near 0 percent illuminated`() {
        val ts = Instant.parse("2024-12-30T22:27:00Z").toEpochMilli()
        val snap = LunarEphemeris.compute(ts)
        println("Dec 30 2024 New Moon -> $snap")
        assertTrue("Expected illumination < 0.03, got ${snap.illuminationFraction}", snap.illuminationFraction < 0.03f)
        assertEquals("New Moon", snap.phaseName)
    }

    @Test
    fun `known first quarter Jan 6 2025 is near 50 percent waxing`() {
        val ts = Instant.parse("2025-01-06T23:56:00Z").toEpochMilli()
        val snap = LunarEphemeris.compute(ts)
        println("Jan 6 2025 First Quarter -> $snap")
        assertTrue("Expected waxing", snap.isWaxing)
        assertEquals(0.50f, snap.illuminationFraction, 0.06f)
        assertTrue("Expected positive phase angle", snap.phaseAngleDeg > 60f && snap.phaseAngleDeg < 115f)
    }

    @Test
    fun `phaseAngleFromIllumination round trips correctly`() {
        val full = LunarEphemeris.phaseAngleFromIllumination(0.99f, true)
        assertTrue("Full phase angle should be small, got $full", full < 15f)
        val qtrRight = LunarEphemeris.phaseAngleFromIllumination(0.5f, true)
        assertEquals(90f, qtrRight, 1f)
        val qtrLeft = LunarEphemeris.phaseAngleFromIllumination(0.5f, false)
        assertEquals(-90f, qtrLeft, 1f)
    }
}
