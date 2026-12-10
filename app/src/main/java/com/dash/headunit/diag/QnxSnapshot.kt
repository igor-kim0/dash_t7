package com.dash.headunit.diag

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.dash.headunit.car.ClusterPps
import com.dash.headunit.car.QnxLauncher
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Проба «Снимок QNX» (2026-12-10): одноразовая опись всего, что есть на
 * живой приборке, — для поиска новых данных (температура КПП, код передачи M,
 * заслонки климата…). Образ ФС QNX у нас есть, но /var/pps живёт в RAM —
 * его содержимое видно только на машине.
 *
 * ТОЛЬКО ЧТЕНИЕ: никаких записей в PPS, модель Kanzi или MCU. Каждая секция —
 * отдельный короткий sh ([QnxLauncher.sh]): долгая сессия на ГУ не работала.
 * Объекты PPS читаются простым `cat` (без ?wait — сразу текущее состояние и
 * EOF), дважды с паузой [PAUSE_S] с — видно, какие живые.
 *
 * Вывод короче 4 КБ со словами «no such file» [QnxLauncher.run] считает
 * ошибкой запуска — поэтому stderr необязательных команд глушится.
 *
 * Отчёт — files/cluster/qnx_snapshot_<время>.txt. Кнопка в CarDebugActivity.
 */
object QnxSnapshot {

    @Volatile
    var running = false
        private set

    fun start(context: Context) {
        if (running) return
        running = true
        val app = context.applicationContext
        Thread {
            val verdict = try {
                run(app)
            } catch (e: Throwable) {
                Log.w(TAG, "snapshot", e)
                "Снимок QNX: ошибка ${e.javaClass.simpleName}: ${e.message}"
            } finally {
                running = false
            }
            Log.i(TAG, verdict)
            toast(app, verdict)
        }.start()
    }

    private fun run(app: Context): String {
        if (!QnxLauncher.reachable()) return "Снимок QNX: qconn не отвечает"
        toast(app, "Снимок QNX: снимаю, ~1 мин")
        val sb = StringBuilder("# QNX snapshot ").append(STAMP.format(Date())).append('\n')
        sb.append("ClusterPps: ").append(ClusterPps.lastStatus).append('\n')
        sb.append("разбор: ").append(ClusterPps.describe()).append('\n')

        section(sb, "система", "uname -a; date; df; mount", 15_000)
        section(sb, "дерево PPS", "ls -lR /var/pps 2>&1 || for d in /var/pps /var/pps/* /var/pps/*/*; do " +
            "[ -d \"\$d\" ] && { echo \"\$d:\"; ls -la \"\$d\"; }; done", 20_000)
        val first = section(sb, "PPS снимок 1", PPS_CAT, PPS_TIMEOUT_MS)
        Thread.sleep(PAUSE_S * 1000L)
        section(sb, "PPS снимок 2 (через $PAUSE_S с)", PPS_CAT, PPS_TIMEOUT_MS)
        section(sb, "процессы", "pidin 2>&1", 20_000)
        section(sb, "процессы (аргументы)", "pidin arg 2>&1", 20_000)
        section(sb, "устройства", "ls -l /dev 2>/dev/null; ls -l /dev/*can* /dev/ser* 2>/dev/null", 15_000)

        val dir = File(app.getExternalFilesDir(null), "cluster").apply { mkdirs() }
        val file = File(dir, "qnx_snapshot_${FILE_STAMP.format(Date())}.txt")
        file.writeText(sb.toString())
        Log.i(TAG, "отчёт: ${file.absolutePath}")
        val objects = first?.lineSequence()?.count { it.startsWith("@@ ") } ?: 0
        return "Снимок QNX: готово, объектов PPS: $objects. Отчёт: ${file.name}"
    }

    /** Секция отчёта: заголовок + вывод sh (null — sh на приборке не нашёлся). */
    private fun section(sb: StringBuilder, title: String, script: String, timeoutMs: Int): String? {
        sb.append("\n== ").append(title).append('\n')
        val out = try {
            QnxLauncher.sh(script, timeoutMs)
        } catch (e: Exception) {
            sb.append("(ошибка ${e.javaClass.simpleName}: ${e.message})\n")
            return null
        }
        sb.append(out ?: "(нет sh на QNX)\n")
        return out
    }

    private fun toast(app: Context, text: String) =
        main.post { Toast.makeText(app, text, Toast.LENGTH_LONG).show() }

    /** Все объекты PPS до 3 уровней; скрытые (.all и т. п.) глоб не берёт. */
    private const val PPS_CAT =
        "for f in /var/pps/* /var/pps/*/* /var/pps/*/*/*; do " +
            "[ -f \"\$f\" ] && { echo \"@@ \$f\"; cat \"\$f\"; }; done; echo '(конец)'"

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val STAMP = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US)
    private val FILE_STAMP = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    private const val PAUSE_S = 5
    private const val PPS_TIMEOUT_MS = 30_000
    private const val TAG = "QnxSnapshot"
}
