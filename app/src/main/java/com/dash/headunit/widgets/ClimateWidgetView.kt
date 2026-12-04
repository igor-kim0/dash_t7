package com.dash.headunit.widgets

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.dash.headunit.R
import com.dash.headunit.car.ClimateHub
import com.dash.headunit.theme.DashTheme
import java.util.Locale

/**
 * Виджет «Климат»: только чтение состояния HVAC (Desay шина + VHAL, [ClimateHub]).
 * Пока данных нет — прочерк. Никаких команд — только показ.
 * У каждого параметра название стоит под его значением.
 */
class ClimateWidgetView(
    context: Context,
    private val theme: DashTheme = DashTheme.DARK
) : LinearLayout(context) {

    private val locale = Locale("ru")
    private val hubListener: () -> Unit = { render() }

    private val tempDriverValue = TextView(context)
    private val tempPassValue = TextView(context)
    private val fanValue = TextView(context)
    private val modeValue = TextView(context)
    private val autoValue = TextView(context)
    private val acValue = TextView(context)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER

        val title = TextView(context).apply {
            text = context.getString(R.string.widget_climate)
            setTextColor(theme.secondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
        }
        addView(title, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        addView(row(context.getString(R.string.cl_temp_driver), tempDriverValue))
        addView(row(context.getString(R.string.cl_temp_pass), tempPassValue))
        addView(row(context.getString(R.string.cl_fan), fanValue))
        addView(row(context.getString(R.string.cl_mode), modeValue))
        addView(row(context.getString(R.string.cl_auto), autoValue))
        addView(row(context.getString(R.string.cl_ac), acValue))

        render()
    }

    /** Строка параметра: значение сверху, название параметра под ним. */
    private fun row(name: String, value: TextView): LinearLayout =
        LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            value.apply {
                setTextColor(theme.primaryText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                gravity = Gravity.CENTER
            }
            addView(value, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            // Подпись метрики — под значением (как во всех виджетах).
            addView(TextView(context).apply {
                text = name
                setTextColor(theme.secondaryText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

    private fun render() {
        val s = ClimateHub.data ?: ClimateHub.ClimateState.EMPTY

        tempDriverValue.text = tempText(s.tempDriverC)
        tempPassValue.text = tempText(s.tempPassC)

        fanValue.text = text(s.fanSpeed?.toString())
        modeValue.text = directionText(s.fanDirection)
        autoValue.text = onOffText(s.auto)
        acValue.text = onOffText(s.ac)
    }

    private fun tempText(t: Float?): String {
        if (t == null) return "—"
        if (t <= ClimateHub.TEMP_LO) return "LO"
        if (t >= ClimateHub.TEMP_HI) return "HI"
        // VHAL-фолбэк может отдать полградуса — показываем как есть.
        return if (t % 1f == 0f) "%.0f°".format(locale, t) else "%.1f°".format(locale, t)
    }

    private fun text(s: String?): String = when (s) {
        null -> "—"
        else -> s
    }

    /**
     * Обдув (Desay 16,6): 1 лицо, 2 ноги, 5 лобовое — по снапшотам ГУ
     * (17/18/21); 3 — ноги+лобовое (на машине 2026-12-04: «ноги+лобовое»
     * показывалось как «лицо+ноги»), 4 — лицо+ноги (оставшаяся комбинация).
     */
    private fun directionText(raw: Int?): String = when (raw) {
        null -> "—"
        1 -> context.getString(R.string.cl_mode_face)
        2 -> context.getString(R.string.cl_mode_feet)
        3 -> context.getString(R.string.cl_mode_feet_windshield)
        4 -> context.getString(R.string.cl_mode_face_feet)
        5 -> context.getString(R.string.cl_mode_windshield)
        else -> raw.toString()
    }

    private fun onOffText(v: Boolean?): String = when (v) {
        null -> "—"
        true -> context.getString(R.string.cl_on)
        else -> context.getString(R.string.cl_off)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ClimateHub.init(context)
        ClimateHub.addListener(hubListener)
        ClimateHub.ensurePolling()
    }

    override fun onDetachedFromWindow() {
        ClimateHub.removeListener(hubListener)
        super.onDetachedFromWindow()
    }
}
