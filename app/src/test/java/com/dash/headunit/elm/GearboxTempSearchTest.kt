package com.dash.headunit.elm

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GearboxTempSearchTest {

    @After
    fun tearDown() = GearboxTempSearch.reset()

    private val dct = GearboxTempSearch.Candidate("703 220A7D", 0, "AB/2 (со знаком)")

    @Test
    fun findsDctOilFromCarScannerLog() {
        // 703 → 713: 62 0A 7D 00 5C — 0x005C / 2 = 46 °C.
        val m = GearboxTempSearch.matches(mapOf("703 220A7D" to listOf(0x00, 0x5C)), 46.0)
        assertEquals(46.0, m.first { it.candidate == dct }.value, 0.01)
    }

    @Test
    fun negativeSigned() {
        val v = GearboxTempSearch.values(mapOf("k" to listOf(0xFF, 0xF6)))
        assertEquals(-5.0, v.getValue(GearboxTempSearch.Candidate("k", 0, "AB/2 (со знаком)")), 0.01)
    }

    @Test
    fun checksNarrowDown() {
        // Сверка 1: обе величины ≈ 46; сверка 2: прогрелась только 0A7D.
        val other = GearboxTempSearch.Candidate("703 220A7C", 0, "AB/2 (со знаком)")
        GearboxTempSearch.check(mapOf("703 220A7D" to listOf(0, 92), "703 220A7C" to listOf(0, 92)), 46.0)
        assertTrue(other in GearboxTempSearch.survivors!!)
        GearboxTempSearch.check(mapOf("703 220A7D" to listOf(0, 140), "703 220A7C" to listOf(0, 92)), 70.0)
        val left = GearboxTempSearch.survivors!!
        assertTrue(dct in left)
        assertTrue(other !in left)
    }
}
