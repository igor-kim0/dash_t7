package com.dash.headunit.navi.cluster

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import com.dash.headunit.car.CarHub
import com.dash.headunit.car.ClusterPps
import com.dash.headunit.car.CoolantCalibration
import com.dash.headunit.widgets.gearIndex
import com.dash.headunit.widgets.gearManual
import com.dash.headunit.widgets.gearUnknownRaw
import java.util.Calendar
import java.util.Locale
import java.util.Random

/**
 * Тема приборки «S» (дисплей 1, 1920×720): «разобранная» приборка —
 * зелёная печатная плата со всеми внутренностями наружу.
 *
 *  - скорость — три больших семисегментных индикатора по центру, часы —
 *    четыре малых сверху, обороты — четыре малых снизу и линейка из 16
 *    светодиодов; передача — два индикатора справа от скорости;
 *  - двигатель, бак, запас, наружная температура, бортовая сеть,
 *    мгновенный и средний расход, поездка — малые индикаторы по плате;
 *  - лампы приборки (биты a00d, [ClusterPps.lampOn]) — светодиоды ровно
 *    в местах штатных ламп (слоты indicator.kzb, раскладка T2-navi —
 *    docs/research/cluster_lamps.md): штатная лампа, которую не спрятать,
 *    загорается поверх «своего» светодиода; подписи — «шелкографией»;
 *  - навигация — символьный ЖК-модуль справа;
 *  - между ними — россыпь SMD-деталей и шины дорожек (раскладка
 *    детерминированная — одинаковая при каждом запуске).
 *
 * Статичная часть (плата, дорожки, детали, корпуса, погашенные сегменты и
 * светодиоды, надписи) — в кэшированном битмапе; поверх каждый кадр —
 * горящие сегменты и светодиоды.
 *
 * Координаты — в пикселях приборки 1920×720 ([s] — масштаб по высоте,
 * [ox] — сдвиг, если окно другого размера).
 */
class SCluster(private val view: ClusterGuidanceView) {

    private val pcb = Color.rgb(0x0E, 0x3B, 0x25)
    private val pcbDark = Color.rgb(0x07, 0x22, 0x14)
    private val copper = Color.rgb(0x26, 0x74, 0x4A)
    private val copperHi = Color.rgb(0x34, 0x88, 0x58)
    private val gold = Color.rgb(0xC8, 0xA4, 0x4A)
    private val silver = Color.rgb(0xB8, 0xBC, 0xC0)
    private val silk = Color.rgb(0xE6, 0xEA, 0xE0)
    private val chip = Color.rgb(0x14, 0x15, 0x17)

    private val segRed = Color.rgb(0xFF, 0x2A, 0x1A)
    private val segAmber = Color.rgb(0xFF, 0xA0, 0x10)
    private val segGreen = Color.rgb(0x40, 0xFF, 0x60)
    private val segBlue = Color.rgb(0x40, 0xB0, 0xFF)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val lcdText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val path = Path()
    private val rect = RectF()

    private var bg: Bitmap? = null
    private var s = 1f
    private var ox = 0f

    /** Семисегментный модуль: [n] знакомест высотой [h], левый верх (x, y). */
    private class Seg(
        val x: Float, val y: Float, val n: Int, val h: Float,
        val color: Int, val label: String, val unit: String? = null,
    ) {
        val w get() = h * 0.56f
        val gap get() = h * 0.18f
        val pad get() = h * 0.16f
        val width get() = n * w + (n - 1) * gap + pad * 2
        val height get() = h + pad * 2
        /** Место модуля с выводами, подписью и единицей — для раскладки деталей. */
        fun keepOut() = RectF(x - 6f, y - 30f, x + width + (if (unit != null) 46f else 6f), y + height + 10f)
    }

    /**
     * Светодиод-лампа: биты a00d [idx] с цветами [colors] (горит первый
     * горящий), центр (x, y), надпись; [r] — радиус линзы.
     */
    private class Led(
        val idx: IntArray, val colors: IntArray, val x: Float, val y: Float,
        val label: String?, val r: Float = 11f,
    )

    private val speedSeg = Seg(712f, 150f, 3, 210f, segRed, "U1  SPEED")
    private val gearSeg = Seg(1236f, 252f, 2, 100f, segGreen, "U3  GEAR")
    private val clockSeg = Seg(866f, 26f, 4, 62f, segBlue, "U9  RTC")
    private val rpmSeg = Seg(866f, 535f, 4, 62f, segAmber, "U2  RPM")
    private val coolSeg = Seg(60f, 384f, 3, 60f, segRed, "U4  COOLANT", "°C")
    private val outSeg = Seg(290f, 384f, 3, 60f, segBlue, "U7  OUTSIDE", "°C")
    private val fuelSeg = Seg(60f, 502f, 2, 60f, segAmber, "U5  FUEL", "L")
    private val rangeSeg = Seg(230f, 502f, 4, 60f, segGreen, "U6  RANGE", "km")
    private val voltSeg = Seg(1430f, 392f, 3, 48f, segGreen, "U10 VBAT", "V")
    private val instSeg = Seg(1640f, 392f, 3, 48f, segAmber, "U11 FUEL/100", "L")
    private val tripSeg = Seg(1430f, 494f, 4, 48f, segBlue, "U12 TRIP", "km")
    private val avgSeg = Seg(1680f, 494f, 3, 48f, segAmber, "U13 AVG", "L")
    private val segs = listOf(speedSeg, gearSeg, clockSeg, rpmSeg, coolSeg, outSeg, fuelSeg, rangeSeg,
        voltSeg, instSeg, tripSeg, avgSeg)

    /** ЖК-модуль навигации. */
    private val lcd = RectF(1420f, 238f, 1880f, 350f)

    /** Линейка оборотов: 16 светодиодов по 500 об/мин. */
    private val barX = 640f
    private val barY = 470f
    private val barStep = 40f

    /** Микросхемы: x, y, w, h, надпись на корпусе, позиционное обозначение. */
    private val chips = listOf(
        Chip(560f, 566f, 130f, 84f, "STM32F4", "U15  MCU"),
        Chip(1232f, 520f, 110f, 58f, "TJA1042", "U14  CAN"),
        Chip(1100f, 128f, 84f, 56f, "W25Q64", "U16  FLASH"),
        Chip(560f, 440f, 56f, 40f, "LM1117", "U17  3V3"),
    )

    private class Chip(val x: Float, val y: Float, val w: Float, val h: Float, val name: String, val ref: String)

    private val leds: List<Led> = buildList {
        // Слоты 52×52 штатных ламп (левый верх) → центр светодиода.
        fun slot(x: Float, y: Float, label: String?, vararg lamps: Pair<Int, Int>) =
            add(Led(lamps.map { it.first }.toIntArray(), lamps.map { it.second }.toIntArray(),
                x + 26f, y + 26f, label))
        val r = Color.rgb(0xFF, 0x30, 0x20)
        val y = Color.rgb(0xFF, 0xB0, 0x10)
        val g = Color.rgb(0x30, 0xFF, 0x50)
        val b = Color.rgb(0x30, 0x90, 0xFF)
        val w = Color.rgb(0xF0, 0xF4, 0xFF)
        // Верхний ряд слева.
        slot(160f, 28f, "AWD", 135 to y, 136 to r)
        slot(218f, 28f, "LDW", 40 to g, 41 to y)
        slot(276f, 28f, "LKA", 43 to g, 44 to y)
        slot(334f, 28f, "BSD", 38 to g, 39 to y)
        slot(392f, 28f, "TJA", 59 to g, 60 to y)
        slot(450f, 28f, "FCW", 56 to r, 57 to y, 55 to y)
        slot(526f, 28f, "TURN L", 0 to g)
        slot(105f, 112f, "FATIGUE", 64 to y)
        slot(158f, 112f, "HDC", 34 to g, 35 to y)
        slot(218f, 112f, "ABS", 23 to y)
        slot(278f, 112f, "BRAKE", 22 to r)
        slot(334f, 112f, "ESP", 24 to y, 25 to y)
        slot(392f, 112f, "TPMS", 27 to y)
        slot(103f, 170f, "ESCL", 70 to r, 71 to y, 72 to w)
        slot(161f, 170f, "EPS", 29 to y)
        slot(184f, 241f, "ACC", 52 to g, 53 to g, 54 to y, 73 to y, 50 to w, 51 to w)
        // Верхний ряд справа.
        slot(1342f, 28f, "TURN R", 1 to g)
        slot(1418f, 28f, "POS", 2 to g)
        slot(1476f, 28f, "FOG R", 7 to y)
        slot(1534f, 28f, "FOG F", 84 to g)
        slot(1592f, 28f, "HI BEAM", 3 to b)
        slot(1650f, 28f, "HMA", 6 to y, 5 to w, 4 to w)
        slot(1708f, 28f, "DRL", 8 to g)
        slot(1418f, 108f, "LO BEAM", 123 to r)
        slot(1476f, 108f, "GPF", 103 to y, 95 to g)
        slot(1534f, 108f, "CHECK", 17 to y)
        slot(1592f, 108f, "EPC", 16 to y)
        slot(1650f, 106f, "CHARGE", 21 to r)
        slot(1708f, 106f, "S/S", 37 to y, 36 to g)
        slot(1342f, 170f, "WARN", 66 to y)
        slot(1418f, 170f, "GBOX", 104 to r, 105 to r, 28 to y, 106 to y)
        slot(1476f, 170f, "OIL P", 32 to r)
        slot(1534f, 170f, "OIL", 139 to y)
        // Низ.
        slot(332f, 658f, "EPB", 18 to r)
        slot(390f, 658f, "AVH", 20 to g, 138 to y, 137 to w)
        slot(448f, 658f, "EPB F", 19 to y)
        slot(845f, 655f, "WASH", 128 to y)
        slot(1190f, 658f, "SERVICE", 65 to y)
        slot(1420f, 658f, "AIRBAG", 26 to r)
        // Топливо / ОЖ — слоты из cluster.kzb, низкая уверенность.
        slot(188f, 605f, "TEMP", 30 to r, 31 to b)
        slot(1682f, 605f, "FUEL", 33 to y)
        // Ремни: слоты по 31 px — светодиоды мельче, подпись одна на группу.
        for ((x, lamps) in listOf(
            1004f to arrayOf(9 to r), 1035f to arrayOf(9 to r),
            1075f to arrayOf(10 to r, 11 to g), 1106f to arrayOf(12 to r, 13 to g), 1136f to arrayOf(14 to r, 15 to g),
            1575f to arrayOf(140 to r, 141 to g), 1605f to arrayOf(143 to r, 144 to g),
        )) add(Led(lamps.map { it.first }.toIntArray(), lamps.map { it.second }.toIntArray(), x + 26f, 680f, null, 8f))
        // Режим движения: слот 143×25 (картинка режима по центру) — шесть мелких.
        for ((i, p) in listOf(61 to g, 82 to b, 62 to r, 132 to w, 133 to y, 134 to y).withIndex()) {
            add(Led(intArrayOf(p.first), intArrayOf(p.second), 1392f + i * 24f, 584f, null, 7f))
        }
    }

    // ── Кадр ──────────────────────────────────────────────────────────

    fun draw(canvas: Canvas, g: Guidance, speed: Float?, rpm: Float?, sweepSpeed: Int?) {
        s = view.height / 720f
        ox = (view.width - 1920f * s) / 2f
        canvas.drawBitmap(ensureBg() ?: return, 0f, 0f, bmpPaint)
        canvas.save()
        canvas.translate(ox, 0f)
        canvas.scale(s, s)

        val d = CarHub.data
        val shownSpeed = sweepSpeed ?: speed?.let { Math.round(it) }
        segValue(canvas, speedSeg, shownSpeed?.coerceIn(0, 999)?.toString() ?: "---")

        val now = Calendar.getInstance()
        segValue(canvas, clockSeg, String.format(Locale.ROOT, "%2d%02d",
            now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE)))
        if (now.get(Calendar.SECOND) % 2 == 0) drawColon(canvas, clockSeg, segBlue)

        segValue(canvas, rpmSeg, rpm?.let { Math.round(it).coerceIn(0, 9999).toString() } ?: "----")
        drawRpmBar(canvas, rpm)

        segValue(canvas, gearSeg, gearText(d?.gearRaw))

        val eng = d?.engineTempC ?: ClusterPps.needle()?.let { CoolantCalibration.estimate(it) }
        segValue(canvas, coolSeg, eng?.let { Math.round(it).coerceIn(-99, 999).toString() } ?: "---")
        segValue(canvas, fuelSeg, d?.fuelLiters?.let { Math.round(it).coerceIn(0, 99).toString() } ?: "--")
        val trip = ClusterPps.trip()
        segValue(canvas, rangeSeg, (trip?.rangeKm ?: d?.rangeKm)?.coerceIn(0, 9999)?.toString() ?: "----")
        val out = ClusterPps.outsideTempC() ?: d?.outsideTempC
        segValue(canvas, outSeg, out?.let { Math.round(it).coerceIn(-99, 999).toString() } ?: "---")
        segValue(canvas, voltSeg, d?.voltageV?.let { fixed1(it, 99.9f) } ?: "--.-")
        segValue(canvas, instSeg, ClusterPps.instFuelL100()?.let { fixed1(it, 99.9f) } ?: "--.-")
        segValue(canvas, tripSeg, trip?.tripKm?.let { fixed1(it, 999.9f) } ?: "---.-")
        segValue(canvas, avgSeg, trip?.avgFuelL100?.let { fixed1(it, 99.9f) } ?: "--.-")

        for (l in leds) {
            val i = l.idx.indexOfFirst { ClusterPps.lampOn(it) == true }
            if (i >= 0) ledOn(canvas, l.x, l.y, l.r, l.colors[i])
        }
        // «Сердцебиение» MCU — мигает раз в секунду, как на живой плате.
        if (now.get(Calendar.SECOND) % 2 == 1) ledOn(canvas, HB_X, HB_Y, 5f, segGreen)

        drawLcd(canvas, g, speed)
        canvas.restore()
    }

    private fun fixed1(v: Float, max: Float) = String.format(Locale.ROOT, "%.1f", v.coerceIn(0f, max))

    /** Передача: P / r / n, в D — «d» и номер, в M — только номер (буквы M в 7 сегментах нет). */
    private fun gearText(raw: Int?): String {
        val gi = gearIndex(raw)
        if (gi < 0) return gearUnknownRaw(raw)?.let { (it % 100).toString().padStart(2) } ?: "--"
        return when (gi) {
            0 -> "r "
            1 -> "n "
            2 -> "P "
            else -> (if (gearManual(raw)) " " else "d") + GEARS[gi]
        }
    }

    // ── Статичный слой ────────────────────────────────────────────────

    private fun ensureBg(): Bitmap? {
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return null
        bg?.let { if (it.width == w && it.height == h) return it }
        bg?.recycle()
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.BLACK)
        c.translate(ox, 0f)
        c.scale(s, s)
        drawBoard(c)
        bg = b
        return b
    }

    private fun drawBoard(c: Canvas) {
        // Плата со скруглёнными углами и лёгким градиентом.
        rect.set(8f, 6f, 1912f, 714f)
        fill.shader = RadialGradient(960f, 360f, 1100f, pcb, pcbDark, Shader.TileMode.CLAMP)
        c.drawRoundRect(rect, 26f, 26f, fill)
        fill.shader = null
        stroke.color = Color.rgb(0x2E, 0x6E, 0x48)
        stroke.strokeWidth = 2f
        c.drawRoundRect(rect, 26f, 26f, stroke)

        drawPour(c)
        drawTraces(c)

        // Крепёжные отверстия и реперные знаки.
        for ((x, y) in listOf(36f to 34f, 1884f to 34f, 36f to 686f, 1884f to 686f)) {
            fill.color = gold
            c.drawCircle(x, y, 15f, fill)
            fill.color = Color.BLACK
            c.drawCircle(x, y, 8f, fill)
        }
        for ((x, y) in listOf(70f to 330f, 1880f to 590f, 640f to 120f)) {
            fill.color = pcbDark
            c.drawCircle(x, y, 9f, fill)
            fill.color = Color.rgb(0xD0, 0xD4, 0xD8)
            c.drawCircle(x, y, 4f, fill)
        }

        drawParts(c)
        for (ch in chips) drawChip(c, ch)

        for (seg in segs) segModule(c, seg)

        // Линейка оборотов.
        silkText(c, "D1..D16  RPM x1000", barX - 6f, barY - 22f, 13f)
        silkRect(c, barX - 8f, barY - 14f, barX + BAR_LEDS * barStep - 4f, barY + 14f)
        for (i in 0 until BAR_LEDS) {
            val x = barX + i * barStep
            smdLed(c, x, barY, barColor(i))
            if (i % 2 == 0) silkText(c, (i / 2).toString(), x + 6f, barY + 32f, 13f)
        }
        silkText(c, "8", barX + BAR_LEDS * barStep - 4f, barY + 32f, 13f)

        // Лампы: светодиод, контур слота, подпись.
        for (l in leds) {
            ledOff(c, l.x, l.y, l.r, l.colors[0])
            l.label?.let { silkCentered(c, it, l.x, l.y + l.r + 14f, 11f) }
        }
        silkText(c, "SEAT BELTS", 1060f, 650f, 11f)
        silkText(c, "BELTS F", 1600f, 650f, 11f)
        silkText(c, "DRIVE MODE", 1392f, 610f, 11f)
        silkCentered(c, "LIMIT", 131f, 270f, 12f)
        silkRect(c, 105f, 243f, 169f, 307f)

        // Разъём, кварц, «сердцебиение».
        drawConnector(c, 1080f, 40f, 12, "J1  CAN / 12V / GND")
        drawCrystal(c, 760f, 680f)
        ledOff(c, HB_X, HB_Y, 5f, segGreen)
        silkText(c, "HB", HB_X + 9f, HB_Y + 4f, 10f)

        // Шелкография.
        silkText(c, "T7-DASH", 540f, 198f, 30f)
        silkText(c, "CLUSTER", 540f, 226f, 18f)
        silkText(c, "REV S", 540f, 250f, 18f)
        silkText(c, "4L 1.6mm FR-4", 540f, 278f, 11f)
        silkText(c, "ENIG  2026-12", 540f, 294f, 11f)
        silkText(c, "LCD1  NAVI 16x2", 1640f, lcd.top - 10f, 13f)

        // ЖК-модуль: рамка, подложка и гребёнка выводов.
        rect.set(lcd.left - 12f, lcd.top, lcd.right + 12f, lcd.bottom + 12f)
        fill.color = Color.rgb(0x22, 0x24, 0x22)
        c.drawRoundRect(rect, 6f, 6f, fill)
        fill.color = Color.rgb(0x3A, 0x5A, 0x10)
        c.drawRect(lcd.left, lcd.top + 10f, lcd.right, lcd.bottom, fill)
        for (i in 0 until 16) {
            fill.color = gold
            c.drawCircle(lcd.left + 10f + i * 28f, lcd.bottom + 6f, 3f, fill)
        }
    }

    /** Земляной полигон: штриховка меди в свободных местах (под маской — чуть светлее). */
    private fun drawPour(c: Canvas) {
        stroke.color = Color.argb(0x22, 0x40, 0xA0, 0x60)
        stroke.strokeWidth = 1.2f
        for (z in POUR) {
            c.save()
            c.clipRect(z)
            var x = z.left - z.height()
            while (x < z.right) {
                c.drawLine(x, z.bottom, x + z.height(), z.top, stroke)
                x += 9f
            }
            c.restore()
            stroke.color = Color.argb(0x40, 0x40, 0xA0, 0x60)
            c.drawRect(z, stroke)
            stroke.color = Color.argb(0x22, 0x40, 0xA0, 0x60)
        }
    }

    // ── Дорожки ───────────────────────────────────────────────────────

    /**
     * Шины: [n] параллельных дорожек с шагом [p]: от (x0, y0) по вертикали
     * до уровня y1, по горизонтали до x2, по вертикали до y2; углы — 45°.
     * Порядок дорожек подобран так, чтобы они не пересекались.
     */
    private fun bus(c: Canvas, n: Int, x0: Float, y0: Float, y1: Float, x2: Float, y2: Float, p: Float = 9f, w: Float = 3f) {
        val sx = Math.signum(x2 - x0).let { if (it == 0f) 1f else it }
        val sy = Math.signum(y1 - y0).let { if (it == 0f) 1f else it }
        val sy2 = Math.signum(y2 - y1).let { if (it == 0f) sy else it }
        stroke.color = copper
        stroke.strokeWidth = w
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.strokeJoin = Paint.Join.ROUND
        for (k in 0 until n) {
            val xs = x0 + k * p * sx
            val yl = y1 - k * p * sy
            val xe = x2 + k * p * sx * (if (sy2 == sy) 1f else -1f)
            chamfered(c, floatArrayOf(xs, y0, xs, yl, xe, yl, xe, y2))
            pad(c, xs, y0, w + 2.2f)
            pad(c, xe, y2, w + 2.2f)
        }
    }

    /** Ломаная с углами, срезанными под 45°. */
    private fun chamfered(c: Canvas, p: FloatArray) {
        path.reset()
        path.moveTo(p[0], p[1])
        var i = 2
        while (i < p.size - 2) {
            val px = p[i - 2]; val py = p[i - 1]
            val x = p[i]; val y = p[i + 1]
            val nx = p[i + 2]; val ny = p[i + 3]
            val l1 = Math.hypot((x - px).toDouble(), (y - py).toDouble()).toFloat()
            val l2 = Math.hypot((nx - x).toDouble(), (ny - y).toDouble()).toFloat()
            val r = minOf(16f, l1 / 2f, l2 / 2f)
            if (l1 > 0f && l2 > 0f) {
                path.lineTo(x - (x - px) / l1 * r, y - (y - py) / l1 * r)
                path.lineTo(x + (nx - x) / l2 * r, y + (ny - y) / l2 * r)
            }
            i += 2
        }
        path.lineTo(p[p.size - 2], p[p.size - 1])
        c.drawPath(path, stroke)
    }

    private fun pad(c: Canvas, x: Float, y: Float, r: Float) {
        fill.color = copperHi
        c.drawCircle(x, y, r, fill)
    }

    private fun via(c: Canvas, x: Float, y: Float) {
        fill.color = gold
        c.drawCircle(x, y, 4.5f, fill)
        fill.color = pcbDark
        c.drawCircle(x, y, 2f, fill)
    }

    private fun drawTraces(c: Canvas) {
        // MCU (560..690, 566..650) — центр шин.
        bus(c, 8, 866f, 625f, 690f, 700f, 640f, p = 8f)           // RPM → MCU
        bus(c, 6, 760f, 427f, 520f, 640f, 566f, p = 9f)           // скорость → MCU
        bus(c, 6, 880f, 115f, 136f, 760f, 150f, p = 8f)           // часы → скорость
        bus(c, 5, 1200f, 427f, 455f, 1236f, 384f, p = 9f)         // скорость → передача
        bus(c, 4, 240f, 470f, 488f, 290f, 470f, p = 8f)           // двигатель ↔ наружная
        bus(c, 5, 170f, 590f, 620f, 560f, 600f, p = 8f)           // бак → MCU
        bus(c, 5, 400f, 590f, 610f, 560f, 625f, p = 7f)           // запас → MCU
        bus(c, 4, 440f, 470f, 492f, 560f, 450f, p = 8f)           // наружная → стабилизатор
        bus(c, 4, 1290f, 520f, 500f, 1250f, 395f, p = 8f)         // CAN → передача
        bus(c, 6, 1342f, 560f, 620f, 1430f, 572f, p = 8f)         // CAN → поездка
        bus(c, 6, 1580f, 470f, 482f, 1640f, 470f, p = 7f)         // вольтметр ↔ расход
        bus(c, 5, 1580f, 560f, 560f, 1680f, 560f, p = 8f)         // поездка ↔ средний
        bus(c, 8, 1430f, 372f, 388f, 1330f, 252f, p = 8f)         // ЖК → передача
        bus(c, 6, 1184f, 150f, 200f, 1236f, 252f, p = 8f)         // флеш → передача
        bus(c, 5, 1100f, 160f, 140f, 1060f, 108f, p = 8f)         // флеш → часы
        bus(c, 6, 1100f, 70f, 90f, 1210f, 128f, p = 9f)           // разъём → флеш
        bus(c, 4, 690f, 650f, 690f, 820f, 700f, p = 8f)           // MCU → низ
        bus(c, 3, 60f, 384f, 350f, 30f, 240f, p = 8f)             // двигатель → край
        bus(c, 3, 1800f, 380f, 392f, 1890f, 470f, p = 8f)         // ЖК → край
        bus(c, 4, 1793f, 525f, 540f, 1880f, 640f, p = 8f)         // средний → край
        // Толстые дорожки питания.
        bus(c, 1, 1250f, 54f, 54f, 1330f, 54f, w = 7f)
        bus(c, 2, 1330f, 54f, 120f, 1300f, 230f, p = 14f, w = 6f)
        bus(c, 1, 616f, 460f, 520f, 700f, 520f, w = 6f)
        bus(c, 2, 1880f, 120f, 230f, 1895f, 380f, p = 12f, w = 6f)
        for ((x, y) in VIAS) via(c, x, y)
    }

    // ── Россыпь деталей ───────────────────────────────────────────────

    /**
     * SMD-резисторы и конденсаторы, транзисторы, диоды, микросхемы SOIC,
     * электролиты, дроссели, контрольные точки — в свободных местах.
     * Генератор с фиксированным зерном: раскладка всегда одна и та же.
     */
    private fun drawParts(c: Canvas) {
        val busy = ArrayList<RectF>()
        for (seg in segs) busy.add(seg.keepOut())
        for (l in leds) busy.add(RectF(l.x - 26f, l.y - 26f, l.x + 26f, l.y + 40f))
        for (ch in chips) busy.add(RectF(ch.x - 12f, ch.y - 28f, ch.x + ch.w + 12f, ch.y + ch.h + 12f))
        busy.add(RectF(lcd.left - 14f, lcd.top - 26f, lcd.right + 14f, lcd.bottom + 18f))
        busy.add(RectF(barX - 14f, barY - 40f, barX + BAR_LEDS * barStep + 6f, barY + 38f))
        busy.add(RectF(1070f, 20f, 1340f, 86f))            // разъём
        busy.add(RectF(530f, 166f, 712f, 300f))            // шелкография
        busy.add(RectF(100f, 238f, 360f, 345f))            // слоты ACC/ограничения
        busy.add(RectF(1380f, 560f, 1530f, 614f))          // слот режима
        busy.add(RectF(990f, 640f, 1200f, 714f))           // ремни
        busy.add(RectF(1560f, 640f, 1670f, 714f))
        busy.add(RectF(720f, 660f, 800f, 700f))            // кварц
        busy.add(RectF(HB_X - 12f, HB_Y - 12f, HB_X + 30f, HB_Y + 12f))
        for ((x, y) in listOf(36f to 34f, 1884f to 34f, 36f to 686f, 1884f to 686f)) busy.add(RectF(x - 20f, y - 20f, x + 20f, y + 20f))
        val board = RectF(22f, 18f, 1898f, 702f)

        val rnd = Random(20261204L)
        var refR = 1; var refC = 1; var refQ = 1; var refD = 20; var refL = 1; var refTp = 1; var refU = 20
        repeat(2600) {
            val kind = rnd.nextInt(100)
            val vert = rnd.nextBoolean()
            val (w0, h0) = when {
                kind < 40 -> 16f to 8f      // 0603 R/C
                kind < 55 -> 22f to 11f     // 1206
                kind < 65 -> 14f to 12f     // SOT-23
                kind < 72 -> 16f to 9f      // SOD-123
                kind < 78 -> 30f to 24f     // SOIC-8
                kind < 84 -> 30f to 30f     // электролит
                kind < 89 -> 24f to 24f     // дроссель
                kind < 95 -> 10f to 10f     // контрольная точка
                else -> 20f to 20f          // QFN
            }
            val w = if (vert) h0 else w0
            val h = if (vert) w0 else h0
            val x = board.left + rnd.nextFloat() * (board.width() - w)
            val y = board.top + rnd.nextFloat() * (board.height() - h)
            val r = RectF(x - 4f, y - 4f, x + w + 4f, y + h + 4f)
            if (busy.any { RectF.intersects(it, r) }) return@repeat
            busy.add(r)
            val cx = x + w / 2; val cy = y + h / 2
            val ref = when {
                kind < 40 -> if (rnd.nextBoolean()) "R${refR++}" else "C${refC++}"
                kind < 55 -> if (rnd.nextInt(3) == 0) "R${refR++}" else "C${refC++}"
                kind < 65 -> "Q${refQ++}"
                kind < 72 -> "D${refD++}"
                kind < 78 -> "U${refU++}"
                kind < 84 -> "C${refC++}"
                kind < 89 -> "L${refL++}"
                kind < 95 -> "TP${refTp++}"
                else -> "U${refU++}"
            }
            when {
                kind < 55 -> passive(c, cx, cy, w0, h0, vert, ref.startsWith("R"))
                kind < 65 -> sot23(c, cx, cy, vert)
                kind < 72 -> diode(c, cx, cy, vert)
                kind < 78 -> soic(c, cx, cy, vert)
                kind < 84 -> electrolytic(c, cx, cy)
                kind < 89 -> inductor(c, cx, cy)
                kind < 95 -> testPoint(c, cx, cy)
                else -> qfn(c, cx, cy)
            }
            // Позиционное обозначение рядом — если есть место.
            text.textSize = 9f
            val tw = text.measureText(ref)
            val tr = RectF(x + w + 3f, cy - 5f, x + w + 5f + tw, cy + 5f)
            if (busy.none { RectF.intersects(it, tr) } && board.contains(tr)) {
                busy.add(tr)
                silkText(c, ref, tr.left, cy + 3.5f, 9f)
            }
        }
    }

    private fun passive(c: Canvas, cx: Float, cy: Float, l: Float, t: Float, vert: Boolean, resistor: Boolean) {
        val hl = l / 2; val ht = t / 2
        val e = l * 0.22f
        /** Полоса вдоль длины корпуса от [a] до [b]. */
        fun band(a: Float, b: Float, color: Int) {
            fill.color = color
            if (vert) c.drawRect(cx - ht, cy - hl + a, cx + ht, cy - hl + b, fill)
            else c.drawRect(cx - hl + a, cy - ht, cx - hl + b, cy + ht, fill)
        }
        band(0f, e, silver)
        band(l - e, l, silver)
        band(e, l - e, if (resistor) Color.rgb(0x16, 0x16, 0x18) else Color.rgb(0x9C, 0x7A, 0x52))
    }

    private fun sot23(c: Canvas, cx: Float, cy: Float, vert: Boolean) {
        fill.color = silver
        if (!vert) {
            c.drawRect(cx - 5f, cy - 7f, cx - 3f, cy - 4f, fill)
            c.drawRect(cx + 3f, cy - 7f, cx + 5f, cy - 4f, fill)
            c.drawRect(cx - 1f, cy + 4f, cx + 1f, cy + 7f, fill)
        } else {
            c.drawRect(cx - 7f, cy - 5f, cx - 4f, cy - 3f, fill)
            c.drawRect(cx - 7f, cy + 3f, cx - 4f, cy + 5f, fill)
            c.drawRect(cx + 4f, cy - 1f, cx + 7f, cy + 1f, fill)
        }
        fill.color = chip
        c.drawRect(cx - 6f, cy - 4f, cx + 6f, cy + 4f, fill)
    }

    private fun diode(c: Canvas, cx: Float, cy: Float, vert: Boolean) {
        fill.color = silver
        if (!vert) {
            c.drawRect(cx - 8f, cy - 2f, cx + 8f, cy + 2f, fill)
            fill.color = chip
            c.drawRect(cx - 5f, cy - 4f, cx + 5f, cy + 4f, fill)
            fill.color = Color.rgb(0xC8, 0xC8, 0xC8)
            c.drawRect(cx + 2f, cy - 4f, cx + 3.5f, cy + 4f, fill)
        } else {
            c.drawRect(cx - 2f, cy - 8f, cx + 2f, cy + 8f, fill)
            fill.color = chip
            c.drawRect(cx - 4f, cy - 5f, cx + 4f, cy + 5f, fill)
            fill.color = Color.rgb(0xC8, 0xC8, 0xC8)
            c.drawRect(cx - 4f, cy + 2f, cx + 4f, cy + 3.5f, fill)
        }
    }

    private fun soic(c: Canvas, cx: Float, cy: Float, vert: Boolean) {
        fill.color = silver
        for (i in 0 until 4) {
            val o = -9f + i * 6f
            if (!vert) {
                c.drawRect(cx + o - 1.2f, cy - 12f, cx + o + 1.2f, cy - 8f, fill)
                c.drawRect(cx + o - 1.2f, cy + 8f, cx + o + 1.2f, cy + 12f, fill)
            } else {
                c.drawRect(cx - 12f, cy + o - 1.2f, cx - 8f, cy + o + 1.2f, fill)
                c.drawRect(cx + 8f, cy + o - 1.2f, cx + 12f, cy + o + 1.2f, fill)
            }
        }
        fill.color = chip
        if (!vert) c.drawRect(cx - 13f, cy - 8f, cx + 13f, cy + 8f, fill)
        else c.drawRect(cx - 8f, cy - 13f, cx + 8f, cy + 13f, fill)
        fill.color = Color.rgb(0x30, 0x32, 0x36)
        c.drawCircle(if (!vert) cx - 9f else cx - 4f, if (!vert) cy + 4f else cy - 9f, 1.8f, fill)
    }

    private fun electrolytic(c: Canvas, cx: Float, cy: Float) {
        fill.color = Color.rgb(0x2A, 0x2C, 0x30)
        c.drawRect(cx - 15f, cy - 15f, cx + 15f, cy + 15f, fill)
        fill.color = Color.rgb(0xA8, 0xAC, 0xB2)
        c.drawCircle(cx, cy, 13f, fill)
        fill.color = Color.rgb(0x20, 0x30, 0x60)
        rect.set(cx - 13f, cy - 13f, cx + 13f, cy + 13f)
        c.drawArc(rect, 200f, 140f, true, fill)
        stroke.color = Color.rgb(0x80, 0x84, 0x8A)
        stroke.strokeWidth = 1.2f
        c.drawLine(cx - 6f, cy, cx + 6f, cy, stroke)
        c.drawLine(cx, cy - 6f, cx, cy + 6f, stroke)
    }

    private fun inductor(c: Canvas, cx: Float, cy: Float) {
        fill.color = Color.rgb(0x3A, 0x3C, 0x40)
        rect.set(cx - 12f, cy - 12f, cx + 12f, cy + 12f)
        c.drawRoundRect(rect, 3f, 3f, fill)
        text.color = Color.rgb(0xB0, 0xB4, 0xB8)
        text.textSize = 9f
        text.textAlign = Paint.Align.CENTER
        c.drawText("4R7", cx, cy + 3f, text)
        text.textAlign = Paint.Align.LEFT
    }

    private fun testPoint(c: Canvas, cx: Float, cy: Float) {
        fill.color = gold
        c.drawCircle(cx, cy, 4.5f, fill)
        stroke.color = silk
        stroke.strokeWidth = 1f
        c.drawCircle(cx, cy, 6.5f, stroke)
    }

    private fun qfn(c: Canvas, cx: Float, cy: Float) {
        fill.color = silver
        for (i in 0 until 4) {
            val o = -6f + i * 4f
            c.drawRect(cx + o - 1f, cy - 10f, cx + o + 1f, cy - 8f, fill)
            c.drawRect(cx + o - 1f, cy + 8f, cx + o + 1f, cy + 10f, fill)
            c.drawRect(cx - 10f, cy + o - 1f, cx - 8f, cy + o + 1f, fill)
            c.drawRect(cx + 8f, cy + o - 1f, cx + 10f, cy + o + 1f, fill)
        }
        fill.color = chip
        c.drawRect(cx - 8f, cy - 8f, cx + 8f, cy + 8f, fill)
        fill.color = Color.rgb(0x30, 0x32, 0x36)
        c.drawCircle(cx - 5f, cy - 5f, 1.5f, fill)
    }

    // ── Индикаторы ────────────────────────────────────────────────────

    private fun segModule(c: Canvas, seg: Seg) {
        // Контур посадочного места шелкографией.
        silkRect(c, seg.x - 5f, seg.y - 11f, seg.x + seg.width + 5f, seg.y + seg.height + 11f)
        rect.set(seg.x, seg.y, seg.x + seg.width, seg.y + seg.height)
        fill.color = chip
        c.drawRoundRect(rect, 6f, 6f, fill)
        stroke.color = Color.rgb(0x30, 0x32, 0x36)
        stroke.strokeWidth = 2f
        c.drawRoundRect(rect, 6f, 6f, stroke)
        // Выводы снизу и сверху.
        val pins = seg.n * 3 + 2
        fill.color = silver
        for (i in 0 until pins) {
            val px = seg.x + 10f + i * (seg.width - 20f) / (pins - 1)
            c.drawRect(px - 2.5f, seg.y - 7f, px + 2.5f, seg.y, fill)
            c.drawRect(px - 2.5f, seg.y + seg.height, px + 2.5f, seg.y + seg.height + 7f, fill)
        }
        // Погашенные сегменты.
        val off = Color.argb(0x26, Color.red(seg.color), Color.green(seg.color), Color.blue(seg.color))
        for (i in 0 until seg.n) {
            digit(c, digitX(seg, i), seg.y + seg.pad, seg.h, 0x7F, true, off)
        }
        // Надпись и единица.
        silkText(c, seg.label, seg.x, seg.y - 15f, if (seg.h > 150f) 16f else 13f)
        seg.unit?.let { silkText(c, it, seg.x + seg.width + 10f, seg.y + seg.height - 4f, 15f) }
        if (seg === speedSeg) {
            text.color = Color.rgb(0x6A, 0x6E, 0x74)
            text.textSize = 18f
            text.textAlign = Paint.Align.RIGHT
            c.drawText("km/h", seg.x + seg.width - 10f, seg.y + seg.height - 8f, text)
            text.textAlign = Paint.Align.LEFT
        }
    }

    private fun digitX(seg: Seg, i: Int) = seg.x + seg.pad + i * (seg.w + seg.gap)

    /** Строка значения справа налево по знакоместам; точка — в предыдущий знак. */
    private fun segValue(c: Canvas, seg: Seg, value: String) {
        val chars = ArrayList<Pair<Char, Boolean>>()
        for (ch in value) {
            if (ch == '.' && chars.isNotEmpty()) chars[chars.size - 1] = chars.last().first to true
            else chars.add(ch to false)
        }
        val start = seg.n - chars.size
        for ((k, p) in chars.withIndex()) {
            val i = start + k
            if (i < 0) continue
            val mask = SEG_MAP[p.first] ?: 0
            if (mask == 0 && !p.second) continue
            digit(c, digitX(seg, i), seg.y + seg.pad, seg.h, mask, p.second, seg.color, lit = true)
        }
    }

    private fun drawColon(c: Canvas, seg: Seg, color: Int) {
        val x = digitX(seg, 2) - seg.gap / 2f
        val r = seg.h * 0.05f
        fill.color = color
        c.drawCircle(x, seg.y + seg.pad + seg.h * 0.32f, r, fill)
        c.drawCircle(x, seg.y + seg.pad + seg.h * 0.68f, r, fill)
    }

    /**
     * Один знак: сегменты a..g ([mask], бит 0 — a) и точка; наклон.
     * [lit] — горящий: с ореолом.
     */
    private fun digit(c: Canvas, x: Float, y: Float, h: Float, mask: Int, dp: Boolean, color: Int, lit: Boolean = false) {
        val w = h * 0.56f
        val t = h * 0.11f
        val skew = h * 0.07f
        val hh = h / 2f
        fun sx(px: Float, py: Float) = x + px + skew * (1f - py / h)
        fun horiz(yy: Float) {
            path.reset()
            val l = t * 0.6f
            val r = w - t * 0.6f
            path.moveTo(sx(l, yy), y + yy)
            path.lineTo(sx(l + t / 2, yy - t / 2), y + yy - t / 2)
            path.lineTo(sx(r - t / 2, yy - t / 2), y + yy - t / 2)
            path.lineTo(sx(r, yy), y + yy)
            path.lineTo(sx(r - t / 2, yy + t / 2), y + yy + t / 2)
            path.lineTo(sx(l + t / 2, yy + t / 2), y + yy + t / 2)
            path.close()
        }
        fun vert(xx: Float, y0: Float, y1: Float) {
            path.reset()
            val a = y0 + t * 0.6f
            val b = y1 - t * 0.6f
            path.moveTo(sx(xx, a), y + a)
            path.lineTo(sx(xx + t / 2, a + t / 2), y + a + t / 2)
            path.lineTo(sx(xx + t / 2, b - t / 2), y + b - t / 2)
            path.lineTo(sx(xx, b), y + b)
            path.lineTo(sx(xx - t / 2, b - t / 2), y + b - t / 2)
            path.lineTo(sx(xx - t / 2, a + t / 2), y + a + t / 2)
            path.close()
        }
        val l = t / 2
        val r = w - t / 2
        fun seg(bit: Int, make: () -> Unit) {
            if (mask and (1 shl bit) == 0) return
            make()
            if (lit) {
                glow.color = color
                glow.alpha = 0x70
                glow.maskFilter = BLUR
                c.drawPath(path, glow)
                glow.maskFilter = null
            }
            fill.color = color
            c.drawPath(path, fill)
        }
        seg(0) { horiz(t / 2) }
        seg(1) { vert(r, 0f, hh) }
        seg(2) { vert(r, hh, h) }
        seg(3) { horiz(h - t / 2) }
        seg(4) { vert(l, hh, h) }
        seg(5) { vert(l, 0f, hh) }
        seg(6) { horiz(hh) }
        if (dp) {
            fill.color = color
            c.drawCircle(sx(w + t * 0.9f, h - t / 2), y + h - t / 2, t * 0.55f, fill)
        }
    }

    // ── Светодиоды ────────────────────────────────────────────────────

    /** Погашенный светодиод: тёмная цветная линза с бликом, выводы. */
    private fun ledOff(c: Canvas, x: Float, y: Float, r: Float, color: Int) {
        fill.color = silver
        c.drawRect(x - r * 0.65f, y + r * 0.7f, x - r * 0.35f, y + r * 1.45f, fill)
        c.drawRect(x + r * 0.35f, y + r * 0.7f, x + r * 0.65f, y + r * 1.45f, fill)
        fill.color = Color.rgb(Color.red(color) / 5, Color.green(color) / 5, Color.blue(color) / 5)
        c.drawCircle(x, y, r, fill)
        stroke.color = Color.argb(0x70, Color.red(color), Color.green(color), Color.blue(color))
        stroke.strokeWidth = 1.5f
        c.drawCircle(x, y, r, stroke)
        fill.color = Color.argb(0x40, 255, 255, 255)
        c.drawCircle(x - r * 0.32f, y - r * 0.32f, r * 0.27f, fill)
    }

    private fun ledOn(c: Canvas, x: Float, y: Float, r: Float, color: Int) {
        val gr = r * 3.1f
        glow.maskFilter = null
        glow.shader = RadialGradient(x, y, gr,
            intArrayOf(Color.argb(0xA0, Color.red(color), Color.green(color), Color.blue(color)), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP)
        c.drawCircle(x, y, gr, glow)
        glow.shader = null
        fill.color = color
        c.drawCircle(x, y, r, fill)
        fill.color = Color.argb(0xC0, 255, 255, 255)
        c.drawCircle(x, y, r * 0.45f, fill)
    }

    /** Плоский SMD-светодиод линейки оборотов. */
    private fun smdLed(c: Canvas, x: Float, y: Float, color: Int) {
        fill.color = Color.rgb(0xC0, 0xC4, 0xC8)
        c.drawRect(x - 2f, y - 8f, x + 3f, y + 8f, fill)
        c.drawRect(x + 25f, y - 8f, x + 30f, y + 8f, fill)
        fill.color = Color.rgb(Color.red(color) / 5, Color.green(color) / 5, Color.blue(color) / 5)
        c.drawRect(x + 3f, y - 9f, x + 25f, y + 9f, fill)
    }

    private fun barColor(i: Int) = when {
        i >= 13 -> Color.rgb(0xFF, 0x30, 0x20)
        i >= 10 -> Color.rgb(0xFF, 0xB0, 0x10)
        else -> Color.rgb(0x30, 0xFF, 0x50)
    }

    private fun drawRpmBar(c: Canvas, rpm: Float?) {
        val n = rpm?.let { Math.round(it / 500f) } ?: return
        for (i in 0 until minOf(n, BAR_LEDS)) {
            val x = barX + i * barStep
            val col = barColor(i)
            glow.shader = null
            glow.color = col
            glow.alpha = 0x60
            glow.maskFilter = BLUR
            c.drawRect(x + 1f, barY - 12f, x + 27f, barY + 12f, glow)
            glow.maskFilter = null
            fill.color = col
            c.drawRect(x + 3f, barY - 9f, x + 25f, barY + 9f, fill)
        }
    }

    // ── ЖК навигации ──────────────────────────────────────────────────

    private fun drawLcd(c: Canvas, g: Guidance, speed: Float?) {
        val l = lcd.left + 14f
        val w = lcd.width() - 28f
        fill.color = Color.rgb(0x9C, 0xC8, 0x20)
        c.drawRect(lcd.left, lcd.top + 10f, lcd.right, lcd.bottom, fill)
        lcdText.color = Color.rgb(0x18, 0x24, 0x08)
        lcdText.textSize = 34f
        val line1: String
        val line2: String
        if (g.hasManeuver) {
            line1 = listOfNotNull(arrow(g.maneuver), g.distance).joinToString(" ")
            line2 = g.street ?: g.currentStreet ?: ""
        } else {
            line1 = "NO ROUTE"
            line2 = g.currentStreet ?: (g.speedLimit?.let { "LIMIT $it" } ?: "")
        }
        c.drawText(TextUtils.ellipsize(line1, lcdText, w, TextUtils.TruncateAt.END).toString(), l, lcd.top + 54f, lcdText)
        c.drawText(TextUtils.ellipsize(line2.uppercase(), lcdText, w, TextUtils.TruncateAt.END).toString(), l, lcd.top + 94f, lcdText)
        val lim = g.speedLimit ?: g.cameraLimit
        if (lim != null && g.hasManeuver) {
            lcdText.textAlign = Paint.Align.RIGHT
            val over = g.overspeed || (speed != null && speed > lim + 0.5f)
            lcdText.color = if (over) Color.rgb(0x80, 0x10, 0x08) else Color.rgb(0x18, 0x24, 0x08)
            c.drawText("[$lim]", lcd.right - 14f, lcd.top + 54f, lcdText)
            lcdText.textAlign = Paint.Align.LEFT
        }
    }

    private fun arrow(m: Maneuver?): String? = m?.let {
        val n = it.name
        when {
            "UTURN" in n || "U_TURN" in n -> "↶"
            "LEFT" in n -> "←"
            "RIGHT" in n -> "→"
            else -> "↑"
        }
    }

    // ── Детали платы ──────────────────────────────────────────────────

    private fun silkText(c: Canvas, s: String, x: Float, y: Float, size: Float) {
        text.color = silk
        text.textSize = size
        text.textAlign = Paint.Align.LEFT
        c.drawText(s, x, y, text)
    }

    private fun silkCentered(c: Canvas, s: String, x: Float, y: Float, size: Float) {
        text.color = silk
        text.textSize = size
        text.textAlign = Paint.Align.CENTER
        c.drawText(s, x, y, text)
        text.textAlign = Paint.Align.LEFT
    }

    private fun silkRect(c: Canvas, l: Float, t: Float, r: Float, b: Float) {
        stroke.color = Color.argb(0xB0, Color.red(silk), Color.green(silk), Color.blue(silk))
        stroke.strokeWidth = 1.5f
        c.drawRect(l, t, r, b, stroke)
    }

    private fun drawChip(c: Canvas, ch: Chip) {
        val x = ch.x; val y = ch.y; val w = ch.w; val h = ch.h
        silkRect(c, x - 11f, y - 11f, x + w + 11f, y + h + 11f)
        fill.color = silver
        val pins = (w / 9f).toInt()
        for (i in 0 until pins) {
            val px = x + 6f + i * (w - 12f) / (pins - 1)
            c.drawRect(px - 1.8f, y - 7f, px + 1.8f, y, fill)
            c.drawRect(px - 1.8f, y + h, px + 1.8f, y + h + 7f, fill)
        }
        val side = (h / 9f).toInt()
        for (i in 0 until side) {
            val py = y + 6f + i * (h - 12f) / (side - 1)
            c.drawRect(x - 7f, py - 1.8f, x, py + 1.8f, fill)
            c.drawRect(x + w, py - 1.8f, x + w + 7f, py + 1.8f, fill)
        }
        rect.set(x, y, x + w, y + h)
        fill.color = chip
        c.drawRect(rect, fill)
        fill.color = Color.rgb(0x30, 0x32, 0x36)
        c.drawCircle(x + 8f, y + 8f, 3.5f, fill)
        text.color = Color.rgb(0x9A, 0x9E, 0xA4)
        text.textSize = 13f
        text.textAlign = Paint.Align.CENTER
        c.drawText(ch.name, x + w / 2, y + h / 2 + 4f, text)
        text.textSize = 9f
        c.drawText("2614 TW", x + w / 2, y + h / 2 + 16f, text)
        text.textAlign = Paint.Align.LEFT
        silkText(c, ch.ref, x - 10f, y - 16f, 12f)
    }

    private fun drawCrystal(c: Canvas, x: Float, y: Float) {
        rect.set(x - 26f, y - 10f, x + 26f, y + 10f)
        fill.color = Color.rgb(0xA8, 0xAC, 0xB0)
        c.drawRoundRect(rect, 10f, 10f, fill)
        text.color = Color.rgb(0x40, 0x44, 0x48)
        text.textSize = 9f
        text.textAlign = Paint.Align.CENTER
        c.drawText("8.000", x, y + 3f, text)
        text.textAlign = Paint.Align.LEFT
        silkText(c, "Y1", x + 30f, y + 4f, 11f)
    }

    private fun drawConnector(c: Canvas, x: Float, y: Float, n: Int, label: String) {
        rect.set(x, y - 14f, x + n * 20f + 8f, y + 14f)
        fill.color = Color.rgb(0xEC, 0xE8, 0xDC)
        c.drawRect(rect, fill)
        fill.color = gold
        for (i in 0 until n) c.drawRect(x + 8f + i * 20f, y - 5f, x + 16f + i * 20f, y + 5f, fill)
        silkText(c, label, x, y + 32f, 12f)
    }

    companion object {
        private const val BAR_LEDS = 16
        private const val HB_X = 712f
        private const val HB_Y = 548f
        private val BLUR = BlurMaskFilter(10f, BlurMaskFilter.Blur.NORMAL)
        private val GEARS = listOf("R", "N", "P", "1", "2", "3", "4", "5", "6", "7")

        /** Знак → сегменты (бит 0 — a … бит 6 — g). */
        private val SEG_MAP = mapOf(
            '0' to 0x3F, '1' to 0x06, '2' to 0x5B, '3' to 0x4F, '4' to 0x66,
            '5' to 0x6D, '6' to 0x7D, '7' to 0x07, '8' to 0x7F, '9' to 0x6F,
            '-' to 0x40, 'P' to 0x73, 'r' to 0x50, 'n' to 0x54, 'd' to 0x5E,
            'E' to 0x79, 'C' to 0x39, 'o' to 0x5C, 'L' to 0x38, 'H' to 0x76,
            ' ' to 0x00,
        )

        /** Штриховка земляного полигона. */
        private val POUR = listOf(
            RectF(22f, 600f, 180f, 700f), RectF(1720f, 380f, 1898f, 470f),
            RectF(1220f, 600f, 1400f, 650f), RectF(560f, 320f, 700f, 420f),
            RectF(1830f, 200f, 1898f, 360f), RectF(22f, 250f, 95f, 360f),
        )

        private val VIAS = listOf(
            616f to 460f, 700f to 520f, 1330f to 54f, 1250f to 54f, 1300f to 230f, 1314f to 230f,
            1895f to 380f, 1883f to 380f, 30f to 240f, 38f to 240f, 46f to 240f,
            1890f to 470f, 1898f to 470f, 1880f to 640f, 1888f to 640f,
            820f to 700f, 828f to 700f, 836f to 700f, 844f to 700f,
        )
    }
}
