package com.dash.headunit.navi.cluster

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import com.dash.headunit.car.CarHub
import com.dash.headunit.car.HuBrightness
import com.dash.headunit.car.ClusterPps
import com.dash.headunit.car.CoolantCalibration
import com.dash.headunit.car.DriveMode
import com.dash.headunit.widgets.engineTempColor
import com.dash.headunit.widgets.fuelLevelColor
import com.dash.headunit.widgets.gearIndex
import com.dash.headunit.widgets.gearManual
import com.dash.headunit.widgets.gearUnknownRaw

/**
 * Тема приборки «M» (дисплей 1, 1920×720): один спидометр по центру.
 *
 *  - тёмный колодец с металлической кромкой;
 *  - узкое белое кольцо-шкала 0–200 км/ч, разомкнутое снизу (торцы со скруглёнными углами, в разрыве часы), чёрные риски и цифры;
 *  - прямоугольная красная стрелка видна только на кольце — центр закрыт экраном;
 *  - по краю экрана — тахометр: мелкие цифры 0–8 (тыс. об/мин) на дуге
 *    напротив 30–170 км/ч, по дуге ходит белый маркер оборотов;
 *  - в центре тёмный круглый экран: крупно скорость, под ней ряд
 *    P R N D (горит текущая, у D — номер передачи), ниже три значения —
 *    температура двигателя, литры в баке и запас хода;
 *  - слева и справа — блоки как у «Тест» ([ModernCluster.drawSides]):
 *    дата, поездка, карточка навигации со знаком ограничения, что играет,
 *    гнёзда штатных ламп.
 *
 * Ночью (флаг день/ночь ГУ) кольцо тёмное, риски и цифры светлые.
 *
 * Вариант «M1» ([m1]): тот же спидометр прижат к правому краю, боковых
 * блоков (дата, поездка, карточка навигации, что играет, гнёзда ламп)
 * нет, прибор температур — на месте; посередине, между ними, при
 * «Яндекс на приборке» ([draw] overMap) — карта от левого края под левую
 * часть спидометра ([mapRight]; окно навигатора ужато до неё,
 * [ClusterOverlay.clusterTarget]), оба прибора поверх карты, стык размыт
 * тёмным ореолом [MAP_FADE] вокруг колодцев и градиентом у правого края
 * карты; иначе фон чёрный.
 *
 * Статичная часть (колодец, кольцо, риски, цифры) — в кэшированном
 * битмапе, перерисовывается только при смене размера. Стрелка сглажена:
 * пока догоняет скорость — кадры через postInvalidateOnAnimation.
 */
class MCluster(private val view: ClusterGuidanceView, private val m1: Boolean = false) {

    private val white = Color.rgb(0xF4, 0xF5, 0xF6)
    private val grey = Color.rgb(0x8A, 0x92, 0x9C)
    private val dimGear = Color.rgb(0x4A, 0x50, 0x58)
    private val red = Color.rgb(0xE8, 0x1C, 0x24)
    private val amber = Color.rgb(0xFF, 0xB3, 0x00)
    private val green = Color.rgb(0x66, 0xBB, 0x6A)
    private val blue = Color.rgb(0x64, 0xB5, 0xF6)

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
    private val needlePath = Path()
    private val oval = RectF()

    private var bg: Bitmap? = null
    /** Для какого режима нарисован [bg]. */
    private var bgNight = false
    private var bgOverMap = false

    /**
     * Ночь по флагу день/ночь ГУ (Desay 5,1) — тот же, по которому ГУ
     * переключает подсветку (датчик света / фары). Ночью кольцо тёмное,
     * риски и цифры светлые — белое кольцо в темноте слепит.
     */
    private var night = false
    private var nightReadAt = 0L

    /** Прибор температур внизу слева (вместо списка поездки). */
    private val temps = MTempGauge(view)

    /** Боковые блоки «Тест» ([ModernCluster.drawSides]). */
    private val sides by lazy { ModernCluster(view, full = true) }

    /** Положение стрелки, км/ч (сглаженное). */
    private var needle: Float? = null
    private var needleAt = 0L

    /** [rpm] — уже сглаженные обороты (и пробег на старте), null — нет данных. */
    fun draw(canvas: Canvas, g: Guidance, speed: Float?, rpm: Float?, sweepSpeed: Int?, overMap: Boolean = false) {
        val s = view.height / 720f
        val cx = centerX(s)
        val cy = CY * s
        pollNight()
        val over = m1 && overMap
        if (over) canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
        canvas.drawBitmap(ensureBg(s, over) ?: return, 0f, 0f, bmpPaint)

        // На старте — пробег стрелки по всей шкале (виду: 0..SPEED_MAX → 0..MAX).
        val target = sweepSpeed?.let { it * MAX / ModernCluster.SPEED_MAX } ?: speed
        drawGlow(canvas, cx, cy, s)
        val shown = step(target)
        if (shown != null) drawNeedle(canvas, cx, cy, s, shown)

        drawScreen(canvas, cx, cy, s, target?.let { Math.round(it) })
        if (rpm != null) drawRpmMarker(canvas, cx, cy, s, rpm)

        // Часы — в разрыве шкалы и рамки экрана снизу, под ними одометр.
        text.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        text.textSize = 50f * s
        text.color = white
        val now = java.util.Calendar.getInstance()
        val hm = String.format(java.util.Locale.ROOT, "%d:%02d",
            now.get(java.util.Calendar.HOUR_OF_DAY), now.get(java.util.Calendar.MINUTE))
        canvas.drawText(hm, cx, CLOCK_Y * s, text)
        val odo = ClusterPps.trip()?.odometerKm ?: CarHub.data?.odoKm?.toLong()
        text.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        text.textSize = 24f * s
        text.color = grey
        canvas.drawText(odo?.let { "%,d км".format(java.util.Locale("ru"), it) } ?: "-- км", cx, ODO_Y * s, text)

        // Слева и справа — блоки как у «Тест» (знак ограничения — в карточке навигации).
        if (!m1) sides.drawSides(canvas, g, cx, cy, R_WELL * s, s, TRIP_GAP, leftBottom = false)
        val eng = engineC()
        temps.draw(canvas, s, eng, CarHub.data?.gearboxTempC, com.dash.headunit.elm.ElmHub.gearboxCoolantC(), eng?.let { engineTempColor(it, white) } ?: white)
    }

    /**
     * Шаг сглаживания стрелки; не догнала — следующий кадр.
     * Сглаживание по времени (постоянная [NEEDLE_TAU_MS]), а не по кадрам:
     * скорость приходит целыми км/ч раз в ~150 мс, и при доле за кадр
     * стрелка рывком догоняла каждую ступеньку и стояла до следующей.
     */
    private fun step(target: Float?): Float? {
        val now = SystemClock.uptimeMillis()
        val cur = needle
        // Стрелка стояла (кадров не было) — считаем от одного кадра, без прыжка в цель.
        val dt = (now - needleAt).let { if (it > 100) 16L else it }.toFloat()
        val next = when {
            target == null -> null
            cur == null -> target
            else -> {
                val k = 1f - Math.exp((-dt / NEEDLE_TAU_MS).toDouble()).toFloat()
                val n = cur + (target - cur) * k
                if (Math.abs(target - n) < 0.05f) target else n
            }
        }
        needle = next
        needleAt = now
        if (next != null && next != target) view.postInvalidateOnAnimation()
        return next?.coerceIn(0f, MAX)
    }

    /**
     * Раз в [NIGHT_POLL_MS] перечитать день/ночь (чтение шины — на потоке
     * [HuBrightness.io]); сменился режим — перерисовать. Кадры идут минимум
     * раз в минуту (часы), так что на стоянке смена видна не позже минуты.
     */
    private fun pollNight() {
        val now = SystemClock.uptimeMillis()
        if (nightReadAt != 0L && now - nightReadAt < NIGHT_POLL_MS) return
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

    /** Центр спидометра: «M» — середина экрана, «M1» — у правого края. */
    private fun centerX(s: Float): Float =
        if (m1) view.width - R_WELL * s else view.width / 2f

    private fun ensureBg(s: Float, overMap: Boolean): Bitmap? {
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return null
        bg?.let { if (it.width == w && it.height == h && bgNight == night && bgOverMap == overMap) return it }
        bg?.recycle()
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        drawStatic(Canvas(b), centerX(s), CY * s, s, overMap)
        bg = b
        bgNight = night
        bgOverMap = overMap
        return b
    }

    /**
     * «M1» над картой: фон прозрачный (там карта); правее конца карты —
     * чёрное с размытым краем; вокруг колодцев спидометра и прибора
     * температур — тёмный ореол, чтобы приборы не стояли на карте резкими кругами.
     */
    private fun drawMapEdges(c: Canvas, cx: Float, cy: Float, s: Float) {
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        val fade = MAP_FADE * s
        val edge = mapRight(view.width, view.height)
        fill.shader = android.graphics.LinearGradient(
            edge - fade, 0f, edge, 0f, Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP
        )
        c.drawRect(edge - fade, 0f, w, h, fill)
        halo(c, cx, cy, R_WELL * s, fade)
        halo(c, MTempGauge.GX * w / 1920f, MTempGauge.GY * s, MTempGauge.R_WELL * s, fade)
        fill.shader = null
    }

    /** Ореол: чёрный под колодцем радиуса [r], к [r] + [fade] — в прозрачность. */
    private fun halo(c: Canvas, x: Float, y: Float, r: Float, fade: Float) {
        val out = r + fade
        fill.shader = RadialGradient(
            x, y, out,
            intArrayOf(Color.BLACK, Color.BLACK, Color.argb(150, 0, 0, 0), Color.TRANSPARENT),
            floatArrayOf(0f, r / out, (r + fade * 0.35f) / out, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(x, y, out, fill)
    }

    private fun drawStatic(c: Canvas, cx: Float, cy: Float, s: Float, overMap: Boolean) {
        if (overMap) drawMapEdges(c, cx, cy, s) else c.drawColor(Color.BLACK)

        // Колодец: тёмная воронка с металлической кромкой.
        val rw = R_WELL * s
        fill.shader = RadialGradient(
            cx, cy, rw,
            intArrayOf(Color.rgb(0x1A, 0x1C, 0x20), Color.rgb(0x0C, 0x0D, 0x10), Color.rgb(0x24, 0x26, 0x2A)),
            floatArrayOf(0f, 0.9f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, rw, fill)
        fill.shader = null
        stroke.strokeWidth = 5f * s
        stroke.shader = android.graphics.LinearGradient(
            cx, cy - rw, cx, cy + rw,
            intArrayOf(Color.rgb(0xC8, 0xCC, 0xD2), Color.rgb(0x4A, 0x4E, 0x55), Color.rgb(0x9A, 0x9E, 0xA5)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, rw - 2.5f * s, stroke)
        stroke.shader = null

        // Узкое белое кольцо — лёгкий градиент к краям, как подсвеченная пластина.
        val ro = R_RING_OUT * s
        val ri = R_RING_IN * s
        val mid = (ro + ri) / 2f
        stroke.strokeWidth = ro - ri
        stroke.shader = RadialGradient(
            cx, cy, ro,
            if (night) intArrayOf(Color.rgb(0x0C, 0x0D, 0x0F), Color.rgb(0x15, 0x17, 0x1A), Color.rgb(0x17, 0x19, 0x1C), Color.rgb(0x0D, 0x0E, 0x10))
            else intArrayOf(Color.rgb(0xB8, 0xBC, 0xC0), Color.rgb(0xF2, 0xF3, 0xF4), Color.rgb(0xF6, 0xF7, 0xF8), Color.rgb(0xC4, 0xC7, 0xCB)),
            floatArrayOf(ri / ro, (ri / ro + 1f) / 2f - 0.05f, (ri / ro + 1f) / 2f + 0.05f, 1f), Shader.TileMode.CLAMP
        )
        // Кольцо разомкнуто снизу: за 0 и MAX оно ещё на RING_PAD градусов,
        // торцы со скруглёнными углами (RING_CORNER); в разрыве — тёмный колодец и часы.
        ringArcPath(needlePath, oval, cx, cy, ro, ri, START - RING_PAD, START + SWEEP + RING_PAD, RING_CORNER * s)
        stroke.style = Paint.Style.FILL
        c.drawPath(needlePath, stroke)
        stroke.style = Paint.Style.STROKE
        stroke.shader = null
        // Тонкая тёмная кромка по контуру.
        stroke.strokeWidth = 1.5f * s
        stroke.color = if (night) Color.rgb(0x4A, 0x4E, 0x55) else Color.rgb(0x30, 0x33, 0x38)
        c.drawPath(needlePath, stroke)

        // Риски: 20 — длинные, 10 — средние, 5 — короткие; от внешнего края внутрь.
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

        // Цифры — чёрные, без наклона, под рисками: кратные 20 — крупно,
        // 10, 30, 50… — мелко. Центр цифры сдвинут внутрь на полуразмер её
        // рамки по направлению луча, чтобы не наезжала на риски.
        // Ночью — светло-серые, не чисто белые: меньше слепят.
        text.color = if (night) Color.rgb(0xCC, 0xD0, 0xD5) else Color.rgb(0x10, 0x11, 0x13)
        text.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        for (n in 0..MAX.toInt() step 10) {
            val major = n % 20 == 0
            text.textSize = (if (major) 35f else 26f) * s
            val fm = text.fontMetrics
            val hw = text.measureText(n.toString()) / 2f
            val hh = (fm.descent - fm.ascent) * 0.36f
            val (cos, sin) = dir(n.toFloat())
            val tr = ro - (if (major) 25f else 21f) * s - (Math.abs(cos) * hw + Math.abs(sin) * hh)
            c.drawText(n.toString(), cx + cos * tr, cy + sin * tr - (fm.ascent + fm.descent) / 2, text)
        }
        // Центральный экран: чёрное стекло с тонкой тёмной рамкой; рамка
        // разомкнута снизу (как кольцо шкалы) — в разрыве часы и одометр.
        val rs = R_SCREEN * s
        stroke.color = Color.rgb(0x1E, 0x20, 0x24)
        stroke.strokeWidth = 7f * s
        stroke.strokeCap = Paint.Cap.ROUND
        oval.set(cx - rs - 3.5f * s, cy - rs - 3.5f * s, cx + rs + 3.5f * s, cy + rs + 3.5f * s)
        c.drawArc(oval, 90f + SCREEN_GAP / 2, 360f - SCREEN_GAP, false, stroke)
        stroke.strokeCap = Paint.Cap.BUTT
        fill.shader = RadialGradient(
            cx, cy - rs * 0.35f, rs * 1.2f,
            intArrayOf(Color.rgb(0x16, 0x1A, 0x22), Color.rgb(0x05, 0x06, 0x08)),
            null, Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, rs, fill)
        fill.shader = null

        drawRpmScale(c, cx, cy, s)
        temps.drawStatic(c, s, night)

        // Разделитель над нижним блоком.
        stroke.strokeWidth = 1.5f * s
        stroke.color = Color.argb(0x40, 255, 255, 255)
        val ly = cy + INFO_LINE * s
        c.drawLine(cx - 150f * s, ly, cx + 150f * s, ly, stroke)
    }

    // ── Подсветка режима ──────────────────────────────────────────────

    private var glowShader: Shader? = null
    private var glowKey = 0L

    /**
     * Лёгкое рассеянное свечение от кромки центрального экрана цветом
     * режима движения (a00d): ECO — зелёный, NORMAL — голубой, SPORT —
     * красный, внедорожные — янтарь; режим неизвестен — без свечения.
     * Только в тёмном зазоре между рамкой экрана и кольцом шкалы: внутрь
     * экрана и на фон цифр не заходит.
     */
    private fun drawGlow(c: Canvas, cx: Float, cy: Float, s: Float) {
        val col = when (ClusterPps.driveMode()) {
            DriveMode.ECO -> green
            DriveMode.NORMAL -> blue
            DriveMode.SPORT -> red
            DriveMode.SNOW, DriveMode.MUD, DriveMode.SAND -> amber
            null -> return
        }
        val rs = R_SCREEN * s
        val r0 = rs + 7f * s // внешний край рамки экрана
        val r = R_RING_IN * s // гаснет к внутреннему краю кольца
        val key = (col.toLong() * 31 + r.toBits()) * 31 + cx.toBits()
        val sh = glowShader?.takeIf { key == glowKey } ?: run {
            // Фон под свечением — тёмный колодец и днём, и ночью.
            val a = 0x80
            fun c(alpha: Int) = Color.argb(alpha, Color.red(col), Color.green(col), Color.blue(col))
            RadialGradient(
                cx, cy, r,
                // Внутрь экрана не заходит: до рамки прозрачно, от рамки — наружу.
                intArrayOf(c(0), c(0), c(a), c(a / 3), c(0)),
                floatArrayOf(0f, r0 / r - 0.002f, r0 / r, (r0 + (r - r0) * 0.35f) / r, 1f),
                Shader.TileMode.CLAMP
            ).also { glowShader = it; glowKey = key }
        }
        fill.shader = sh
        // Не под часами: в разрыве рамки экрана свечения нет.
        c.save()
        oval.set(cx - r, cy - r, cx + r, cy + r)
        needlePath.reset()
        needlePath.moveTo(cx, cy)
        needlePath.arcTo(oval, 90f - SCREEN_GAP / 2, SCREEN_GAP)
        needlePath.close()
        c.clipOutPath(needlePath)
        c.drawCircle(cx, cy, r, fill)
        c.restore()
        fill.shader = null
    }

    // ── Стрелка ───────────────────────────────────────────────────────

    /** Прямоугольная красная стрелка от экрана до рисок. */
    private fun drawNeedle(c: Canvas, cx: Float, cy: Float, s: Float, kmh: Float) {
        val a = Math.toRadians(angle(kmh).toDouble())
        val cos = Math.cos(a).toFloat()
        val sin = Math.sin(a).toFloat()
        val r0 = R_SCREEN * s
        val r1 = (R_RING_OUT - 6f) * s
        val w0 = NEEDLE_HALF_W * s
        val w1 = w0
        // Нормаль к стрелке.
        val nx = -sin
        val ny = cos
        needlePath.reset()
        needlePath.moveTo(cx + cos * r0 + nx * w0, cy + sin * r0 + ny * w0)
        needlePath.lineTo(cx + cos * r1 + nx * w1, cy + sin * r1 + ny * w1)
        needlePath.lineTo(cx + cos * r1 - nx * w1, cy + sin * r1 - ny * w1)
        needlePath.lineTo(cx + cos * r0 - nx * w0, cy + sin * r0 - ny * w0)
        needlePath.close()
        // Тень на кольце, затем сама стрелка.
        c.save()
        c.translate(3f * s, 4f * s)
        fill.color = Color.argb(0x50, 0, 0, 0)
        c.drawPath(needlePath, fill)
        c.restore()
        fill.color = red
        c.drawPath(needlePath, fill)
    }

    // ── Центральный экран ─────────────────────────────────────────────

    private fun drawScreen(c: Canvas, cx: Float, cy: Float, s: Float, speed: Int?) {
        // Крупно скорость.
        speedText.color = white
        speedText.textSize = 165f * s
        c.drawText(speed?.toString() ?: "--", cx, cy - 6f * s, speedText)

        drawGear(c, cx, cy + 66f * s, s)

        // Нижний блок: двигатель °C | бак л | запас км.
        val d = CarHub.data
        val eng = engineC()
        val liters = d?.fuelLiters
        val pct = d?.fuelPct
        val range = ClusterPps.trip()?.rangeKm ?: d?.rangeKm
        val vy = cy + INFO_VALUE * s
        val ly = cy + INFO_LABEL * s
        val col = 120f * s
        info(c, cx - col, vy, ly, s, "двигатель", eng?.let { "${Math.round(it)}°C" },
            eng?.let { engineTempColor(it, white) } ?: white)
        info(c, cx, vy, ly, s, "в баке", liters?.let { "${Math.round(it)} л" },
            pct?.let { fuelLevelColor(it, white) } ?: white)
        info(c, cx + col, vy, ly, s, "запас", range?.let { "$it км" }, white)
    }

    /** Двигатель °C: прямые градусы, иначе по стрелке приборки. */
    private fun engineC(): Float? =
        CarHub.data?.engineTempC ?: ClusterPps.needle()?.let { CoolantCalibration.estimate(it) }

    private fun info(c: Canvas, x: Float, vy: Float, ly: Float, s: Float, label: String, value: String?, color: Int) {
        text.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        text.textSize = 34f * s
        text.color = if (value == null) grey else color
        c.drawText(value ?: "--", x, vy, text)
        text.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        text.textSize = 19f * s
        text.color = grey
        c.drawText(label, x, ly, text)
    }

    /** Ряд P R N D: текущая — белая крупнее, у D — номер передачи. */
    private fun drawGear(c: Canvas, cx: Float, y: Float, s: Float) {
        val raw = CarHub.data?.gearRaw
        val gi = gearIndex(raw)
        text.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        if (gi < 0) {
            // Код вне карты (ручной режим?) — показать сырое, чтобы узнать с ГУ.
            val unknown = gearUnknownRaw(raw)
            text.textSize = 40f * s
            text.color = if (unknown != null) grey else dimGear
            c.drawText(unknown?.let { "?$it" } ?: "P R N D", cx, y, text)
            return
        }
        val gear = GEARS[gi]
        val manual = gearManual(raw)
        val drive = if (manual) "M" else "D"
        val active = if (gi >= 3) drive else gear
        val step = 54f * s
        for ((i, letter) in listOf("P", "R", "N", drive).withIndex()) {
            val x = cx + (i - 1.5f) * step
            val on = letter == active
            text.textSize = if (on) 46f * s else 36f * s
            text.color = when {
                !on -> dimGear
                letter == "R" -> amber
                letter == drive -> green
                else -> white
            }
            c.drawText(letter, x, y, text)
            if (on && letter == drive) {
                text.textSize = 24f * s
                text.textAlign = Paint.Align.LEFT
                c.drawText(gear, x + (if (manual) 20f else 16f) * s, y, text)
                text.textAlign = Paint.Align.CENTER
            }
        }
    }

    // ── Тахометр по краю экрана ───────────────────────────────────────

    /** Угол оборотов [rpm]: 0 — напротив RPM_FROM км/ч, RPM_MAX — напротив RPM_TO км/ч. */
    private fun rpmAngle(rpm: Float): Float =
        angle(RPM_FROM + (RPM_TO - RPM_FROM) * rpm.coerceIn(0f, RPM_MAX) / RPM_MAX)

    /** Статичная часть: короткие риски на каждую тысячу и цифры 0–8 под ними. */
    private fun drawRpmScale(c: Canvas, cx: Float, cy: Float, s: Float) {
        val rs = R_SCREEN * s
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeWidth = 2f * s
        stroke.color = Color.argb(0x60, 255, 255, 255)
        text.typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
        text.textSize = 20f * s
        text.color = grey
        val fm = text.fontMetrics
        for (k in 0..(RPM_MAX / 1000f).toInt()) {
            val a = Math.toRadians(rpmAngle(k * 1000f).toDouble())
            val cos = Math.cos(a).toFloat()
            val sin = Math.sin(a).toFloat()
            val r0 = rs - RPM_TRACK * s - 5f * s
            val r1 = rs - RPM_TRACK * s + 5f * s
            c.drawLine(cx + cos * r0, cy + sin * r0, cx + cos * r1, cy + sin * r1, stroke)
            val tr = rs - RPM_DIGITS * s
            c.drawText(k.toString(), cx + cos * tr, cy + sin * tr - (fm.ascent + fm.descent) / 2, text)
        }
        stroke.strokeCap = Paint.Cap.BUTT
    }

    /** Белый маркер оборотов — короткая черта поперёк дуги. */
    private fun drawRpmMarker(c: Canvas, cx: Float, cy: Float, s: Float, rpm: Float) {
        val rs = R_SCREEN * s
        val a = Math.toRadians(rpmAngle(rpm).toDouble())
        val cos = Math.cos(a).toFloat()
        val sin = Math.sin(a).toFloat()
        val r0 = rs - RPM_TRACK * s - 6f * s
        val r1 = rs - RPM_TRACK * s + 6f * s
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeWidth = 4f * s
        stroke.color = white
        c.drawLine(cx + cos * r0, cy + sin * r0, cx + cos * r1, cy + sin * r1, stroke)
        stroke.strokeCap = Paint.Cap.BUTT
    }

    /** Угол (градусы canvas: 0 — вправо, по часовой) значения [kmh]. */
    private fun angle(kmh: Float): Float = START + SWEEP * kmh / MAX

    private fun dir(kmh: Float): Pair<Float, Float> {
        val a = Math.toRadians(angle(kmh).toDouble())
        return Math.cos(a).toFloat() to Math.sin(a).toFloat()
    }

    companion object {
        /**
         * Шкала: 0 слева внизу (120°), по часовой через верх до 200 справа
         * внизу (60°); снизу разрыв 60°, как у «Тест», в нём часы.
         */
        const val START = 120f
        const val SWEEP = 300f
        const val MAX = 200f
        /** Постоянная сглаживания стрелки, мс: больше интервала опроса (150 мс), чтобы ступеньки сливались. */
        const val NEEDLE_TAU_MS = 250f
        /** Тахометр 0..RPM_MAX об/мин на дуге напротив RPM_FROM..RPM_TO км/ч. */
        const val RPM_MAX = ModernCluster.RPM_MAX
        const val RPM_FROM = 30f
        const val RPM_TO = 170f
        /** Отступ от края экрана внутрь, px@720: дорожка маркера и центр цифр. */
        const val RPM_TRACK = 16f
        const val RPM_DIGITS = 42f
        /** Как часто перечитывать день/ночь ГУ, мс. */
        const val NIGHT_POLL_MS = 5000L
        /**
         * Кольцо продолжается за 0 и MAX на столько градусов — чтобы «200»
         * поместилось до торца. Больше нельзя: внешний скруглённый угол уйдёт
         * ниже экрана (внешний край на y 720 — при ≈116°/64°).
         */
        const val RING_PAD = 7f
        /** Радиус скругления углов торцов кольца, px@720 (у прибора температур — полукруг). */
        const val RING_CORNER = 16f
        /**
         * Центр и радиусы, px дисплея 1920×720. За счёт разрыва круг опущен:
         * низ колодца уходит за край экрана, концы кольца — выше y = 720.
         */
        const val CY = 392f
        /** «M1»: ширина размытия стыка карты и приборов. */
        const val MAP_FADE = 56f

        /**
         * «M1»: правый край карты, px дисплея шириной [w] — под левой частью спидометра.
         * Яндекс ставит центр карты (стрелку) в середину окна: 1450 → центр на 725
         * (пользователь 2026-12-11: «центр левее»; до того — центр спидометра, 1536).
         */
        const val MAP_RIGHT = 1450f

        @Suppress("UNUSED_PARAMETER")
        fun mapRight(w: Int, h: Int): Float = MAP_RIGHT * w / 1920f
        const val R_WELL = 384f
        const val R_RING_OUT = 366f
        const val R_RING_IN = 280f
        const val R_SCREEN = 248f
        const val NEEDLE_HALF_W = 4.5f
        /** Часы в разрыве шкалы и рамки экрана, базовая линия y; под ними одометр. */
        const val CLOCK_Y = 664f
        const val ODO_Y = 704f
        /** Разрыв рамки центрального экрана снизу, градусы (как у кольца шкалы). */
        const val SCREEN_GAP = 60f
        /** Нижний блок экрана: линия-разделитель, значения, подписи (от центра). */
        const val INFO_LINE = 94f
        const val INFO_VALUE = 142f
        const val INFO_LABEL = 170f
        /** Зазор от колодца до списка поездки слева, px. */
        const val TRIP_GAP = 40f
        private val GEARS = listOf("R", "N", "P", "1", "2", "3", "4", "5", "6", "7")
    }
}
