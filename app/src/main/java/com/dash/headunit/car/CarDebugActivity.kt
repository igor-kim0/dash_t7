package com.dash.headunit.car

import android.os.Bundle
import android.util.TypedValue
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.dash.headunit.diag.ClusterGaugesTest

/**
 * Экран диагностики (кнопка в колонке дашборда). Остался только тест
 * приборки «Спрятать всё» / «Показать всё» ([ClusterGaugesTest.setAll]).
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
        setContentView(android.widget.ScrollView(this).apply { addView(root) })
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
        ).toInt()
}
