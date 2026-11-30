package com.dash.headunit.elm

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ValueSearchTest {

    private val S = ValueSearch.GEARBOX

    @After
    fun tearDown() = S.reset()

    private val dct = ValueSearch.Candidate("703 220A7D", 0, "AB/2 (со знаком)")

    @Test
    fun findsDctOilFromCarScannerLog() {
        // 703 → 713: 62 0A 7D 00 5C — 0x005C / 2 = 46 °C.
        val m = S.matches(mapOf("703 220A7D" to listOf(0x00, 0x5C)), 46.0)
        assertEquals(46.0, m.first { it.candidate == dct }.value, 0.01)
    }

    @Test
    fun negativeSigned() {
        val v = S.values(mapOf("k" to listOf(0xFF, 0xF6)))
        assertEquals(-5.0, v.getValue(ValueSearch.Candidate("k", 0, "AB/2 (со знаком)")), 0.01)
    }

    @Test
    fun checksNarrowDown() {
        // Сверка 1: обе величины ≈ 46; сверка 2: прогрелась только 0A7D.
        val other = ValueSearch.Candidate("703 220A7C", 0, "AB/2 (со знаком)")
        S.check(mapOf("703 220A7D" to listOf(0, 92), "703 220A7C" to listOf(0, 92)), 46.0)
        assertTrue(other in S.survivors!!)
        S.check(mapOf("703 220A7D" to listOf(0, 140), "703 220A7C" to listOf(0, 92)), 70.0)
        val left = S.survivors!!
        assertTrue(dct in left)
        assertTrue(other !in left)
    }

    @Test
    fun flapsPercent() {
        val m = ValueSearch.HVAC_FLAPS.matches(mapOf("74B 226801" to listOf(0x80)), 50.0)
        assertTrue(m.any { it.candidate.formula == "A×100/255" })
    }
}
