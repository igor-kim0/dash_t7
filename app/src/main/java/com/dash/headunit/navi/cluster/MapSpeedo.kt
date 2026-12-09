package com.dash.headunit.navi.cluster

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import com.dash.headunit.car.CarHub
import com.dash.headunit.car.HuBrightness
import com.dash.headunit.widgets.gearIndex

/**
 * Спидометр-полукруг у правого края поверх карты Яндекса на приборке
 * (режим «Яндекс на приборке» + своя тема; всё штатное спрятано
 * [ClusterGauges]). Внешне — половина спидометра «M» ([MCluster]): тёмный
 * колодец с металлической кромкой, белое кольцо-шкала 0–200 км/ч с
 * чёрными рисками и цифрами (ночью — тёмное кольцо, светлые риски),
 * красная стрелка, в центре тёмный экран со скоростью и передачей.
 *
 *                    ╭──
 *                 ╭─ 200
 *               ╭  ⑥⓪     ← знак ограничения, если известен
 *              │    87 │  центр круга — на правом краю экрана
 *               ╰  км/ч
 *                 ╰─ 0
 *                    ╰──
 *
 * 0 внизу, шкала идёт по часовой через левую точку вверх до 200.
 * Фон окна прозрачный — вокруг полукруга видна карта. Колонку кнопок
 * Яндекса у правого края полукруг закрывает.
 *
 * Статичная часть — в кэшированном битмапе; стрелка сглажена по времени, как у «M».
 */
class MapSpeedo(private val view: ClusterGuidanceView) {

    private val white = Color.rgb(0xF4, 0xF5, 0xF6)
    private val grey = Color.rgb(0x8A, 0x92, 0x9C)
    private val red = Color.rgb(0xE8, 0x1C, 0x24)
    private val amber = Color.rgb(0xFF, 0xB3, 0x00)
    private val green = Color.rgb(0x66, 0xBB, 0x6A)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val speedText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private val path = Path()

    private var bg: Bitmap? = null
    private var bgNight = false

    /** Ночь по флагу день/ночь ГУ (Desay 5,1), как у «M». */
    private var night = false
    private var nightReadAt = 0L

    /** Положение стрелки, км/ч (сглаженное). */
    private var needle: Float? = null
    private var needleAt = 0L

    /** Что показано — перерисовывать только при смене (опрос [ClusterGuidanceView]). */
    fun key(g: Guidance?, speed: Float?): String =
        "${speed?.let { Math.round(it) }}|${g?.speedLimit}|${CarHub.data?.gearRaw}|$night"

    fun draw(c: Canvas, g: Guidance?, speed: Float?) {
        val s = view.height / 720f
        val cx = view.width.toFloat()
        val cy = view.height / 2f
        pollNight()
        c.drawBitmap(ensureBg(s, cx, cy) ?: return, 0f, 0f, bmpPaint)

        step(speed)?.let { drawNeedle(c, cx, cy, s, it) }

        // Центр видимого полудиска экрана — левее края.
        val tx = cx - R_SCREEN * s * 0.45f
        val limit = g?.speedLimit
        val kmh = speed?.let { Math.round(it) }
        val over = limit != null && kmh != null && kmh > limit
        speedText.color = if (over) red else white
        speedText.textSize = 120f * s
        c.drawText(kmh?.toString() ?: "--", tx, cy + 40f * s, speedText)
        text.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        text.textSize = 22f * s
        text.color = grey
        c.drawText("км/ч", tx, cy + 76f * s, text)
        drawGear(c, tx, cy + 136f * s, s)
        if (limit != null) view.drawSign(c, limit, over, tx, cy - 120f * s, 40f * s)
    }

    /** Сглаживание стрелки по времени (как [MCluster]); не догнала — следующий кадр. */
    private fun step(target: Float?): Float? {
        val now = SystemClock.uptimeMillis()
        val cur = needle
        val dt = (now - needleAt).let { if (it > 100) 16L else it }.toFloat()
        val next = when {
            target == null -> null
            cur == null -> target
            else -> {
                val k = 1f - Math.exp((-dt / MCluster.NEEDLE_TAU_MS).toDouble()).toFloat()
                val n = cur + (target - cur) * k
                if (Math.abs(target - n) < 0.05f) target else n
            }
        }
        needle = next
        needleAt = now
        if (next != null && next != target) view.postInvalidateOnAnimation()
        return next?.coerceIn(0f, MAX)
    }

    private fun pollNight() {
        val now = SystemClock.uptimeMillis()
        if (nightReadAt != 0L && now - nightReadAt < MCluster.NIGHT_POLL_MS) return
        nightReadAt = now
        HuBrightness.readAsync(view.context) { st ->
            val n = st?.isNight ?: return@readAsync
            if (n != night) {
                night = n
                view.invalidate()
            }
        }
    }

    // ── Статичный слой ────────────────────────────────────────────────

    private fun ensureBg(s: Float, cx: Float, cy: Float): Bitmap? {
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return null
        bg?.let { if (it.width == w && it.height == h && bgNight == night) return it }
        bg?.recycle()
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        drawStatic(Canvas(b), cx, cy, s)
        bg = b
        bgNight = night
        return b
    }

    private fun drawStatic(c: Canvas, cx: Float, cy: Float, s: Float) {
        // Колодец: тёмный полудиск с металлической кромкой (правая половина — за краем экрана).
        val rw = R_WELL * s
        fill.shader = RadialGradient(
            cx, cy, rw,
            intArrayOf(Color.rgb(0x1A, 0x1C, 0x20), Color.rgb(0x0C, 0x0D, 0x10), Color.rgb(0x24, 0x26, 0x2A)),
            floatArrayOf(0f, 0.9f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, rw, fill)
        fill.shader = null
        stroke.strokeWidth = 5f * s
        stroke.shader = LinearGradient(
            cx - rw, cy - rw, cx - rw, cy + rw,
            intArrayOf(Color.rgb(0xC8, 0xCC, 0xD2), Color.rgb(0x4A, 0x4E, 0x55), Color.rgb(0x9A, 0x9E, 0xA5)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, rw - 2.5f * s, stroke)
        stroke.shader = null

        // Кольцо-шкала: днём белое, ночью тёмное; концы — сужающиеся лепестки.
        val ro = R_RING_OUT * s
        val ri = R_RING_IN * s
        fill.shader = RadialGradient(
            cx, cy, ro,
            if (night) intArrayOf(Color.rgb(0x0C, 0x0D, 0x0F), Color.rgb(0x15, 0x17, 0x1A), Color.rgb(0x17, 0x19, 0x1C), Color.rgb(0x0D, 0x0E, 0x10))
            else intArrayOf(Color.rgb(0xB8, 0xBC, 0xC0), Color.rgb(0xF2, 0xF3, 0xF4), Color.rgb(0xF6, 0xF7, 0xF8), Color.rgb(0xC4, 0xC7, 0xCB)),
            floatArrayOf(ri / ro, (ri / ro + 1f) / 2f - 0.05f, (ri / ro + 1f) / 2f + 0.05f, 1f), Shader.TileMode.CLAMP
        )
        ringPath(cx, cy, ro, ri, s)
        c.drawPath(path, fill)
        fill.shader = null
        stroke.strokeWidth = 1.5f * s
        stroke.color = if (night) Color.rgb(0x4A, 0x4E, 0x55) else Color.rgb(0x30, 0x33, 0x38)
        c.drawPath(path, stroke)

        // Риски: 20 — длинные, 10 — средние, 5 — короткие.
        stroke.color = if (night) Color.rgb(0xB4, 0xB8, 0xBE) else Color.rgb(0x12, 0x13, 0x15)
        stroke.strokeCap = Paint.Cap.BUTT
        var v = 0
        while (v <= MAX.toInt()) {
            val k = when {
                v % 20 == 0 -> 0
                v % 10 == 0 -> 1
                else -> 2
            }
            val len = floatArrayOf(18f, 13f, 8f)[k] * s
            stroke.strokeWidth = floatArrayOf(4.5f, 3f, 2f)[k] * s
            val (cos, sin) = dir(v.toFloat())
            val r0 = ro - 4f * s
            c.drawLine(cx + cos * r0, cy + sin * r0, cx + cos * (r0 - len), cy + sin * (r0 - len), stroke)
            v += 5
        }

        // Цифры: кратные 20 — крупно, остальные десятки — мелко.
        text.color = if (night) Color.rgb(0xCC, 0xD0, 0xD5) else Color.rgb(0x10, 0x11, 0x13)
        text.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        for (n in 0..MAX.toInt() step 10) {
            val major = n % 20 == 0
            text.textSize = (if (major) 32f else 24f) * s
            val fm = text.fontMetrics
            val hw = text.measureText(n.toString()) / 2f
            val hh = (fm.descent - fm.ascent) * 0.36f
            val (cos, sin) = dir(n.toFloat())
            val tr = ro - (if (major) 25f else 21f) * s - (Math.abs(cos) * hw + Math.abs(sin) * hh)
            c.drawText(n.toString(), cx + cos * tr, cy + sin * tr - (fm.ascent + fm.descent) / 2, text)
        }

        // Экран: чёрное стекло с тонкой рамкой.
        val rs = R_SCREEN * s
        fill.color = Color.rgb(0x1E, 0x20, 0x24)
        c.drawCircle(cx, cy, rs + 7f * s, fill)
        fill.shader = RadialGradient(
            cx - rs * 0.45f, cy - rs * 0.35f, rs * 1.2f,
            intArrayOf(Color.rgb(0x16, 0x1A, 0x22), Color.rgb(0x05, 0x06, 0x08)),
            null, Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, rs, fill)
        fill.shader = null
    }

    /** Контур кольца в [path]: на концах (RING_PAD°) кромки сходятся в лепесток. */
    private fun ringPath(cx: Float, cy: Float, ro: Float, ri: Float, s: Float) {
        val mid = (ro + ri) / 2f
        val half = (ro - ri) / 2f
        val tip = RING_TIP / 2f * s
        val a0 = START - RING_PAD
        val a1 = START + SWEEP + RING_PAD
        val steps = (a1 - a0).toInt()
        fun halfAt(a: Float): Float {
            val d = minOf(a - a0, a1 - a) / RING_PAD
            if (d >= 1f) return half
            val t = d.coerceIn(0f, 1f)
            return tip + (half - tip) * t * t * (3 - 2 * t)
        }
        path.reset()
        for (i in 0..steps) {
            val a = a0 + (a1 - a0) * i / steps
            val r = mid + halfAt(a)
            val rad = Math.toRadians(a.toDouble())
            val x = cx + Math.cos(rad).toFloat() * r
            val y = cy + Math.sin(rad).toFloat() * r
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        for (i in steps downTo 0) {
            val a = a0 + (a1 - a0) * i / steps
            val r = mid - halfAt(a)
            val rad = Math.toRadians(a.toDouble())
            path.lineTo(cx + Math.cos(rad).toFloat() * r, cy + Math.sin(rad).toFloat() * r)
        }
        path.close()
    }

    /** Прямоугольная красная стрелка от экрана до рисок, с тенью. */
    private fun drawNeedle(c: Canvas, cx: Float, cy: Float, s: Float, kmh: Float) {
        val (cos, sin) = dir(kmh)
        val r0 = R_SCREEN * s
        val r1 = (R_RING_OUT - 6f) * s
        val w = NEEDLE_HALF_W * s
        val nx = -sin
        val ny = cos
        path.reset()
        path.moveTo(cx + cos * r0 + nx * w, cy + sin * r0 + ny * w)
        path.lineTo(cx + cos * r1 + nx * w, cy + sin * r1 + ny * w)
        path.lineTo(cx + cos * r1 - nx * w, cy + sin * r1 - ny * w)
        path.lineTo(cx + cos * r0 - nx * w, cy + sin * r0 - ny * w)
        path.close()
        c.save()
        c.translate(3f * s, 4f * s)
        fill.color = Color.argb(0x50, 0, 0, 0)
        c.drawPath(path, fill)
        c.restore()
        fill.color = red
        c.drawPath(path, fill)
    }

    /** Передача: P/R/N — буквой, D — «D» и номер; нет данных — ничего. */
    private fun drawGear(c: Canvas, x: Float, y: Float, s: Float) {
        val gi = gearIndex(CarHub.data?.gearRaw)
        if (gi < 0) return
        val gear = GEARS[gi]
        text.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        text.textSize = 44f * s
        text.color = when (gear) {
            "R" -> amber
            "N", "P" -> white
            else -> green
        }
        c.drawText(if (gi >= 3) "D$gear" else gear, x, y, text)
    }

    /** Угол (градусы canvas: 0 — вправо, по часовой) значения [kmh]: 0 внизу, MAX вверху. */
    private fun dir(kmh: Float): Pair<Float, Float> {
        val a = Math.toRadians((START + SWEEP * kmh / MAX).toDouble())
        return Math.cos(a).toFloat() to Math.sin(a).toFloat()
    }

    private companion object {
        /** Шкала по левой половине круга: 0 у низа (START), MAX у верха; концы не уходят за край. */
        const val START = 104f
        const val SWEEP = 152f
        const val MAX = 200f
        const val RING_PAD = 10f
        const val RING_TIP = 3f
        /** Радиусы, px@720: круг почти во всю высоту экрана. */
        const val R_WELL = 352f
        const val R_RING_OUT = 336f
        const val R_RING_IN = 262f
        const val R_SCREEN = 232f
        const val NEEDLE_HALF_W = 4.5f
        private val GEARS = listOf("R", "N", "P", "1", "2", "3", "4", "5", "6", "7")
    }
}
