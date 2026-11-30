package com.dash.headunit.elm

import kotlin.math.abs

/**
 * Поиск температуры КПП в ответах блоков ([ElmScanner.gearbox]): пользователь
 * вводит, что показывает Car Scanner, — перебираем байты каждого ответа
 * (со всеми смещениями) и типовые формулы, оставляем близкие к введённому.
 * Одна сверка даёт много случайных совпадений (A и A−40 покрывают почти всё),
 * поэтому сверки копятся: остаются кандидаты, совпавшие КАЖДЫЙ раз —
 * сверять стоит при разной температуре (холодная / прогретая коробка).
 */
object GearboxTempSearch {

    /** Формула над байтами ответа начиная со смещения; null — не хватает байт. */
    class Formula(val name: String, val width: Int, val f: (Int, Int) -> Double)

    val FORMULAS = listOf(
        Formula("A", 1) { a, _ -> a.toDouble() },
        Formula("A−40", 1) { a, _ -> a - 40.0 },
        Formula("A−50", 1) { a, _ -> a - 50.0 },
        Formula("A×0,75−48", 1) { a, _ -> a * 0.75 - 48 },
        Formula("A/2−40", 1) { a, _ -> a / 2.0 - 40 },
        Formula("AB/2 (со знаком)", 2) { a, b -> signed16(a, b) / 2.0 },
        Formula("AB/10 (со знаком)", 2) { a, b -> signed16(a, b) / 10.0 },
        Formula("AB/10−40", 2) { a, b -> (a * 256 + b) / 10.0 - 40 },
        Formula("AB/16 (со знаком)", 2) { a, b -> signed16(a, b) / 16.0 },
        Formula("AB/100 (со знаком)", 2) { a, b -> signed16(a, b) / 100.0 },
        Formula("AB−40", 2) { a, b -> (a * 256 + b) - 40.0 },
        Formula("AB/10−273,1", 2) { a, b -> (a * 256 + b) / 10.0 - 273.1 },
    )

    private fun signed16(a: Int, b: Int): Int = ((a shl 8) or b).let { if (it >= 0x8000) it - 0x10000 else it }

    /** Кандидат: ключ ответа + смещение + формула. */
    data class Candidate(val key: String, val offset: Int, val formula: String) {
        override fun toString() = "$key +$offset $formula"
    }

    data class Match(val candidate: Candidate, val value: Double, val diff: Double)

    /** Все значения каждого кандидата в текущих ответах. */
    fun values(readings: Map<String, List<Int>>): Map<Candidate, Double> {
        val out = LinkedHashMap<Candidate, Double>()
        for ((key, bytes) in readings) {
            for (off in bytes.indices) for (fm in FORMULAS) {
                if (off + fm.width > bytes.size) continue
                out[Candidate(key, off, fm.name)] = fm.f(bytes[off], bytes.getOrElse(off + 1) { 0 })
            }
        }
        return out
    }

    /** Кандидаты, отличающиеся от [target] не больше [tol], — ближайшие первыми. */
    fun matches(readings: Map<String, List<Int>>, target: Double, tol: Double = TOLERANCE): List<Match> =
        values(readings).mapNotNull { (c, v) ->
            val d = abs(v - target)
            if (d <= tol) Match(c, v, d) else null
        }.sortedBy { it.diff }

    const val TOLERANCE = 2.0

    // ---------- накопленные сверки ----------

    /** Сверки: введённое значение и сколько кандидатов совпало. */
    val checks = ArrayList<Pair<Double, Int>>()

    /** Кандидаты, совпавшие во всех сверках; null — сверок ещё не было. */
    var survivors: Set<Candidate>? = null
        private set

    /** Новая сверка с текущими ответами; вернуть оставшихся (ближайшие первыми). */
    @Synchronized
    fun check(readings: Map<String, List<Int>>, target: Double): List<Match> {
        val now = matches(readings, target)
        val prev = survivors
        val keep = if (prev == null) now else now.filter { it.candidate in prev }
        survivors = keep.map { it.candidate }.toSet()
        checks += target to keep.size
        return keep
    }

    @Synchronized
    fun reset() {
        checks.clear()
        survivors = null
    }
}
