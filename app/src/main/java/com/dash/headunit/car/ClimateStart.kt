package com.dash.headunit.car

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.dash.headunit.settings.AppSettings
import com.dash.headunit.widgets.ClimateControlView.Item

/**
 * «Включать при старте» (настройки виджета «Управление климатом»): выбранные
 * подогревы и уставки пишутся в шину, когда двигатель запущен — при запуске
 * приложения (если уже заведено) и при каждом следующем запуске двигателя
 * (процесс переживает сон ГУ, а машина сама гасит подогревы при остановке).
 *
 * Пишем через [START_DELAY_MS] после запуска: блок климата отдаёт значения
 * не сразу ([ClimateHub] сам перечитывает через 2 и 6 с). Уставки
 * [ClimateControl] не трогает, если они уже такие.
 */
object ClimateStart {

    /** Что можно включить при старте (ключи — [Item.key]). */
    val ITEMS = listOf(
        Item.TEMP_DRIVER, Item.TEMP_PASS, Item.WINDSHIELD_HEAT,
        Item.SEAT_DRIVER, Item.SEAT_PASS, Item.SEAT_REAR_LEFT, Item.SEAT_REAR_RIGHT
    )

    private const val START_DELAY_MS = 7000L

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var listening = false
    private var engineWasOn: Boolean? = null
    private val listener: () -> Unit = { onData() }
    private val applyTask = Runnable { apply() }

    /** При старте приложения и после смены настройки (главный поток). */
    fun init(context: Context) {
        val ctx = context.applicationContext
        app = ctx
        val enabled = ITEMS.any { AppSettings.climateStart(ctx, it.key) != 0 }
        if (enabled && !listening) {
            listening = true
            ClimateHub.init(ctx)
            ClimateHub.addListener(listener) // держит опрос шины, как виджет климата
            ClimateHub.ensurePolling()
        } else if (!enabled && listening) {
            listening = false
            main.removeCallbacks(applyTask)
            ClimateHub.removeListener(listener)
        }
    }

    private fun onData() {
        val on = ClimateHub.data?.engineOn ?: return
        if (on && engineWasOn != true) {
            main.removeCallbacks(applyTask)
            main.postDelayed(applyTask, START_DELAY_MS)
        } else if (!on) {
            main.removeCallbacks(applyTask)
        }
        engineWasOn = on
    }

    private fun apply() {
        val ctx = app ?: return
        if (ClimateHub.data?.engineOn != true) return
        val steps = AppSettings.seatHeatLevels(ctx)
        val done = mutableListOf<String>()
        for (item in ITEMS) {
            val v = AppSettings.climateStart(ctx, item.key)
            if (v == 0) continue
            val value = when (item) {
                Item.TEMP_DRIVER, Item.TEMP_PASS -> ClimateControl.tempRaw(v / 2f)
                Item.WINDSHIELD_HEAT -> 1
                else -> v.coerceIn(1, steps)
            }
            ClimateControl.send(ctx, item.cmd, value)
            done += "${item.cmd.title}=$value"
        }
        if (done.isNotEmpty()) {
            val line = "при старте: ${done.joinToString(" ")}"
            Thread { ClimateLog.write(ctx, line) }.start()
        }
    }
}
