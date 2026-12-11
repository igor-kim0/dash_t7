package com.dash.headunit.widgets

import android.content.Context
import android.text.TextPaint
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.dash.headunit.R
import com.dash.headunit.car.CarHub
import com.dash.headunit.car.DemoData
import com.dash.headunit.theme.DashTheme
import java.util.Locale

/**
 * Индекс подсвеченной ячейки селектора: 0=R, 1=N, 2=P, 3..9=цифры 1..7,
 * -1 — ничего не подсвечивать.
 *
 * Карта Desay (4,26) выведена из логов ГУ: 1=P и 2=R строго (точные
 * переходы туда-обратно); дальше значение = 4 + передача в D:
 * реальная 1-я читается как 5 (жалоба «показывает 3-ю» при старом
 * маппинге raw-1), 8 на 42 км/ч = 4-я (а не «8-я на 42» — прошлая
 * теория требовала невозможного), дауншифты 8→5 к остановке и
 * 5 при 0 км/ч = D1 на месте (а не «5-я на месте»).
 * N=3 — вывод по порядку (в записях не встречалась!): включить N —
 * должна загореться синяя N, иначе сообщить сырое значение (тестовый
 * виджет). Ручной режим M (с ГУ 2026-12-11): 13 = M1, 14 = M2 …
 * (19 = M7, по аналогии) — та же цифра, см. [gearManual].
 * 4, 12 и 20+ — неизвестно, не подсвечиваем.
 */
internal fun gearIndex(raw: Int?): Int = when (raw) {
    2 -> 0 // R
    3 -> 1 // N (вывод, требует проверки на ГУ)
    1 -> 2 // P (D1 = 5, неоднозначности с тормозом больше нет)
    // Цифра raw-4 в списке [R,N,P,1..7]: индекс = 3 + (raw-4-1) = raw-2.
    else -> when {
        raw == null -> -1
        raw in 5..11 -> raw - 2 // D: 5→«1» … 11→«7»
        raw in 13..19 -> raw - 10 // M: 13→«1» … 19→«7»
        else -> -1
    }
}

/** Ручной режим (M1..M7): цифру передачи показывать с «M», а не с «D». */
internal fun gearManual(raw: Int?): Boolean = raw != null && raw in 13..19

/**
 * Сырое значение (4,26), которого нет в карте [gearIndex] (напр. ручной
 * режим M — код пока неизвестен): показываем его как «?N», чтобы узнать
 * с ГУ. null — значение известно или не прочитано.
 */
internal fun gearUnknownRaw(raw: Int?): Int? =
    raw?.takeIf { it >= 0 && gearIndex(it) < 0 }

/**
 * Виджет «Спидометр»: скорость крупно и обороты (×1000) мельче — в одну
 * строку по базовой линии; внизу блока ряд селектора R N P 1–7 — текущая
 * подсвечена крупно (R жёлтая, N синяя, P зелёная, цифры белые).
 *
 * Скорость — VHAL, при отказе прав — приборка (PPS); обороты — Desay
 * (4,62/4), при пропуске чтения — приборка; селектор — Desay (4,26).
 * Тап — обновить данные авто.
 *
 * Шрифты (и отступы между ними) масштабируются по размеру блока: эталонная
 * строка «188 км/ч  8,8 ×1000» + ряд селектора вписываются в блок целиком.
 */
class SpeedWidgetView(
    context: Context,
    private val theme: DashTheme = DashTheme.DARK
) : LinearLayout(context) {

    private val locale = Locale("ru")
    private val hubListener: () -> Unit = { render() }

    private val speedValue = TextView(context)
    private val rpmValue = TextView(context)
    private val gearCells = mutableListOf<TextView>()
    /** «?N» — сырое значение вне карты ([gearUnknownRaw]) или «M» в ручном режиме. */
    private val unknownCell = TextView(context)
    private val speedUnit = TextView(context)
    private val rpmUnit = TextView(context)
    private lateinit var gearRow: LinearLayout

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER

        // BOTTOM (не CENTER) — иначе LinearLayout не выравнивает по базовой линии.
        val speedRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
        }
        speedValue.apply {
            setTextColor(theme.primaryText)
        }
        speedUnit.apply {
            text = context.getString(R.string.speed_unit)
            setTextColor(theme.secondaryText)
            gravity = Gravity.BOTTOM
        }
        speedRow.addView(speedValue, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        speedRow.addView(speedUnit, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        rpmValue.apply {
            setTextColor(theme.secondaryText)
        }
        rpmUnit.apply {
            text = context.getString(R.string.speed_rpm_unit)
            setTextColor(theme.secondaryText)
            gravity = Gravity.BOTTOM
        }
        speedRow.addView(rpmValue, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        speedRow.addView(rpmUnit, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        // Строка скорости занимает всё над селектором и стоит по центру.
        addView(FrameLayout(context).apply {
            addView(speedRow, FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER
            ))
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        // Селектор — у нижнего края блока, ячейки по базовой линии.
        gearRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
        }
        for (label in GEAR_LABELS) {
            val cell = TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                setTextColor(theme.secondaryText)
            }
            gearCells.add(cell)
            gearRow.addView(cell, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        unknownCell.apply {
            gravity = Gravity.CENTER
            setTextColor(theme.secondaryText)
            visibility = GONE
        }
        gearRow.addView(unknownCell, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(gearRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        setOnClickListener { CarHub.refresh() }
        setTextScale(1f)
        render()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wMode = MeasureSpec.getMode(widthMeasureSpec)
        val hMode = MeasureSpec.getMode(heightMeasureSpec)
        if (wMode != MeasureSpec.UNSPECIFIED && hMode != MeasureSpec.UNSPECIFIED) {
            val w = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
            val h = MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom
            if (w > 0 && h > 0) {
                val k = minOf(w / baseWidth(), h / baseHeight()) * 0.92f
                setTextScale(k.coerceIn(MIN_SCALE, MAX_SCALE))
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    private val probe = TextPaint(TextPaint.ANTI_ALIAS_FLAG)

    private fun textW(text: String, sizeSp: Float): Float {
        probe.textSize = sp(sizeSp)
        return probe.measureText(text)
    }

    private fun lineH(sizeSp: Float): Float {
        probe.textSize = sp(sizeSp)
        return probe.fontMetrics.let { it.descent - it.ascent }
    }

    /** Ширина эталонной строки скорости при масштабе 1 (px). */
    private fun baseWidth(): Float {
        val row = textW("188", SPEED_SP) + sp(SPEED_UNIT_GAP) +
            textW(context.getString(R.string.speed_unit), SPEED_UNIT_SP) +
            sp(RPM_GAP) + textW("8,8", RPM_SP) + sp(RPM_UNIT_GAP) +
            textW(context.getString(R.string.speed_rpm_unit), RPM_UNIT_SP)
        // Ряд селектора: 10 ячеек поровну, крупная — шире мелких.
        val gears = textW("7", GEAR_BIG_SP) * 1.6f * GEAR_LABELS.size
        return maxOf(row, gears)
    }

    /** Высота строки скорости + ряда селектора при масштабе 1 (px). */
    private fun baseHeight(): Float =
        lineH(SPEED_SP) + lineH(GEAR_BIG_SP) + sp(GEAR_BOTTOM_PAD)

    private var textScale = 0f

    /** Масштаб всех шрифтов и отступов между ними (1 — эталонный размер). */
    private fun setTextScale(k: Float) {
        if (k == textScale) return
        textScale = k
        speedValue.setTextSize(TypedValue.COMPLEX_UNIT_SP, SPEED_SP * k)
        speedUnit.setTextSize(TypedValue.COMPLEX_UNIT_SP, SPEED_UNIT_SP * k)
        speedUnit.setPadding((sp(SPEED_UNIT_GAP) * k).toInt(), 0, 0, 0)
        rpmValue.setTextSize(TypedValue.COMPLEX_UNIT_SP, RPM_SP * k)
        (rpmValue.layoutParams as? MarginLayoutParams)?.marginStart = (sp(RPM_GAP) * k).toInt()
        rpmUnit.setTextSize(TypedValue.COMPLEX_UNIT_SP, RPM_UNIT_SP * k)
        rpmUnit.setPadding((sp(RPM_UNIT_GAP) * k).toInt(), 0, 0, 0)
        gearRow.setPadding(0, 0, 0, (sp(GEAR_BOTTOM_PAD) * k).toInt())
        unknownCell.setTextSize(TypedValue.COMPLEX_UNIT_SP, GEAR_SMALL_SP * k)
        gearCells.forEachIndexed { i, cell ->
            cell.setTextSize(
                TypedValue.COMPLEX_UNIT_SP,
                (if (i == shownGear) GEAR_BIG_SP else GEAR_SMALL_SP) * k
            )
        }
    }

    /** Последнее показанное — живой канал зовёт render() до 10 раз в секунду. */
    private var shownSpeed: String? = null
    private var shownRpm: String? = null
    private var shownGear = Int.MIN_VALUE
    private var shownUnknown: String? = null

    private fun render() {
        val d = CarHub.data ?: DemoData.car()
        val speed = d.speedKmh?.let { "%.0f".format(locale, it) } ?: "—"
        if (speed != shownSpeed) {
            shownSpeed = speed
            speedValue.text = speed
        }
        val rpm = d.rpm?.let { "%.1f".format(locale, it / 1000f) } ?: "—"
        if (rpm != shownRpm) {
            shownRpm = rpm
            rpmValue.text = rpm
        }

        // «?N» — код вне карты; «M» — ручной режим (цифра подсвечена в ряду).
        val extra = gearUnknownRaw(d.gearRaw)?.let { "?$it" }
            ?: if (gearManual(d.gearRaw)) "M" else null
        if (extra != shownUnknown) {
            shownUnknown = extra
            unknownCell.text = extra
            unknownCell.visibility = if (extra != null) VISIBLE else GONE
        }

        val current = gearIndex(d.gearRaw)
        if (current == shownGear) return
        shownGear = current
        gearCells.forEachIndexed { i, cell ->
            if (i == current) {
                cell.setTextSize(TypedValue.COMPLEX_UNIT_SP, GEAR_BIG_SP * textScale)
                cell.setTextColor(
                    when (i) {
                        0 -> GEAR_R
                        1 -> GEAR_N
                        2 -> theme.success
                        else -> theme.primaryText
                    }
                )
            } else {
                cell.setTextSize(TypedValue.COMPLEX_UNIT_SP, GEAR_SMALL_SP * textScale)
                cell.setTextColor(theme.secondaryText)
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        CarHub.init(context)
        // Живой канал: скорость/обороты с каждого кадра приборки, передача — часто.
        CarHub.addLiveListener(hubListener)
        CarHub.ensurePolling()
    }

    override fun onDetachedFromWindow() {
        CarHub.removeLiveListener(hubListener)
        super.onDetachedFromWindow()
    }

    companion object {
        private val GEAR_LABELS = listOf("R", "N", "P", "1", "2", "3", "4", "5", "6", "7")

        // Эталонные размеры (масштаб 1); отступы — тоже в sp, чтобы росли со шрифтом.
        private const val SPEED_SP = 64f
        private const val SPEED_UNIT_SP = 18f
        private const val SPEED_UNIT_GAP = 8f
        private const val RPM_SP = 30f
        private const val RPM_UNIT_SP = 16f
        private const val RPM_UNIT_GAP = 6f
        private const val RPM_GAP = 28f
        private const val GEAR_SMALL_SP = 16f
        private const val GEAR_BIG_SP = 30f
        private const val GEAR_BOTTOM_PAD = 10f

        private const val MIN_SCALE = 0.4f
        private const val MAX_SCALE = 4f

        private val GEAR_R = 0xFFFDD835.toInt()
        private val GEAR_N = 0xFF42A5F5.toInt()
    }
}
