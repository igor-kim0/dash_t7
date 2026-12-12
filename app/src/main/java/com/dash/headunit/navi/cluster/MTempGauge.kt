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
 *    (лепестки на концах): левая — масло КПП −20–140 °C, правая — ОЖ двигателя
 *    40–130 °C. Обе растут снизу вверх, к разделу: холодные синие зоны внизу,
 *    красные зоны перегрева сходятся наверху;
 *  - по красной стрелке от центра на каждую половину;
 *  - в разрыве снизу — цифрами: слева значок коробки и °C, справа двигателя;
 *  - в разрыве снизу загораются штатные лампы (стояночный, AUTO HOLD).
 *
 * Ночью кольцо тёмное, риски и цифры светлые — как у спидометра.
 * [drawStatic] рисуется в кэш-битмап [MCluster], [draw] — каждый кадр.
 */
class MTempGauge(private val view: View) {

    private val white = Color.rgb(0xF4, 0xF5, 0xF6)
    private val grey = Color.rgb(0x8A, 0x92, 0x9C)
    private val red = Color.rgb(0xE8, 0x1C, 0x24)
    private val coldBlue = Color.rgb(0x1E, 0x6F, 0xD9)
    private val hotRed = Color.rgb(0xD3, 0x2F, 0x2F)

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

        // Кольцо: две дуги — слева КПП, справа двигатель.
        val ro = R_RING_OUT * s
        val ri = R_RING_IN * s
        ringPath(cx, cy, ro, ri, s, GB_FROM - RING_PAD, GB_TO + RING_PAD)
        ringPath(cx, cy, ro, ri, s, ENG_TO - RING_PAD, ENG_FROM + RING_PAD, append = true)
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
        arc(c, cx, cy, band, 5f * s, engAngle(ENG_HOT), engAngle(ENG_MAX), hotRed)
        arc(c, cx, cy, band, 5f * s, gbAngle(GB_MIN), gbAngle(GB_COLD), coldBlue)
        arc(c, cx, cy, band, 5f * s, gbAngle(GB_HOT), gbAngle(GB_MAX), hotRed)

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
        // КПП: 40 — длинные, 20 — средние, 10 — короткие.
        t = GB_MIN
        while (t <= GB_MAX) {
            val k = when {
                (t - GB_MIN) % 40 == 0 -> 0
                (t - GB_MIN) % 20 == 0 -> 1
                else -> 2
            }
            tick(c, cx, cy, gbAngle(t), r0, k, s)
            t += 10
        }
        text.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        text.color = if (night) Color.rgb(0xCC, 0xD0, 0xD5) else Color.rgb(0x10, 0x11, 0x13)
        text.textSize = 20f * s
        for (n in ENG_MIN..ENG_MAX step 20) label(c, cx, cy, engAngle(n), ro - 19f * s, n.toString())
        for (n in GB_MIN..GB_MAX step 40) label(c, cx, cy, gbAngle(n), ro - 19f * s, n.toString())
    }

    private fun tick(c: Canvas, cx: Float, cy: Float, deg: Float, r0: Float, k: Int, s: Float) {
        stroke.strokeWidth = floatArrayOf(3f, 2.2f, 1.5f)[k] * s
        line(c, cx, cy, deg, r0, r0 - floatArrayOf(8f, 6f, 4f)[k] * s)
    }

    // ── Каждый кадр: стрелки и цифры ─────────────────────────────────

    fun draw(c: Canvas, s: Float, engineC: Float?, gearboxC: Float?, engineColor: Int) {
        val cx = gx()
        val cy = gy(s)
        val ro = R_RING_OUT * s
        val ri = R_RING_IN * s

        // Цифрами — в разрыве снизу: КПП слева, двигатель справа (как половины шкалы).
        value(c, cx - READ_DX * s, cy, s, gearboxIcon, gearboxC, gearboxColor(gearboxC))
        value(c, cx + READ_DX * s, cy, s, engineIcon, engineC, engineColor)

        // По красной стрелке на половину: от центра через кольцо.
        stroke.color = red
        stroke.strokeCap = Paint.Cap.ROUND
        if (gearboxC != null) {
            val a = gbAngle(gearboxC.coerceIn(GB_MIN.toFloat(), GB_MAX.toFloat()))
            needle(c, cx, cy, a, ri, ro, s)
        }
        if (engineC != null) {
            val a = engAngle(engineC.coerceIn(ENG_MIN.toFloat(), ENG_MAX.toFloat()))
            needle(c, cx, cy, a, ri, ro, s)
        }
        // Колпачок оси.
        fill.color = Color.rgb(0x2A, 0x2D, 0x33)
        c.drawCircle(cx, cy, 9f * s, fill)
        stroke.color = Color.rgb(0x5A, 0x5E, 0x66)
        stroke.strokeWidth = 1.5f * s
        c.drawCircle(cx, cy, 9f * s, stroke)
        stroke.strokeCap = Paint.Cap.BUTT
    }

    /** Стрелка: тонкая по тёмному от оси, толще на кольце. Цвет — [stroke]. */
    private fun needle(c: Canvas, cx: Float, cy: Float, a: Float, ri: Float, ro: Float, s: Float) {
        stroke.strokeWidth = 3f * s
        line(c, cx, cy, a, 0f, ri)
        stroke.strokeWidth = 5f * s
        line(c, cx, cy, a, ri - 2f * s, ro - 3f * s)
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
        text.textSize = 30f * s
        text.color = if (v == null) grey else color
        c.drawText(v?.let { "${Math.round(it)}°" } ?: "--", x, cy + READ_VALUE_Y * s, text)
    }

    /** Масло DCT: холодное — синим, ≥105 °C — жёлтым, ≥120 °C — красным. */
    private fun gearboxColor(t: Float?): Int = when {
        t == null -> grey
        t < 20f -> Color.rgb(0x42, 0xA5, 0xF5)
        t >= 120f -> Color.rgb(0xE5, 0x39, 0x35)
        t >= 105f -> Color.rgb(0xFD, 0xD8, 0x35)
        else -> white
    }

    // ── Геометрия ────────────────────────────────────────────────────

    /** Двигатель — справа, растёт против часовой (снизу вверх): ENG_FROM → ENG_TO. */
    private fun engAngle(t: Number) = ENG_FROM + (t.toFloat() - ENG_MIN) / (ENG_MAX - ENG_MIN) * (ENG_TO - ENG_FROM)
    /** КПП — слева, растёт по часовой (снизу вверх): GB_FROM → GB_TO. */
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

    /**
     * Контур дуги кольца [a0]..[a1] (° по часовой): на концах (RING_PAD°) кромки
     * сходятся к середине лепестком. [append] — добавить к [path], не сбрасывая.
     */
    private fun ringPath(cx: Float, cy: Float, ro: Float, ri: Float, s: Float, a0: Float, a1: Float, append: Boolean = false) {
        val mid = (ro + ri) / 2f
        val half = (ro - ri) / 2f
        val tip = 1.5f * s
        val steps = (a1 - a0).toInt()
        fun halfAt(a: Float): Float {
            val d = (minOf(a - a0, a1 - a) / RING_PAD).coerceIn(0f, 1f)
            if (d >= 1f) return half
            val k = d * d * (3 - 2 * d)
            return tip + (half - tip) * k
        }
        if (!append) path.reset()
        for (i in 0..steps) {
            val a = a0 + (a1 - a0) * i / steps
            val rad = Math.toRadians(a.toDouble())
            val r = mid + halfAt(a)
            val x = cx + Math.cos(rad).toFloat() * r
            val y = cy + Math.sin(rad).toFloat() * r
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        for (i in steps downTo 0) {
            val a = a0 + (a1 - a0) * i / steps
            val rad = Math.toRadians(a.toDouble())
            val r = mid - halfAt(a)
            path.lineTo(cx + Math.cos(rad).toFloat() * r, cy + Math.sin(rad).toFloat() * r)
        }
        path.close()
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
        /** Раздел половин сверху (270°): концы шкал отступают на SPLIT_GAP, лепестки почти смыкаются. */
        const val SPLIT_GAP = 12f
        const val GB_FROM = START
        const val GB_TO = 270f - SPLIT_GAP
        const val ENG_FROM = START + SWEEP
        const val ENG_TO = 270f + SPLIT_GAP
        const val ENG_MIN = 40
        const val ENG_MAX = 130
        const val ENG_COLD = 60
        const val ENG_HOT = 110
        const val GB_MIN = -20
        const val GB_MAX = 140
        const val GB_COLD = 20
        const val GB_HOT = 110
        /** Цифры в разрыве снизу: смещение колонок, значок и значение (от центра вниз). */
        const val READ_DX = 50f
        const val READ_ICON = 26f
        const val READ_ICON_Y = 58f
        const val READ_VALUE_Y = 114f
    }
}
