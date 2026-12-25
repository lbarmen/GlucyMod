package tk.glucodata.mod.calreminder

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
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
import tk.glucodata.UiRefreshBus
import tk.glucodata.mod.aod.ModAodMarks
import tk.glucodata.mod.notify.ModTopNotify

/**
 * JugglucoNGmod, calibration reminder: the check, on our own thread, on every bump of upstream's
 * `UiRefreshBus.revision` - their GS1 driver bumps it with each new reading (and calibration changes bump it too). No
 * alarms, no wake lock, no network: with the phone asleep a reading still wakes it, and so this.
 *
 * Each bump: cheap checks in memory first ([CalReminderPolicy.gate]); the heavy part (their history and trend) at most
 * once per [CalReminderPolicy.HEAVY_GAP_MS]; while a reminder waits, every bump looks for a calibration typed since
 * (in memory once loaded). Bursts of bumps queue one check. Never throws into upstream's code. Since build 48 each check
 * also lifts our notifications that still hang ([ModTopNotify.lift]) and keeps the drop of the always-on block
 * ([CalDrop], [ModAodMarks]).
 */
object CalReminderWatcher {

    @Volatile
    private var executor: ScheduledExecutorService? = null
    private val queued = AtomicBoolean(false)
    private val stability = CalStability()
    private var stabilitySensor: String? = null
    private var lastHeavyMs = 0L
    private var lastReason: String? = null
    private var hourBucket = -1L
    private var heavyThisHour = 0
    private val aodDrop = CalDrop()

    @Synchronized
    fun start(context: Context) {
        if (executor != null) return
        val app = context.applicationContext
        try {
            val ex = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "ModCalReminder").apply { isDaemon = true } }
            executor = ex
            CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, t ->
                CalReminderLog.w("watch failed (${t.javaClass.simpleName})")
            }).launch {
                UiRefreshBus.revision.drop(1).collect { queue(app) }
            }
            ModAodMarks.calibrationDue = { nowMs -> dropLit(app, nowMs) }
            CalReminderLog.i("started")
        } catch (t: Throwable) {
            CalReminderLog.w("not started (${t.javaClass.simpleName})")
        }
    }

    private fun queue(app: Context) {
        val ex = executor ?: return
        if (!queued.compareAndSet(false, true)) return
        try {
            ex.execute {
                queued.set(false)
                check(app)
            }
        } catch (_: Throwable) {
            queued.set(false)
        }
    }

    /** "Show an example" of the settings window: a reminder at once with the current reading (6.2 without one). */
    fun sample(context: Context, done: (Boolean) -> Unit) {
        val app = context.applicationContext
        val run = Runnable {
            val ok = try {
                val now = System.currentTimeMillis()
                val sensor = runCatching { CalReminderInputs.sensor() }.getOrNull()
                val mmol = sensor?.let { runCatching { CalReminderInputs.reading(it.serial, now) }.getOrNull()?.mmol } ?: 6.2
                CalReminderNotifier.postReminder(app, CalDecision.Remind(CalKind.CHECK, CalLevel.MID, 3), mmol, sample = true)
            } catch (t: Throwable) {
                CalReminderLog.w("sample failed (${t.javaClass.simpleName})")
                false
            }
            CalReminderLog.i("sample shown=$ok")
            done(ok)
        }
        val ex = executor
        if (ex != null) ex.execute(run) else Thread(run, "ModCalReminderSample").start()
    }

    /** One look (our thread). Never throws. */
    private fun check(app: Context) {
        // before any way out: the pump's watchdog, which lifts them too, is silent while the pump is off
        ModTopNotify.lift(app)
        try {
            val s = CalReminderStore.settings(app)
            if (!s.enabled) {
                aodDrop.off()
                return note("off")
            }
            val sensor = CalReminderInputs.sensor() ?: run {
                aodDrop.off()
                return note("no sensor")
            }
            if (stabilitySensor != sensor.serial) {
                stability.reset()
                stabilitySensor = sensor.serial
                aodDrop.off()
            }
            val now = System.currentTimeMillis()
            var state = CalReminderStore.state(app, sensor.serial)

            // step 7 first: a calibration typed while the reminder is up
            if (state.pendingSinceMs > 0L) {
                val res = CalReminderPolicy.result(s, state, now, CalReminderInputs.points(sensor.serial))
                if (res != null) {
                    state = CalReminderStore.update(app, sensor.serial) { CalReminderPolicy.afterResult(s, it, res, now) }
                    val shown = when (res) {
                        is CalResult.Fine, is CalResult.Off -> CalReminderNotifier.postResult(app, res)
                        CalResult.NoCompare -> {
                            CalReminderNotifier.cancel(app)
                            false
                        }
                        CalResult.Expired -> false
                    }
                    CalReminderLog.i("result ${res.javaClass.simpleName} shown=$shown")
                }
            }

            // a reminder nobody answered (07.12): after the interval it is judged again, as if it had not been shown
            val minute = CalReminderNotifier.minuteOfDay()
            lookForDrop(s, sensor, state, now, minute)
            var repeat = false
            when (CalReminderRepeat.phase(s, state, now, minute)) {
                CalRepeatPhase.NONE -> {}
                CalRepeatPhase.WAIT -> return note("unanswered: repeat later")
                CalRepeatPhase.END -> {
                    CalReminderStore.update(app, sensor.serial) { CalReminderRepeat.end(it) }
                    return note("unanswered: no repeat (off, window or gap over)")
                }
                CalRepeatPhase.DUE -> repeat = true
            }
            val judged = if (repeat) CalReminderRepeat.base(state) else state

            val reason = CalReminderPolicy.gate(
                s, judged, now, minute, sensor.ok, sensor.ageHours,
            )
            if (reason != null) {
                if (repeat) dropOff(now, reason)
                if (reason == "sensor") return note("sensor ${sensor.why}")
                return note(if (repeat) "repeat: $reason" else reason)
            }
            if (judged.pendingSinceMs > 0L) return note("waiting")
            if (now - lastHeavyMs < CalReminderPolicy.HEAVY_GAP_MS) return
            lastHeavyMs = now
            countHeavy(now)

            val reading = CalReminderInputs.reading(sensor.serial, now) ?: run {
                stability.feed(now, false)
                return note("no reading")
            }
            val ok = reading.steady && CalReminderPolicy.inRange(reading.mmol, s)
            val streak = stability.feed(now, ok)
            if (!ok) return note(if (reading.why.isNotEmpty()) reading.why else "out of range")
            if (streak < s.stableChecks) return note("steady $streak/${s.stableChecks}")

            val all = CalReminderInputs.points(sensor.serial)
            // a calibration typed since the unanswered reminder: that was the answer - no repeat
            if (repeat && CalReminderRepeat.calibratedSince(state, all)) {
                CalReminderStore.update(app, sensor.serial) { CalReminderRepeat.end(it) }
                return note("unanswered: calibrated since, no repeat")
            }
            when (val d = CalReminderPolicy.choose(s, judged, now, reading.mmol, all)) {
                is CalDecision.Wait -> {
                    if (repeat) dropOff(now, d.reason)
                    note(if (repeat) "repeat: ${d.reason}" else d.reason)
                }
                is CalDecision.Remind -> {
                    val mark = CalReminderInputs.idMark()
                    val shown = CalReminderNotifier.postReminder(app, d, reading.mmol)
                    if (shown) {
                        CalReminderStore.update(app, sensor.serial) {
                            if (repeat) CalReminderRepeat.reshown(it, d.kind, d.level, now, mark)
                            else it.shown(d.kind, d.level, now, mark)
                        }
                        aodDrop.shown(now)
                        lastReason = null
                        CalReminderLog.i("remind ${d.kind} ${d.level} days=${d.daysSince}" + if (repeat) " (repeat)" else "")
                    } else {
                        note("remind ${d.kind} not shown: notifications off")
                    }
                }
            }
        } catch (t: Throwable) {
            note("check failed ${t.javaClass.simpleName}")
        }
    }

    /**
     * The drop of the always-on block ([CalDrop]), apart from the reminder's own rules: their count of steady checks,
     * their five minutes and their log line stay as they are. While a reminder waits the history and the trend are read
     * with each reading - an hour, the repeats included a few hours a day at most. A swiped reminder and a calibration
     * typed since: answered, though the rules above notice it only when the repeat is due. The repeat due: a lit drop
     * stays until the glucose moves or those rules say no ([dropOff]); one that is out comes back with the reminder
     * itself, so the history is not read for it till then.
     */
    private fun lookForDrop(s: CalReminderSettings, sensor: CalReminderInputs.Sensor, state: CalSensorState, now: Long, minute: Int) {
        val before = aodDrop.lit(now)
        try {
            val waits = sensor.ok && CalDrop.waits(s, state, now, minute) &&
                !(state.unansweredMs > 0L && CalReminderRepeat.calibratedSince(state, CalReminderInputs.points(sensor.serial)))
            val due = CalReminderRepeat.phase(s, state, now, minute) == CalRepeatPhase.DUE
            if (!waits || (due && !before)) {
                aodDrop.off()
            } else if (aodDrop.due(now)) {
                val reading = CalReminderInputs.reading(sensor.serial, now)
                aodDrop.look(now, reading != null && reading.steady && CalReminderPolicy.inRange(reading.mmol, s), s.stableMinutes)
            }
        } catch (t: Throwable) {
            aodDrop.off()
            CalReminderLog.w("drop not judged (${t.javaClass.simpleName})")
        }
        val after = aodDrop.lit(now)
        if (after != before) CalReminderLog.i(if (after) "drop on: steady again" else "drop off")
    }

    /** The repeat is due and its rules say no ([why]): no calibration is asked for now. */
    private fun dropOff(now: Long, why: String) {
        if (aodDrop.lit(now)) CalReminderLog.i("drop off: $why")
        aodDrop.off()
    }

    /**
     * The drop at a drawing: the last look, and the reminder still waits by its stored state - "Later", "Not today", the
     * reminder turned off and the end of its hours count at once, without waiting for the next reading.
     */
    private fun dropLit(app: Context, nowMs: Long): Boolean = aodDrop.lit(nowMs) &&
        CalDrop.waits(CalReminderStore.settings(app), CalReminderStore.currentState(app), nowMs, CalReminderNotifier.minuteOfDay(nowMs))

    /** Why nothing was shown - logged only when it changes (a reading a minute must not fill the log). */
    private fun note(reason: String) {
        if (reason == lastReason) return
        lastReason = reason
        CalReminderLog.i("wait: $reason")
    }

    /** The plan's battery check: heavy checks per hour, one line per hour (at most 12 expected). */
    private fun countHeavy(now: Long) {
        val bucket = now / CalReminderPolicy.HOUR_MS
        if (bucket != hourBucket) {
            if (hourBucket >= 0L) CalReminderLog.i("heavy checks last hour: $heavyThisHour")
            hourBucket = bucket
            heavyThisHour = 0
        }
        heavyThisHour++
    }
}

/**
 * Starts the reminder without a hook in upstream files: declared only in Common/src/mobileMod/AndroidManifest.xml, so it
 * runs in the phone `mod` build alone. onCreate stays cheap and never throws; the watcher starts after
 * Application.onCreate (posted to the main thread). Its own starter, not the pump's or the watch's: a failure of one does
 * not stop the others.
 */
class ModCalReminderStarter : ContentProvider() {
    override fun onCreate(): Boolean {
        try {
            val app = context?.applicationContext ?: return true
            Handler(Looper.getMainLooper()).post {
                try {
                    CalReminderWatcher.start(app)
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
        return true
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
                       sortOrder: String?): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
