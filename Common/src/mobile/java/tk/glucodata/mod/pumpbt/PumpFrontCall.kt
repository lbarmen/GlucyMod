package tk.glucodata.mod.pumpbt

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tk.glucodata.mod.carelink.CareLinkClock
import tk.glucodata.mod.carelink.PumpSourceSwitch
import tk.glucodata.mod.notify.ModTopNotify
import tk.glucodata.mod.pumpbt.ble.PumpLinkRules
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The Bluetooth helper as the decision needs it ([ModBtHelper.frontHelper]). */
internal data class FrontHelper(
    /** Installed and signed like us. */
    val installed: Boolean = false,
    /** The page's switch "Restart Bluetooth automatically". */
    val on: Boolean = true,
    /** A cycle runs now, whoever asked for it. */
    val restarting: Boolean = false,
    /** Restarts of the present case so far. */
    val tries: Int = 0,
    /** The last of them did not restart Bluetooth at all. */
    val failed: Boolean = false,
    /** Why the insurance does not work ([ModBtHelperRules.frontTrouble]): told when the case is over. */
    val trouble: ModBtHelperRules.Fail? = null,
)

/** What the call shows: the notification ([PumpBtNotifier.showFront]) and the window's card. */
internal data class FrontLook(
    /** The restarts were done and did not help: stop the other app first. */
    val notHelped: Boolean = false,
    /** "Restart Bluetooth" does it; else the person does it in the Bluetooth settings. */
    val canRestart: Boolean = false,
    val restarting: Boolean = false,
    /** OMRON connect is installed: named as the likely one. */
    val omron: Boolean = false,
    /** A pairing is under way: it goes on after the restart. */
    val pairing: Boolean = false,
    /** Nobody is called, the helper restarts Bluetooth in a moment: the window says just that. */
    val byItself: Boolean = false,
    /** Nobody is called, the pump is connected and works: no card in the window either. */
    val pumpWorks: Boolean = false,
)

/** Everything [PumpFrontRules.decide] looks at. */
internal data class FrontFacts(
    val sourceOn: Boolean,
    /** Another app's server lies in front of ours by the link's last judgement. */
    val front: Boolean,
    val bondLost: Boolean,
    val pairing: Boolean,
    /** Connected to our server, or gone a moment ago and what lies in front not looked at again yet. */
    val pumpPresent: Boolean,
    val helper: FrontHelper,
    /** How long the server has been in front with the helper free to act, in this process. */
    val waitedMs: Long,
)

/**
 * JugglucoNGmod, build 48 (the owner, 25.12): the rules of [PumpFrontCall] - no Android here, JVM tests reach them all.
 * In one line: silent while the helper can mend it by itself, never silent when it cannot.
 */
internal object PumpFrontRules {

    /** The round while a case lasts, and how often the call sounds. */
    const val TICK_MS = 60_000L

    /**
     * The round while nobody is called and nothing is about to come: the pump works (for hours, perhaps), or the pairing
     * is lost (all night). The link tells when either ends; this one is only in case that is missed.
     */
    const val SLOW_TICK_MS = 5 * 60_000L

    /** A round a little early still sounds; two rounds from different places never both do. */
    const val RING_MIN_MS = 50_000L

    /** "Pause 1 h": the sound only. */
    const val PAUSE_MS = 60 * 60_000L

    /**
     * The helper is waited for in silence this long with the pump away: two restarts take about a minute and a half, so
     * by then something is stuck (a timer that sleeps with the phone, a check that is always busy).
     */
    const val WAIT_LIMIT_MS = 5 * 60_000L

    enum class State {
        /** The pump source is off: nothing to call for, the case ends. */
        SOURCE_OFF,

        /** The pairing is lost: its own notification says what to do. */
        BOND_LOST,

        /** The helper is restarting Bluetooth right now. */
        RESTARTING,

        /**
         * A case, but nothing in front at this moment: Bluetooth off, or our server not judged yet. Not the end - only
         * the link's judgement "our services are the first" is.
         */
        NOT_JUDGED,

        /**
         * The pump is connected and works: nobody is told to break that. Nor could the call end by itself then - our
         * server's place is not looked at again while the pump is there. When it leaves, the helper or the person.
         */
        WAIT_PUMP,

        /** The helper restarts Bluetooth at the next check. */
        WAIT_HELPER,

        CALL,
    }

    /** Why the person is needed ([line] - for the journal). */
    enum class Why(val line: String) {
        PAIRING("a pairing is under way, the helper does not touch it"),
        NO_HELPER("no Bluetooth helper of ours installed"),
        HELPER_OFF("the automatic restart is switched off"),
        FAILED("the helper could not restart Bluetooth"),
        NOT_HELPED("the helper's restarts did not help"),
        WAITED("no restart came for ${WAIT_LIMIT_MS / 60_000} min with the pump away"),
    }

    data class Decision(val state: State, val why: Why? = null)

    /** Whom to call. In doubt - the person. */
    fun decide(f: FrontFacts): Decision = when {
        !f.sourceOn -> Decision(State.SOURCE_OFF)
        // paired anew after a loss: the pairing would fail the same way, so it is called for like a first one
        f.bondLost && !f.pairing -> Decision(State.BOND_LOST)
        // before "nothing in front": our own restart takes the front away for a moment
        f.helper.restarting -> Decision(State.RESTARTING)
        !f.front -> Decision(State.NOT_JUDGED)
        f.pumpPresent -> Decision(State.WAIT_PUMP)
        f.pairing -> Decision(State.CALL, Why.PAIRING)
        !f.helper.installed -> Decision(State.CALL, Why.NO_HELPER)
        !f.helper.on -> Decision(State.CALL, Why.HELPER_OFF)
        f.helper.failed -> Decision(State.CALL, Why.FAILED)
        f.helper.tries >= ModBtHelperRules.HELPER_TRIES -> Decision(State.CALL, Why.NOT_HELPED)
        f.waitedMs >= WAIT_LIMIT_MS -> Decision(State.CALL, Why.WAITED)
        else -> Decision(State.WAIT_HELPER)
    }

    /**
     * What the call of [d] says, or the window when nobody is called. The button restarts Bluetooth whenever the helper
     * is there, also with its automatic restart switched off (that is the person's own press); not after a restart that
     * did not work at all.
     */
    fun look(d: Decision, h: FrontHelper, omron: Boolean): FrontLook {
        val can = h.installed && !h.failed
        return FrontLook(
            notHelped = can && h.tries >= ModBtHelperRules.HELPER_TRIES, canRestart = can, restarting = h.restarting, omron = omron,
            pairing = d.why == Why.PAIRING, byItself = d.state == State.WAIT_HELPER, pumpWorks = d.state == State.WAIT_PUMP,
        )
    }

    /** The call sounds now: never yet, [RING_MIN_MS] since the last time, or the clock went back. */
    fun ringDue(lastRingMs: Long?, nowMs: Long): Boolean =
        ModBtHelperRules.since(nowMs, lastRingMs)?.let { it >= RING_MIN_MS } ?: true

    /** The pause's end while it lasts; null - none. One further away than a pause is long: the clock went back. */
    fun pausedUntil(untilMs: Long?, nowMs: Long): Long? = untilMs?.takeIf { nowMs < it && it - nowMs <= PAUSE_MS }
}

/**
 * JugglucoNGmod, build 48: another app's Bluetooth server in front of ours - a case, from the link's first such judgement
 * to its judgement "our services are the first" ([judged]). Until build 47 the person was told at once and only once,
 * although the helper usually mends it within a minute, and nobody was told again when it did not. Now
 * [PumpFrontRules.decide] is asked at every change ([check]: the front, a pairing, the pump coming and leaving, the bond,
 * the helper's cycle) and every minute; when the person is needed, the call sounds once a minute until the cause is gone,
 * also after a swipe, and goes by itself.
 *
 * The minute is an exact alarm of its own: a delayed message of a Handler stands still while the phone sleeps, and with it
 * the link's re-check of our server's place - a round does an overdue one too ([PumpBtSource.frontTick]).
 *
 * Kept between processes (own preferences): when the case began, the last ring, the rings, the pause. The restarts are
 * counted by [ModBtHelper] in its own file. Everything here runs on one thread of its own ([worker]): the decision reads
 * files and packages, and one thread means two events cannot ring twice.
 */
internal object PumpFrontCall {

    const val ACTION_TICK = "tk.glucodata.mod.pumpbt.FRONT_TICK"
    const val ACTION_RESTART = "tk.glucodata.mod.pumpbt.FRONT_RESTART"
    const val ACTION_PAUSE = "tk.glucodata.mod.pumpbt.FRONT_PAUSE"
    internal const val REQUEST_CODE = 1_947_021

    private const val PREFS = "mod_pumpbt_front"
    private const val K_SINCE = "since"
    private const val K_RANG_AT = "rangAt"
    private const val K_RINGS = "rings"
    private const val K_PAUSED = "pausedUntil"

    private const val WAKE_TAG = "JugglucoNGmod:front"

    /**
     * A round keeps the phone awake this long: the re-check opens our server anew, is answered in a part of a second, and
     * [AFTER_RECHECK_MS] later the call is decided and sounds. The helper's restart holds the phone by itself.
     */
    private const val WAKE_MS = 5_000L

    /** A round decides this much later than it asked for the re-check: no ring for a cause that has just gone. */
    internal const val AFTER_RECHECK_MS = 2_000L

    /**
     * The pump has just left: what lies in front may have gone hours ago - our server's place was not looked at while it
     * was there. The link looks now ([PumpLinkRules.FRONT_PUMP_LEFT_MS]); not answered by then - decided without it.
     */
    internal const val AFTER_PUMP_LEFT_MS = PumpLinkRules.FRONT_PUMP_LEFT_MS + AFTER_RECHECK_MS

    // tests put their own
    @Volatile internal var elapsed: () -> Long = { SystemClock.elapsedRealtime() }
    @Volatile internal var helper: (Context) -> FrontHelper = { ModBtHelper.frontHelper(it) }
    @Volatile internal var restart: (Context) -> Boolean = { ModBtHelper.restartAsked(it) }
    @Volatile internal var begins: (Context) -> Unit = { ModBtHelper.frontBegins(it) }
    @Volatile internal var pumpPresent: () -> Boolean = { PumpBtSource.pumpPresent }
    @Volatile internal var tellTrouble: (Context, ModBtHelperRules.Fail) -> Unit = { c, f -> ModBtHelper.troubleNotice(c, f) }

    /** The person is being called: the notification, also while its sound is paused ([PumpHands]). */
    @Volatile var calling = false
        private set

    private val _look = MutableStateFlow<FrontLook?>(null)

    /** For the window's card while a server lies in front; null - not decided yet, the helper is being asked. */
    val look: StateFlow<FrontLook?> = _look.asStateFlow()

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "ModPumpFrontCall").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    /** elapsedRealtime of the alarm set in this process; null - none. Under [alarmLock]: the receiver sets it too. */
    private var armedFor: Long? = null
    private var armedSlow = false
    private val alarmLock = Any()
    private var wake: PowerManager.WakeLock? = null

    // the worker's thread
    /** Since when (elapsedRealtime) the server is in front with the helper free to act; null - it is not so. */
    private var waitingFrom: Long? = null
    /** What is wrong with the helper, as last seen with the server in front. */
    private var helperTrouble: ModBtHelperRules.Fail? = null
    /** The pump was there at the last look. */
    private var pumpWas = false
    /** It has just left: until then (elapsedRealtime) the link's look at our server's place is waited for; null - not. */
    private var lookUntil: Long? = null
    /** What the last silent or sounding post showed; null - nothing shown since it was last taken away. */
    private var posted: Posted? = null
    private var postedAt = 0L
    /** The last decision written to the journal: one line per change, not per minute. */
    private var told: PumpFrontRules.Decision? = null
    private var notShownTold = false

    private data class Posted(val look: FrontLook, val pausedUntilMs: Long?)

    // MARK: - Events (any thread)

    /** Something the decision looks at has changed. */
    fun check(context: Context) {
        val app = context.applicationContext
        onWorker { round(app) }
    }

    /** The link judged where our services stand: [foreign] - behind another app's; else the case is over. */
    fun judged(context: Context, foreign: Boolean) {
        if (!foreign) return ended(context, "our services are the first")
        val app = context.applicationContext
        onWorker {
            lookUntil = null
            round(app)
        }
    }

    /** The case is over for another reason than the source's switch ([why] - for the journal). */
    fun ended(context: Context, why: String) {
        val app = context.applicationContext
        onWorker {
            val p = prefs(app)
            if (p.contains(K_SINCE)) end(app, p, why) else quiet(app)
        }
    }

    /** "Restart Bluetooth" of the notification or the window. Main thread. */
    fun restartPressed(context: Context) {
        val app = context.applicationContext
        if (!restart(app)) PumpBtLog.i("restart asked while one runs")
        // the notification says "Restarting..." at once, so that it is not pressed twice
        check(app)
    }

    /** "Mute 1 h": the sound goes off, the notification stays and says when it is back. */
    fun pausePressed(context: Context) {
        val app = context.applicationContext
        onWorker {
            val p = prefs(app)
            if (!p.contains(K_SINCE)) return@onWorker
            val until = CareLinkClock.now() + PumpFrontRules.PAUSE_MS
            p.edit().putLong(K_PAUSED, until).commit()
            journal(app, "front: the person paused the sound for ${PumpFrontRules.PAUSE_MS / 60_000} min")
            round(app)
        }
    }

    /** The alarm: the next one first (the chain never breaks), an overdue re-check of our server's place, the decision. */
    fun tick(context: Context) {
        val app = context.applicationContext
        hold(app)
        if (PumpSourceSwitch.bluetoothOn(app)) arm(app, force = true)
        PumpBtSource.frontTick()
        main.postDelayed({ check(app) }, AFTER_RECHECK_MS)
    }

    // MARK: - The worker

    private fun onWorker(block: () -> Unit) {
        worker.execute {
            try {
                block()
            } catch (t: Throwable) {
                PumpBtLog.w("pump call not decided (${t.javaClass.simpleName})")
                // the window does not wait for a decision that does not come
                if (_look.value == null) _look.value = FrontLook()
            }
        }
    }

    private fun round(app: Context) {
        val p = prefs(app)
        val source = PumpBtSource.state.value
        val front = source.link.front != null
        val on = PumpSourceSwitch.bluetoothOn(app)
        val now = CareLinkClock.now()
        if (!p.contains(K_SINCE)) {
            if (!front || !on) return quiet(app)
            // before the helper is asked: a case closed by the source's switch or by "call the pump anyway" left its count
            begins(app)
            helperTrouble = null
            p.edit().putLong(K_SINCE, now).remove(K_RINGS).remove(K_PAUSED).commit()
            journal(app, "front: another app's Bluetooth server is in front of ours - the case begins")
        }
        // a helper that cannot be looked up counts as none: the person is called
        val h = try {
            helper(app)
        } catch (t: Throwable) {
            PumpBtLog.w("helper not looked up for the pump call (${t.javaClass.simpleName})")
            FrontHelper()
        }
        // nothing in front any more: the helper's own file is cleared about now, what was wrong before is still to be told
        if (front) helperTrouble = h.trouble
        val there = pumpPresent()
        // asked at every look, also with the pump there: that is how its leaving is seen
        val left = justLeft(app, there, front)
        val present = there || left
        val pairing = PumpBtWindow.pairing(source.link)
        val facts = FrontFacts(
            sourceOn = on, front = front, bondLost = source.bondLost, pairing = pairing, pumpPresent = present, helper = h,
            // the helper leaves a connected pump, a pairing and a lost bond alone: that is no wait for it
            waitedMs = waited(front, present || pairing || source.bondLost, h.restarting),
        )
        val d = PumpFrontRules.decide(facts)
        val look = PumpFrontRules.look(d, h, PumpLinkRules.OMRON_CONNECT in source.foreignApps).let {
            // a restart nobody was called for: the window goes on saying that it is done by itself, or nothing at all
            if (d.state == PumpFrontRules.State.RESTARTING) {
                it.copy(byItself = _look.value?.byItself == true, pumpWorks = _look.value?.pumpWorks == true)
            } else {
                it
            }
        }
        _look.value = look
        if (d.state == PumpFrontRules.State.SOURCE_OFF) {
            helperTrouble = null // no pump, no insurance to mend
            return end(app, p, "the pump is switched off in the app")
        }
        tell(app, d)
        when (d.state) {
            PumpFrontRules.State.CALL -> {
                calling = true
                call(app, p, look, now)
                arm(app)
            }
            PumpFrontRules.State.RESTARTING -> {
                // only what hangs changes: a restart the person was not called for stays silent
                if (posted != Posted(look, null) && PumpBtNotifier.shown(app, PumpBtAlertKind.FOREIGN_SERVER)) {
                    post(app, p, look, null, now, ring = false)
                }
                arm(app)
            }
            PumpFrontRules.State.NOT_JUDGED -> {
                hide(app)
                disarm(app)
            }
            PumpFrontRules.State.WAIT_PUMP, PumpFrontRules.State.BOND_LOST -> {
                hide(app)
                arm(app, slow = lookUntil == null)
            }
            else -> {
                hide(app)
                arm(app)
            }
        }
    }

    /**
     * The pump [there] a moment ago is gone and another app's server was [front] of ours before: true until the link has
     * looked again ([judged]) or [AFTER_PUMP_LEFT_MS] passed. The phone is kept awake for it.
     */
    private fun justLeft(app: Context, there: Boolean, front: Boolean): Boolean {
        val e = elapsed()
        if (there || !front) {
            lookUntil = null
        } else if (pumpWas) {
            hold(app)
            lookUntil = e + AFTER_PUMP_LEFT_MS
            main.postDelayed({ check(app) }, AFTER_PUMP_LEFT_MS)
        } else if (lookUntil?.let { e < it } == false) {
            lookUntil = null
        }
        pumpWas = there
        return lookUntil != null
    }

    /**
     * How long the server has been in front and nothing [held] the helper back; our own restart in between does not begin
     * it anew.
     */
    private fun waited(front: Boolean, held: Boolean, restarting: Boolean): Long {
        val e = elapsed()
        if (held || (!front && !restarting)) waitingFrom = null
        else if (front && waitingFrom == null) waitingFrom = e
        return waitingFrom?.let { e - it } ?: 0L
    }

    private fun call(app: Context, p: SharedPreferences, look: FrontLook, now: Long) {
        val paused = PumpFrontRules.pausedUntil(p.long(K_PAUSED), now)
        if (paused == null && p.contains(K_PAUSED)) {
            p.edit().remove(K_PAUSED).commit()
            journal(app, "front: the pause is over")
        }
        if (paused == null && PumpFrontRules.ringDue(p.long(K_RANG_AT), now)) {
            if (post(app, p, look, null, now, ring = true)) {
                val rings = p.getInt(K_RINGS, 0) + 1
                p.edit().putLong(K_RANG_AT, now).putInt(K_RINGS, rings).commit()
                notShownTold = false
                if (rings == 1) journal(app, "front: the first call sounded, again every minute until it is over")
                // counted from this sound: the next round is the next one
                arm(app, force = true)
            } else if (!notShownTold) {
                notShownTold = true
                journal(app, "front: the call was not shown (notifications or the pump channels off)")
            }
            return
        }
        // silent: a new text, or the pause's one hangs for long and sinks among the others ([ModTopNotify] lifts only its
        // own channels); swiped away during the pause it stays away until the pause ends or Bluetooth is restarted
        val sunk = ModBtHelperRules.noticeDue(postedAt, now, ModTopNotify.LIFT_MS)
        if (posted != Posted(look, paused) || (sunk && PumpBtNotifier.shown(app, PumpBtAlertKind.FOREIGN_SERVER))) {
            post(app, p, look, paused, now, ring = false)
        }
    }

    private fun post(app: Context, p: SharedPreferences, look: FrontLook, pausedUntilMs: Long?, now: Long, ring: Boolean): Boolean {
        val shown = PumpBtNotifier.showFront(app, look, pausedUntilMs, p.getLong(K_SINCE, now), now, ring)
        if (shown) {
            posted = Posted(look, pausedUntilMs)
            postedAt = now
        }
        return shown
    }

    /** A line per change of what is being done; the restart itself and the moments without a judgement are the helper's. */
    private fun tell(app: Context, d: PumpFrontRules.Decision) {
        val line = when (d.state) {
            PumpFrontRules.State.CALL -> "front: calling the person - ${d.why?.line}"
            PumpFrontRules.State.WAIT_PUMP -> "front: the pump is connected and works - nobody is called, looked at again when it leaves"
            PumpFrontRules.State.WAIT_HELPER -> "front: the helper restarts Bluetooth by itself, the person is not called"
            PumpFrontRules.State.BOND_LOST -> "front: the pairing is lost - its own notification says what to do"
            else -> return
        }
        if (d == told) return
        told = d
        journal(app, line)
    }

    private fun hide(app: Context) {
        calling = false
        posted = null
        PumpBtNotifier.cancel(app, PumpBtAlertKind.FOREIGN_SERVER)
    }

    /** No case: nothing hangs (one of a process that died may) and no alarm. */
    private fun quiet(app: Context) {
        waitingFrom = null
        // of this case: the next one begins with a judgement of its own, whenever the pump left
        pumpWas = false
        lookUntil = null
        told = null
        hide(app)
        disarm(app)
    }

    private fun end(app: Context, p: SharedPreferences, why: String) {
        val min = ((CareLinkClock.now() - p.getLong(K_SINCE, 0L)) / 60_000).coerceAtLeast(0L)
        val rings = p.getInt(K_RINGS, 0)
        // the last ring stays: a case that comes back at once must not sound twice within the minute
        p.edit().remove(K_SINCE).remove(K_RINGS).remove(K_PAUSED).commit()
        notShownTold = false
        _look.value = null
        quiet(app)
        journal(app, "front: the case is over after $min min - $why; the call sounded $rings times")
        // the person did by hand what the helper should have done
        helperTrouble?.takeIf { rings > 0 }?.let { tellTrouble(app, it) }
        helperTrouble = null
    }

    private fun prefs(app: Context): SharedPreferences = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun SharedPreferences.long(key: String): Long? = if (contains(key)) getLong(key, 0L) else null

    private fun journal(app: Context, line: String) {
        PumpBtJournal.init(app)
        PumpBtJournal.add(line)
        PumpBtLog.i(line)
    }

    // MARK: - The alarm

    /**
     * The next round in [PumpFrontRules.TICK_MS], [slow] - in [PumpFrontRules.SLOW_TICK_MS]; one already set at the same
     * pace stays, unless [force].
     */
    private fun arm(app: Context, force: Boolean = false, slow: Boolean = false) = synchronized(alarmLock) {
        val now = elapsed()
        val pace = if (slow) PumpFrontRules.SLOW_TICK_MS else PumpFrontRules.TICK_MS
        val kept = armedFor?.takeIf { !force && slow == armedSlow && it > now && it - now <= pace }
        if (kept == null) {
            val at = now + pace
            armedFor = if (setAlarm(app, at)) at else null
            armedSlow = slow
        }
    }

    private fun disarm(app: Context) = synchronized(alarmLock) {
        armedFor = null
        try {
            pending(app, ACTION_TICK, PendingIntent.FLAG_NO_CREATE)?.let { p ->
                (app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager)?.cancel(p)
                p.cancel()
            }
        } catch (t: Throwable) {
            PumpBtLog.w("pump call alarm not removed (${t.javaClass.simpleName})")
        }
        Unit
    }

    /** As [PumpBtWatchdog]'s: exact when allowed, else as exact as Android gives. false - none was set. */
    private fun setAlarm(app: Context, atElapsedMs: Long): Boolean {
        val alarms = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        if (alarms == null) {
            PumpBtLog.w("no alarm service: no pump call rounds")
            return false
        }
        val pending = intent(app, ACTION_TICK, 0)
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()
        return try {
            if (exact) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, atElapsedMs, pending)
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, atElapsedMs, pending)
            }
            true
        } catch (t: Throwable) {
            try {
                alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, atElapsedMs, pending)
                true
            } catch (t2: Throwable) {
                PumpBtLog.w("pump call alarm refused (${t2.javaClass.simpleName})")
                false
            }
        }
    }

    /** The alarm's and the buttons' broadcast to [PumpFrontCallReceiver]; the action keeps them apart. */
    internal fun intent(app: Context, action: String, flags: Int): PendingIntent = pending(app, action, flags)!!

    private fun pending(app: Context, action: String, flags: Int): PendingIntent? = PendingIntent.getBroadcast(
        app, REQUEST_CODE, Intent(app, PumpFrontCallReceiver::class.java).setAction(action),
        flags or PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun hold(app: Context) = synchronized(alarmLock) {
        try {
            val w = wake ?: (app.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG)
                ?.apply { setReferenceCounted(false) }
                ?.also { wake = it }
            w?.acquire(WAKE_MS)
        } catch (t: Throwable) {
            PumpBtLog.w("pump call: no wake lock (${t.javaClass.simpleName})")
        }
        Unit
    }

    /** What was asked of the worker is done (tests; not from the worker). */
    internal fun awaitForTest() {
        worker.submit {}.get(10, TimeUnit.SECONDS)
    }

    /** As after the death of the process (tests): the preferences and the notification stay. */
    internal fun resetForTest() {
        runCatching { awaitForTest() }
        elapsed = { SystemClock.elapsedRealtime() }
        helper = { ModBtHelper.frontHelper(it) }
        restart = { ModBtHelper.restartAsked(it) }
        begins = { ModBtHelper.frontBegins(it) }
        pumpPresent = { PumpBtSource.pumpPresent }
        tellTrouble = { c, f -> ModBtHelper.troubleNotice(c, f) }
        calling = false
        waitingFrom = null
        helperTrouble = null
        pumpWas = false
        lookUntil = null
        posted = null
        postedAt = 0L
        told = null
        notShownTold = false
        wake = null
        synchronized(alarmLock) {
            armedFor = null
            armedSlow = false
        }
        _look.value = null
    }
}

/** The round's alarm and the call's buttons. Not exported (manifest): only our own PendingIntents send them. */
class PumpFrontCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            when (intent.action) {
                PumpFrontCall.ACTION_TICK -> PumpFrontCall.tick(context)
                PumpFrontCall.ACTION_RESTART -> PumpFrontCall.restartPressed(context)
                PumpFrontCall.ACTION_PAUSE -> PumpFrontCall.pausePressed(context)
            }
        } catch (t: Throwable) {
            PumpBtLog.w("pump call receiver failed (${t.javaClass.simpleName})")
        }
    }
}
