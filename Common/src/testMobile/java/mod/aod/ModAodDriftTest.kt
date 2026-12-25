package mod.aod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tk.glucodata.mod.aod.ModAodDrift
import kotlin.math.abs

/**
 * JugglucoNGmod phone AOD, the slow drift against burn-in (the owner, 04.12: "±8 dp"): a pixel a minute by the wall
 * clock, the whole travel walked evenly, on top of upstream's burn-in steps.
 */
class ModAodDriftTest {

    /** The test phone (Galaxy S24 Ultra at FHD+): 450 dpi - by memory, not measured. */
    private val phone = 2.8125f
    private val dashPeriod = 2f * 4f * phone
    private val m0 = 29_400_000L // a minute of December 2026 since the epoch

    @Test
    fun eightDpEachWayOnThePhone() {
        val d = ModAodDrift.at(m0, phone, dashPeriod)
        assertEquals(45, d.room) // 2 x 8 dp x 2.8125
        assertEquals(39, ModAodDrift.span(ModAodDrift.NUMBER_DRIFT_DP, phone))
    }

    @Test
    fun aPixelAMinuteAtMostSoNoEyeCatchesIt() {
        var last = ModAodDrift.at(m0, phone, dashPeriod)
        for (m in m0 + 1..m0 + 3_000) {
            val d = ModAodDrift.at(m, phone, dashPeriod)
            assertTrue("y jumps at $m", abs(d.y - last.y) <= 1)
            assertTrue("number jumps at $m", abs(d.numberX - last.numberX) <= 1)
            assertTrue("labels jump at $m", abs(d.labelX - last.labelX) <= 1)
            val step = (d.dashPhase - last.dashPhase + dashPeriod) % dashPeriod
            assertEquals("dashes at $m", 1f, step, 1e-3f)
            last = d
        }
    }

    @Test
    fun theWholeTravelIsWalkedEvenlyAndNeverLeft() {
        val room = ModAodDrift.span(ModAodDrift.DRIFT_DP, phone)
        val number = ModAodDrift.span(ModAodDrift.NUMBER_DRIFT_DP, phone)
        val seenY = IntArray(room + 1)
        val seenX = HashSet<Int>()
        for (m in m0 until m0 + 2L * room * number) {
            val d = ModAodDrift.at(m, phone, dashPeriod)
            assertTrue("y ${d.y} at $m", d.y in 0..room)
            assertTrue("number ${d.numberX} at $m", d.numberX in -number / 2..number - number / 2)
            assertTrue("labels ${d.labelX} at $m", d.labelX in 0..Math.round(ModAodDrift.LABEL_DRIFT_DP * phone))
            assertTrue("dashes ${d.dashPhase} at $m", d.dashPhase >= 0f && d.dashPhase < dashPeriod)
            seenY[d.y]++
            seenX += d.numberX
        }
        assertEquals(number + 1, seenX.size)
        // a triangle: the ends once a period, every inner pixel twice - nothing in the middle is favoured
        val inner = seenY.slice(1 until room)
        assertEquals(inner.first(), inner.min())
        assertEquals(inner.first(), inner.max())
        assertEquals(inner.first(), 2 * seenY[0])
    }

    @Test
    fun theUpAndDownAndTheSidewaysPeriodsDifferOnAnyPhone() {
        for (density in listOf(1.5f, 2f, 2.625f, 2.75f, 2.8125f, 3f, 3.5f, 4f)) {
            assertNotEquals("density $density", ModAodDrift.span(ModAodDrift.DRIFT_DP, density),
                ModAodDrift.span(ModAodDrift.NUMBER_DRIFT_DP, density))
        }
    }

    @Test
    fun anyMinuteStaysInRangeNegativeOrFarAhead() {
        val number = ModAodDrift.span(ModAodDrift.NUMBER_DRIFT_DP, phone)
        val label = Math.round(ModAodDrift.LABEL_DRIFT_DP * phone)
        for (m in listOf(Long.MIN_VALUE / 2, -1L, 0L, 1L, Long.MAX_VALUE / 2)) {
            val d = ModAodDrift.at(m, phone, dashPeriod)
            assertTrue("y at $m", d.y in 0..d.room)
            assertTrue("number at $m", d.numberX in -number / 2..number - number / 2)
            assertTrue("labels at $m", d.labelX in 0..label)
            assertTrue("dashes at $m", d.dashPhase >= 0f && d.dashPhase < dashPeriod)
        }
        assertEquals(0, ModAodDrift.triangle(123L, 0))
        assertEquals(0f, ModAodDrift.dashPhase(123L, 0f))
        // no density, no drift: the block as before
        val flat = ModAodDrift.at(m0, 0f, 0f)
        assertEquals(listOf(0, 0, 0, 0), listOf(flat.room, flat.y, flat.numberX, flat.labelX))
    }
}
