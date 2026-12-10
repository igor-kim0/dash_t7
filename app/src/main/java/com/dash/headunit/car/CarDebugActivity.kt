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
import com.dash.headunit.diag.QnxSnapshot
import com.dash.headunit.elm.ElmScanner
import com.dash.headunit.elm.ValueSearch
import java.util.Locale

/**
 * Экран диагностики (кнопка в колонке дашборда): тест приборки «Спрятать всё» /
 * «Показать всё» ([ClusterGaugesTest.setAll]) и поиск по OBD (сверка с Car Scanner,
 * [ValueSearch]): температура КПП ([ElmScanner.Mode.GEARBOX]) и положение
 * заслонок климата ([ElmScanner.Mode.HVAC]), «Снимок QNX» ([QnxSnapshot]) — опись
 * всего PPS, процессов и устройств приборки (только чтение).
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
        root.addView(TextView(this).apply {
            text = "Снимок QNX"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setPadding(0, dp(24), 0, 0)
        })
        root.addView(TextView(this).apply {
            text = "Только чтение: все объекты PPS приборки (дважды с паузой 5 с), процессы и " +
                "устройства QNX. Около минуты. Лучше при работающем двигателе; можно снять дважды — " +
                "на стоянке и в движении. Отчёт — files/cluster/qnx_snapshot_*.txt."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(8), 0, 0)
        })
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(Button(this@CarDebugActivity).apply {
                text = "Снять"
                setOnClickListener { QnxSnapshot.start(this@CarDebugActivity) }
            })
        })
        sections += addSearch(root, GEARBOX)
        sections += addSearch(root, HVAC)
        setContentView(android.widget.ScrollView(this).apply { addView(root) })
    }

    // ---------- OBD: поиск величины по значению из Car Scanner ----------

    /** Описание секции поиска. */
    private class SearchSpec(
        val title: String,
        val about: String,
        val mode: ElmScanner.Mode,
        val search: ValueSearch,
        val unit: String,
        /** Префиксы ключей [ElmScanner.live] этой секции («703 », «7E1 »). */
        val prefixes: List<String>,
        /** Известные варианты: ключ ответа, подпись, формула. */
        val known: List<Triple<String, String, (List<Int>) -> Double?>> = emptyList(),
        /** Показывать сырые ответы (когда известных вариантов нет). */
        val raw: Boolean = false,
    )

    private class Section(val spec: SearchSpec, val status: TextView, val known: TextView, val result: TextView)

    private val sections = ArrayList<Section>()
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            sections.forEach(::render)
            handler.postDelayed(this, 1000)
        }
    }

    private fun addSearch(root: LinearLayout, spec: SearchSpec): Section {
        root.addView(TextView(this).apply {
            text = spec.title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setPadding(0, dp(24), 0, 0)
        })
        root.addView(TextView(this).apply {
            text = spec.about + " Введите, что сейчас показывает Car Scanner, и нажмите «Сверить» — " +
                "останутся параметры, совпавшие (±${fmt(spec.search.tolerance)} ${spec.unit}) во всех " +
                "сверках. Сверяйте 2–3 раза при разных значениях. Car Scanner и наш опрос не работают " +
                "одновременно на одном адаптере — значение запишите заранее. " +
                "Лог — files/obd_scan/obd_${spec.mode.name.lowercase()}_*.txt."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(8), 0, 0)
        })
        val run = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        run.addView(Button(this).apply {
            text = "Запустить опрос"
            setOnClickListener { ElmScanner.request(this@CarDebugActivity, spec.mode) }
        })
        run.addView(Button(this).apply {
            text = "Остановить"
            setOnClickListener { ElmScanner.stop() }
        })
        root.addView(run)
        val status = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f) }
        root.addView(status)
        val known = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, dp(8), 0, 0)
        }
        root.addView(known)

        val result = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        val section = Section(spec, status, known, result)
        val input = EditText(this).apply {
            hint = "${spec.unit} в Car Scanner"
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
                    result.text = "Введите число, напр. 45 или 12,5"
                    return@setOnClickListener
                }
                val fresh = freshReadings(spec)
                if (fresh.isEmpty()) {
                    result.text = "Нет свежих ответов — запустите опрос (ELM подключён, зажигание включено)"
                    return@setOnClickListener
                }
                spec.search.check(fresh, t)
                input.text.clear()
                render(section)
            }
        })
        checkRow.addView(Button(this).apply {
            text = "Сбросить сверки"
            setOnClickListener {
                spec.search.reset()
                render(section)
            }
        })
        root.addView(checkRow)
        root.addView(result)
        return section
    }

    /** Ответы этой секции не старше [FRESH_MS]. */
    private fun freshReadings(spec: SearchSpec): Map<String, List<Int>> {
        val now = SystemClock.uptimeMillis()
        return ElmScanner.live.filter { (k, r) -> spec.prefixes.any(k::startsWith) && now - r.at < FRESH_MS }
            .mapValues { it.value.bytes }
    }

    private fun render(sec: Section) {
        val spec = sec.spec
        sec.status.text = if (ElmScanner.running == spec.mode || ElmScanner.status.startsWith(spec.mode.title))
            ElmScanner.status else "не запущен"
        val now = SystemClock.uptimeMillis()
        val live = ElmScanner.live
        sec.known.text = spec.known.joinToString("\n") { (key, label, f) ->
            val rd = live[key]
            val v = rd?.bytes?.let(f)
            val age = rd?.let { (now - it.at) / 1000 }
            "$label: " + (if (v == null) "—" else "${fmt(v)} ${spec.unit}" +
                if (age != null && age > 5) " (${age} с назад)" else "")
        }
        sec.known.visibility = if (spec.known.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        val sb = StringBuilder()
        val survivors = spec.search.survivors
        if (survivors == null) {
            sb.append("Сверок нет.\n")
        } else {
            val values = spec.search.values(freshReadings(spec))
            sb.append("Сверки: ").append(spec.search.checks.joinToString(" → ") {
                "${fmt(it.first)} ${spec.unit} (${it.second})"
            }).append('\n')
            sb.append("Осталось кандидатов: ${survivors.size}\n")
            survivors.sortedBy { it.toString() }.take(MAX_SHOWN).forEach { c ->
                sb.append("$c = ").append(values[c]?.let(::fmt) ?: "—").append('\n')
            }
            if (survivors.size > MAX_SHOWN) sb.append("… ещё ${survivors.size - MAX_SHOWN}\n")
        }
        if (spec.raw) {
            val fresh = live.filterKeys { k -> spec.prefixes.any(k::startsWith) }
            sb.append("\nОтветы (${fresh.size}), байты hex:\n")
            fresh.keys.sorted().forEach { k ->
                sb.append(k).append(": ").append(fresh.getValue(k).bytes.joinToString(" ") { "%02X".format(it) })
                    .append('\n')
            }
        }
        sec.result.text = sb
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
        ).toInt()

    private companion object {
        const val FRESH_MS = 10_000L
        const val MAX_SHOWN = 40

        fun fmt(v: Double): String = "%.1f".format(Locale.US, v).removeSuffix(".0")

        private fun s16half(b: List<Int>): Double? =
            if (b.size < 2) null else ValueSearch.signed16(b[0], b[1]) / 2.0

        val GEARBOX = SearchSpec(
            title = "OBD: температура КПП",
            about = "Опрос по кругу блоков КПП через ELM: DCT 703 (все DID страницы 0Axx из лога " +
                "Car Scanner) и 7E1 (те же 0A7D/0A7B/0A7C — на клоне ELM отвечает только он; 222002, 0105).",
            mode = ElmScanner.Mode.GEARBOX,
            search = ValueSearch.GEARBOX,
            unit = "°C",
            prefixes = listOf("703 ", "7E1 "),
            known = listOf(
                Triple("703 220A7D", "Масло DCT (703 220A7D, AB/2)", ::s16half),
                Triple("703 220A7B", "Сцепление 1 (703 220A7B, AB/2)", ::s16half),
                Triple("703 220A7C", "Сцепление 2 (703 220A7C, AB/2)", ::s16half),
                Triple("7E1 220A7D", "Масло DCT (7E1 220A7D, AB/2)", ::s16half),
                Triple("7E1 220A7B", "Сцепление 1 (7E1 220A7B, AB/2)", ::s16half),
                Triple("7E1 220A7C", "Сцепление 2 (7E1 220A7C, AB/2)", ::s16half),
                Triple("7E1 222002", "Масло DCT? (7E1 222002, A−40)", { b -> b.firstOrNull()?.let { it - 40.0 } }),
                Triple("7E1 0105", "ОЖ от КПП (7E1 0105, A−40)", { b -> b.firstOrNull()?.let { it - 40.0 } }),
            ),
        )

        val HVAC = SearchSpec(
            title = "OBD: заслонки климата",
            about = "Блок климата 74B→75B: сначала поиск отвечающих DID на странице 68xx (~1–2 мин), " +
                "затем опрос их по кругу. Ниже — сырые ответы: двигайте заслонку (режим обдува, " +
                "температура, рециркуляция) и смотрите, какие байты меняются.",
            mode = ElmScanner.Mode.HVAC,
            search = ValueSearch.HVAC_FLAPS,
            unit = "%",
            prefixes = listOf("74B "),
            raw = true,
        )
    }
}
