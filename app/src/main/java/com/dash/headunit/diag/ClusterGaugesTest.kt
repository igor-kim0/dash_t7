package com.dash.headunit.diag

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.dash.headunit.car.ClusterPps
import com.dash.headunit.car.QnxLauncher
import com.dash.headunit.car.UitData
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Проба «спрятать штатные шкалы приборки» (docs/research/cluster_theme.md,
 * 2026-11-21). Кнопка в CarDebugActivity, только на стоянке.
 *
 * Приборку рисует Kanzi (uit.uid.cluster-kanzi) по модели данных uit.svc.data.
 * Ключ System.InitialStartUpInt sva.cluster пишет один раз после самотеста
 * стрелок; 0 → состояние HMITrigerAni State_0_init → cluster.ThemeInOutStateInt=0:
 * скорость/обороты прозрачные, нижняя полоса уезжает, лампы остаются.
 * Пишем штатной утилитой Desay uit.test.data-controller через qconn (без MCU).
 *
 * Через [HOLD_MS] — обратно 1 (и в любом случае при ошибке / «Вернуть сейчас»).
 * Если приложение упадёт посередине — вернётся само при следующем включении
 * зажигания (EnteringIGNONTrigerAni State_2_ON ставит 1).
 * Отчёт с выводом утилиты — files/cluster/gauges_<режим>_<время>.txt.
 *
 * Режим [Mode.ALL] (разбор kzb 2026-11-22): после [Mode.GAUGES] на ГУ остались
 * затемнения по краям (виньетка Prefab_Navi — от Navigation.NaviModeInt,
 * sva.cluster пишет его каждый цикл) и нижняя строка (TopBottom на
 * InitialStartUpInt не реагирует, её Out — только от IGNState).
 * System.IGNState (Global.MarkEnum Default/OFF/ON) sva.cluster пишет только при
 * смене питания; 0 прячет весь Root/IGNON — навигационный слой с виньеткой и
 * TBT, приборы, верх, низ и ТЕКСТОВЫЕ ПРЕДУПРЕЖДЕНИЯ; остаются лампы
 * (Root/Indicator) и наше видео. ON возвращает (с анимацией включения).
 * Enum утилита разбирает через stoi — только номер (0 Default, 2 ON).
 */
object ClusterGaugesTest {

    /** Что прятать: [hide] — аргументы утилиты по порядку, [restore] — чем вернуть. */
    enum class Mode(val key: String, val title: String, val hide: List<String>, val restore: List<String>) {
        GAUGES("gauges", "Шкалы", UitData.HIDE_GAUGES, UitData.SHOW_GAUGES),
        ALL("all", "Всё штатное", UitData.HIDE_ALL, UitData.SHOW_ALL)
    }

    @Volatile
    var running = false
        private set

    @Volatile
    private var worker: Thread? = null

    fun start(context: Context, mode: Mode = Mode.GAUGES) {
        if (running) return
        running = true
        val app = context.applicationContext
        worker = Thread {
            val verdict = try {
                run(app, mode)
            } catch (e: Throwable) {
                Log.w(TAG, "gauges test", e)
                "${mode.title}: ошибка ${e.javaClass.simpleName}: ${e.message}"
            } finally {
                running = false
                worker = null
            }
            Log.i(TAG, verdict)
            toast(app, verdict)
        }.apply { start() }
    }

    /**
     * Разово спрятать ([hide]) или показать всё штатное (IGNState #0 / #2) —
     * без автовозврата. Спрятанное вернёт «Показать всё» или следующее
     * включение зажигания. Отчёт — files/cluster/gauges_set_*.txt.
     */
    fun setAll(context: Context, hide: Boolean) {
        if (running) return
        running = true
        val app = context.applicationContext
        val title = if (hide) "Спрятать всё" else "Показать всё"
        Thread {
            val verdict = try {
                if (!QnxLauncher.reachable()) {
                    "$title: qconn не отвечает"
                } else {
                    val args = if (hide) UitData.HIDE_ALL else UitData.SHOW_ALL
                    val sb = StringBuilder("# $title ").append(STAMP.format(Date())).append('\n')
                    for (arg in args) sb.append("\n== $arg\n").append(controller(arg))
                    val dir = File(app.getExternalFilesDir(null), "cluster").apply { mkdirs() }
                    val file = File(dir, "gauges_set_${if (hide) "hide" else "show"}_${FILE_STAMP.format(Date())}.txt")
                    file.writeText(sb.toString())
                    "$title: отправлено. Отчёт: ${file.name}"
                }
            } catch (e: Throwable) {
                Log.w(TAG, "set all", e)
                "$title: ошибка ${e.javaClass.simpleName}: ${e.message}"
            } finally {
                running = false
            }
            Log.i(TAG, verdict)
            toast(app, verdict)
        }.start()
    }

    /**
     * Проба «погасить родные лампы» (docs/research/cluster_lamps.md, раздел
     * «Можно ли погасить родную лампу», 2026-11-29). sva.cluster
     * (RcMIndicatorStatus_update) пишет Indicator.LED_* только при смене бита
     * a00d — значит, наш 0 должен держаться, пока лампа сама не переключится,
     * и сам он его НЕ вернёт. Поэтому возврат — фактическим состоянием из
     * карты a00d ([ClusterPps.lampOn]); нет карты — не пишем ничего.
     * Только неаварийные лампы [PROBE_LAMPS]. Отчёт — files/cluster/lamps_*.txt.
     */
    fun startLamps(context: Context) {
        if (running) return
        running = true
        val app = context.applicationContext
        ClusterPps.start()
        worker = Thread {
            val verdict = try {
                runLamps(app)
            } catch (e: Throwable) {
                Log.w(TAG, "lamps test", e)
                "Лампы: ошибка ${e.javaClass.simpleName}: ${e.message}"
            } finally {
                running = false
                worker = null
            }
            Log.i(TAG, verdict)
            toast(app, verdict)
        }.apply { start() }
    }

    private fun runLamps(app: Context): String {
        val sb = StringBuilder("# cluster lamps test ").append(STAMP.format(Date())).append('\n')
        val dir = File(app.getExternalFilesDir(null), "cluster").apply { mkdirs() }
        val file = File(dir, "lamps_${FILE_STAMP.format(Date())}.txt")
        if (!QnxLauncher.reachable()) {
            file.writeText(sb.append("qconn: нет\n").toString())
            return "Лампы: qconn не отвечает"
        }
        sb.append("\n== до\n").append(lampsLine())
        val names = PROBE_LAMPS.map { it.second }
        try {
            toast(app, "Лампы: гашу ${names.size} шт. (~${names.size * UitData.RUN_S} с), " +
                "фото сразу и через ${LAMPS_HOLD_MS / 1000} с")
            val hide = names.map { "--setint=Indicator.$it#0" }
            sb.append("\n== гашу\n").append(sh(hide))
            sb.append("\n== сразу после\n").append(lampsLine())
            try {
                Thread.sleep(LAMPS_HOLD_MS)
            } catch (e: InterruptedException) {
                sb.append("\n(возврат по кнопке)\n")
            }
            sb.append("\n== перед возвратом\n").append(lampsLine())
        } finally {
            Thread.interrupted()
            // Только по факту из a00d: sva.cluster сам не перепишет, а «1»
            // вслепую зажгла бы лампу, которая не горит.
            val restore = PROBE_LAMPS.mapNotNull { (idx, name) ->
                ClusterPps.lampOn(idx)?.let { on -> "--setint=Indicator.$name#${if (on) 1 else 0}" }
            }
            sb.append("\n== возврат (${restore.size} из ${PROBE_LAMPS.size})\n")
            if (restore.isNotEmpty()) sb.append(sh(restore))
            else sb.append("карты ламп a00d нет — не пишу; лампы вернутся при своей смене или следующем запуске sva.cluster\n")
            file.writeText(sb.toString())
        }
        return "Лампы: возвращено. Отчёт: ${file.name}"
    }

    private fun sh(args: List<String>): String =
        QnxLauncher.sh("${UitData.ENV}\n${UitData.runs(args)}\necho '(конец)'", UitData.timeoutMs(args.size))
            ?: "(нет sh на QNX)\n"

    private fun lampsLine(): String {
        val bits = ClusterPps.lampBits() ?: return "a00d: нет карты\n"
        val hex = bits.joinToString(" ") { "%02x".format(it) }
        val on = PROBE_LAMPS.joinToString(", ") { (idx, name) -> "$name=${if (ClusterPps.lampOn(idx) == true) 1 else 0}" }
        return "a00d: $hex\n$on\n"
    }

    /** Вернуть шкалы, не дожидаясь [HOLD_MS]. */
    fun restoreNow() {
        worker?.interrupt()
    }

    private fun run(app: Context, mode: Mode): String {
        val sb = StringBuilder()
        sb.append("# cluster gauges test, mode ${mode.key} ").append(STAMP.format(Date())).append('\n')
        if (!QnxLauncher.reachable()) {
            return "${mode.title}: qconn не отвечает".also { save(app, mode, sb.append("qconn: нет\n")) }
        }

        sb.append("\n== help\n").append(controller("--help"))
        var hidden = false
        try {
            toast(app, "${mode.title}: прячу на приборке — сфотографируйте. Вернётся через ${HOLD_MS / 1000} с")
            for (arg in mode.hide) {
                sb.append("\n== hide $arg\n").append(controller(arg))
                hidden = true
            }
            try {
                Thread.sleep(HOLD_MS)
            } catch (e: InterruptedException) {
                sb.append("\n(возврат по кнопке)\n")
            }
        } finally {
            // Возвращаем всегда, даже если запись «не прошла» — вдруг прошла.
            Thread.interrupted()
            for (arg in mode.restore) sb.append("\n== restore $arg\n").append(controller(arg))
        }
        val file = save(app, mode, sb)
        return "${mode.title}: ${if (hidden) "возвращено" else "проба не дошла до записи"}. Отчёт: ${file.name}"
    }

    private fun controller(arg: String): String = UitData.run(arg) ?: "(нет sh на QNX)\n"

    private fun save(app: Context, mode: Mode, sb: StringBuilder): File {
        val dir = File(app.getExternalFilesDir(null), "cluster").apply { mkdirs() }
        val file = File(dir, "gauges_${mode.key}_${FILE_STAMP.format(Date())}.txt")
        file.writeText(sb.toString())
        Log.i(TAG, "отчёт: ${file.absolutePath}")
        return file
    }

    private fun toast(app: Context, text: String) =
        main.post { Toast.makeText(app, text, Toast.LENGTH_LONG).show() }

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val STAMP = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US)
    private val FILE_STAMP = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    private const val HOLD_MS = 30_000L
    private const val LAMPS_HOLD_MS = 30_000L

    /** Неаварийные лампы для пробы: номер бита a00d (kzbLedName) → ключ модели. */
    private val PROBE_LAMPS = listOf(
        61 to "LED_DrivingModeECO",
        2 to "LED_Position",
        8 to "LED_Daytime-Green",
        36 to "LED_StartStop-Green",
        20 to "LED_AVH-Green"
    )
    private const val TAG = "ClusterGaugesTest"
}
