package tk.glucodata.mod.watch.alarm

import android.content.Context
import android.content.SharedPreferences
import android.os.PowerManager
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import tk.glucodata.Natives
import tk.glucodata.WearAlertSync
import tk.glucodata.alerts.AlertRuntimeManager
import tk.glucodata.alerts.AlertType
import tk.glucodata.mod.watch.AlarmRelayMessages
import tk.glucodata.mod.watch.ModWatchLog
import tk.glucodata.mod.watch.PhoneBatteryStore
import tk.glucodata.mod.watch.PhoneLeads
import tk.glucodata.mod.watch.WatchPhoneLink

/**
 * JugglucoNGmod, alarms together (build 43): the watch's own alarms wait for the phone's word. Upstream's alert code
 * runs on both devices and each used to decide alone; now, while the phone leads (its ticks and forecasts say so,
 * [onSign]), an alarm the watch's calculation wants is held ([PhoneLeads], upstream's `isSuppressed`) and the phone is
 * asked ([AlarmRelayMessages.PATH_ASK]). It answers with its alarm ([PhoneAlarm] vibrates) or "no alarm" (silence).
 *
 * **No answer in [PhoneLeadRules.ANSWER_MS]** - the phone is far, off or our code there failed: the kind is let go for
 * [PhoneLeadRules.RELEASE_MS] and upstream's own alarm comes, as before build 43. For the glucose alerts upstream took
 * the held alarm for a played one, so their public `AlertRuntimeManager.onAlertSnoozed` marks the episode as still to
 * be told, and their public `ensureMonitoring` looks at once. "Signal loss" and "no readings" upstream looks at again
 * by itself (every 5.5 minutes - less than the release - and every 15 s). We start no alarm of our own here.
 *
 * **A dismissed one.** Held, an alarm opens no episode of upstream's here, so a "Dismiss" made on the phone lasts only
 * its few minutes - and a kind upstream offers every 15 s ([PhoneLeadRules.OFFERED_ON]) would be asked about again and,
 * the phone gone, alarm. Dismissed within the series of offers going on, it stays held until the series ends.
 *
 * **A dismissed loss of the signal** ([PhoneLeadRules.NO_READINGS], build 52). Without a fresh reading the phone does
 * not answer "no alarm" (`AlarmRelay.answer`), and at a loss it never has one: 10-18 minutes after a "Dismiss" the
 * watch vibrated once more by itself. Dismissed after the last reading this watch got, it is the same silence of the
 * sensor, told and answered: held until a reading comes. A reading since (also one only the watch has) makes it
 * another loss. "Snooze" asks to be told again, and the phone does not repeat a loss: after it the watch still does, once.
 * As all of this only while the phone leads: left alone by it for [PhoneLeadRules.LEAD_MS], the watch tells a loss itself.
 *
 * The processor is kept awake for the wait: the watch sleeps between the phone's messages, and a phone out of reach
 * sends none.
 */
internal object PhoneLead {

    private const val WAKE_MS = 60_000L

    /** Asked again while there is no answer: a message may be lost. */
    private val ASK_AGAIN_MS = listOf(10_000L, 20_000L)

    private const val KEY_LEADS_AT = "phone_leads_at"

    /** Upstream's acknowledgements (`WearAlertSync`, private there) and the keys of one in them. */
    private const val ACK_PREFS = "wear_alert_ack"
    private const val ACK_AT = "at_"
    private const val ACK_UNTIL = "until_"
    private const val ACK_SNOOZED = "snoozed_"

    internal val rules = PhoneLeadRules()

    private val executor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "ModPhoneLead").apply { isDaemon = true }
    }

    @Volatile
    private var app: Context? = null

    private var wakeLock: PowerManager.WakeLock? = null

    /** Tests put a recorder here instead of the Data Layer. */
    @Volatile
    internal var ask: (Context, Int) -> Unit = { context, kind ->
        WatchPhoneLink.sendAsync(context, AlarmRelayMessages.PATH_ASK, AlarmRelayMessages.encodeAsk(AlarmRelayMessages.Ask(kind)))
    }

    /** Tests run the timers themselves. */
    @Volatile
    internal var schedule: (Long, () -> Unit) -> Unit = { delayMs, task ->
        executor.schedule({
            try {
                task()
            } catch (t: Throwable) {
                ModWatchLog.w("phone lead task failed: ${t.javaClass.simpleName}")
            }
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    /**
     * When the last reading this watch has was made, ms; 0 - there is none: upstream's native code leaves out a sensor
     * without data for a day. Tests put their own time here.
     */
    @Volatile
    internal var lastReadingAt: () -> Long = { Natives.lastglucosetime() }

    /** At process start, before upstream's alert code runs: the mark kept by the last process, and the gate. */
    fun start(context: Context) {
        val a = context.applicationContext ?: context
        app = a
        rules.restore(
            try {
                PhoneBatteryStore.prefs(a).getLong(KEY_LEADS_AT, 0L)
            } catch (_: Throwable) {
                0L
            },
        )
        PhoneLeads.register { kind -> holds(kind) }
    }

    /**
     * A message of the phone at [nowMs] (watch time) says whether it [leads]; [edit] - the write of our preferences it
     * goes into (a tick), `null` - kept in memory only (a forecast, every minute).
     */
    fun onSign(leads: Boolean, nowMs: Long, edit: SharedPreferences.Editor?) {
        rules.onSign(leads, nowMs)
        edit?.putLong(KEY_LEADS_AT, if (leads) nowMs else 0L)
    }

    /** The phone's alarm goes on here: the phone is there and decides. */
    fun onPhoneAlive() {
        rules.onPhoneAlive()
        sleepIfIdle()
    }

    /** "No alarm" in answer to our question about [kind]. */
    fun onNoAlarm(kind: Int) {
        rules.onNoAlarm(kind)
        sleepIfIdle()
    }

    /** Under upstream's locks: answers at once. */
    private fun holds(kind: Int): Boolean {
        // an alarm of the watch is about to go: its sound off and vibration on now, not a moment later as the guard
        // writes it back after upstream's sync (critic of 25.12: their write and our listener are a few ms apart)
        app?.let { tk.glucodata.mod.watch.WatchAlertGuard.enforceFor(it, kind) }
        val now = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        // silenced by an acknowledgement or a snooze anyway: nothing to ask about (upstream's own check says so next)
        if (WearAlertSync.shouldCloseAlarm(kind, 0L)) {
            rules.offered(kind, now, elapsed)
            return false
        }
        val dismissedAt = dismissedAt(kind)
        val readingAt = if (dismissedAt > 0L) lastReadingFor(kind) else PhoneLeadRules.UNKNOWN
        return when (val answer = rules.holds(kind, now, elapsed, PhoneAlarm.ringsHere(kind), dismissedAt, readingAt)) {
            PhoneLeadRules.Hold.No -> false
            PhoneLeadRules.Hold.Yes -> true
            is PhoneLeadRules.Hold.Ask -> {
                begin(kind, answer.id)
                true
            }
        }
    }

    /** When the alert of [kind] was dismissed last (either side); 0 - never, or the last action is another one. */
    private fun dismissedAt(kind: Int): Long {
        if (kind !in PhoneLeadRules.OFFERED_ON && kind !in PhoneLeadRules.NO_READINGS) return 0L
        val a = app ?: return 0L
        return try {
            val acks = a.getSharedPreferences(ACK_PREFS, Context.MODE_PRIVATE)
            val at = acks.getLong(ACK_AT + kind, 0L)
            if (!acks.getBoolean(ACK_SNOOZED + kind, false) && acks.getLong(ACK_UNTIL + kind, 0L) > at) at else 0L
        } catch (_: Throwable) {
            0L
        }
    }

    /** [lastReadingAt] for an alert about the readings themselves; [PhoneLeadRules.UNKNOWN] for the others, or if it fails. */
    private fun lastReadingFor(kind: Int): Long = try {
        if (kind in PhoneLeadRules.NO_READINGS) lastReadingAt() else PhoneLeadRules.UNKNOWN
    } catch (_: Throwable) {
        PhoneLeadRules.UNKNOWN
    }

    private fun begin(kind: Int, id: Int) {
        val a = app
        if (a == null) {
            rules.drop(kind, id)
            return
        }
        // on our own thread: the caller holds upstream's locks
        schedule(0L) {
            awake(a)
            ModWatchLog.i("own alarm held, the phone is asked")
            ask(a, kind)
        }
        for (delay in ASK_AGAIN_MS) schedule(delay) { if (rules.waits(kind, id)) ask(a, kind) }
        schedule(PhoneLeadRules.ANSWER_MS) {
            if (rules.onTimeout(kind, id, SystemClock.elapsedRealtime())) letGo(kind)
        }
    }

    private fun letGo(kind: Int) {
        ModWatchLog.w("the phone does not answer: the watch's own alarm")
        val type = AlertType.fromId(kind) ?: return
        // a glucose alert upstream holds for played: still to be told; another kind - no effect
        AlertRuntimeManager.onAlertSnoozed(type)
        AlertRuntimeManager.ensureMonitoring()
    }

    @Synchronized
    private fun awake(context: Context) {
        try {
            val lock = wakeLock ?: context.getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JugglucoNGmod:phonelead")
                ?.apply { setReferenceCounted(false) }
                ?.also { wakeLock = it } ?: return
            lock.acquire(WAKE_MS)
        } catch (t: Throwable) {
            ModWatchLog.w("phone lead: not kept awake: ${t.javaClass.simpleName}")
        }
    }

    @Synchronized
    private fun sleepIfIdle() {
        if (rules.waitsForAny()) return
        try {
            wakeLock?.takeIf { it.isHeld }?.release()
        } catch (_: Throwable) {
        }
    }
}

/** When the watch holds its own alarm and when it asks the phone (pure, tested; any thread). */
internal class PhoneLeadRules {

    sealed class Hold {
        /** Upstream's alarm goes on as it would. */
        object No : Hold()

        object Yes : Hold()

        /** Held, and the phone is to be asked: the question [id]. */
        data class Ask(val id: Int) : Hold()
    }

    private class Question(val id: Int, val atMs: Long, var answered: Boolean = false)

    /** Watch time of the phone's last "I decide"; 0 - never, or the last message did not say it. */
    private var leadsAtMs = 0L

    private val questions = HashMap<Int, Question>()

    /** Kinds let go: until when, `elapsedRealtime`. */
    private val released = HashMap<Int, Long>()
    private var lastId = 0

    /** Offers of a kind one soon after another: when they began (wall clock), when the last one was (since boot). */
    private class Series(val sinceMs: Long, var lastMs: Long)

    private val series = HashMap<Int, Series>()

    @Synchronized
    fun restore(leadsAtMs: Long) {
        this.leadsAtMs = leadsAtMs
    }

    @Synchronized
    fun onSign(leads: Boolean, nowMs: Long) {
        leadsAtMs = if (leads) nowMs else 0L
    }

    @Synchronized
    fun leads(nowMs: Long): Boolean = leadsAtMs > 0L && nowMs - leadsAtMs in -CLOCK_SLACK_MS..LEAD_MS

    /**
     * An alarm of [kind] is wanted at [nowMs] (wall clock, for the mark), [elapsedMs] (since boot, for the rest);
     * [ringsHere] - the phone's alarm of this kind vibrates here already; [dismissedAtMs] - when it was dismissed last
     * (wall clock, 0 - never); [lastReadingAtMs] - the time of the last reading here (wall clock, 0 - none, or [UNKNOWN]).
     */
    @Synchronized
    fun holds(
        kind: Int, nowMs: Long, elapsedMs: Long, ringsHere: Boolean, dismissedAtMs: Long = 0L, lastReadingAtMs: Long = UNKNOWN,
    ): Hold {
        val since = offered(kind, nowMs, elapsedMs)
        if (!leads(nowMs)) return Hold.No
        if (kind in OFFERED_ON && dismissedAtMs > 0L && dismissedAtMs >= since) return Hold.Yes
        if (kind in NO_READINGS && dismissedAtMs > 0L && lastReadingAtMs in 0L..dismissedAtMs) return Hold.Yes
        released[kind]?.let { until ->
            if (elapsedMs < until) return Hold.No
            released.remove(kind)
        }
        if (ringsHere) return Hold.Yes
        val last = questions[kind]
        if (last != null && elapsedMs - last.atMs in 0 until ASK_GAP_MS) return Hold.Yes
        val question = Question(++lastId, elapsedMs)
        questions[kind] = question
        return Hold.Ask(question.id)
    }

    /** Upstream wants an alarm of [kind] now, whatever becomes of it: since when it has been wanting it. */
    @Synchronized
    fun offered(kind: Int, nowMs: Long, elapsedMs: Long): Long {
        val s = series[kind]
        if (s != null && elapsedMs - s.lastMs in 0 until SERIES_GAP_MS) {
            s.lastMs = elapsedMs
            return s.sinceMs
        }
        series[kind] = Series(nowMs, elapsedMs)
        return nowMs
    }

    /** The question [id] about [kind] is the last one and has no answer. */
    @Synchronized
    fun waits(kind: Int, id: Int): Boolean = questions[kind]?.let { it.id == id && !it.answered } ?: false

    @Synchronized
    fun waitsForAny(): Boolean = questions.values.any { !it.answered }

    /** The question [id] about [kind] could not be asked: as never asked. */
    @Synchronized
    fun drop(kind: Int, id: Int) {
        if (questions[kind]?.id == id) questions.remove(kind)
    }

    /** [ANSWER_MS] are over: true - no answer, the kind is let go. */
    @Synchronized
    fun onTimeout(kind: Int, id: Int, elapsedMs: Long): Boolean {
        val q = questions[kind] ?: return false
        if (q.id != id || q.answered) return false
        questions.remove(kind)
        released[kind] = elapsedMs + RELEASE_MS
        return true
    }

    @Synchronized
    fun onNoAlarm(kind: Int) {
        questions[kind]?.answered = true
        released.remove(kind)
    }

    @Synchronized
    fun onPhoneAlive() {
        questions.values.forEach { it.answered = true }
        released.clear()
    }

    companion object {
        /** The phone's "I decide" holds this long without another (a tick comes every 5 minutes). */
        const val LEAD_MS = 30 * 60_000L

        /** The watch's clock was set back a little since the mark. */
        const val CLOCK_SLACK_MS = 60_000L

        /** The wait for the phone's answer. */
        const val ANSWER_MS = 30_000L

        /** One question about a kind in this long. */
        const val ASK_GAP_MS = 5 * 60_000L

        /** No answer: the kind is upstream's for this long (longer than their 5.5 minutes between looks at a loss). */
        const val RELEASE_MS = 10 * 60_000L

        /**
         * Kinds upstream offers again every 15 s while their reason lasts: missed reading, persistent high, sensor
         * expiry, falling fast, rising fast.
         */
        val OFFERED_ON = setOf(9, 10, 11, 12, 13)

        /** Kinds that say no reading comes: signal loss, missed reading. Until one does, a dismissed one is told already. */
        val NO_READINGS = setOf(4, 9)

        /** The time of the last reading could not be asked: nothing is held for it. */
        const val UNKNOWN = -1L

        /** Offers this far apart are two series. */
        const val SERIES_GAP_MS = 3 * 60_000L
    }
}
