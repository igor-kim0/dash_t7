package com.dash.headunit.navi.cluster

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextPaint
import androidx.core.content.ContextCompat
import com.dash.headunit.R
import com.dash.headunit.car.CarHub
import com.dash.headunit.car.ClusterPps
import com.dash.headunit.car.CoolantCalibration
import com.dash.headunit.widgets.engineTempColor
import com.dash.headunit.widgets.fuelLevelColor
import com.dash.headunit.widgets.rangeColor

/**
 * Свой блок поверх карты Яндекса на приборке (режим «Яндекс на приборке» +
 * своя тема; всё штатное спрятано [ClusterGauges]). Прижат к нижнему краю
 * справа, левее колонки кнопок Яндекса (по просьбе пользователя 2026-11-29).
 * Штатные лампы T2-navi в этой зоне — «режим» (1380,572) и нижний ряд
 * y=654 x 1420–1657 (docs/research/cluster_lamps.md) — Kanzi рисует поверх
 * блока, когда они горят:
 *
 *  ╭──────────────────────────╮
 *  │      87            (60)  │   скорость крупно, знак — если лимит известен
 *  │──────────────────────────│
 *  │ 🌡 89°   ⛽ 42 л   ⟶ 510 км │
 *  ╰──────────────────────────╯
 *
 * Фон окна прозрачный — вокруг блока видна карта.
 */
class MapSpeedBlock(private val view: ClusterGuidanceView) {

    private val white = Color.rgb(0xF2, 0xF4, 0xF7)
    private val grey = Color.rgb(0x9A, 0xA3, 0xAE)
    private val red = Color.rgb(0xE5, 0x39, 0x35)
    private val green = Color.rgb(0x66, 0xBB, 0x6A)

    private val plate = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 0x10, 0x14, 0x1A) }
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 0x3A, 0x43, 0x50)
        style = Paint.Style.STROKE
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(160, 0x3A, 0x43, 0x50) }
    private val speedText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val valueText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private val rect = RectF()

    private val thermo: Drawable? = icon(R.drawable.ic_thermo)
    private val fuel: Drawable? = icon(R.drawable.ic_fuel)
    private val range: Drawable? = icon(R.drawable.ic_range)

    private fun icon(id: Int) = ContextCompat.getDrawable(view.context, id)?.mutate()

    /** Что показано — перерисовывать только при смене (опрос [ClusterGuidanceView]). */
    fun key(g: Guidance?, speed: Float?): String {
        val v = values()
        return "${speed?.let { Math.round(it) }}|${g?.speedLimit}|${v.eng?.let { Math.round(it) }}|" +
            "${v.liters?.let { Math.round(it) }}|${v.range}"
    }

    private class Values(val eng: Float?, val liters: Float?, val pct: Float?, val range: Int?)

    private fun values(): Values {
        val d = CarHub.data
        val eng = d?.engineTempC ?: ClusterPps.coolantC() ?: ClusterPps.needle()?.let { CoolantCalibration.estimate(it) }
        return Values(eng, d?.fuelLiters, d?.fuelPct, ClusterPps.trip()?.rangeKm ?: d?.rangeKm)
    }

    fun draw(c: Canvas, g: Guidance?, speed: Float?) {
        val s = view.height / 720f
        val sx = view.width / 1920f
        val left = LEFT * sx
        val right = RIGHT * sx
        val top = TOP * s
        val bottom = BOTTOM * s

        rect.set(left, top, right, bottom)
        c.drawRoundRect(rect, RADIUS * s, RADIUS * s, plate)
        frame.strokeWidth = 2f * s
        c.drawRoundRect(rect, RADIUS * s, RADIUS * s, frame)

        // Скорость и знак.
        val limit = g?.speedLimit
        val kmh = speed?.let { Math.round(it) }
        val over = limit != null && kmh != null && kmh > limit
        val signR = SIGN_R * s
        val speedRight = if (limit != null) right - signR * 2 - 40f * s else right
        val speedCx = (left + speedRight) / 2
        speedText.color = if (over) red else white
        speedText.textSize = 110f * s
        val sfm = speedText.fontMetrics
        val speedCy = top + DIVIDER * s / 2
        c.drawText(kmh?.toString() ?: "--", speedCx, speedCy - (sfm.ascent + sfm.descent) / 2, speedText)
        if (limit != null) {
            view.drawSign(c, limit, over, right - 30f * s - signR, speedCy, signR)
        }

        // Нижняя строка: двигатель, топливо, запас.
        val divY = top + DIVIDER * s
        c.drawRect(left + 20f * s, divY, right - 20f * s, divY + 2f * s, line)
        val v = values()
        val rowCy = (divY + bottom) / 2
        val colW = (right - left) / 3
        cell(c, thermo, v.eng?.let { "${Math.round(it)}°" }, v.eng?.let { engineTempColor(it, green) },
            left, colW, rowCy, s)
        cell(c, fuel, v.liters?.let { "${Math.round(it)} л" }, v.pct?.let { fuelLevelColor(it, green) },
            left + colW, colW, rowCy, s)
        cell(c, range, v.range?.let { "$it км" }, v.range?.let { rangeColor(it, green) },
            left + colW * 2, colW, rowCy, s)
    }

    /** Значок + значение по центру колонки; нет данных — серые «--». */
    private fun cell(c: Canvas, icon: Drawable?, value: String?, color: Int?, x: Float, w: Float, cy: Float, s: Float) {
        val size = ICON * s
        val gap = 8f * s
        valueText.textSize = 30f * s
        valueText.color = if (value != null) white else grey
        val text = value ?: "--"
        val total = size + gap + valueText.measureText(text)
        var cx = x + (w - total) / 2
        icon?.let {
            it.setTint(color ?: grey)
            it.setBounds(cx.toInt(), (cy - size / 2).toInt(), (cx + size).toInt(), (cy + size / 2).toInt())
            it.draw(c)
        }
        cx += size + gap
        val fm = valueText.fontMetrics
        c.drawText(text, cx, cy - (fm.ascent + fm.descent) / 2, valueText)
    }

    private companion object {
        const val LEFT = 1370f
        const val RIGHT = 1830f
        const val TOP = 505f
        const val BOTTOM = 710f
        const val DIVIDER = 135f
        const val RADIUS = 28f
        const val SIGN_R = 50f
        const val ICON = 34f
    }
}
