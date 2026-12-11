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
 * (по мотивам термоманометра: две шкалы на одном циферблате).
 *
 *  - тёмный колодец с металлической кромкой, как у спидометра;
 *  - белое кольцо, разомкнутое снизу (лепестки на концах): внешняя шкала —
 *    двигатель 40–130 °C, по краю синяя (холодный) и красная (перегрев) дуги;
 *    красная стрелка видна только на кольце;
 *  - внутри, на тёмном, вторая шкала — масло КПП −20–140 °C, светлые риски,
 *    тонкая белая стрелка от центра;
 *  - в разрыве снизу — цифрами: значок двигателя и °C, значок коробки и °C;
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
        // Вырез под штатные лампы EPB/AVH справа снизу: колодец и кольцо их не перекрывают.
        val sx = view.width / 1920f
        val lampL = LAMPS_L * sx
        val lampT = LAMPS_T * s
        val lampR = LAMPS_R * sx
        val lampB = LAMPS_B * s
        c.save()
        c.clipOutRect(lampL, lampT, lampR, lampB)
        fill.shader = RadialGradient(
            cx, cy, rw,
            intArrayOf(Color.rgb(0x1A, 0x1C, 0x20), Color.rgb(0x0C, 0x0D, 0x10), Color.rgb(0x24, 0x26, 0x2A)),
            floatArrayOf(0f, 0.9f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, rw, fill)
        fill.shader = null
        stroke.strokeWidth = 4f * s
        stroke.shader = LinearGradient(
            cx, cy - rw, cx, cy + rw,
            intArrayOf(Color.rgb(0xC8, 0xCC, 0xD2), Color.rgb(0x4A, 0x4E, 0x55), Color.rgb(0x9A, 0x9E, 0xA5)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, rw - 2f * s, stroke)
        stroke.shader = null

        // Кольцо внешней шкалы (двигатель).
        val ro = R_RING_OUT * s
        val ri = R_RING_IN * s
        ringPath(cx, cy, ro, ri, s)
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
        c.restore()

        // Кромка по краю выреза — только внутри колодца.
        c.save()
        path.reset()
        path.addCircle(cx, cy, rw - 1f * s, Path.Direction.CW)
        c.clipPath(path)
        stroke.strokeWidth = 2f * s
        stroke.color = Color.rgb(0x6A, 0x6E, 0x75)
        c.drawLine(lampL, lampT, lampR, lampT, stroke)
        c.drawLine(lampL, lampT, lampL, lampB, stroke)
        c.restore()

        // Цветные дуги по краю кольца: холодный и перегрев.
        val band = ro - 4f * s
        arc(c, cx, cy, band, 5f * s, engAngle(ENG_MIN), engAngle(ENG_COLD), coldBlue)
        arc(c, cx, cy, band, 5f * s, engAngle(ENG_HOT), engAngle(ENG_MAX), hotRed)

        // Риски двигателя: 20 — длинные, 10 — средние, 5 — короткие.
        val tickCol = if (night) Color.rgb(0xB4, 0xB8, 0xBE) else Color.rgb(0x12, 0x13, 0x15)
        stroke.color = tickCol
        stroke.strokeCap = Paint.Cap.BUTT
        var t = ENG_MIN
        while (t <= ENG_MAX) {
            val k = when {
                (t - ENG_MIN) % 20 == 0 -> 0
                t % 10 == 0 -> 1
                else -> 2
            }
            stroke.strokeWidth = floatArrayOf(3f, 2.2f, 1.5f)[k] * s
            val len = floatArrayOf(8f, 6f, 4f)[k] * s
            val r0 = ro - 8f * s
            line(c, cx, cy, engAngle(t), r0, r0 - len)
            t += 5
        }
        text.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        text.color = if (night) Color.rgb(0xCC, 0xD0, 0xD5) else Color.rgb(0x10, 0x11, 0x13)
        text.textSize = 20f * s
        for (n in ENG_MIN..ENG_MAX step 20) label(c, cx, cy, engAngle(n), ro - 19f * s, n.toString())

        // Внутренняя шкала (КПП) — светлые риски по тёмному.
        val rt = R_INNER_TICKS * s
        arc(c, cx, cy, rt + 2f * s, 3f * s, gbAngle(GB_MIN), gbAngle(GB_COLD), coldBlue)
        arc(c, cx, cy, rt + 2f * s, 3f * s, gbAngle(GB_HOT), gbAngle(GB_MAX), hotRed)
        stroke.color = Color.rgb(0x9A, 0xA0, 0xA8)
        t = GB_MIN
        while (t <= GB_MAX) {
            val major = (t - GB_MIN) % 40 == 0
            stroke.strokeWidth = (if (major) 2.2f else 1.4f) * s
            line(c, cx, cy, gbAngle(t), rt, rt - (if (major) 9f else 5f) * s)
            t += 10
        }
        text.typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
        text.color = Color.rgb(0xB4, 0xB8, 0xBE)
        text.textSize = 17f * s
        // Подписи 20, 60, 100 — у концов шкалы место занято цифрами показаний.
        for (n in GB_MIN + 40..GB_MAX - 40 step 40) label(c, cx, cy, gbAngle(n), rt - 13f * s, n.toString())
    }

    // ── Каждый кадр: стрелки и цифры ─────────────────────────────────

    fun draw(c: Canvas, s: Float, engineC: Float?, gearboxC: Float?, engineColor: Int) {
        val cx = gx()
        val cy = gy(s)
        val ro = R_RING_OUT * s
        val ri = R_RING_IN * s

        // Цифрами — в разрыве снизу: двигатель слева, КПП справа.
        value(c, cx - READ_DX * s, cy, s, engineIcon, engineC, engineColor)
        value(c, cx + READ_DX * s, cy, s, gearboxIcon, gearboxC, gearboxColor(gearboxC))

        // КПП — тонкая светлая стрелка от центра.
        if (gearboxC != null) {
            val a = gbAngle(gearboxC.coerceIn(GB_MIN.toFloat(), GB_MAX.toFloat()))
            stroke.color = white
            stroke.strokeCap = Paint.Cap.ROUND
            stroke.strokeWidth = 3f * s
            line(c, cx, cy, a, -10f * s, (R_INNER_TICKS - 4f) * s)
        }
        // Двигатель — красная стрелка только на кольце.
        if (engineC != null) {
            val a = engAngle(engineC.coerceIn(ENG_MIN.toFloat(), ENG_MAX.toFloat()))
            stroke.color = red
            stroke.strokeCap = Paint.Cap.BUTT
            stroke.strokeWidth = 5f * s
            line(c, cx, cy, a, ri - 2f * s, ro - 2f * s)
        }
        // Колпачок оси.
        fill.color = Color.rgb(0x2A, 0x2D, 0x33)
        c.drawCircle(cx, cy, 9f * s, fill)
        stroke.color = Color.rgb(0x5A, 0x5E, 0x66)
        stroke.strokeWidth = 1.5f * s
        c.drawCircle(cx, cy, 9f * s, stroke)
        stroke.strokeCap = Paint.Cap.BUTT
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

    private fun engAngle(t: Number) = START + (t.toFloat() - ENG_MIN) / (ENG_MAX - ENG_MIN) * SWEEP
    private fun gbAngle(t: Number) = START + (t.toFloat() - GB_MIN) / (GB_MAX - GB_MIN) * SWEEP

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

    /** Контур кольца: на концах (RING_PAD°) кромки сходятся к середине лепестком. */
    private fun ringPath(cx: Float, cy: Float, ro: Float, ri: Float, s: Float) {
        val mid = (ro + ri) / 2f
        val half = (ro - ri) / 2f
        val tip = 1.5f * s
        val a0 = START - RING_PAD
        val a1 = START + SWEEP + RING_PAD
        val steps = (a1 - a0).toInt()
        fun halfAt(a: Float): Float {
            val d = (minOf(a - a0, a1 - a) / RING_PAD).coerceIn(0f, 1f)
            if (d >= 1f) return half
            val k = d * d * (3 - 2 * d)
            return tip + (half - tip) * k
        }
        path.reset()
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
        const val R_INNER_TICKS = 116f
        /**
         * Шкала: начало (° по часовой от «3 часов») и размах; разрыв снизу — под штатные лампы.
         * Несимметрично: правый конец (8°) поднят над лампами стояночного/AUTO HOLD,
         * которые горят справа снизу (≈25–35° от центра прибора).
         */
        /**
         * Вырез под штатные лампы EPB-Red/AVH/EPB-Yellow (слоты 332..500 × 658..710 в T2/T2-navi,
         * docs/research/cluster_lamps.md) с запасом 6 px.
         */
        const val LAMPS_L = 326f
        const val LAMPS_T = 652f
        const val LAMPS_R = 506f
        const val LAMPS_B = 720f
        const val START = 140f
        const val SWEEP = 228f
        const val RING_PAD = 10f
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
