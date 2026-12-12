package com.dash.headunit.navi.cluster

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.view.View
import androidx.core.content.ContextCompat
import com.dash.headunit.R

/**
 * Прибор температур для приборки «M» — внизу слева, вместо списка поездки
 * (две шкалы на одном циферблате, половинками).
 *
 *  - тёмный колодец с металлической кромкой, как у спидометра;
 *  - белое кольцо, разомкнутое снизу и разделённое сверху на две дуги
 *    (концы закруглены): левая — ОЖ двигателя 40–130 °C, правая — масло КПП
 *    0–105 °C (максимум), красная зона 95–105 °C (поменяны местами 2026-12-12 по просьбе пользователя). Обе растут снизу вверх, к разделу: холодные синие зоны внизу,
 *    красные зоны перегрева сходятся наверху;
 *  - по толстой красной стрелке на каждую половину — только на белом кольце;
 *    на шкале КПП ещё оранжевая — ОЖ по данным блока КПП (7E1 0105);
 *  - в центре, на тёмном — цифрами: слева значок двигателя и °C, справа коробки;
 *  - в разрыве снизу загораются штатные лампы (стояночный, AUTO HOLD).
 *
 * Ночью кольцо тёмное, риски и цифры светлые — как у спидометра.
 * [drawStatic] рисуется в кэш-битмап [MCluster], [draw] — каждый кадр.
 */
class MTempGauge(private val view: View) {

    private val white = Color.rgb(0xF4, 0xF5, 0xF6)
    private val grey = Color.rgb(0x8A, 0x92, 0x9C)
    private val red = Color.rgb(0xE8, 0x1C, 0x24)
    private val orange = Color.rgb(0xFF, 0x8C, 0x1A)
    private val coldBlue = Color.rgb(0x1E, 0x6F, 0xD9)
    private val hotRed = Color.rgb(0xD3, 0x2F, 0x2F)
    private val okGreen = Color.rgb(0x2E, 0xA0, 0x4A)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val path = Path()
    private val oval = RectF()

    private val engineIcon = icon(R.drawable.ic_engine)
    private val gearboxIcon = icon(R.drawable.ic_gearbox)

    private fun icon(id: Int): Drawable? = ContextCompat.getDrawable(view.context, id)?.mutate()

    private fun gx() = GX * view.width / 1920f
    private fun gy(s: Float) = GY * s

    // ── Статика: колодец, кольцо, шкалы ──────────────────────────────

    fun drawStatic(c: Canvas, s: Float, night: Boolean) {
        val cx = gx()
        val cy = gy(s)
        val rw = R_WELL * s
        // Справа снизу (WELL_END..90°) внешний край колодца не рисуется — там штатные
        // лампы стояночного/AUTO HOLD: светлый край и кромка заканчиваются дугой над ними.
        c.save()
        oval.set(cx - rw - 4f * s, cy - rw - 4f * s, cx + rw + 4f * s, cy + rw + 4f * s)
        path.reset()
        path.arcTo(oval, WELL_END, 90f - WELL_END, true)
        val rc = (R_RING_OUT + 4f) * s
        oval.set(cx - rc, cy - rc, cx + rc, cy + rc)
        path.arcTo(oval, 90f, WELL_END - 90f)
        path.close()
        c.clipOutPath(path)
        fill.shader = RadialGradient(
            cx, cy, rw,
            intArrayOf(Color.rgb(0x1A, 0x1C, 0x20), Color.rgb(0x0C, 0x0D, 0x10), Color.rgb(0x24, 0x26, 0x2A)),
            floatArrayOf(0f, 0.9f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, rw, fill)
        fill.shader = null
        c.restore()
        stroke.strokeWidth = 4f * s
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.shader = LinearGradient(
            cx, cy - rw, cx, cy + rw,
            intArrayOf(Color.rgb(0xC8, 0xCC, 0xD2), Color.rgb(0x4A, 0x4E, 0x55), Color.rgb(0x9A, 0x9E, 0xA5)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        val rr = rw - 2f * s
        oval.set(cx - rr, cy - rr, cx + rr, cy + rr)
        c.drawArc(oval, 90f, 270f + WELL_END, false, stroke)
        stroke.shader = null
        stroke.strokeCap = Paint.Cap.BUTT

        // Кольцо: две дуги — слева двигатель, справа КПП.
        val ro = R_RING_OUT * s
        val ri = R_RING_IN * s
        // Концы — прямые торцы со скруглёнными углами, как у спидометра ([MCluster.RING_CORNER]).
        val corner = MCluster.RING_CORNER * s
        ringArcPath(path, oval, cx, cy, ro, ri, ENG_FROM - RING_PAD, ENG_TO + RING_PAD, corner)
        ringArcPath(path, oval, cx, cy, ro, ri, GB_TO - RING_PAD, GB_FROM + RING_PAD, corner, append = true)
        fill.shader = RadialGradient(
            cx, cy, ro,
            if (night) intArrayOf(Color.rgb(0x0C, 0x0D, 0x0F), Color.rgb(0x16, 0x18, 0x1B), Color.rgb(0x0D, 0x0E, 0x10))
            else intArrayOf(Color.rgb(0xB8, 0xBC, 0xC0), Color.rgb(0xF4, 0xF5, 0xF6), Color.rgb(0xC4, 0xC7, 0xCB)),
            floatArrayOf(ri / ro, (ri / ro + 1f) / 2f, 1f), Shader.TileMode.CLAMP
        )
        c.drawPath(path, fill)
        fill.shader = null
        stroke.strokeWidth = 1.5f * s
        stroke.color = if (night) Color.rgb(0x4A, 0x4E, 0x55) else Color.rgb(0x30, 0x33, 0x38)
        c.drawPath(path, stroke)

        // Цветные дуги по краю кольца: холодный и перегрев.
        val band = ro - 4f * s
        arc(c, cx, cy, band, 5f * s, engAngle(ENG_MIN), engAngle(ENG_COLD), coldBlue)
        arc(c, cx, cy, band, 5f * s, engAngle(ENG_OK_FROM), engAngle(ENG_OK_TO), okGreen)
        arc(c, cx, cy, band, 5f * s, engAngle(ENG_HOT), engAngle(ENG_MAX), hotRed)
        arc(c, cx, cy, band, 5f * s, gbAngle(GB_MIN), gbAngle(GB_COLD), coldBlue)
        arc(c, cx, cy, band, 5f * s, gbAngle(GB_WARN), gbAngle(GB_MAX), hotRed)

        val tickCol = if (night) Color.rgb(0xB4, 0xB8, 0xBE) else Color.rgb(0x12, 0x13, 0x15)
        val r0 = ro - 8f * s
        stroke.color = tickCol
        stroke.strokeCap = Paint.Cap.BUTT
        // Двигатель: 20 — длинные, 10 — средние, 5 — короткие.
        var t = ENG_MIN
        while (t <= ENG_MAX) {
            val k = when {
                (t - ENG_MIN) % 20 == 0 -> 0
                t % 10 == 0 -> 1
                else -> 2
            }
            tick(c, cx, cy, engAngle(t), r0, k, s)
            t += 5
        }
        // КПП: 20 — длинные, 10 — средние, 5 — короткие.
        t = GB_MIN
        while (t <= GB_MAX) {
            val k = when {
                (t - GB_MIN) % 20 == 0 -> 0
                (t - GB_MIN) % 10 == 0 -> 1
                else -> 2
            }
            tick(c, cx, cy, gbAngle(t), r0, k, s)
            t += 5
        }
        text.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        text.color = if (night) Color.rgb(0xCC, 0xD0, 0xD5) else Color.rgb(0x10, 0x11, 0x13)
        text.textSize = 20f * s
        for (n in ENG_MIN..ENG_MAX step 20) label(c, cx, cy, engAngle(n), ro - 19f * s, n.toString())
        // КПП: подписи через 20 (0..100), конец шкалы — 105.
        for (n in GB_MIN..GB_MAX step 20) label(c, cx, cy, gbAngle(n), ro - 19f * s, n.toString())
    }

    private fun tick(c: Canvas, cx: Float, cy: Float, deg: Float, r0: Float, k: Int, s: Float) {
        stroke.strokeWidth = floatArrayOf(3f, 2.2f, 1.5f)[k] * s
        line(c, cx, cy, deg, r0, r0 - floatArrayOf(8f, 6f, 4f)[k] * s)
    }

    // ── Каждый кадр: стрелки и цифры ─────────────────────────────────

    /** [gearboxCoolantC] — ОЖ по данным КПП (7E1 0105): оранжевая стрелка на шкале КПП. */
    fun draw(c: Canvas, s: Float, engineC: Float?, gearboxC: Float?, gearboxCoolantC: Float?, engineColor: Int) {
        val cx = gx()
        val cy = gy(s)
        val ro = R_RING_OUT * s
        val ri = R_RING_IN * s

        // Цифрами — в центре прибора: двигатель слева, КПП справа (как половины шкалы).
        value(c, cx - READ_DX * s, cy, s, engineIcon, engineC, engineColor)
        value(c, cx + READ_DX * s, cy, s, gearboxIcon, gearboxC, gearboxColor(gearboxC))

        // ОЖ по данным КПП — оранжевая стрелка на шкале КПП, под красной стрелкой масла.
        stroke.strokeCap = Paint.Cap.BUTT
        if (gearboxCoolantC != null) {
            // Меньше красной: тоньше и только внешняя половина кольца (у рисок).
            stroke.color = orange
            stroke.strokeWidth = 5f * s
            line(c, cx, cy, gbAngle(gearboxCoolantC.coerceIn(GB_MIN.toFloat(), GB_MAX.toFloat())),
                (ri + ro) / 2f, ro - 2f * s)
        }
        // По красной стрелке на половину — только на белом кольце.
        stroke.color = red
        if (gearboxC != null) {
            val a = gbAngle(gearboxC.coerceIn(GB_MIN.toFloat(), GB_MAX.toFloat()))
            needle(c, cx, cy, a, ri, ro, s)
        }
        if (engineC != null) {
            val a = engAngle(engineC.coerceIn(ENG_MIN.toFloat(), ENG_MAX.toFloat()))
            needle(c, cx, cy, a, ri, ro, s)
        }
    }

    /** Стрелка — толстая полоса поперёк белого кольца, внутрь не выходит. Цвет — [stroke]. */
    private fun needle(c: Canvas, cx: Float, cy: Float, a: Float, ri: Float, ro: Float, s: Float) {
        stroke.strokeWidth = 8f * s
        line(c, cx, cy, a, ri + 1f * s, ro - 2f * s)
    }

    private fun value(c: Canvas, x: Float, cy: Float, s: Float, icon: Drawable?, v: Float?, color: Int) {
        icon?.let {
            val h = READ_ICON * s
            val top = cy + READ_ICON_Y * s
            it.setBounds((x - h / 2f).toInt(), top.toInt(), (x + h / 2f).toInt(), (top + h).toInt())
            it.setTint(grey)
            it.draw(c)
        }
        text.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        text.textSize = READ_TEXT * s
        text.color = if (v == null) grey else color
        c.drawText(v?.let { "${Math.round(it)}°" } ?: "--", x, cy + READ_VALUE_Y * s, text)
    }

    /** Масло DCT (максимум 105 °C, со слов пользователя): холодное — синим, ≥95 °C — жёлтым, ≥105 °C — красным. */
    private fun gearboxColor(t: Float?): Int = when {
        t == null -> grey
        t < 20f -> Color.rgb(0x42, 0xA5, 0xF5)
        t >= GB_HOT -> Color.rgb(0xE5, 0x39, 0x35)
        t >= GB_WARN -> Color.rgb(0xFD, 0xD8, 0x35)
        else -> white
    }

    // ── Геометрия ────────────────────────────────────────────────────

    /** Двигатель — слева, растёт по часовой (снизу вверх): ENG_FROM → ENG_TO. */
    private fun engAngle(t: Number) = ENG_FROM + (t.toFloat() - ENG_MIN) / (ENG_MAX - ENG_MIN) * (ENG_TO - ENG_FROM)
    /** КПП — справа, растёт против часовой (снизу вверх): GB_FROM → GB_TO. */
    private fun gbAngle(t: Number) = GB_FROM + (t.toFloat() - GB_MIN) / (GB_MAX - GB_MIN) * (GB_TO - GB_FROM)

    private fun line(c: Canvas, cx: Float, cy: Float, deg: Float, r0: Float, r1: Float) {
        val a = Math.toRadians(deg.toDouble())
        val cos = Math.cos(a).toFloat()
        val sin = Math.sin(a).toFloat()
        c.drawLine(cx + cos * r0, cy + sin * r0, cx + cos * r1, cy + sin * r1, stroke)
    }

    private fun arc(c: Canvas, cx: Float, cy: Float, r: Float, w: Float, from: Float, to: Float, color: Int) {
        oval.set(cx - r, cy - r, cx + r, cy + r)
        stroke.color = color
        stroke.strokeWidth = w
        stroke.strokeCap = Paint.Cap.BUTT
        c.drawArc(oval, from, to - from, false, stroke)
    }

    /** Цифра шкалы: центр сдвинут внутрь на полуразмер рамки, чтобы не наезжала на риски. */
    private fun label(c: Canvas, cx: Float, cy: Float, deg: Float, r: Float, s: String) {
        val a = Math.toRadians(deg.toDouble())
        val cos = Math.cos(a).toFloat()
        val sin = Math.sin(a).toFloat()
        val fm = text.fontMetrics
        val hw = text.measureText(s) / 2f
        val hh = (fm.descent - fm.ascent) * 0.36f
        val tr = r - (Math.abs(cos) * hw + Math.abs(sin) * hh)
        c.drawText(s, cx + cos * tr, cy + sin * tr - (fm.ascent + fm.descent) / 2, text)
    }

    companion object {
        /** Центр прибора, px дисплея 1920×720: справа край кольца не доходит до колодца спидометра (x 576). */
        const val GX = 246f
        const val GY = 596f
        const val R_WELL = 202f
        const val R_RING_OUT = 186f
        const val R_RING_IN = 126f
        /**
         * Шкала: начало (° по часовой от «3 часов») и размах; разрыв снизу — под штатные лампы.
         * Несимметрично: правый конец (8°) поднят над лампами стояночного/AUTO HOLD,
         * которые горят справа снизу (≈25–35° от центра прибора).
         */
        /**
         * Конец внешнего края колодца справа (° от «3 часов»): лампы EPB/AVH
         * (слоты y 658..710 в T2/T2-navi, docs/research/cluster_lamps.md) начинаются ниже ≈18°.
         */
        const val WELL_END = 12f
        const val START = 140f
        const val SWEEP = 228f
        const val RING_PAD = 10f
        /** Раздел половин сверху (270°): концы шкал отступают на SPLIT_GAP, закруглённые концы почти смыкаются. */
        const val SPLIT_GAP = 12f
        const val ENG_FROM = START
        const val ENG_TO = 270f - SPLIT_GAP
        const val GB_FROM = START + SWEEP
        const val GB_TO = 270f + SPLIT_GAP
        const val ENG_MIN = 40
        const val ENG_MAX = 130
        const val ENG_COLD = 60
        const val ENG_HOT = 110
        /** Рабочая зона ОЖ — зелёная дуга. */
        const val ENG_OK_FROM = 84
        const val ENG_OK_TO = 105
        const val GB_MIN = 0
        /** Конец шкалы КПП — максимум масла DCT 105 °C (со слов пользователя). */
        const val GB_MAX = 105
        const val GB_COLD = 20
        /** Цифры КПП: с [GB_WARN] жёлтые (и красная зона шкалы), с [GB_HOT] — красные. */
        const val GB_HOT = 105
        const val GB_WARN = 95
        /** Цифры в центре прибора: смещение колонок, значок (верх) и строка значения, от центра; размер цифр. */
        const val READ_DX = 52f
        const val READ_ICON = 30f
        const val READ_ICON_Y = -44f
        const val READ_VALUE_Y = 28f
        const val READ_TEXT = 38f
    }
}
