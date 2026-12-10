package com.dash.headunit.car

import android.content.Context
import com.dash.headunit.elm.ElmHub
import com.dash.headunit.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Общий источник автомобильных данных. Опрашивает все доступные
 * провайдеры (Desay SV binder → VHAL) и склеивает лучший снимок:
 * каждое поле берётся из первого провайдера, где оно есть.
 *
 * Объём бака — настройка (по умолчанию 51 л, как в Jarvis для Chery).
 *
 * Полный опрос — раз в [POLL_MS]. Для спидометра есть «живой» канал
 * ([addLiveListener]): скорость и обороты приходят с приборки на каждом
 * кадре PPS (~10 раз в секунду), передача — опросом шины раз в [LIVE_POLL_MS],
 * пока есть живые подписчики. Подписчикам — не чаще раза в [LIVE_UI_MS].
 */
object CarHub {

    private var desay: DesayCarReader? = null
    private var vhal: VhalReader? = null
    private var appContext: Context? = null

    var data: CarData? = null
        private set

    /** Момент последнего УСПЕШНОГО чтения провайдеров (wall ms). */
    @Volatile
    private var lastFreshTs = 0L

    /** Последний вид поездки ([TripTracker.update] в цикле опроса). */
    @Volatile
    var tripView: TripTracker.TripView? = null
        private set

    private val listeners = mutableSetOf<() -> Unit>()
    private val liveListeners = mutableSetOf<() -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var livePosted = false
    private var lastLiveUi = 0L
    private var liveJob: Job? = null
    /** Есть ли сервис шины Desay (проверяем один раз — опрос частый). */
    @Volatile
    private var desayAvailable: Boolean? = null
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var pollJob: Job? = null

    fun init(context: Context) {
        if (appContext == null) {
            val app = context.applicationContext
            appContext = app
            TripLog.init(app)
            TripLog.write { "процесс поднят (${context.javaClass.simpleName}): ${TripLog.processInfo(app)}" }
            installCrashLog()
            // Система поджимает процесс (перед убийством в фоне) — только лог.
            app.registerComponentCallbacks(object : android.content.ComponentCallbacks2 {
                override fun onTrimMemory(level: Int) {
                    TripLog.write { "onTrimMemory level=$level" }
                }
                override fun onConfigurationChanged(c: android.content.res.Configuration) = Unit
                override fun onLowMemory() {
                    TripLog.write("onLowMemory")
                }
            })
            desay = DesayCarReader(app)
            vhal = VhalReader(app)
            CoolantCalibration.init(app)
            CoolantEtm.init(app)
            // Экран гаснет (ГУ засыпает с зажиганием) — сохранить поездку и
            // моточасы: сами по себе они пишутся только на пуске/глушении.
            // Запись синхронная — не в главном потоке.
            app.registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(c: Context?, i: android.content.Intent?) {
                    TripLog.write("SCREEN_OFF")
                    scope.launch(Dispatchers.IO) { runCatching { TripTracker.persist(app) } }
                }
            }, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF))
            // Выключили зажигание: ГУ уходит в режим питания 19 (экран ещё
            // горит, SCREEN_OFF нет), Desay рассылает power.half (дамп ГУ
            // 2026-10-12, шаг engine_stop). Закрываем поездку сразу — до сна
            // ГУ опрос раз в 5 с может глушение не увидеть.
            app.registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(c: Context?, i: android.content.Intent?) {
                    TripLog.write { "power.half (rpm=${ClusterPps.rpm()} engineRunning=${TripTracker.engineRunning})" }
                    scope.launch(Dispatchers.IO) { runCatching { TripTracker.endTrip(app, tankLiters()) } }
                }
            }, android.content.IntentFilter(ACTION_POWER_HALF))
        }
    }

    @Volatile
    private var crashLogInstalled = false

    /** Падение процесса — строка в [TripLog] (синхронно), затем прежний обработчик. */
    private fun installCrashLog() {
        if (crashLogInstalled) return
        crashLogInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { TripLog.writeNow("CRASH в ${thread.name}: ${android.util.Log.getStackTraceString(error).take(2000)}") }
            previous?.uncaughtException(thread, error)
        }
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
        listener()
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        listeners.toList().forEach { it() }
        liveListeners.toList().forEach { it() }
    }

    /**
     * Подписка на быстрые обновления скорости/оборотов/передачи (и на
     * обычные тоже). Пока подписчики есть — передача опрашивается часто.
     */
    fun addLiveListener(listener: () -> Unit) {
        liveListeners.add(listener)
        listener()
        if (liveJob == null) {
            liveJob = scope.launch {
                while (true) {
                    // Дашборд не виден — виджетам опрос не нужен.
                    com.dash.headunit.ui.DashVisibility.awaitVisible()
                    pollLive()
                    delay(LIVE_POLL_MS)
                }
            }
        }
    }

    fun removeLiveListener(listener: () -> Unit) {
        liveListeners.remove(listener)
        if (liveListeners.isEmpty()) {
            liveJob?.cancel()
            liveJob = null
        }
    }

    /** Кадр приборки (поток чтения PPS) → скорость/обороты в главный поток. */
    private val onClusterLive: () -> Unit = onClusterLive@{
        checkEngineStop()
        // Спидометров нет или дашборд не виден — главный поток не будим.
        if (liveListeners.isEmpty() || !com.dash.headunit.ui.DashVisibility.visible) return@onClusterLive
        synchronized(main) {
            if (!livePosted) {
                livePosted = true
                val wait = (lastLiveUi + LIVE_UI_MS - android.os.SystemClock.uptimeMillis()).coerceAtLeast(0)
                main.postDelayed(applyClusterLive, wait)
            }
        }
    }

    @Volatile
    private var lastStopKick = 0L

    /**
     * Запасной путь к концу поездки (если power.half не пришёл): обороты
     * с приборки упали, а борткомпьютер ещё считает двигатель работающим —
     * внеочередной тик сразу, а не через до 5 с: ГУ может уснуть раньше.
     * Поток чтения PPS; не чаще раза в [STOP_KICK_MS].
     */
    private fun checkEngineStop() {
        if (!TripTracker.engineRunning) return
        val rpm = ClusterPps.rpm() ?: return
        if (rpm > 400) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastStopKick < STOP_KICK_MS) return
        lastStopKick = now
        TripLog.write { "обороты с приборки $rpm — внеочередной тик" }
        scope.launch {
            try {
                refreshNow()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w(TAG, "stop tick", e)
            }
        }
    }

    private val applyClusterLive = Runnable {
        synchronized(main) { livePosted = false }
        lastLiveUi = android.os.SystemClock.uptimeMillis()
        val d = data ?: return@Runnable
        val speed = ClusterPps.speedKmh()?.toFloat() ?: d.speedKmh
        val rpm = ClusterPps.rpm() ?: d.rpm
        if (speed == d.speedKmh && rpm == d.rpm) return@Runnable
        data = d.copy(speedKmh = speed, rpm = rpm)
        liveListeners.toList().forEach { it() }
    }

    /** Передача (и обороты, если приборка молчит) — короткое чтение шины. */
    private suspend fun pollLive() {
        val desay = desay ?: return
        val (gear, rpm) = withContext(Dispatchers.IO) {
            val available = desayAvailable ?: desay.isAvailable().also { desayAvailable = it }
            if (!available) return@withContext null to null
            val g = desay.readInt(4, 26).takeIf { it >= 0 }
            val r = if (ClusterPps.rpm() == null) CarScaling.rpmDesay(desay.readInt(4, 62)) else null
            g to r
        }
        val d = data ?: return
        val newGear = gear ?: d.gearRaw
        val newRpm = ClusterPps.rpm() ?: rpm ?: d.rpm
        if (newGear == d.gearRaw && newRpm == d.rpm) return
        data = d.copy(gearRaw = newGear, rpm = newRpm)
        liveListeners.toList().forEach { it() }
    }

    fun ensurePolling() {
        // ОЖ есть только на приборке — читаем её отдельным потоком.
        ClusterPps.onLive = onClusterLive
        ClusterPps.start()
        if (pollJob == null) {
            TripLog.write("опрос запущен")
            pollJob = scope.launch {
                while (true) {
                    // Ждём конца чтения: при сбое svcarinfo оно идёт десятки
                    // секунд, и запуск без ожидания копил чтения в очереди IO.
                    try {
                        refreshNow()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Раньше чтение шло отдельной корутиной и его падение
                        // цикл не трогало — так и оставляем.
                        android.util.Log.w(TAG, "refresh", e)
                    }
                    pruneTripJournal()
                    delay(POLL_MS)
                }
            }
        }
    }

    /**
     * Срок хранения журнала поездок применяется в цикле опроса — независимо
     * от того, привязались ли провайдеры машины (на эмуляторе их нет,
     * а журнал всё равно должен стареть).
     */
    private fun pruneTripJournal() {
        val ctx = appContext ?: return
        runCatching {
            // Не чаще раза в час (смену настройки применяет MainActivity сразу).
            TripTracker.applyJournalKeep(ctx, AppSettings.journalKeepDays(ctx), force = false)
        }.onFailure {
            android.util.Log.w(TAG, "journal prune", it)
        }
    }

    /**
     * Данные можно верить: снимок молодой. Пока шина спит, старый снимок
     * («двигатель работает») остаётся для показа виджетам, но расчётам
     * борткомпьютера он не годится — иначе «заглушили» не наступит никогда.
     */
    fun freshData(): CarData? {
        val stale = System.currentTimeMillis() - lastFreshTs > FRESH_MS
        return data?.takeIf { !stale }
    }

    fun refresh() {
        scope.launch { refreshNow() }
    }

    private suspend fun refreshNow() {
        val desay = desay ?: return
        val vhal = vhal ?: return
        run {
            val snapshot = withContext(Dispatchers.IO) {
                readMerged(desay, vhal)
            }
            if (snapshot != null) {
                data = snapshot
                lastFreshTs = System.currentTimeMillis()
            }
            // Уведомляем и при пустом снимке: тики борткомпьютера идут
            // даже когда шина спит / провайдеры молчат.
            notifyListeners()
            // Счётчик поездок пишет prefs — не в главном потоке.
            withContext(Dispatchers.IO) { tickTripTracker(snapshot) }
            tickShadeTick(snapshot)
        }
    }

    /**
     * Шторка ([ShadeResume]): пока двигатель работает, на каждом тике читаем
     * 0,10 и запоминаем с отставанием на пару тиков (состояние незадолго до
     * глушения). В момент конца поездки НЕ читаем: машина сама закрывает
     * шторку при глушении. Здесь же — автооткрытие на старте. Всё на IO: чтение/запись
     * шины синхронные.
     */
    private suspend fun tickShadeTick(freshSnapshot: CarData?) {
        val ctx = appContext ?: return
        val d = desay ?: return
        try {
            withContext(Dispatchers.IO) {
                val read = { runCatching { d.readInt(0, 10) }.getOrDefault(-1) }
                ShadeResume.tick(
                    ctx,
                    busAlive = freshSnapshot != null,
                    engineOn = TripTracker.engineOn(freshSnapshot),
                    readShade = read,
                    writeOpen = {
                        d.connect() && d.write(
                            ShadeResume.WRITE_GROUP, ShadeResume.WRITE_ID, ShadeResume.VALUE_OPEN
                        )
                    }
                )
                if (freshSnapshot == null) return@withContext
                ShadeResume.observe(ctx, TripTracker.engineOn(freshSnapshot), read)
            }
        } catch (e: Exception) {
            android.util.Log.w(TAG, "shade tick", e)
        }
    }

    /**
     * Счётчик и журнал поездок качаются прямо в цикле опроса — независимо
     * от того, какие виджеты на экране. Снимок отдаём только свежий: старый
     * «работающий» двигатель завешал бы переход «заглушили».
     */
    private fun tickTripTracker(freshSnapshot: CarData?) {
        val ctx = appContext ?: return
        try {
            tripView = TripTracker.update(
                ctx,
                freshSnapshot,
                tankLiters(),
                ClusterPps.trip(),
                keepDays = AppSettings.journalKeepDays(ctx)
            )
        } catch (e: Exception) {
            android.util.Log.w(TAG, "trip tick", e)
        }
    }

    private fun readMerged(desay: DesayCarReader, vhal: VhalReader): CarData? {
        val tank = tankLiters()
        var merged: CarData? = null
        // Порядок — от приоритетного: сначала Desay (родной для ГУ Chery).
        val fromDesay = runCatching { desay.snapshot() }.getOrNull()
        // VHAL — только запасной: ~10 вызовов на тик, а всё, что он даёт,
        // обычно уже есть из Desay (или приборки, она приоритетнее обоих).
        val needVhal = fromDesay == null ||
            fromDesay.fuelPct == null || fromDesay.rangeKm == null || fromDesay.voltageV == null ||
            fromDesay.odoKm == null ||
            (fromDesay.engineTempC == null && ClusterPps.coolantC() == null) ||
            (fromDesay.outsideTempC == null && ClusterPps.outsideTempC() == null) ||
            (fromDesay.speedKmh == null && ClusterPps.speedKmh() == null)
        val parts = listOf(
            fromDesay,
            if (needVhal) runCatching { vhal.snapshot() }.getOrNull() else null
        )
        for (p in parts) {
            if (p == null) continue
            merged = CarData(
                fuelPct = merged?.fuelPct ?: p.fuelPct,
                fuelLiters = null, // досчитаем ниже
                rangeKm = merged?.rangeKm ?: p.rangeKm,
                voltageV = merged?.voltageV ?: p.voltageV,
                charging = merged?.charging ?: p.charging,
                engineTempC = merged?.engineTempC ?: p.engineTempC,
                gearboxTempC = merged?.gearboxTempC ?: p.gearboxTempC,
                outsideTempC = merged?.outsideTempC ?: p.outsideTempC,
                outsideRaw = merged?.outsideRaw ?: p.outsideRaw,
                odoKm = merged?.odoKm ?: p.odoKm,
                rpm = merged?.rpm ?: p.rpm,
                speedKmh = merged?.speedKmh ?: p.speedKmh,
                brakePressed = merged?.brakePressed ?: p.brakePressed,
                gearRaw = merged?.gearRaw ?: p.gearRaw,
                tirePressure = merged?.tirePressure ?: p.tirePressure,
                source = if (merged == null) p.source else CarData.SOURCE_MERGED
            )
        }
        // Прямые градусы ОЖ — приоритет над провайдерами: приборка (a0ff),
        // затем OBD-адаптер (PID 0105).
        val elmCoolant = ElmHub.coolantC()
        // Сканер на связи — учим стрелку ОЖ приборки его градусам.
        CoolantCalibration.observe(ClusterPps.needle(), elmCoolant)
        val coolant = ClusterPps.coolantC() ?: elmCoolant
        // Давление в шинах — с машины: Desay 4,10 (уже в merged), затем
        // приборка (a005 b4–b7, те же байты), и только потом OBD-профиль
        // с TPMS. Пусто — виджет покажет «нет данных».
        val tires = merged?.tirePressure ?: ClusterPps.tirePressures() ?: elmTires()
        if (merged == null) {
            val gearbox = ElmHub.gearboxC()
            if (coolant == null && tires == null && gearbox == null) return null
            return CarData(
                fuelPct = null, fuelLiters = null, rangeKm = null, voltageV = null,
                charging = null, engineTempC = coolant, gearboxTempC = gearbox,
                outsideTempC = ClusterPps.outsideTempC(), odoKm = null,
                tirePressure = tires, source = CarData.SOURCE_MERGED
            )
        }
        return merged.copy(
            fuelLiters = CarScaling.fuelLiters(merged.fuelPct, tank),
            engineTempC = coolant ?: merged.engineTempC,
            gearboxTempC = merged.gearboxTempC ?: ElmHub.gearboxC(),
            tirePressure = tires,
            // VHAL в приложении без прав (CAR_VENDOR_EXTENSION denied),
            // а Desay-ячейка может не читаться: дублируем с приборки (PPS),
            // которая на ГУ proven working (скорость/обороты в логах).
            // Приборка — первой: она же идёт в «живой» канал, иначе раз в
            // POLL_MS значения прыгали бы между источниками.
            speedKmh = ClusterPps.speedKmh()?.toFloat() ?: merged.speedKmh,
            rpm = ClusterPps.rpm() ?: merged.rpm,
            // Забортная — с приборки (PPS a006 b3 × 0.5 − 55, как в её прошивке):
            // то же сырое значение, что Desay 16,19, но a006 приходит чаще.
            // Приборка — первой, как и ОЖ выше.
            outsideTempC = ClusterPps.outsideTempC() ?: merged.outsideTempC
        )
    }

    /** Давление в шинах из OBD-профиля с TPMS ([ElmHub]) или null. */
    private fun elmTires(): TirePressures? =
        ElmHub.tirePressures().takeIf { it.isNotEmpty() }?.let { m ->
            TirePressures(fl = m[Wheel.FL], fr = m[Wheel.FR], rl = m[Wheel.RL], rr = m[Wheel.RR])
        }

    fun tankLiters(): Int = appContext?.let { tankLiters(it) } ?: DEFAULT_TANK_L

    /** Объём бака из настроек приложения; читается на каждом опросе — смена применяется сразу. */
    fun tankLiters(ctx: Context): Int = try {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_TANK, DEFAULT_TANK_L)
            .takeIf { it in TANK_RANGE_L } ?: DEFAULT_TANK_L
    } catch (e: Exception) {
        DEFAULT_TANK_L
    }

    fun setTankLiters(ctx: Context, liters: Int) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_TANK, liters.coerceIn(TANK_RANGE_L)).apply()
    }

    /** Для тестов. */
    fun resetForTests() {
        scope.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        listeners.clear()
        liveListeners.clear()
        liveJob = null
        data = null
        lastFreshTs = 0L
        tripView = null
        pollJob = null
        appContext = null
        desay = null
        vhal = null
    }

    private const val POLL_MS = 5000L
    /** Опрос передачи для живых подписчиков. */
    private const val LIVE_POLL_MS = 300L
    /** Не чаще — обновление живых подписчиков (10 кадров/с). */
    private const val LIVE_UI_MS = 100L
    /** Данные устарели: шина спит/сервис отвалился — двигателю не верим. */
    private const val FRESH_MS = 25_000L
    private const val TAG = "CarHub"
    /** Не чаще — внеочередной тик по падению оборотов. */
    private const val STOP_KICK_MS = 5000L
    /** Desay: зажигание выключено, ГУ в режиме питания 19 (TIMING). */
    private const val ACTION_POWER_HALF = "com.desaysv.power.half"
    private const val PREFS = "car_prefs"
    private const val KEY_TANK = "tankLiters"
    const val DEFAULT_TANK_L = 51
    val TANK_RANGE_L = 20..150
}
