package com.dash.headunit.navi.cluster

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import com.dash.headunit.car.CarHub
import com.dash.headunit.car.ClusterPps
import com.dash.headunit.car.CoolantCalibration
import com.dash.headunit.car.DriveMode
import com.dash.headunit.widgets.engineTempColor
import com.dash.headunit.widgets.fuelLevelColor
import com.dash.headunit.widgets.gearIndex
import com.dash.headunit.widgets.gearUnknownRaw

/**
 * Тема приборки «А» (дисплей 1, 1920×720): два круглых прибора по бокам,
 * посередине — карта.
 *
 *   ╭──────╮                       ╭──────╮
 *  │ 0..8  │      карта Яндекса    │0..220 │
 *  │   D3  │   (или наша карточка  │  87   │
 *  │ 15:28 │       манёвра)        │ км/ч  │
 *   ╰─°C──╯                        ╰──л──╯
 *
 *  - слева тахометр 0–8 тыс. об/мин (с 6 тыс. — красная зона), в центре
 *    передача, над ней часы, под ней наружная температура; в нижнем
 *    разрыве шкалы — температура двигателя полоской;
 *  - справа спидометр 0–220 км/ч, в центре скорость (над ней знак
 *    ограничения, если известен), под ней запас хода; в нижнем разрыве —
 *    топливо полоской;
 *  - дуга значения вдоль шкалы — цветом режима движения (a00d): ECO
 *    зелёная, NORMAL голубая, SPORT красная, внедорожные — янтарь;
 *  - посередине при «Яндекс на приборке» ([overMap]) — прозрачно, там карта
 *    (окно навигатора ужато до полосы [MAP_LEFT]..[MAP_RIGHT],
 *    [ClusterOverlay.clusterTarget]); иначе — своя карточка манёвра.
 *
 * Штатные лампы T2-navi (docs/research/cluster_lamps.md) Kanzi рисует
 * поверх: верхние ряды — над шкалами, нижний ряд (y=654…) — под полосками
 * в разрывах.
 *
 * Статичная часть (боковые подложки, циферблаты, риски, цифры) — в
 * кэшированном битмапе; стрелка спидометра сглажена по времени, как у «M».
 */
class ACluster(private val view: ClusterGuidanceView) {

    private val white = Color.rgb(0xF2, 0xF4, 0xF7)
    private val grey = Color.rgb(0x8A, 0x93, 0x9E)
    private val dim = Color.rgb(0x46, 0x4C, 0x55)
    private val red = Color.rgb(0xF0, 0x3C, 0x32)
    private val amber = Color.rgb(0xFF, 0xB3, 0x00)
    private val green = Color.rgb(0x66, 0xBB, 0x6A)
    private val blue = Color.rgb(0x4F, 0xC3, 0xF7)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private val light = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private val path = Path()
    private val oval = RectF()

    private var bg: Bitmap? = null
    private var bgOverMap = false

    /** Положение стрелки спидометра, км/ч (сглаженное). */
    private var needle: Float? = null
    private var needleAt = 0L

    /**
     * [rpm] — уже сглаженные обороты (и пробег на старте); [overMap] — под
     * нами карта Яндекса: середина прозрачная, карточки нет.
     */
    fun draw(c: Canvas, g: Guidance, speed: Float?, rpm: Float?, sweepSpeed: Int?, overMap: Boolean) {
        val s = view.height / 720f
        val cy = CY * s
        val r = R * s
        val lx = GX * s
        val rx = view.width - GX * s
        if (overMap) c.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
        c.drawBitmap(ensureBg(s, overMap) ?: return, 0f, 0f, bmpPaint)

        val accent = accent()
        // Тахометр.
        val rpmV = rpm?.coerceIn(0f, RPM_MAX)
        if (rpmV != null) {
            valueArc(c, lx, cy, r, s, rpmV / RPM_MAX, accent, RED_FROM / RPM_MAX)
            needle(c, lx, cy, r, s, rpmV / RPM_MAX)
        }
        drawTachHub(c, lx, cy, s)
        drawCoolant(c, lx, cy, s)

        // Спидометр: на старте — пробег стрелки по всей шкале.
        val target = sweepSpeed?.let { it * SPEED_MAX / ModernCluster.SPEED_MAX } ?: speed
        // Пробег — без сглаживания, иначе стрелка отстаёт от цифры.
        val shown = if (sweepSpeed != null) target.also { needle = it } else step(target)
        if (shown != null) {
            valueArc(c, rx, cy, r, s, shown / SPEED_MAX, accent, null)
            needle(c, rx, cy, r, s, shown / SPEED_MAX)
        }
        drawSpeedHub(c, rx, cy, s, g, target?.let { Math.round(it) })
        drawFuel(c, rx, cy, s)

        if (!overMap) drawCard(c, g, s)
    }

    /** Цвет дуги значения по режиму движения; неизвестен — белёсый. */
    private fun accent(): Int = when (ClusterPps.driveMode()) {
        DriveMode.ECO -> green
        DriveMode.NORMAL -> blue
        DriveMode.SPORT -> red
        DriveMode.SNOW, DriveMode.MUD, DriveMode.SAND -> amber
        null -> Color.rgb(0xC8, 0xD0, 0xDA)
    }

    /** Шаг сглаживания стрелки спидометра (как у «M»); не догнала — следующий кадр. */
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
        return next?.coerceIn(0f, SPEED_MAX)
    }

    // ── Статичный слой ────────────────────────────────────────────────

    private fun ensureBg(s: Float, overMap: Boolean): Bitmap? {
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return null
        bg?.let { if (it.width == w && it.height == h && bgOverMap == overMap) return it }
        bg?.recycle()
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        drawStatic(Canvas(b), s, overMap)
        bg = b
        bgOverMap = overMap
        return b
    }

    private fun drawStatic(c: Canvas, s: Float, overMap: Boolean) {
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        if (overMap) {
            // Чёрные бока, к карте — мягкий переход (если окно навигатора
            // не ужалось и карта на весь дисплей — края карты под ним гаснут).
            val inner = MAP_LEFT * s
            val fade = FADE * s
            fill.color = Color.BLACK
            c.drawRect(0f, 0f, inner, h, fill)
            c.drawRect(w - inner, 0f, w, h, fill)
            fill.shader = LinearGradient(inner, 0f, inner + fade, 0f, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawRect(inner, 0f, inner + fade, h, fill)
            fill.shader = LinearGradient(w - inner, 0f, w - inner - fade, 0f, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawRect(w - inner - fade, 0f, w - inner, h, fill)
            fill.shader = null
        } else {
            c.drawColor(Color.BLACK)
        }
        val cy = CY * s
        val r = R * s
        dial(c, GX * s, cy, r, s, tach = true)
        dial(c, w - GX * s, cy, r, s, tach = false)
    }

    /** Циферблат: подложка, кромка, дорожка дуги, риски, цифры, ступица. */
    private fun dial(c: Canvas, cx: Float, cy: Float, r: Float, s: Float, tach: Boolean) {
        fill.shader = RadialGradient(
            cx, cy, r,
            intArrayOf(Color.rgb(0x18, 0x1B, 0x21), Color.rgb(0x0B, 0x0C, 0x0F), Color.rgb(0x15, 0x17, 0x1B)),
            floatArrayOf(0f, 0.88f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, r, fill)
        fill.shader = null
        // Тонкая металлическая кромка.
        stroke.strokeWidth = 3f * s
        stroke.shader = LinearGradient(
            cx, cy - r, cx, cy + r,
            intArrayOf(Color.rgb(0x9A, 0xA0, 0xA8), Color.rgb(0x30, 0x34, 0x3A), Color.rgb(0x70, 0x76, 0x7E)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, r - 1.5f * s, stroke)
        stroke.shader = null

        // Дорожка дуги значения.
        val ar = r - ARC_INSET * s
        oval.set(cx - ar, cy - ar, cx + ar, cy + ar)
        stroke.strokeWidth = ARC_W * s
        stroke.strokeCap = Paint.Cap.BUTT
        stroke.color = Color.rgb(0x20, 0x24, 0x2B)
        c.drawArc(oval, START, SWEEP, false, stroke)
        if (tach) {
            // Красная зона — тусклой подкладкой на дорожке.
            stroke.color = Color.argb(0x70, 0xF0, 0x3C, 0x32)
            val f = RED_FROM / RPM_MAX
            c.drawArc(oval, START + SWEEP * f, SWEEP * (1 - f), false, stroke)
        }

        // Риски: тахометр — каждые 500 (тысячи длинные), спидометр — каждые 10 (20 длинные).
        val steps = if (tach) 16 else 22
        val tr = r - TICKS_INSET * s
        for (i in 0..steps) {
            val major = i % 2 == 0
            val f = i.toFloat() / steps
            val a = Math.toRadians((START + SWEEP * f).toDouble())
            val cos = Math.cos(a).toFloat()
            val sin = Math.sin(a).toFloat()
            val len = (if (major) 18f else 9f) * s
            stroke.strokeWidth = (if (major) 3.5f else 2f) * s
            stroke.color = when {
                tach && f >= RED_FROM / RPM_MAX -> red
                major -> Color.rgb(0xDD, 0xE2, 0xE8)
                else -> grey
            }
            c.drawLine(cx + cos * tr, cy + sin * tr, cx + cos * (tr - len), cy + sin * (tr - len), stroke)
        }

        // Цифры под рисками.
        text.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        text.textSize = (if (tach) 36f else 28f) * s
        val fm = text.fontMetrics
        val majors = steps / 2
        for (i in 0..majors) {
            val f = i.toFloat() / majors
            val label = if (tach) i.toString() else (i * 20).toString()
            val a = Math.toRadians((START + SWEEP * f).toDouble())
            val cos = Math.cos(a).toFloat()
            val sin = Math.sin(a).toFloat()
            val hw = text.measureText(label) / 2f
            val hh = (fm.descent - fm.ascent) * 0.36f
            val nr = r - NUM_INSET * s - (Math.abs(cos) * hw + Math.abs(sin) * hh)
            text.color = if (tach && f >= RED_FROM / RPM_MAX) red else Color.rgb(0xDD, 0xE2, 0xE8)
            c.drawText(label, cx + cos * nr, cy + sin * nr - (fm.ascent + fm.descent) / 2, text)
        }
        text.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        // Ступица — тёмное стекло с тонкой рамкой.
        val hr = HUB * s
        fill.shader = RadialGradient(
            cx, cy - hr * 0.4f, hr * 1.3f,
            intArrayOf(Color.rgb(0x16, 0x1A, 0x22), Color.rgb(0x05, 0x06, 0x08)),
            null, Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, hr, fill)
        fill.shader = null
        stroke.strokeWidth = 2f * s
        stroke.color = Color.rgb(0x2C, 0x31, 0x39)
        c.drawCircle(cx, cy, hr, stroke)

        // Подписи полосок в нижнем разрыве.
        text.textSize = 18f * s
        text.color = grey
        val by = cy + BAR_DY * s
        val bw = BAR_HALF * s
        text.textAlign = Paint.Align.RIGHT
        c.drawText(if (tach) "C" else "E", cx - bw - 10f * s, by + 6f * s, text)
        text.textAlign = Paint.Align.LEFT
        c.drawText(if (tach) "H" else "F", cx + bw + 10f * s, by + 6f * s, text)
        text.textAlign = Paint.Align.CENTER
        // Дорожка полоски.
        fill.color = Color.rgb(0x20, 0x24, 0x2B)
        oval.set(cx - bw, by - BAR_H / 2 * s, cx + bw, by + BAR_H / 2 * s)
        c.drawRoundRect(oval, BAR_H / 2 * s, BAR_H / 2 * s, fill)
    }

    // ── Дуга и стрелка ────────────────────────────────────────────────

    /** Дуга от нуля до [f] (0..1); с [redFrom] — часть за ним красная. */
    private fun valueArc(c: Canvas, cx: Float, cy: Float, r: Float, s: Float, f: Float, color: Int, redFrom: Float?) {
        if (f <= 0.002f) return
        val ar = r - ARC_INSET * s
        oval.set(cx - ar, cy - ar, cx + ar, cy + ar)
        stroke.strokeCap = Paint.Cap.BUTT
        val norm = if (redFrom != null) minOf(f, redFrom) else f
        // Мягкое свечение под дугой, затем сама дуга.
        stroke.strokeWidth = ARC_W * 2.2f * s
        stroke.color = Color.argb(0x38, Color.red(color), Color.green(color), Color.blue(color))
        c.drawArc(oval, START, SWEEP * norm, false, stroke)
        stroke.strokeWidth = ARC_W * s
        stroke.color = color
        c.drawArc(oval, START, SWEEP * norm, false, stroke)
        if (redFrom != null && f > redFrom) {
            stroke.color = red
            c.drawArc(oval, START + SWEEP * redFrom, SWEEP * (f - redFrom), false, stroke)
        }
    }

    /** Сужающаяся стрелка от ступицы до рисок; кончик — красный. */
    private fun needle(c: Canvas, cx: Float, cy: Float, r: Float, s: Float, f: Float) {
        val a = Math.toRadians((START + SWEEP * f.coerceIn(0f, 1f)).toDouble())
        val cos = Math.cos(a).toFloat()
        val sin = Math.sin(a).toFloat()
        val nx = -sin
        val ny = cos
        val r0 = HUB * s
        val r1 = r - NEEDLE_TIP * s
        val w0 = 5f * s
        val w1 = 1.6f * s
        path.reset()
        path.moveTo(cx + cos * r0 + nx * w0, cy + sin * r0 + ny * w0)
        path.lineTo(cx + cos * r1 + nx * w1, cy + sin * r1 + ny * w1)
        path.lineTo(cx + cos * r1 - nx * w1, cy + sin * r1 - ny * w1)
        path.lineTo(cx + cos * r0 - nx * w0, cy + sin * r0 - ny * w0)
        path.close()
        fill.shader = LinearGradient(
            cx + cos * r0, cy + sin * r0, cx + cos * r1, cy + sin * r1,
            intArrayOf(Color.rgb(0x9A, 0x20, 0x18), red, Color.rgb(0xFF, 0x8A, 0x70)),
            floatArrayOf(0f, 0.7f, 1f), Shader.TileMode.CLAMP
        )
        c.drawPath(path, fill)
        fill.shader = null
    }

    // ── Ступицы ───────────────────────────────────────────────────────

    /** Тахометр: часы сверху, передача крупно, наружная температура снизу. */
    private fun drawTachHub(c: Canvas, cx: Float, cy: Float, s: Float) {
        val now = java.util.Calendar.getInstance()
        light.textSize = 34f * s
        light.color = white
        c.drawText(
            String.format(java.util.Locale.ROOT, "%d:%02d",
                now.get(java.util.Calendar.HOUR_OF_DAY), now.get(java.util.Calendar.MINUTE)),
            cx, cy - 58f * s, light
        )

        val raw = CarHub.data?.gearRaw
        val gi = gearIndex(raw)
        text.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        val gy = cy + 34f * s
        if (gi < 0) {
            val unknown = gearUnknownRaw(raw)
            text.textSize = 64f * s
            text.color = if (unknown != null) grey else dim
            c.drawText(unknown?.let { "?$it" } ?: "–", cx, gy, text)
        } else {
            val gear = GEARS[gi]
            val drive = gi >= 3
            text.textSize = 96f * s
            text.color = when (gi) {
                0 -> amber
                1 -> blue
                2 -> white
                else -> green
            }
            if (drive) {
                // «D» и номер передачи помельче справа.
                val dw = text.measureText("D")
                text.textSize = 52f * s
                val nw = text.measureText(gear)
                val x0 = cx - (dw + 6f * s + nw) / 2
                text.textAlign = Paint.Align.LEFT
                c.drawText(gear, x0 + dw + 6f * s, gy, text)
                text.textSize = 96f * s
                c.drawText("D", x0, gy, text)
                text.textAlign = Paint.Align.CENTER
            } else {
                c.drawText(gear, cx, gy, text)
            }
        }
        text.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        val out = ClusterPps.outsideTempC() ?: CarHub.data?.outsideTempC
        text.textSize = 26f * s
        text.color = grey
        c.drawText(out?.let { "${Math.round(it)}°" } ?: "×1000 об/мин", cx, cy + 82f * s, text)
    }

    /** Спидометр: знак ограничения сверху, скорость крупно, «км/ч», запас хода снизу. */
    private fun drawSpeedHub(c: Canvas, cx: Float, cy: Float, s: Float, g: Guidance, kmh: Int?) {
        val limit = g.speedLimit
        val over = limit != null && kmh != null && kmh > limit
        if (limit != null) view.drawSign(c, limit, over, cx, cy - 84f * s, 30f * s)
        light.textSize = 104f * s
        light.color = if (over) red else white
        c.drawText(kmh?.toString() ?: "--", cx, cy + 34f * s, light)
        text.textSize = 22f * s
        text.color = grey
        c.drawText("км/ч", cx, cy + 62f * s, text)
        val range = ClusterPps.trip()?.rangeKm ?: CarHub.data?.rangeKm
        if (range != null) {
            text.textSize = 24f * s
            text.color = white
            c.drawText("$range км", cx, cy + 96f * s, text)
        }
    }

    // ── Полоски в разрывах ────────────────────────────────────────────

    /** Температура двигателя: 40–130 °C полоской, значение над ней. */
    private fun drawCoolant(c: Canvas, cx: Float, cy: Float, s: Float) {
        val eng = CarHub.data?.engineTempC ?: ClusterPps.coolantC()
            ?: ClusterPps.needle()?.let { CoolantCalibration.estimate(it) }
        val col = eng?.let { engineTempColor(it, white) } ?: grey
        bar(c, cx, cy, s, eng?.let { (it - TEMP_MIN) / (TEMP_MAX - TEMP_MIN) }, col)
        value(c, cx, cy, s, eng?.let { "${Math.round(it)}°C" }, col)
    }

    /** Топливо: процент бака полоской, литры над ней. */
    private fun drawFuel(c: Canvas, cx: Float, cy: Float, s: Float) {
        val d = CarHub.data
        val pct = d?.fuelPct
        val col = pct?.let { fuelLevelColor(it, white) } ?: grey
        bar(c, cx, cy, s, pct?.let { it / 100f }, col)
        value(c, cx, cy, s, d?.fuelLiters?.let { "${Math.round(it)} л" }, col)
    }

    private fun bar(c: Canvas, cx: Float, cy: Float, s: Float, f: Float?, color: Int) {
        f ?: return
        val k = f.coerceIn(0f, 1f)
        if (k <= 0f) return
        val by = cy + BAR_DY * s
        val bw = BAR_HALF * s
        val bh = BAR_H * s
        fill.color = color
        oval.set(cx - bw, by - bh / 2, cx - bw + 2 * bw * k, by + bh / 2)
        c.drawRoundRect(oval, bh / 2, bh / 2, fill)
    }

    private fun value(c: Canvas, cx: Float, cy: Float, s: Float, v: String?, color: Int) {
        text.textSize = 30f * s
        text.color = if (v == null) grey else color
        c.drawText(v ?: "--", cx, cy + (BAR_DY - 18f) * s, text)
    }

    // ── Карточка манёвра (без карты) ──────────────────────────────────

    /**
     * Посередине, когда карты нет: на маршруте — стрелка манёвра,
     * расстояние, улица, остаток и прибытие; без маршрута — «Маршрут не
     * задан» и текущая улица. Камера — внизу янтарём.
     */
    private fun drawCard(c: Canvas, g: Guidance, s: Float) {
        val left = (view.width / 2f) - CARD_HALF * s
        val right = (view.width / 2f) + CARD_HALF * s
        val top = CARD_TOP * s
        val bottom = CARD_BOTTOM * s
        oval.set(left, top, right, bottom)
        fill.color = Color.rgb(0x0E, 0x12, 0x18)
        c.drawRoundRect(oval, 28f * s, 28f * s, fill)
        stroke.color = Color.rgb(0x26, 0x2D, 0x37)
        stroke.strokeWidth = 2f * s
        c.drawRoundRect(oval, 28f * s, 28f * s, stroke)

        val cx = view.width / 2f
        val w = right - left - 2 * CARD_PAD * s
        var y = top + CARD_PAD * s
        if (g.hasManeuver) {
            val icon = 150f * s
            if (g.maneuver != null || g.maneuverIcon != null) {
                view.drawManeuver(c, g, cx - icon / 2, y, icon)
                y += icon
            }
            g.distance?.let {
                text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                text.textSize = 76f * s
                text.color = white
                y += 78f * s
                c.drawText(view.fit(it, text, w), cx, y, text)
                text.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            g.street?.let {
                text.textSize = 34f * s
                text.color = white
                y += 52f * s
                c.drawText(view.fit(it, text, w), cx, y, text)
            }
            val rest = listOfNotNull(g.remainingDistance, g.remainingTime, g.arrival?.let { "до $it" })
                .joinToString(" · ")
            if (rest.isNotEmpty()) {
                text.textSize = 28f * s
                text.color = grey
                c.drawText(view.fit(rest, text, w), cx, bottom - CARD_PAD * s - 44f * s, text)
            }
        } else {
            text.textSize = 30f * s
            text.color = grey
            c.drawText(if (g.onRoute) "Маршрут" else "Маршрут не задан", cx, top + 150f * s, text)
            g.currentStreet?.let {
                text.textSize = 40f * s
                text.color = white
                c.drawText(view.fit(it, text, w), cx, top + 210f * s, text)
            }
        }
        g.cameraDistance?.let {
            text.textSize = 28f * s
            text.color = amber
            val cam = listOfNotNull("камера", g.cameraLimit?.toString(), it).joinToString(" · ")
            c.drawText(view.fit(cam, text, w), cx, bottom - CARD_PAD * s, text)
        }
    }

    companion object {
        /** Шкала: 0 слева внизу (135°), по часовой через верх, 270°; снизу разрыв 90°. */
        const val START = 135f
        const val SWEEP = 270f
        const val RPM_MAX = 8000f
        const val RED_FROM = 6000f
        const val SPEED_MAX = 220f
        const val TEMP_MIN = 40f
        const val TEMP_MAX = 130f

        /** Центры приборов: x от края экрана, y; радиус. px дисплея 1920×720. */
        const val GX = 380f
        const val CY = 400f
        const val R = 262f
        /** Ступица. */
        const val HUB = 118f
        /** Дуга значения: отступ от края и толщина; риски и цифры — отступы от края. */
        const val ARC_INSET = 14f
        const val ARC_W = 8f
        const val TICKS_INSET = 26f
        const val NUM_INSET = 52f
        const val NEEDLE_TIP = 28f
        /** Полоски в нижнем разрыве: смещение от центра, полуширина, толщина. */
        const val BAR_DY = 214f
        const val BAR_HALF = 80f
        const val BAR_H = 8f

        /**
         * Полоса карты посередине (px@1920): окно навигатора ужимается до
         * неё ([ClusterOverlay.clusterTarget]); от её краёв наружу — чёрное.
         */
        const val MAP_LEFT = 652f
        const val MAP_RIGHT = 1920f - MAP_LEFT
        /** Переход от чёрного к карте, px. */
        const val FADE = 40f

        /** Карточка манёвра посередине (без карты). */
        const val CARD_HALF = 280f
        const val CARD_TOP = 120f
        const val CARD_BOTTOM = 620f
        const val CARD_PAD = 30f

        private val GEARS = listOf("R", "N", "P", "1", "2", "3", "4", "5", "6", "7")
    }
}
