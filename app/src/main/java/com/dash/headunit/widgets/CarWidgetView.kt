package com.dash.headunit.widgets

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.dash.headunit.R
import com.dash.headunit.car.CarData
import com.dash.headunit.car.CarHub
import com.dash.headunit.car.CarScaling
import com.dash.headunit.car.ClusterPps
import com.dash.headunit.car.CoolantCalibration
import com.dash.headunit.car.DemoData
import com.dash.headunit.car.TirePressures
import com.dash.headunit.dashboard.WidgetSettingsStore
import com.dash.headunit.elm.ElmHub
import com.dash.headunit.settings.AppSettings
import com.dash.headunit.theme.DashTheme
import java.util.Locale

/** Иконка бака: силуэт заливается снизу вверх на fraction (0..1) цветом [fillColor]. */
private class FuelGaugeIconView(context: Context) : View(context) {

    // Два отдельных инстанса drawable: на аппаратном canvas повторный draw()
    // одного объекта с разными setTint рисует одинаковым последним цветом.
    private val baseIcon = androidx.appcompat.content.res.AppCompatResources
        .getDrawable(context, R.drawable.ic_fuel)?.mutate()
    private val fillIcon = androidx.appcompat.content.res.AppCompatResources
        .getDrawable(context, R.drawable.ic_fuel)?.mutate()

    var fraction: Float? = null
        set(value) {
            field = value?.coerceIn(0f, 1f)
            invalidate()
        }

    var baseColor: Int = DashTheme.DARK.secondaryText
        set(value) {
            field = value
            baseIcon?.setTint(value)
            invalidate()
        }

    var fillColor: Int = DashTheme.DARK.success
        set(value) {
            field = value
            fillIcon?.setTint(value)
            invalidate()
        }

    init {
        baseIcon?.setTint(baseColor)
        fillIcon?.setTint(fillColor)
    }

    override fun onDraw(canvas: Canvas) {
        val b = baseIcon ?: return
        // Незалитый силуэт (фон иконки).
        b.setBounds(0, 0, width, height)
        b.draw(canvas)
        // Заливка снизу вверх — «уровень топлива».
        val f = fraction ?: return
        if (f <= 0f) return
        val fi = fillIcon ?: return
        val save = canvas.save()
        canvas.clipRect(0, (height * (1f - f)).toInt(), width, height)
        fi.setBounds(0, 0, width, height)
        fi.draw(canvas)
        canvas.restoreToCount(save)
    }
}

internal val FUEL_RED = 0xFFE53935.toInt()
internal val FUEL_YELLOW = 0xFFFDD835.toInt()
internal val TEMP_BLUE = 0xFF42A5F5.toInt()

/**
 * Цвет заливки иконки бака: больше 25 % — зелёный ([green]),
 * меньше 8 % — красный, между этими значениями (включая границы) — жёлтый.
 */
internal fun fuelLevelColor(pct: Float, green: Int): Int = when {
    pct > 25f -> green
    pct < 8f -> FUEL_RED
    else -> FUEL_YELLOW
}

/** Цвет иконки бортовой сети: 11,2…14,6 В (включительно) — зелёный, вне диапазона — красный. */
internal fun voltageColor(v: Float, green: Int): Int =
    if (v < 11.2f || v > 14.6f) FUEL_RED else green

/** Цвет иконки температуры двигателя: <35 синий, <80 жёлтый, <110 зелёный, иначе красный. */
internal fun engineTempColor(t: Float, green: Int): Int = when {
    t < 35f -> TEMP_BLUE
    t < 80f -> FUEL_YELLOW
    t < 110f -> green
    else -> FUEL_RED
}

/** Цвет иконки запаса хода: <70 км красный, <200 км жёлтый, иначе зелёный. */
internal fun rangeColor(km: Int, green: Int): Int = when {
    km < 70 -> FUEL_RED
    km < 200 -> FUEL_YELLOW
    else -> green
}

/**
 * Виджет «Автомобиль»: компактный ряд из метрик —
 * ТОПЛИВО (литры / % бака; иконка бака заливается снизу вверх:
 * >25 % зелёный, <8 % красный, иначе жёлтый) | АККУМУЛЯТОР (вольты / статус) |
 * ДВИГАТЕЛЬ (температура / прогрев) | ЗАПАС ХОДА (км) | КОЛЁСА (давление
 * в шинах: схема машины вид сверху, колесо ниже порога из настроек — красное) |
 * РАСХОД (мгновенный, л/100 км, с приборки a001; стоим — «—»).
 * Иконки остальных метрик целиком окрашиваются по порогам
 * ([voltageColor], [engineTempColor], [rangeColor]).
 * Вместо текстовых заголовков — иконки слева от значений (если в колонку
 * не помещается — над значениями, у всех метрик сразу); подписи — от левого
 * края иконки; единицы выровнены по низу цифр.
 *
 * Какие метрики показывать и в каком порядке — настройка виджета
 * (ключи "items" и "order" в [WidgetSettingsStore], см. [MainActivity.showCarSettings]);
 * по умолчанию — все в порядке [ITEM_KEYS].
 * Данные — из общего [CarHub] (Desay SV binder → VHAL, опрос каждые 5 с);
 * давление в шинах — с машины (Desay 4,10 / приборка a005), запасной —
 * OBD-профиль с TPMS ([ElmHub]).
 * Отсутствующие значения рисуются как "—"; метрики только из OBD (масло КПП,
 * сцепления) без данных (нет адаптера / блок не отвечает) не показываются.
 */
class CarWidgetView(
    context: Context,
    private val theme: DashTheme = DashTheme.DARK,
    private val widgetId: String? = null,
    private val settings: WidgetSettingsStore? = null
) : ViewGroup(context) {

    private val locale = Locale("ru")
    private val hubListener: () -> Unit = { render() }

    // Метрики.
    private val fuelValue = valueView()
    private val fuelUnit = unitView()
    private val fuelSub = subView()
    private val fuelIcon = FuelGaugeIconView(context).apply {
        baseColor = theme.secondaryText
    }
    private val battValue = valueView()
    private val battUnit = unitView()
    private val battSub = subView()
    private val battIcon = iconView(R.drawable.ic_battery)
    private val engValue = valueView()
    private val engUnit = unitView()
    private val engSub = subView()
    private val engIcon = iconView(R.drawable.ic_thermo)
    private val rangeValue = valueView()
    private val rangeUnit = unitView()
    private val rangeSub = subView()
    private val rangeIcon = iconView(R.drawable.ic_range)
    private val tireValue = valueView()
    private val tireUnit = unitView()
    private val tireSub = subView()
    private val tireIcon = TireSchematicView(context)
    private val instValue = valueView()
    private val instUnit = unitView()
    private val instSub = subView()
    private val instIcon = iconView(R.drawable.ic_fuel_drop)
    private val dctValue = valueView()
    private val dctUnit = unitView()
    private val dctSub = subView()
    private val dctIcon = iconView(R.drawable.ic_gearbox)
    private val clutchValue = valueView()
    private val clutchUnit = unitView()
    private val clutchSub = subView()
    private val clutchIcon = iconView(R.drawable.ic_clutch)

    // Объявлены до init: заполняются в metric().
    private val metricViews = mutableListOf<MetricViews>()

    /** Колонки метрик по ключу — чтобы прятать OBD-метрики без данных. */
    private val colByKey = mutableMapOf<String, View>()

    /** Видимые метрики (OBD-метрики без данных — GONE), по порядку. */
    private val shown get() = metricViews.filter { it.col.visibility != View.GONE }
    private var iconBeside = true

    init {
        orderedItems().forEach { key ->
            val col = when (key) {
                "batt" -> metric(battIcon, battValue, battUnit, battSub)
                "eng" -> metric(engIcon, engValue, engUnit, engSub, unitTop = true)
                "range" -> metric(rangeIcon, rangeValue, rangeUnit, rangeSub)
                "tires" -> metric(tireIcon, tireValue, tireUnit, tireSub, iconDp = TIRE_ICON_DP)
                "inst" -> metric(instIcon, instValue, instUnit, instSub)
                "dct" -> metric(dctIcon, dctValue, dctUnit, dctSub, unitTop = true)
                "clutch" -> metric(clutchIcon, clutchValue, clutchUnit, clutchSub, unitTop = true)
                else -> metric(fuelIcon, fuelValue, fuelUnit, fuelSub)
            }
            colByKey[key] = col
            addView(col)
        }
        setOnClickListener { CarHub.refresh() }
        render()
    }

    private fun valueView(): TextView = TextView(context).apply {
        setTextColor(theme.primaryText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, VALUE_SP)
    }

    private fun unitView(): TextView = TextView(context).apply {
        setTextColor(theme.secondaryText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, UNIT_SP)
        setPadding(dp(4), 0, 0, 0)
    }

    private fun subView(): TextView = TextView(context).apply {
        setTextColor(theme.secondaryText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, SUB_SP)
    }

    private fun iconView(res: Int): ImageView = ImageView(context).apply {
        setImageResource(res)
        setColorFilter(theme.secondaryText)
    }

    /** Вёрстка одной метрики — нужна для переключения «иконка сбоку / сверху». */
    private class MetricViews(
        val col: LinearLayout,
        val top: LinearLayout,
        val icon: View,
        val iconDp: Int,
        val value: TextView,
        val unit: TextView,
        val sub: TextView
    )

    /**
     * Колонка метрики: иконка слева от значения+единицы (или над ним, если
     * в ширину виджета не помещается — см. [onMeasure]); под ними — подпись
     * от левого края иконки.
     * [unitTop] — единицу прижать к верху цифр (для «°»: кружок живёт
     * в верхней части кегля, снизу выглядит оторванной точкой).
     */
    private fun metric(
        icon: View,
        value: TextView,
        unit: TextView,
        sub: TextView,
        unitTop: Boolean = false,
        iconDp: Int = ICON_DP
    ): LinearLayout {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val iconSize = dp(iconDp)
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(icon, LinearLayout.LayoutParams(iconSize, iconSize).apply { rightMargin = dp(ICON_GAP_DP) })
        val valueRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            // Единицы (л / В / ° / км) — по нижнему краю цифр, у всех метрик одинаково.
            gravity = Gravity.BOTTOM
        }
        valueRow.addView(value, LinearLayout.LayoutParams(WRAP, WRAP))
        valueRow.addView(unit, LinearLayout.LayoutParams(WRAP, WRAP).apply {
            if (unitTop) gravity = Gravity.TOP
        })
        top.addView(valueRow)
        col.addView(top)
        col.addView(sub)
        metricViews += MetricViews(col, top, icon, iconDp, value, unit, sub)
        return col
    }

    /** Иконка сбоку от значения ([beside]) или над ним — у всех метрик сразу. */
    private fun applyIconBeside(beside: Boolean) {
        if (beside == iconBeside) return
        iconBeside = beside
        for (m in metricViews) {
            m.top.orientation = if (beside) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            m.top.gravity = if (beside) Gravity.CENTER_VERTICAL else Gravity.START
        }
        textScale = 0f // отступ иконки пересчитает setScale
    }

    // ---------- раскладка: сетка, заполняющая плитку ----------

    /** Итог [onMeasure]: колонок, ширины колонок и высоты строк. */
    private var gridCols = 1
    private var colW = IntArray(0)
    private var rowH = IntArray(0)

    /**
     * Метрики — сеткой: число строк и масштаб (шрифты, иконки) подбираются
     * так, чтобы содержимое было как можно крупнее и заполняло плитку:
     * длинная низкая плитка — одна строка, высокая — две и больше.
     * Перебираем строки 1..n и иконку сбоку / сверху, берём наибольший
     * масштаб (до [MAX_SCALE]); почти равные — меньше строк и иконка сбоку.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wSize = MeasureSpec.getSize(widthMeasureSpec)
        val hSize = MeasureSpec.getSize(heightMeasureSpec)
        val wFree = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
        val hFree = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED
        val availW = (wSize - paddingLeft - paddingRight - 2 * dp(SIDE_INDENT_DP)).coerceAtLeast(1)
        val availH = (hSize - paddingTop - paddingBottom - 2 * dp(V_INDENT_DP)).coerceAtLeast(1)
        val n = shown.size
        if (n == 0) {
            setMeasuredDimension(wSize, hSize)
            return
        }
        var bestK = -1f
        var bestRows = 1
        var bestBeside = true
        for (beside in listOf(true, false)) {
            applyIconBeside(beside)
            setScale(1f)
            val sizes = measureCols()
            for (r in 1..n) {
                val c = (n + r - 1) / r
                if ((r - 1) * c >= n) continue // была бы пустая строка
                val (needW, needH) = need(sizes, c)
                val k = when {
                    wFree && hFree -> 1f
                    wFree -> availH.toFloat() / needH
                    hFree -> availW.toFloat() / needW
                    else -> minOf(availW.toFloat() / needW, availH.toFloat() / needH)
                }
                if (k > bestK * TIE) {
                    bestK = k
                    bestRows = r
                    bestBeside = beside
                }
            }
        }
        applyIconBeside(bestBeside)
        var k = bestK.coerceAtMost(MAX_SCALE)
        val c = (n + bestRows - 1) / bestRows
        // Шрифт масштабируется не строго линейно — дожимаем, пока не влезет.
        var sizes: List<Pair<Int, Int>>
        var tries = 0
        while (true) {
            setScale(k)
            sizes = measureCols()
            val (needW, needH) = need(sizes, c)
            val over = maxOf(
                if (wFree) 0f else needW.toFloat() / availW,
                if (hFree) 0f else needH.toFloat() / availH
            )
            if (over <= 1f || ++tries > 4) break
            k *= 0.98f / over
        }
        gridCols = c
        colW = IntArray(c)
        rowH = IntArray(bestRows)
        sizes.forEachIndexed { i, (w, h) ->
            colW[i % c] = maxOf(colW[i % c], w)
            rowH[i / c] = maxOf(rowH[i / c], h)
        }
        val (needW, needH) = need(sizes, c)
        setMeasuredDimension(
            if (wFree) needW + paddingLeft + paddingRight + 2 * dp(SIDE_INDENT_DP) else wSize,
            if (hFree) needH + paddingTop + paddingBottom + 2 * dp(V_INDENT_DP) else hSize
        )
    }

    /** Колонки метрик по содержимому: (ширина, высота). */
    private fun measureCols(): List<Pair<Int, Int>> {
        val spec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        return shown.map {
            it.col.measure(spec, spec)
            it.col.measuredWidth to it.col.measuredHeight
        }
    }

    /** Нужные ширина и высота сетки в [c] колонок с минимальными промежутками. */
    private fun need(sizes: List<Pair<Int, Int>>, c: Int): Pair<Int, Int> {
        val rows = (sizes.size + c - 1) / c
        val cw = IntArray(c)
        val rh = IntArray(rows)
        sizes.forEachIndexed { i, (w, h) ->
            cw[i % c] = maxOf(cw[i % c], w)
            rh[i / c] = maxOf(rh[i / c], h)
        }
        return (cw.sum() + (c - 1) * dp(MIN_COL_GAP_DP)) to (rh.sum() + (rows - 1) * dp(MIN_ROW_GAP_DP))
    }

    /**
     * Свободное место — поровну между колонками (крайние — у краёв с отступом,
     * одна колонка — по центру) и между строками, сверху и снизу.
     */
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val c = gridCols
        val rows = rowH.size
        if (c == 0 || rows == 0) return
        val left = paddingLeft + dp(SIDE_INDENT_DP)
        val top = paddingTop + dp(V_INDENT_DP)
        val availW = width - left - paddingRight - dp(SIDE_INDENT_DP)
        val availH = height - top - paddingBottom - dp(V_INDENT_DP)
        val freeW = (availW - colW.sum()).coerceAtLeast(0)
        val gapX = if (c > 1) freeW / (c - 1) else 0
        val gapY = (availH - rowH.sum()).coerceAtLeast(0) / (rows + 1)
        val xs = IntArray(c)
        var x = left + if (c > 1) 0 else freeW / 2
        for (j in 0 until c) {
            xs[j] = x
            x += colW[j] + gapX
        }
        val visible = shown
        var y = top + gapY
        for (row in 0 until rows) {
            for (j in 0 until c) {
                val v = visible.getOrNull(row * c + j)?.col ?: break
                v.layout(xs[j], y, xs[j] + v.measuredWidth, y + v.measuredHeight)
            }
            y += rowH[row] + gapY
        }
    }

    private var textScale = 0f

    /** Масштаб шрифтов, иконок и отступа иконки (1 — обычный). */
    private fun setScale(k: Float) {
        if (k == textScale) return
        textScale = k
        for (m in metricViews) {
            m.value.setTextSize(TypedValue.COMPLEX_UNIT_SP, VALUE_SP * k)
            m.unit.setTextSize(TypedValue.COMPLEX_UNIT_SP, UNIT_SP * k)
            m.sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, SUB_SP * k)
            val lp = m.icon.layoutParams as LinearLayout.LayoutParams
            lp.width = (dp(m.iconDp) * k).toInt()
            lp.height = lp.width
            lp.rightMargin = if (iconBeside) (dp(ICON_GAP_DP) * k).toInt() else 0
            m.icon.layoutParams = lp
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
        ).toInt()

    /** Выбранные в настройках метрики в порядке пользователя; пусто/нет настроек — все по умолчанию. */
    private fun orderedItems(): List<String> {
        val orderRaw = widgetId?.let { settings?.getOption(it, OPT_ORDER, "") } ?: ""
        val order = orderRaw.split(',')
            .mapNotNull { it.trim().takeIf { s -> s in ITEM_KEYS } }
            .distinct()
        val base = if (order.isEmpty()) ITEM_KEYS
        else order + ITEM_KEYS.filter { it !in order }
        val visible = visibleItems(settings, widgetId)
        return base.filter { it in visible }.ifEmpty { ITEM_KEYS }
    }

    // ---------- отрисовка ----------

    private fun render() {
        // Нет данных авто (эмулятор) — показываем демо-снимок.
        val d = CarHub.data ?: DemoData.car()
        // Топливо.
        if (d?.fuelLiters != null) {
            fuelValue.text = "%.0f".format(locale, d.fuelLiters)
            fuelUnit.text = "л"
            val pct = d.fuelPct
            fuelSub.text = if (pct != null) {
                context.getString(R.string.car_fuel_sub, Math.round(pct))
            } else {
                context.getString(R.string.car_no_data)
            }
            fuelIcon.fraction = pct?.div(100f)
            if (pct != null) fuelIcon.fillColor = fuelLevelColor(pct, theme.success)
        } else {
            fuelValue.text = "—"
            fuelUnit.text = ""
            fuelSub.text = context.getString(R.string.car_no_data)
            fuelIcon.fraction = null
        }
        // Аккумулятор.
        if (d?.voltageV != null) {
            battValue.text = "%.1f".format(locale, d.voltageV)
            battUnit.text = "В"
            battSub.text = if (d.charging == true) {
                context.getString(R.string.car_charging)
            } else {
                context.getString(R.string.car_board_net)
            }
            battIcon.setColorFilter(voltageColor(d.voltageV, theme.success))
        } else {
            battValue.text = "—"
            battUnit.text = ""
            battSub.text = context.getString(R.string.car_no_data)
            battIcon.setColorFilter(theme.secondaryText)
        }
        // Двигатель: прямые градусы (a0ff приборки / OBD / VHAL / Desay),
        // без них — оценка по стрелке ОЖ приборки, как у ретро-спидометра
        // ([CoolantCalibration.estimate], со знаком «≈»), иначе «—».
        val engExact = d?.engineTempC
        val eng = engExact ?: ClusterPps.needle()?.let { CoolantCalibration.estimate(it) }
        if (eng != null) {
            engValue.text = (if (engExact == null) "≈" else "") + "%.0f".format(locale, eng)
            engUnit.text = "°"
            engIcon.setColorFilter(engineTempColor(eng, theme.success))
            // Те же пороги, что у цвета иконки ([engineTempColor]).
            engSub.text = when {
                eng < 35f -> context.getString(R.string.car_cold)
                eng < 80f -> context.getString(R.string.car_warming)
                eng < 110f -> context.getString(R.string.car_warm)
                else -> context.getString(R.string.car_overheat)
            }
        } else {
            engValue.text = "—"
            engUnit.text = ""
            engSub.text = context.getString(R.string.car_no_data)
            engIcon.setColorFilter(theme.secondaryText)
        }
        // Запас хода.
        if (d?.rangeKm != null && d.rangeKm > 0) {
            rangeValue.text = d.rangeKm.toString()
            rangeUnit.text = "км"
            rangeSub.text = context.getString(R.string.car_range_sub)
            rangeIcon.setColorFilter(rangeColor(d.rangeKm, theme.success))
        } else {
            rangeValue.text = "—"
            rangeUnit.text = ""
            rangeSub.text = context.getString(R.string.car_no_data)
            rangeIcon.setColorFilter(theme.secondaryText)
        }
        // Колёса: давление в шинах (OBD-профиль с TPMS). Ниже порога из
        // настроек — колесо красное, все в норме — зелёные.
        renderTires(d?.tirePressure)
        // Мгновенный расход — с приборки (a001); на стоянке приборка его не даёт.
        val inst = ClusterPps.instFuelL100()
        instValue.text = inst?.let { "%.1f".format(locale, it.coerceAtMost(INST_MAX)) } ?: "—"
        instUnit.text = if (inst != null) "л" else ""
        instSub.text = context.getString(R.string.car_inst_sub)
        // Масло DCT и сцепления — ELM, блок КПП 7E1 (на эмуляторе нет).
        renderGearbox(d?.gearboxTempC, ElmHub.clutchC())
        // Забортная температура переехала в виджет «Часы».
    }

    /**
     * Метрика «Колёса»: схема машины вид сверху (колёса зелёные/красные) и
     * самое низкое давление; в подписи — какое колесо ниже порога и сколько.
     */
    private fun renderTires(tp: TirePressures?) {
        val minBar = AppSettings.tirePressureMin(context)
        if (tp == null || tp.isEmpty) {
            tireValue.text = "—"
            tireUnit.text = ""
            tireSub.text = context.getString(R.string.car_no_data)
            tireValue.setTextColor(theme.primaryText)
            tireIcon.setState(null, minBar, theme.success, theme.secondaryText)
            return
        }
        val low = tp.below(minBar)
        val lowest = tp.min() ?: 0f
        tireValue.text = "%.1f".format(locale, lowest)
        tireUnit.text = "бар"
        tireValue.setTextColor(if (low.isNotEmpty()) FUEL_RED else theme.success)
        tireSub.text = if (low.isEmpty()) {
            context.getString(R.string.car_tires_ok)
        } else {
            low.joinToString(" · ") { (w, v) ->
                "${w.short} ${"%.1f".format(locale, v)}"
            }
        }
        tireIcon.setState(tp, minBar, theme.success, theme.secondaryText)
    }

    /**
     * «КПП»: масло DCT, цвет как у цифр приборки «M» (холодное синее, с 95 °C
     * жёлтое, с 105 °C — максимум — красное). «Сцепления»: крупно — горячее
     * из двух, в подписи оба; порогов для сцеплений не знаем — без предупреждающих цветов.
     */
    private fun renderGearbox(oil: Float?, clutch: Pair<Float?, Float?>) {
        // Только OBD: адаптера нет или блок КПП не отвечает — метрику не показываем.
        showIf("dct", oil != null)
        showIf("clutch", clutch.first != null || clutch.second != null)
        if (oil != null) {
            dctValue.text = "%.0f".format(locale, oil)
            dctUnit.text = "°"
            dctIcon.setColorFilter(when {
                oil < 20f -> TEMP_BLUE
                oil >= 105f -> FUEL_RED
                oil >= 95f -> FUEL_YELLOW
                else -> theme.success
            })
        } else {
            dctValue.text = "—"
            dctUnit.text = ""
            dctIcon.setColorFilter(theme.secondaryText)
        }
        dctSub.text = context.getString(R.string.car_dct_sub)
        val (c1, c2) = clutch
        val hot = listOfNotNull(c1, c2).maxOrNull()
        if (hot != null) {
            clutchValue.text = "%.0f".format(locale, hot)
            clutchUnit.text = "°"
            clutchIcon.setColorFilter(theme.success)
            fun f(v: Float?) = v?.let { "%.0f°".format(locale, it) } ?: "—"
            clutchSub.text = "1: ${f(c1)} · 2: ${f(c2)}"
        } else {
            clutchValue.text = "—"
            clutchUnit.text = ""
            clutchIcon.setColorFilter(theme.secondaryText)
            clutchSub.text = context.getString(R.string.car_clutch_sub)
        }
    }

    /** Показать / спрятать метрику [key] (сетка перестроится сама). */
    private fun showIf(key: String, show: Boolean) {
        val v = colByKey[key] ?: return
        val vis = if (show) View.VISIBLE else View.GONE
        if (v.visibility != vis) v.visibility = vis
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        CarHub.init(context)
        CarHub.addListener(hubListener)
        CarHub.ensurePolling()
        // Давление в шинах — запасной источник OBD (если машина не отдаёт TPMS).
        // Масло DCT и сцепления — только OBD.
        if (orderedItems().any { it == "tires" || it == "dct" || it == "clutch" }) ElmHub.start(context)
    }

    override fun onDetachedFromWindow() {
        CarHub.removeListener(hubListener)
        super.onDetachedFromWindow()
    }

    companion object {
        /** Ключи метрик в настройке "items" (порядок — порядок отображения). */
        val ITEM_KEYS = listOf("fuel", "batt", "eng", "range", "tires", "inst", "dct", "clutch")

        /**
         * Видимые метрики: сохранённый список плюс те, что добавлены после
         * него (пока пользователь не открывал настройки плитки — он их ещё
         * не выбирал). Версия списка — [OPT_ITEMS_VER].
         */
        fun visibleItems(settings: WidgetSettingsStore?, widgetId: String?): Set<String> {
            val raw = widgetId?.let { settings?.getOption(it, OPT_ITEMS, "") } ?: ""
            // Пустая опция = по умолчанию показываем всё.
            if (raw.isEmpty()) return ITEM_KEYS.toSet()
            val saved = raw.split(',')
                .mapNotNull { it.trim().takeIf { s -> s in ITEM_KEYS } }
                .toSet()
            val ver = widgetId?.let { settings?.getOption(it, OPT_ITEMS_VER, "1") } ?: "1"
            // Добавленные после сохранённой версии списка — показываем.
            return saved + NEW_KEYS.filterKeys { it > ver }.values.flatten()
        }

        /** Имя опции в [WidgetSettingsStore] со списком видимых метрик. */
        const val OPT_ITEMS = "items"

        /** Имя опции в [WidgetSettingsStore] с порядком всех метрик. */
        const val OPT_ORDER = "order"

        /** Имя опции с версией списка метрик (новые метрики добавляются к старому списку). */
        const val OPT_ITEMS_VER = "items_ver"

        /** Текущая версия списка метрик; 2 — «Колёса», 3 — «Мгновенный расход», 4 — КПП и сцепления. */
        const val ITEMS_VER = "4"

        /** Метрики по версии, в которой они добавлены. */
        private val NEW_KEYS = mapOf("2" to listOf("tires"), "3" to listOf("inst"), "4" to listOf("dct", "clutch"))

        /** Больше не показываем (в разгон с места — сотни л/100). */
        private const val INST_MAX = 99.9f

        /** Размер иконки метрики, dp. */
        private const val ICON_DP = 40

        /** Схема машины с колёсами — крупнее прочих иконок. */
        private const val TIRE_ICON_DP = 56

        /** Отступ между иконкой и значением, когда иконка сбоку. */
        private const val ICON_GAP_DP = 8

        /** Дополнительный отступ крайних метрик от краёв карточки. */
        private const val SIDE_INDENT_DP = 12

        /** Минимальные промежутки между колонками и строками сетки. */
        private const val MIN_COL_GAP_DP = 16
        private const val MIN_ROW_GAP_DP = 8

        /** Отступ сетки от верха и низа карточки. */
        private const val V_INDENT_DP = 4

        /** Крупнее этого метрики не растут, как бы ни была велика плитка. */
        private const val MAX_SCALE = 2f

        /** Новый вариант раскладки лучше, только если крупнее на 4 %. */
        private const val TIE = 1.04f

        private const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

        /** Шрифты метрик при масштабе 1, sp. */
        private const val VALUE_SP = 44f
        private const val UNIT_SP = 18f
        private const val SUB_SP = 16f
    }
}
