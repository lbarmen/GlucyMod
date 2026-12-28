package tk.glucodata.mod.watch

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import tk.glucodata.AlertDeliveryPolicy
import tk.glucodata.CurrentDisplaySource
import tk.glucodata.MessageSender
import tk.glucodata.Natives
import tk.glucodata.Notify
import tk.glucodata.UiRefreshBus
import tk.glucodata.WearAlertSync
import tk.glucodata.alerts.AlertActions
import tk.glucodata.alerts.AlertStateTracker
import tk.glucodata.alerts.AlertType
import tk.glucodata.alerts.QuietWindow
import tk.glucodata.alerts.SnoozeManager
import tk.glucodata.ui.AlarmActivityAccess
import tk.glucodata.ui.AlarmActivityHost
import tk.glucodata.ui.MobileAlarmActivityHost

/**
 * JugglucoNGmod, alarms together (build 43; the owner, 11.12: "it must be together"): the phone's alarms to the watch.
 * The phone decides; the watch repeats its alarm and vibrates until somebody stops it. Before that each of the two
 * worked out its alarms by itself, and they differed.
 *
 * **Beginning.** Without a hook: upstream asks a public one-slot registry for its alarm window at every delivery
 * (`AlarmActivityAccess`), and our [Host] in that slot answers with their own window's intent and looks at the extras
 * they put into it in the next main thread message. An alarm without a window (delivery "notification only") is found
 * by the checks: [OngoingAlert.find] at every `UiRefreshBus.revision`, and by its sound.
 *
 * **Going on** ([isGoing]): an ordinary alert - [OngoingAlert.isGoingOn]; "signal loss" (upstream opens no episode for
 * it) - until it is acknowledged or a new reading comes; a test - until it is stopped; "signal restored" and a custom
 * alert - while the phone rings. An alarm whose place a signal loss or the like took goes on again after it while
 * upstream's episode is alive ([AlarmRelayState.onIdle]).
 *
 * **Again** (the owner, 11.12: "until it is switched off"). The watch vibrates 5 minutes and is silent for one; an
 * alarm still going on then goes to it once more under a new number ([AlarmRelayState.onRecall]), whatever repeat is set
 * on the phone. Our own exact alarm wakes the phone for it ([AlarmRelayReceiver]), only while an alarm goes on: at a
 * signal loss no data refresh comes. Out of reach nothing comes and the watch stays silent.
 *
 * **End.** Upstream's acknowledgement of either side is kept in their `wear_alert_ack` preferences - our listener sees
 * it at once; everything else by the checks (every 5 s while an alarm is young, then at every data refresh). The
 * watch is told until it says it heard, up to half an hour.
 *
 * Messages: [AlarmRelayMessages]; to reachable watches with [AlarmRelayMessages.CAPABILITY_ALARM] (to every one of ours
 * when none declares it) and only with upstream's companion switch on. State on the main thread, sends on our own. The log has no alert kinds and values.
 * A failure of ours never touches upstream's alarm.
 */
object AlarmRelay {

    private const val WAIT_SECONDS = 10L

    /** Look again this long after a data refresh: the alert of a new reading may come a moment after it. */
    private const val SECOND_LOOK_MS = 3_000L

    /** While an alarm is going on and its last ring is younger than [WATCHED_MS], it is looked at this often. */
    private const val LOOK_MS = 5_000L
    private const val WATCHED_MS = 3 * 60_000L

    /** Our exact alarm comes this long after the time to tell the watch again. */
    private const val RECALL_SLACK_MS = 500L
    private const val REQUEST = 0x4d42

    /** A custom alert just begun: its sound may start a moment later. */
    private const val SOUND_GRACE_MS = 6_000L

    /** Upstream's acknowledgements, and the key of one's time in them (`WearAlertSync`, private there). */
    const val ACK_PREFS = "wear_alert_ack"
    const val ACK_KEY = "at_"

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "ModAlarmRelay").apply { isDaemon = true } }

    internal val state = AlarmRelayState()
    internal val outbox = AlarmOutbox()
    private val stamps = SendStamps()

    private var app: Context? = null

    @Volatile
    private var ready = false

    /** Kept here: SharedPreferences holds its listeners weakly. */
    private var ackListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    private val lookQueued = AtomicBoolean(false)

    private var noWatchLogged = false

    /** Tests put a recorder here instead of the Data Layer. */
    @Volatile
    internal var transport: (Context, ByteArray, String?) -> Unit = ::sendToWatches

    /** The time of the phone's last reading (0 - none); tests stand in for upstream's resolver. */
    @Volatile
    internal var lastReadingAt: () -> Long = { lastReadingAtMs() }

    /** The watch is told about the alarms (the mark in a tick and a forecast): its own ones wait for our word. */
    fun leads(): Boolean = ready && try {
        MessageSender.outgoingAllowed()
    } catch (_: Throwable) {
        false
    }

    /** On the main thread, behind `Application.onCreate` (from [ModWatchStarter]), once. Never throws. */
    fun start(context: Context) {
        if (ready) return
        val a = context.applicationContext ?: context
        app = a
        try {
            claim(a)
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == null || key.startsWith(ACK_KEY)) main.post { look() }
            }
            ackListener = listener
            a.getSharedPreferences(ACK_PREFS, Context.MODE_PRIVATE).registerOnSharedPreferenceChangeListener(listener)
            CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, t ->
                ModWatchLog.w("alarm relay watch failed: ${t.javaClass.simpleName}")
            }).launch {
                UiRefreshBus.revision.drop(1).collect { queueLook() }
            }
            ready = true
        } catch (t: Throwable) {
            ModWatchLog.w("alarm relay not started: ${t.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------------ the beginning: upstream's alarm window

    /** True while [claim] asks the registry whose entry is in the slot; main thread only. */
    private var probing = false
    private var probeHit = false

    /** Our entry in upstream's slot: their own window, and a look at what they put into its intent. */
    internal object Host : AlarmActivityHost {
        override fun newAlarmActivityIntent(context: Context): Intent {
            val intent = MobileAlarmActivityHost.newAlarmActivityIntent(context)
            try {
                onWindow(intent)
            } catch (_: Throwable) {
                // our code must not take upstream's alarm down
            }
            return intent
        }
    }

    private fun onWindow(intent: Intent) {
        if (Looper.myLooper() == Looper.getMainLooper() && probing) {
            probeHit = true
            return
        }
        // the extras are put in after we return; deliveries run in one main thread message, so the next one sees them
        main.post { onWindowIntent(intent) }
    }

    /** Puts [Host] into upstream's slot unless it is there. Main thread. */
    internal fun claim(context: Context) {
        try {
            probing = true
            probeHit = false
            AlarmActivityAccess.newIntent(context)
        } catch (_: Throwable) {
        } finally {
            probing = false
        }
        if (!probeHit) AlarmActivityAccess.register(Host)
    }

    private fun onWindowIntent(intent: Intent) {
        try {
            val kind = intent.getIntExtra(EXTRA_KIND, -1)
            val type = AlertType.fromId(kind) ?: return
            if (!ModWatchMessages.isStandardKind(kind)) return
            val custom = intent.getStringExtra(Notify.EXTRA_CUSTOM_ALERT_ID)?.takeIf { it.isNotEmpty() }
            val test = custom == null && AlertStateTracker.isManualTestActive(type)
            val now = System.currentTimeMillis()
            val ring = AlarmRelayState.Ring(
                kind, custom, test,
                presentedAtMs = intent.getLongExtra(WearAlertSync.EXTRA_PRESENTED_AT_MS, now),
                value = intent.getStringExtra(EXTRA_VALUE).orEmpty(),
                text = intent.getStringExtra(EXTRA_MESSAGE).orEmpty(),
                rate = intent.getFloatExtra(EXTRA_RATE, Float.NaN),
            )
            // an intent built for an alarm that is over by now (a late backup launch) begins nothing
            if (!isGoing(ring.kind, ring.custom, ring.test, ring.presentedAtMs, ring.presentedAtMs, false, now)) return
            if (state.onRing(ring)) tellAlarm("window")
        } catch (t: Throwable) {
            ModWatchLog.w("alarm relay: window not read: ${t.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------------ the checks

    private val secondLook = Runnable { look() }

    /** A data refresh (any thread): a look now and one a moment later. */
    private fun queueLook() {
        if (!lookQueued.compareAndSet(false, true)) return
        main.post {
            lookQueued.set(false)
            look()
            main.removeCallbacks(secondLook)
            main.postDelayed(secondLook, SECOND_LOOK_MS)
        }
    }

    private val watchLook = Runnable { look() }

    /** One look at the alarms (main thread). Never throws. */
    internal fun look() {
        val a = app ?: return
        try {
            claim(a)
            val now = System.currentTimeMillis()
            val found = try {
                OngoingAlert.find()
            } catch (_: Throwable) {
                null
            }
            state.going?.let { g ->
                if (!isGoing(g.kind, g.custom, g.test, g.begunAtMs, g.ringAtMs, g.resumed, now)) {
                    state.end(found, now)?.let { tellEnd(it) }
                }
            }
            // (an alert snoozed ahead of time is still found: it goes to no watch)
            if (!isSnoozed(found) && state.onFound(found, now)) {
                tellAlarm("found")
            } else if (state.onIdle(now) { episodeAlive(it.kind, it.begunAtMs) }) {
                tellAlarm("resumed")
            } else {
                val g = state.going
                if (g != null) {
                    val rings = state.onSound(soundOn(g.kind, g.custom), now)
                    val loud = state.onQuiet(quietNow(g, now), now)
                    if (rings || loud) tellAlarm(if (rings) "sound" else "quiet window over")
                    else if (state.onRecall(now)) tellAlarm("again")
                    else if (outbox.dueAtLook() && now - g.ringAtMs in 0..AlarmRelayState.MAX_RING_AGE_MS) transmit()
                } else if (outbox.dueAtLook() && endAwaited(now)) {
                    transmit()
                }
            }
            main.removeCallbacks(watchLook)
            val g = state.going
            if (g != null) {
                // (a test switched off on the phone: nothing tells us, and the watch should stop at once)
                if (g.test || now - g.ringAtMs < WATCHED_MS) main.postDelayed(watchLook, LOOK_MS)
            } else if (state.displaced != null) {
                main.postDelayed(watchLook, AlarmRelayState.RESUME_MS)
            }
        } catch (t: Throwable) {
            ModWatchLog.w("alarm relay look failed: ${t.javaClass.simpleName}")
        }
    }

    /** No alarm goes on and the watch has not heard yet that the last one is over. */
    private fun endAwaited(nowMs: Long): Boolean = state.going == null && !outbox.delivered &&
        outbox.message is AlarmRelayMessages.End && nowMs - state.endedAtMs in 0..AlarmRelayState.MAX_RING_AGE_MS

    private fun isSnoozed(kind: Int?): Boolean {
        val type = AlertType.fromId(kind ?: return false) ?: return false
        return SnoozeManager.isSnoozed(type)
    }

    /** Our exact alarm came: a look, and the next one while the alarm goes on - this look may have told nothing. */
    internal fun onWake() {
        look()
        val g = state.going ?: return
        if (AlarmRelayState.recalls(g, System.currentTimeMillis())) wakeForRecall()
    }

    /**
     * The alarm is still going on (see the class comment). [begunAtMs] - when it began, [ringAtMs] - its last ring;
     * [resumed] - upstream shows another one by now ([AlarmRelayState.onIdle]).
     */
    private fun isGoing(
        kind: Int, custom: String?, test: Boolean, begunAtMs: Long, ringAtMs: Long, resumed: Boolean, nowMs: Long,
    ): Boolean {
        val type = AlertType.fromId(kind) ?: return false
        return when {
            custom != null -> nowMs - ringAtMs in 0 until SOUND_GRACE_MS || soundOn(kind, custom)
            test -> Notify.isPresentedStandardAlert(kind) && AlertStateTracker.isManualTestActive(type) &&
                nowMs - begunAtMs < AlarmRelayState.MAX_RING_AGE_MS
            resumed -> episodeAlive(kind, begunAtMs)
            !Notify.isCurrentStandardAlert(kind) -> false
            type == AlertType.LOSS -> !WearAlertSync.shouldCloseAlarm(kind, begunAtMs) && lastReadingAtMs() <= begunAtMs
            type == AlertType.SIGNAL_RESTORED -> nowMs - ringAtMs in 0 until SOUND_GRACE_MS || soundOn(kind, null)
            else -> OngoingAlert.isGoingOn(type) && !SnoozeManager.isSnoozed(type)
        }
    }

    /** Upstream's episode of [kind], begun at [begunAtMs], is open and nobody stopped it, shown or not. */
    private fun episodeAlive(kind: Int, begunAtMs: Long): Boolean {
        val type = AlertType.fromId(kind) ?: return false
        return AlertStateTracker.isEpisodeActive(type) && !AlertStateTracker.isDismissed(type) &&
            !SnoozeManager.isSnoozed(type) && !WearAlertSync.shouldCloseAlarm(kind, begunAtMs)
    }

    private fun lastReadingAtMs(): Long = try {
        CurrentDisplaySource.resolveCurrent(Notify.glucosetimeout)?.timeMillis ?: 0L
    } catch (_: Throwable) {
        0L
    }

    /** The phone rings for this alarm ([OngoingAlert]: other sounds set the same native flag). */
    private fun soundOn(kind: Int, custom: String?): Boolean = try {
        Natives.getisalarm() && (custom != null || Notify.resolveAlertKind(-1) == kind)
    } catch (_: Throwable) {
        false
    }

    /** The quiet window takes this alarm's vibration away now, as upstream's `Notify.playringhier` decides. */
    private fun quietNow(g: AlarmRelayState.Going, nowMs: Long): Boolean = try {
        val window = QuietWindow.untilMs(nowMs) > 0L
        val through = AlertDeliveryPolicy.quietWindowBreakthroughAppliesTo(g.kind, QuietWindow.breakthroughScope()) &&
            AlertDeliveryPolicy.quietWindowBreaksThrough(g.begunAtMs, nowMs, QuietWindow.breakthroughMillis())
        AlertDeliveryPolicy.shouldSuppressVibration(window, QuietWindow.mode(), through)
    } catch (_: Throwable) {
        false
    }

    // ------------------------------------------------------------------ messages

    private val resend = Runnable { transmit() }

    /** The alarm going on to the watch, new or rung again ([why] - for the log). Main thread. */
    private fun tellAlarm(why: String) {
        val now = System.currentTimeMillis()
        state.going?.let { state.onQuiet(quietNow(it, now), now) }
        val g = state.going ?: return
        ModWatchLog.i("alarm relay: alarm ($why)")
        outbox.put(message(g, now))
        transmit()
        if (AlarmRelayState.recalls(g)) wakeForRecall() else dropWake()
        main.removeCallbacks(watchLook)
        main.postDelayed(watchLook, LOOK_MS)
    }

    private fun tellEnd(g: AlarmRelayState.Going) {
        ModWatchLog.i("alarm relay: over")
        outbox.put(AlarmRelayMessages.End(g.kind, g.id))
        transmit()
        dropWake()
    }

    /** Our exact alarm [AlarmRelayState.RECALL_MS] from now: the look that tells the watch again. */
    private fun wakeForRecall() {
        val a = app ?: return
        try {
            val manager = a.getSystemService(AlarmManager::class.java) ?: return
            val at = SystemClock.elapsedRealtime() + AlarmRelayState.RECALL_MS + RECALL_SLACK_MS
            val wake = PendingIntent.getBroadcast(
                a, REQUEST, Intent(a, AlarmRelayReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            try {
                manager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, wake)
            } catch (_: SecurityException) { // exact alarms not allowed: a few minutes late is better than none
                manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, wake)
            }
        } catch (t: Throwable) {
            ModWatchLog.w("alarm relay: not woken again: ${t.javaClass.simpleName}")
        }
    }

    private fun dropWake() {
        val a = app ?: return
        try {
            val wake = PendingIntent.getBroadcast(
                a, REQUEST, Intent(a, AlarmRelayReceiver::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            ) ?: return
            a.getSystemService(AlarmManager::class.java)?.cancel(wake)
            wake.cancel()
        } catch (t: Throwable) {
            ModWatchLog.w("alarm relay: wake not dropped: ${t.javaClass.simpleName}")
        }
    }

    private fun message(g: AlarmRelayState.Going, nowMs: Long) = AlarmRelayMessages.Alarm(
        kind = g.kind,
        id = g.id,
        ringAtMs = g.ringAtMs,
        sentAtMs = stamps.next(nowMs),
        test = g.test,
        custom = g.custom != null,
        quiet = g.quiet,
        snoozeMinutes = try {
            AlertActions.defaultSnoozeMinutes(g.kind, g.custom)
        } catch (_: Throwable) {
            AlarmRelayMessages.DEFAULT_SNOOZE_MINUTES
        },
        rate = g.rate,
        value = g.value,
        text = g.text,
    )

    /** The outbox's message to the watches; again later until one says it got it. Main thread. */
    private fun transmit() {
        main.removeCallbacks(resend)
        val a = app ?: return
        val message = outbox.message ?: return
        if (outbox.delivered) return
        send(a, message, null)
        outbox.sent()?.let { main.postDelayed(resend, it) }
    }

    private fun send(context: Context, message: AlarmRelayMessages.Message, nodeId: String?) {
        // stamped at every send: the watch counts the ring's age from it
        val fresh = if (message is AlarmRelayMessages.Alarm) {
            message.copy(sentAtMs = stamps.next(System.currentTimeMillis()))
        } else {
            message
        }
        val data = AlarmRelayMessages.encode(fresh)
        try {
            worker.execute {
                try {
                    transport(context, data, nodeId)
                } catch (t: Throwable) {
                    ModWatchLog.w("alarm relay: not sent: ${t.javaClass.simpleName}")
                }
            }
        } catch (t: Throwable) {
            ModWatchLog.w("alarm relay: not queued: ${t.javaClass.simpleName}")
        }
    }

    /** Our thread: to [nodeId], or to every reachable watch that takes it - to every watch of ours when none says so. */
    private fun sendToWatches(context: Context, data: ByteArray, nodeId: String?) {
        if (!MessageSender.outgoingAllowed()) return
        // the capability our watch app adds at run time may be lost or late; an older app drops a path it does not know
        val ids = nodeId?.let { listOf(it) }
            ?: reachable(context, AlarmRelayMessages.CAPABILITY_ALARM).ifEmpty {
                reachable(context, ModWatchMessages.CAPABILITY_WATCH)
            }
        if (ids.isEmpty()) {
            if (!noWatchLogged) ModWatchLog.i("alarm relay: no watch takes it")
            noWatchLogged = true
            return
        }
        noWatchLogged = false
        val client = Wearable.getMessageClient(context)
        var sent = 0
        for (id in ids) {
            try {
                Tasks.await(client.sendMessage(id, AlarmRelayMessages.PATH_ALARM, data), WAIT_SECONDS, TimeUnit.SECONDS)
                sent++
            } catch (t: Throwable) {
                ModWatchLog.w("alarm relay: node failed: ${t.javaClass.simpleName}")
            }
        }
        ModWatchLog.i("alarm relay: sent to $sent of ${ids.size}")
    }

    private fun reachable(context: Context, capability: String): List<String> = Tasks.await(
        Wearable.getCapabilityClient(context).getCapability(capability, CapabilityClient.FILTER_REACHABLE),
        WAIT_SECONDS, TimeUnit.SECONDS,
    ).nodes.map { it.id }

    // ------------------------------------------------------------------ the watch speaks (listener thread)

    /** One message of ours from the watch [nodeId]; true when the path is an alarm one. */
    fun onMessage(path: String, data: ByteArray?, nodeId: String): Boolean {
        when (path) {
            AlarmRelayMessages.PATH_GOT -> AlarmRelayMessages.decodeGot(data)?.let { got ->
                main.post {
                    if (outbox.got(got)) {
                        main.removeCallbacks(resend)
                        ModWatchLog.i("alarm relay: watch got it")
                    }
                }
            }
            AlarmRelayMessages.PATH_ASK -> AlarmRelayMessages.decodeAsk(data)?.let { ask -> main.post { answer(ask, nodeId) } }
            AlarmRelayMessages.PATH_ACT -> AlarmRelayMessages.decodeAct(data)?.let { act -> main.post { act(act) } }
            else -> return false
        }
        return true
    }

    /**
     * "My calculation wants an alarm": the alarm going on here, or "no alarm" - but only while this phone has a fresh
     * reading ([answersNoAlarm]). Without one the phone cannot know (a sensor read by the watch, readings not reaching
     * the phone while messages do): no answer, and the watch lets its own alarm go when its wait of 30 s ends. At a loss
     * of the signal the reading is never fresh, dismissed here or not: that the user has answered it the watch knows
     * itself, by the time of its own last reading (`PhoneLeadRules.NO_READINGS`), and does not ask.
     */
    private fun answer(ask: AlarmRelayMessages.Ask, nodeId: String) {
        val a = app ?: return
        look()
        val now = System.currentTimeMillis()
        val g = state.going?.takeIf { now - it.ringAtMs in 0..AlarmRelayState.MAX_RING_AGE_MS }
        // a kind on pause here (our alert pause sets upstream's snooze) gets "no alarm" whatever the reading's age: the
        // pause reaches the watch only through this answer (critic of 25.12)
        val paused = try {
            AlertType.fromId(ask.kind)?.let { SnoozeManager.isSnoozed(it) } == true
        } catch (_: Throwable) {
            false
        }
        if (g == null && !paused && !answersNoAlarm(lastReadingAt(), now)) {
            ModWatchLog.i("alarm relay: asked, no alarm but no fresh reading here: no answer, the watch decides")
            return
        }
        ModWatchLog.i("alarm relay: asked, " + if (g != null) "alarm" else "no alarm")
        send(a, if (g != null) message(g, now) else AlarmRelayMessages.None(ask.kind, stamps.next(now)), nodeId)
    }

    /**
     * "No alarm" may go to the watch: the phone's last reading at [lastReadingAtMs] (0 - none) is fresh at [nowMs] -
     * not older than upstream's own limit of a current reading (`Notify.glucosetimeout`, 5.5 min), and not from the
     * future beyond a minute of clock slack.
     */
    internal fun answersNoAlarm(lastReadingAtMs: Long, nowMs: Long): Boolean =
        lastReadingAtMs > 0L && nowMs - lastReadingAtMs in -FRESH_SLACK_MS..Notify.glucosetimeout

    /** A reading this much "in the future" (the sensor's clock against the phone's) still counts as fresh. */
    private const val FRESH_SLACK_MS = 60_000L

    /** "Snooze" or "Dismiss" on the watch of a test or a custom alarm: as upstream's own button here. */
    private fun act(act: AlarmRelayMessages.Act) {
        try {
            val g = state.going
            // (the watch may have answered the number before: the alarm was told again meanwhile)
            if (g == null || act.id !in g.begunAtMs..g.id || g.ordinary) {
                ModWatchLog.i("alarm relay: late button ignored")
                return
            }
            val type = AlertType.fromId(g.kind) ?: return
            // a test that is no longer one: the button must not acknowledge a real alert of its kind
            if (g.custom == null && !AlertStateTracker.isManualTestActive(type)) return
            AlertActions.handle(g.kind, g.custom, act.snoozeMinutes.takeIf { act.action == AlarmRelayMessages.ACTION_SNOOZE })
            AlarmActivityAccess.acknowledge(g.kind)
            ModWatchLog.i("alarm relay: stopped from the watch")
            look()
        } catch (t: Throwable) {
            ModWatchLog.w("alarm relay: button failed: ${t.javaClass.simpleName}")
        }
    }

    /** Our watch app became reachable: an alarm still going on, or its end, goes to it (again). Any thread. */
    fun onWatchAppeared() {
        main.post {
            val a = app ?: return@post
            val now = System.currentTimeMillis()
            val g = state.going
            if (g == null) {
                // "over" that never got there
                if (endAwaited(now)) {
                    outbox.message?.let { outbox.put(it) }
                    transmit()
                }
                return@post
            }
            if (now - g.ringAtMs !in 0..AlarmRelayState.MAX_RING_AGE_MS) return@post
            outbox.put(message(g, now))
            transmit()
        }
    }

    /** The extras of upstream's `Notify.buildAlarmActivityIntent`. */
    const val EXTRA_KIND = "EXTRA_ALERT_TYPE_ID"
    const val EXTRA_VALUE = "EXTRA_GLUCOSE_VAL"
    const val EXTRA_MESSAGE = "EXTRA_ALARM_MESSAGE"
    const val EXTRA_RATE = "EXTRA_RATE"

    internal fun resetForTest(context: Context?) {
        main.removeCallbacksAndMessages(null)
        dropWake()
        state.resetForTest()
        app = context
        ready = false
        transport = ::sendToWatches
        lastReadingAt = { lastReadingAtMs() }
    }
}

/** Our exact alarm while an alarm goes on ([AlarmRelay]); declared only in Common/src/mobileMod/AndroidManifest.xml. */
class AlarmRelayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            // the message goes out on our own thread, after this is done
            (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JugglucoNGmod:alarmrelay")?.acquire(WAKE_MS)
        } catch (t: Throwable) {
            ModWatchLog.w("alarm relay: not kept awake: ${t.javaClass.simpleName}")
        }
        try {
            AlarmRelay.onWake()
        } catch (t: Throwable) {
            ModWatchLog.w("alarm relay: wake failed: ${t.javaClass.simpleName}")
        }
    }

    private companion object {
        const val WAKE_MS = 15_000L
    }
}
