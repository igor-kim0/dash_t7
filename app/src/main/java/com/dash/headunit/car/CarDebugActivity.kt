package com.dash.headunit.car

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.graphics.Typeface
import android.widget.EditText
import android.util.TypedValue
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.dash.headunit.diag.ClusterGaugesTest
import com.dash.headunit.elm.ElmScanner
import com.dash.headunit.elm.GearboxTempSearch
import java.util.Locale

/**
 * Экран диагностики (кнопка в колонке дашборда): тест приборки «Спрятать всё» /
 * «Показать всё» ([ClusterGaugesTest.setAll]) и поиск температуры КПП по OBD
 * ([ElmScanner.Mode.GEARBOX] + [GearboxTempSearch]).
 * Прежние пробы (лог поездок, вид приборки, шкалы/лампы на 30 с, GPS,
 * шины, яркость, радио) убраны — их классы и история в git.
 */
class CarDebugActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        root.addView(TextView(this).apply {
            text = "Тест приборки"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        })
        root.addView(TextView(this).apply {
            text = "«Спрятать всё» прячет всё штатное на приборке, кроме ламп, пока не нажмёте " +
                "«Показать всё» (или до следующего включения зажигания). Своя тема приборки может " +
                "спрятать/вернуть штатное сама — для проверки выберите «Штатную». " +
                "Отчёт — files/cluster/gauges_set_*.txt."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(8), 0, 0)
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Button(this).apply {
            text = "Спрятать всё"
            setOnClickListener { ClusterGaugesTest.setAll(this@CarDebugActivity, hide = true) }
        })
        row.addView(Button(this).apply {
            text = "Показать всё"
            setOnClickListener { ClusterGaugesTest.setAll(this@CarDebugActivity, hide = false) }
        })
        root.addView(row)
        addGearbox(root)
        setContentView(android.widget.ScrollView(this).apply { addView(root) })
    }

    // ---------- OBD: температура КПП ----------

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var gbStatus: TextView
    private lateinit var gbKnown: TextView
    private lateinit var gbResult: TextView
    private val gbTick = object : Runnable {
        override fun run() {
            renderGearbox()
            handler.postDelayed(this, 1000)
        }
    }

    private fun addGearbox(root: LinearLayout) {
        root.addView(TextView(this).apply {
            text = "OBD: температура КПП"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setPadding(0, dp(24), 0, 0)
        })
        root.addView(TextView(this).apply {
            text = "Опрос по кругу блоков КПП через ELM: DCT 703 (все DID страницы 0Axx из лога " +
                "Car Scanner) и 7E1 (222002, 0105). Введите, что сейчас показывает Car Scanner, и " +
                "нажмите «Сверить» — останутся DID, совпавшие (±${GearboxTempSearch.TOLERANCE.toInt()} °C) " +
                "во всех сверках. Сверяйте 2–3 раза при разной температуре (холодная / после поездки). " +
                "Car Scanner и наш опрос не работают одновременно на одном адаптере — значение " +
                "запишите заранее. Лог — files/obd_scan/obd_gearbox_*.txt."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(8), 0, 0)
        })
        val run = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        run.addView(Button(this).apply {
            text = "Запустить опрос"
            setOnClickListener { ElmScanner.request(this@CarDebugActivity, ElmScanner.Mode.GEARBOX) }
        })
        run.addView(Button(this).apply {
            text = "Остановить"
            setOnClickListener { ElmScanner.stop() }
        })
        root.addView(run)
        gbStatus = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) }
        root.addView(gbStatus)
        gbKnown = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, dp(8), 0, 0)
        }
        root.addView(gbKnown)

        val input = EditText(this).apply {
            hint = "°C в Car Scanner"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or
                InputType.TYPE_NUMBER_FLAG_DECIMAL
            minEms = 6
        }
        val checkRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        checkRow.addView(input)
        checkRow.addView(Button(this).apply {
            text = "Сверить"
            setOnClickListener {
                val t = input.text.toString().replace(',', '.').toDoubleOrNull()
                if (t == null) {
                    gbResult.text = "Введите число, напр. 45 или -3,5"
                    return@setOnClickListener
                }
                val fresh = freshReadings()
                if (fresh.isEmpty()) {
                    gbResult.text = "Нет свежих ответов КПП — запустите опрос (ELM подключён, зажигание включено)"
                    return@setOnClickListener
                }
                GearboxTempSearch.check(fresh, t)
                input.text.clear()
                renderGearbox()
            }
        })
        checkRow.addView(Button(this).apply {
            text = "Сбросить сверки"
            setOnClickListener {
                GearboxTempSearch.reset()
                renderGearbox()
            }
        })
        root.addView(checkRow)
        gbResult = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        root.addView(gbResult)
    }

    /** Ответы не старше [FRESH_MS] — для сверки. */
    private fun freshReadings(): Map<String, List<Int>> {
        val now = SystemClock.uptimeMillis()
        return ElmScanner.gearbox.filterValues { now - it.at < FRESH_MS }.mapValues { it.value.bytes }
    }

    private fun renderGearbox() {
        if (!::gbStatus.isInitialized) return
        gbStatus.text = ElmScanner.status
        val now = SystemClock.uptimeMillis()
        val r = ElmScanner.gearbox
        gbKnown.text = KNOWN.joinToString("\n") { (key, label, f) ->
            val rd = r[key]
            val v = rd?.bytes?.let(f)
            val age = rd?.let { (now - it.at) / 1000 }
            "$label: " + (if (v == null) "—" else "%.1f °C".format(Locale.US, v) + if (age != null && age > 5) " (${age} с назад)" else "")
        }
        val survivors = GearboxTempSearch.survivors
        if (survivors == null) {
            gbResult.text = "Сверок нет. Ответов КПП: ${r.size}."
            return
        }
        val values = GearboxTempSearch.values(freshReadings())
        val sb = StringBuilder()
        sb.append("Сверки: ").append(GearboxTempSearch.checks.joinToString(" → ") {
            "%.1f °C (%d)".format(Locale.US, it.first, it.second)
        }).append('\n')
        sb.append("Осталось кандидатов: ${survivors.size}\n")
        survivors.sortedBy { it.toString() }.take(MAX_SHOWN).forEach { c ->
            val v = values[c]
            sb.append("$c = ").append(if (v == null) "—" else "%.1f".format(Locale.US, v)).append('\n')
        }
        if (survivors.size > MAX_SHOWN) sb.append("… ещё ${survivors.size - MAX_SHOWN}")
        gbResult.text = sb
    }

    override fun onResume() {
        super.onResume()
        handler.post(gbTick)
    }

    override fun onPause() {
        handler.removeCallbacks(gbTick)
        super.onPause()
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
        ).toInt()

    private companion object {
        const val FRESH_MS = 10_000L
        const val MAX_SHOWN = 40

        private fun s16(b: List<Int>): Double? =
            if (b.size < 2) null else ((b[0] shl 8) or b[1]).let { if (it >= 0x8000) it - 0x10000 else it } / 2.0

        /** Известные варианты: ключ ответа, подпись, формула. */
        val KNOWN: List<Triple<String, String, (List<Int>) -> Double?>> = listOf(
            Triple("703 220A7D", "Масло DCT (703 220A7D, AB/2)", ::s16),
            Triple("703 220A7B", "Сцепление 1 (703 220A7B, AB/2)", ::s16),
            Triple("703 220A7C", "Сцепление 2 (703 220A7C, AB/2)", ::s16),
            Triple("7E1 222002", "Масло DCT? (7E1 222002, A−40)", { b -> b.firstOrNull()?.let { it - 40.0 } }),
            Triple("7E1 0105", "ОЖ от КПП (7E1 0105, A−40)", { b -> b.firstOrNull()?.let { it - 40.0 } }),
        )
    }
}
