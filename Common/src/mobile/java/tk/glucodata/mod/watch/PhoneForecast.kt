package tk.glucodata.mod.watch

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import tk.glucodata.Applic
import tk.glucodata.CurrentDisplaySource
import tk.glucodata.DisplayTrendSource
import tk.glucodata.MessageSender
import tk.glucodata.NightscoutCalibration
import tk.glucodata.NotificationPredictionAccess
import tk.glucodata.NotificationPredictionSeries
import tk.glucodata.Notify
import tk.glucodata.UiRefreshBus
import tk.glucodata.WidgetDisplaySource
import tk.glucodata.mod.aod.ModAodBlock
import tk.glucodata.settings.SettingsRegistry

/**
 * JugglucoNGmod, watch block (build 32, owner's word 03.12: "maybe just send the watch the same forecast?"): the phone's
 * own forecast line and active insulin to our watch face on every new reading, `/mod/forecast`
 * ([ModWatchMessages.Forecast]). The watch then draws the line the always-on display draws and does not compute one of
 * its own.
 *
 * **When.** Upstream's `UiRefreshBus.revision` (as [PumpIobPhone]) is only the trigger - other sensors, history,
 * journal and calibration bump it as well: a message goes only when the main sensor's current reading is newer than the
 * last one handled, and at most once a [ForecastSendRule.MIN_GAP_MS] (a reading inside that gap goes when it is over).
 * Bursts of revisions queue one check. Everything runs on our own thread: upstream's forecast skips the journal (meals,
 * insulin) on the main thread.
 *
 * **What.** The same call and inputs as the always-on display (`ModAodBlock.forecast`): upstream's
 * `NotificationPredictionAccess.buildPredictionSeries` over the 3-hour history with the live reading added
 * (`WidgetDisplaySource.resolveChartHistory` - the reading is stored a moment after the refresh), their main line of
 * it ([ForecastLine.primary]), the user's limits. The whole horizon goes (the face's 6-hour window shows 90 minutes).
 * The phone's active insulin ([PumpIobPhone]) rides along, so the watch has it with every reading.
 *
 * **Settings.** Forecast switched off - a message saying so (the watch draws no line). The notification chart's
 * forecast switched off - upstream's call answers nothing, so nothing is sent and the watch computes its own line, as
 * before build 32. Too little data - nothing.
 *
 * **To whom.** Only reachable watches that declare [ModWatchMessages.CAPABILITY_FORECAST] (an older watch app is not
 * woken by a path it does not know), only while the watch companion is on ([MessageSender.outgoingAllowed]). Never
 * through [WatchTicker]: a tick attempt there holds the battery, active insulin and "watch appeared" ticks back, and a
 * tick on the watch starts its heart rate hand-over and history check. The log has counts and codes, no glucose.
 */
object PhoneForecast {

    private const val WAIT_SECONDS = 10L

    /** The history the line is computed from: the always-on display's window. */
    private const val HISTORY_MS = 3L * 60L * 60L * 1000L

    /** Upstream's switch "forecast in the notification chart" (`NotificationPredictionOverlay`, private there). */
    private const val NOTIFICATION_CHART_KEY = "dashboard_prediction_notification_chart_enabled"

    private val rule = ForecastSendRule()
    private val queued = AtomicBoolean(false)

    @Volatile private var started = false
    private var executor: ScheduledExecutorService? = null

    /** The last "no watch takes it" was logged (once per change, not every minute). */
    private var noWatchLogged = false

    /** Starts the watch for new readings for the life of the process (from [ModWatchStarter]); a second call does nothing. */
    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext ?: context
        try {
            val ex = Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "ModForecast").apply { isDaemon = true }
            }
            executor = ex
            CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, t ->
                ModWatchLog.w("forecast watch failed: ${t.javaClass.simpleName}")
            }).launch {
                UiRefreshBus.revision.drop(1).collect { queue(app, 0L) }
            }
        } catch (t: Throwable) {
            ModWatchLog.w("forecast watch not started: ${t.javaClass.simpleName}")
        }
    }

    /** One check on our thread after [delayMs], unless one is queued already (it will see the newest reading). */
    private fun queue(context: Context, delayMs: Long) {
        val ex = executor ?: return
        if (!queued.compareAndSet(false, true)) return
        try {
            ex.schedule({
                queued.set(false)
                check(context)
            }, delayMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            queued.set(false)
        }
    }

    /** One look (our thread): a message when the main sensor has a new reading and the gap allows it. Never throws. */
    private fun check(context: Context) {
        try {
            if (!MessageSender.outgoingAllowed()) return
            val now = System.currentTimeMillis()
            val sensor = WidgetDisplaySource.resolveActiveSensorSerial()
            val current = CurrentDisplaySource.resolveCurrent(
                Notify.glucosetimeout, sensor, DisplayTrendSource.TREND_WINDOW_MS,
            ) ?: return
            when (val decision = rule.decide(current.timeMillis, now)) {
                ForecastSendRule.Decision.Skip -> return
                is ForecastSendRule.Decision.Later -> {
                    queue(context, decision.waitMs)
                    return
                }
                ForecastSendRule.Decision.Send -> Unit
            }
            // the watches first: without one that takes it the line is not computed at all
            val nodes = Tasks.await(
                Wearable.getCapabilityClient(context)
                    .getCapability(ModWatchMessages.CAPABILITY_FORECAST, CapabilityClient.FILTER_REACHABLE),
                WAIT_SECONDS, TimeUnit.SECONDS,
            ).nodes
            if (nodes.isEmpty()) {
                rule.handled(current.timeMillis)
                if (!noWatchLogged) ModWatchLog.i("forecast: no watch takes it")
                noWatchLogged = true
                return
            }
            noWatchLogged = false
            val iob = PumpIobPhone.forForecast(now)
            val forecast = build(context, current, sensor, now, iob?.let(PumpIobPhone::toMessage))
            if (forecast == null) {
                rule.handled(current.timeMillis)
                return
            }
            val data = ModWatchMessages.encodeForecast(forecast)
            val client = Wearable.getMessageClient(context)
            var sent = 0
            for (node in nodes) {
                try {
                    Tasks.await(client.sendMessage(node.id, ModWatchMessages.PATH_FORECAST, data), WAIT_SECONDS, TimeUnit.SECONDS)
                    sent++
                } catch (t: Throwable) {
                    ModWatchLog.w("forecast: node failed: ${t.javaClass.simpleName}")
                }
            }
            rule.sent(current.timeMillis, now)
            if (sent > 0) PumpIobPhone.forecastDelivered(iob)
            failureLogged = null
            ModWatchLog.i("forecast ${forecast.state}: $sent of ${nodes.size} n=${forecast.points.size}" +
                " lane=${forecast.lane} iob=${if (forecast.iob != null) 1 else 0}")
        } catch (t: Throwable) {
            // critic 32: Wear OS services missing on the phone fail every reading - one line until it changes
            val name = t.javaClass.simpleName
            if (failureLogged != name) ModWatchLog.w("forecast check failed: $name")
            failureLogged = name
        }
    }

    /** The failure last logged by [check]; `null` - none since the last message sent. */
    private var failureLogged: String? = null

    /**
     * The message for [current]: off when the forecast is switched off; `null` (nothing sent) when the notification
     * chart's forecast is off or the line is empty.
     */
    private fun build(
        context: Context,
        current: CurrentDisplaySource.Snapshot,
        sensor: String?,
        now: Long,
        iob: ModWatchMessages.PumpIob?,
    ): ModWatchMessages.Forecast? {
        val prefs = context.getSharedPreferences(SettingsRegistry.FILE, Context.MODE_PRIVATE)
        val isMmol = Applic.unit == 1
        val enabled = SettingsRegistry.PREDICTION_ENABLED.readBool(prefs)
        val chart = prefs.getBoolean(NOTIFICATION_CHART_KEY, true)
        when (ForecastLine.state(enabled, chart)) {
            ModWatchMessages.FORECAST_OFF -> return ModWatchMessages.Forecast(
                ModWatchMessages.FORECAST_OFF, now, isMmol, ModWatchMessages.LANE_AUTO, emptyList(),
                iob, AlarmRelay.leads(),
            )
            null -> return null
        }
        val sensorId = current.sensorId ?: sensor
        var viewMode = CurrentDisplaySource.resolveViewModeForSensor(sensorId)
        if (viewMode == 0) viewMode = current.viewMode
        val history = WidgetDisplaySource.resolveChartHistory(current, HISTORY_MS)
        val hasCalibration = NightscoutCalibration.hasCalibrationForViewMode(sensorId, viewMode)
        val range = ModAodBlock.range(isMmol)
        val series = NotificationPredictionAccess.buildPredictionSeries(
            context, history, isMmol, viewMode, hasCalibration, sensorId, range.low, range.high,
        )
        val line = ForecastLine.primary(
            series.map { s -> s.kind to s.points.map { ModWatchMessages.ForecastPoint(it.timestamp, it.value) } },
            viewMode,
        ) ?: return null
        return ModWatchMessages.Forecast(
            ModWatchMessages.FORECAST_ON, now, isMmol, line.first, line.second, iob, AlarmRelay.leads(),
        )
    }
}

/** What goes in a forecast message (pure, tested). */
object ForecastLine {

    /**
     * [ModWatchMessages.FORECAST_ON] when the forecast is [enabled] and upstream draws it in the notification chart
     * ([chart]); [ModWatchMessages.FORECAST_OFF] when switched off; `null` - nothing is sent (upstream's call answers
     * nothing with the chart's forecast off, and the watch keeps its own line).
     */
    fun state(enabled: Boolean, chart: Boolean): Int? = when {
        !enabled -> ModWatchMessages.FORECAST_OFF
        !chart -> null
        else -> ModWatchMessages.FORECAST_ON
    }

    /**
     * Of upstream's forecast lines ([series] - their kind and points) the main one, as the always-on display picks it
     * (`ModAodBlock.primaryForecast`, upstream's `NotificationChartDrawer.isPrimaryPrediction`): calibrated when there
     * is one, else raw in the raw view modes (1, 3) and auto in the others - with its lane code; `null` when it has
     * fewer than 2 usable points or does not start at a positive time.
     */
    fun primary(
        series: List<Pair<Int, List<ModWatchMessages.ForecastPoint>>>,
        viewMode: Int,
    ): Pair<Int, List<ModWatchMessages.ForecastPoint>>? {
        val raw = viewMode == 1 || viewMode == 3
        val picked = series.firstOrNull { it.first == NotificationPredictionSeries.KIND_CALIBRATED }
            ?.let { ModWatchMessages.LANE_CALIBRATED to it.second }
            ?: series.firstOrNull { it.first == if (raw) NotificationPredictionSeries.KIND_RAW else NotificationPredictionSeries.KIND_AUTO }
                ?.let { (if (raw) ModWatchMessages.LANE_RAW else ModWatchMessages.LANE_AUTO) to it.second }
            ?: return null
        val points = picked.second
            .filter { it.atMs > 0L && it.value.isFinite() && it.value > 0.1f }
            .sortedBy { it.atMs }
            .distinctBy { it.atMs }
            .take(ModWatchMessages.FORECAST_MAX_POINTS)
        val first = points.firstOrNull()?.atMs ?: return null
        val kept = points.filter { it.atMs - first <= ModWatchMessages.FORECAST_MAX_SPAN_SEC * 1000L }
        return if (kept.size >= 2) picked.first to kept else null
    }
}

/**
 * When a forecast message goes (pure, tested; used on one thread): only for a reading newer than the last one handled
 * (sent, or found with no watch to take it or nothing to send), and not within [MIN_GAP_MS] of the last message - a
 * reading inside the gap waits for its end ([Decision.Later]), so a second reading in one burst is not lost. A reading
 * more than [CLOCK_JUMP_MS] older than the last one handled counts as new (the phone's clock was set back).
 */
class ForecastSendRule {

    sealed class Decision {
        object Skip : Decision()
        object Send : Decision()
        data class Later(val waitMs: Long) : Decision()
    }

    /** The time of the last reading handled; 0 - none. */
    var lastBaseAtMs = 0L
        private set

    /** The phone time of the last message sent; 0 - none. */
    var lastSentAtMs = 0L
        private set

    fun decide(baseAtMs: Long, nowMs: Long): Decision {
        if (baseAtMs <= 0L) return Decision.Skip
        val newer = baseAtMs > lastBaseAtMs || lastBaseAtMs - baseAtMs > CLOCK_JUMP_MS
        if (!newer) return Decision.Skip
        val since = nowMs - lastSentAtMs
        if (lastSentAtMs != 0L && since in 0 until MIN_GAP_MS) return Decision.Later(MIN_GAP_MS - since)
        return Decision.Send
    }

    /** The reading at [baseAtMs] needs no message (no watch takes it, nothing to send). */
    fun handled(baseAtMs: Long) {
        lastBaseAtMs = baseAtMs
    }

    /** A message for the reading at [baseAtMs] went at [nowMs]. */
    fun sent(baseAtMs: Long, nowMs: Long) {
        lastBaseAtMs = baseAtMs
        lastSentAtMs = nowMs
    }

    companion object {
        /** At most one message in this long (readings come about once a minute). */
        const val MIN_GAP_MS = 30_000L

        /** A reading this much older than the last handled one: the clock was set back, it counts as new. */
        const val CLOCK_JUMP_MS = 10 * 60_000L
    }
}
