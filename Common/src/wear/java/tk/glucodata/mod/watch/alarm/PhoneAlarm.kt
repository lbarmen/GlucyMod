package tk.glucodata.mod.watch.alarm

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableStatusCodes
import java.util.concurrent.atomic.AtomicBoolean
import tk.glucodata.AlertDeliveryPolicy
import tk.glucodata.Notify
import tk.glucodata.R
import tk.glucodata.WearAlertSync
import tk.glucodata.alerts.AlertActions
import tk.glucodata.alerts.AlertRepository
import tk.glucodata.alerts.AlertType
import tk.glucodata.mod.watch.AlarmRelayMessages
import tk.glucodata.mod.watch.ModAlertSettings
import tk.glucodata.mod.watch.ModWatchLog
import tk.glucodata.mod.watch.OngoingAlert
import tk.glucodata.mod.watch.WatchPhoneLink
import tk.glucodata.receivers.AlarmLaunchReceiver
import tk.glucodata.ui.AlarmActivity
import tk.glucodata.ui.AlarmActivityAccess

/**
 * JugglucoNGmod, alarms together (build 43): the phone's alarm on the watch ([AlarmRelayMessages]). The watch vibrates
 * ([AlarmBuzz]) and shows our alarm screen from the phone's "alarm" to the first of: its button, our "Snooze alarm"
 * hardware button, an acknowledgement of either side (upstream's `wear_alert_ack`), the phone's "over", or
 * [PhoneAlarmRules.BUZZ_MS] after the phone's last ring - a repeat on the phone starts the vibration again. An alarm
 * nobody stopped the phone sends once more every 6 minutes, under a new number (`AlarmRelay`): 5 minutes of vibration,
 * one of silence, until it is stopped or over. No sound, ever (the owner, 19.11).
 *
 * The buttons. An ordinary alert: upstream's own `AlertActions.handle`, which silences the phone too (`/alertack`). A
 * test and a custom alert: only a word to the phone ([AlarmRelayMessages.PATH_ACT]) - an acknowledgement of a test
 * would snooze the real alert of its kind.
 *
 * The screen comes the ways upstream's comes (at once, and through their `AlarmLaunchReceiver` by an exact alarm);
 * when it is not up in [SCREEN_WAIT_MS], and again at any pattern with neither it nor the notification there, a silent
 * full-screen notification with the same two buttons - never a vibration without a button to stop it.
 *
 * State on the main thread. The log has no alert kinds and values.
 */
object PhoneAlarm {

    /** On the intent of our alarm screen: the phone's number of the alarm. */
    const val EXTRA_ID = "mod_phone_alarm"
    const val EXTRA_CUSTOM = "mod_phone_alarm_custom"
    const val EXTRA_SNOOZE = "mod_phone_alarm_snooze"

    internal const val CHANNEL = "mod_phone_alarm"
    internal const val NOTIFICATION_ID = 0x4d41
    private const val REQUEST = 0x4d41

    private const val SCREEN_WAIT_MS = 2_000L

    private const val MESSAGE_WAKE_MS = 10_000L

    /** A silent alarm (the phone's quiet window) keeps the screen on this long. */
    private const val QUIET_SCREEN_MS = 60_000L

    /** Sent again while the phone has not said "over". */
    private val ACT_AGAIN_MS = listOf(3_000L, 8_000L)

    /** Upstream's acknowledgements (`WearAlertSync`, private there) and the keys of one in them. */
    private const val ACK_PREFS = "wear_alert_ack"
    private const val ACK_AT = "at_"
    private const val ACK_UNTIL = "until_"

    private const val KEPT_PREFS = "mod_phone_alarm"
    private const val KEY_ID = "id"
    private const val KEY_RING = "ring"

    private val main = Handler(Looper.getMainLooper())
    internal val buzz = AlarmBuzz()
    internal val rules = PhoneAlarmRules()

    /**
     * The processor awake: [messageLock] - for a message on its way through our threads, [buzzLock] - while the alarm
     * vibrates. Two: a lock has one time limit, and a message that comes during the vibration would cut it short.
     */
    private var messageLock: PowerManager.WakeLock? = null
    private var buzzLock: PowerManager.WakeLock? = null
    private var ackListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    /** The alarm going on here as [ringsHere] sees it from any thread. */
    @Volatile
    private var shown: Pair<Int, Long>? = null

    /** Tests put recorders here instead of the Data Layer. */
    @Volatile
    internal var reply: (Context, String, ByteArray) -> Unit = { context, nodeId, data ->
        Wearable.getMessageClient(context).sendMessage(nodeId, AlarmRelayMessages.PATH_GOT, data)
    }

    @Volatile
    internal var act: (Context, ByteArray) -> Unit = { context, data ->
        WatchPhoneLink.sendAsync(context, AlarmRelayMessages.PATH_ACT, data)
    }

    @Volatile
    internal var pushAcks: (String) -> Unit = { nodeId -> WearAlertSync.pushTo(nodeId) }

    // ------------------------------------------------------------------ messages

    /** A [AlarmRelayMessages.PATH_ALARM] message (the listener's thread) from [nodeId]. */
    fun onMessage(context: Context, data: ByteArray?, nodeId: String?): Boolean {
        val message = AlarmRelayMessages.decode(data)
        if (message == null) {
            ModWatchLog.w("phone alarm: bad message")
            return false
        }
        val app = context.applicationContext ?: context
        if (message is AlarmRelayMessages.None) PhoneLead.onNoAlarm(message.kind)
        // the main thread may get to it only after the listener is done
        awakeForMessage(app)
        main.post {
            try {
                when (message) {
                    is AlarmRelayMessages.Alarm -> onAlarm(app, message, nodeId)
                    is AlarmRelayMessages.End -> onEnd(app, message)
                    is AlarmRelayMessages.None -> onNone(app, message)
                }
            } catch (t: Throwable) {
                ModWatchLog.w("phone alarm failed: ${t.javaClass.simpleName}")
            }
        }
        if (nodeId != null) {
            val got = when (message) {
                is AlarmRelayMessages.Alarm -> AlarmRelayMessages.Got(AlarmRelayMessages.WHAT_ALARM, message.id, message.ringAtMs)
                is AlarmRelayMessages.End -> AlarmRelayMessages.Got(AlarmRelayMessages.WHAT_END, message.id, 0L)
                is AlarmRelayMessages.None -> null
            }
            try {
                if (got != null) reply(app, nodeId, AlarmRelayMessages.encodeGot(got))
            } catch (t: Throwable) {
                ModWatchLog.w("phone alarm: not answered: ${t.javaClass.simpleName}")
            }
        }
        return true
    }

    private fun onAlarm(app: Context, alarm: AlarmRelayMessages.Alarm, nodeId: String?) {
        restoreKept(app)
        if (alarm.ordinary && nodeId != null) repeatAcknowledgement(alarm.kind, nodeId)
        if (alarm.ordinary && acknowledgedSince(app, alarm)) {
            // stopped here already, the phone did not know yet
            if (rules.current?.id == alarm.id) finish(app, "acknowledged") else rules.forget(alarm.id)
            return
        }
        val before = rules.current
        val change = rules.onAlarm(alarm)
        // an alarm goes on here: the phone is there and decides (one that is over here is no answer to a question)
        if (rules.current != null) PhoneLead.onPhoneAlive()
        when (change) {
            PhoneAlarmRules.Change.NOTHING -> return
            PhoneAlarmRules.Change.NEW -> {
                before?.let { close(app, it.id) }
                ModWatchLog.i("phone alarm: begins")
            }
            PhoneAlarmRules.Change.RING -> ModWatchLog.i("phone alarm: rings again")
        }
        ring(app, alarm)
    }

    /**
     * The phone alarms about a kind silenced here: the acknowledgement was made out of its reach and is not repeated by
     * upstream's code until it finds the phone anew - so it goes again (an older one the phone drops). Does not wait.
     */
    private fun repeatAcknowledgement(kind: Int, nodeId: String) {
        try {
            if (WearAlertSync.shouldCloseAlarm(kind, 0L)) pushAcks(nodeId)
        } catch (t: Throwable) {
            ModWatchLog.w("phone alarm: acknowledgement not repeated: ${t.javaClass.simpleName}")
        }
    }

    private fun onEnd(app: Context, end: AlarmRelayMessages.End) {
        rules.forget(end.id)
        rules.endedByPhone(end.id)
        // (an earlier number too: the phone told it again under a new one, and that message was lost)
        if (rules.endedBy(end.id)) finish(app, "the phone")
    }

    /**
     * The phone has no alarm: one still here (its "over" was lost) goes - unless it was sent later than this answer.
     * Its number is not over for good: sent once more, it rings.
     */
    private fun onNone(app: Context, none: AlarmRelayMessages.None) {
        val alarm = rules.current
        if (alarm == null || none.sentAtMs <= alarm.sentAtMs) {
            ModWatchLog.i("phone alarm: none" + if (alarm != null) ", an older answer" else "")
            return
        }
        ModWatchLog.i("phone alarm: the phone has none")
        rules.drop()
        hush(app, alarm.id)
    }

    // ------------------------------------------------------------------ vibration and screen

    private fun ring(app: Context, alarm: AlarmRelayMessages.Alarm) {
        shown = alarm.kind to SystemClock.elapsedRealtime()
        listenToAcks(app)
        hushOwn(alarm.kind)
        val id = alarm.id
        if (!AlarmScreens.phoneAlarmShown(id)) showScreen(app, alarm)
        main.postDelayed({ if (rules.current?.id == id) buttonsThere(app) }, SCREEN_WAIT_MS)
        if (alarm.quiet) {
            buzz.stop()
            sleep()
            // nothing to feel: the screen need not shine for long
            main.postDelayed({
                if (rules.current?.let { it.id == id && it.quiet } == true) AlarmScreens.letPhoneAlarmSleep(id)
            }, QUIET_SCREEN_MS)
            return
        }
        awakeForBuzz(app)
        // every ring vibrates at once, with its own pattern: Android may have cut the running one short (screen off)
        buzz.stop()
        buzz.start(
            app, alarm.kind, SystemClock.elapsedRealtime() + PhoneAlarmRules.BUZZ_MS,
            allowed = { vibrationAllowed(app) },
            onCycle = { if (rules.current != null && SystemClock.elapsedRealtime() - (shown?.second ?: 0L) > SCREEN_WAIT_MS) buttonsThere(app) },
            onOver = { quietDown(app) },
        )
    }


    /** [PhoneAlarmRules.BUZZ_MS] without a reaction: no more vibration, the screen stays and may go dark. */
    private fun quietDown(app: Context) {
        ModWatchLog.i("phone alarm: vibration over")
        rules.current?.let {
            keep(app, it)
            AlarmScreens.letPhoneAlarmSleep(it.id)
        }
        sleep()
    }

    /** Do not disturb on the watch, as upstream's own alarm here decides it (a custom alert always comes through). */
    private fun vibrationAllowed(app: Context): Boolean {
        val alarm = rules.current ?: return false
        if (alarm.custom) return true
        val filter = app.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter ?: return true
        val override = AlertDeliveryPolicy.effectiveOverrideDnd(
            true,
            AlertRepository.isOverrideDndFromPhone(alarm.kind),
            app.getSharedPreferences(ModAlertSettings.ALERT_PREFS, Context.MODE_PRIVATE)
                .getBoolean("alert_${alarm.kind}_dnd", false),
        )
        return !AlertDeliveryPolicy.dndBlocksEffects(AlertDeliveryPolicy.isDoNotDisturbActive(filter), override)
    }

    /** The watch's own alarm of this kind (let go while the phone did not answer) gives way to the phone's. */
    private fun hushOwn(kind: Int) {
        try {
            if (OngoingAlert.find() != kind) return
            Notify.cancelRetrySession(kind, "mod-phone-alarm")
            Notify.stopalarmnotsend(false)
            Notify.cancelAlertNotification()
        } catch (t: Throwable) {
            ModWatchLog.w("phone alarm: own one not hushed: ${t.javaClass.simpleName}")
        }
    }

    private fun screenIntent(app: Context, alarm: AlarmRelayMessages.Alarm): Intent =
        (AlarmActivityAccess.newIntent(app) ?: Intent(app, ModAlarmActivity::class.java)).also {
            it.putExtras(extras(alarm))
            it.flags = AlarmLaunchReceiver.launchFlags(true)
        }

    private fun extras(alarm: AlarmRelayMessages.Alarm): Intent = Intent()
        .putExtra(AlarmActivity.EXTRA_GLUCOSE_VAL, alarm.value)
        .putExtra(AlarmActivity.EXTRA_ALARM_TYPE, "ALARM")
        .putExtra(AlarmActivity.EXTRA_ALARM_MESSAGE, alarm.text)
        .putExtra(AlarmActivity.EXTRA_ALERT_TYPE_ID, alarm.kind)
        .putExtra(AlarmActivity.EXTRA_RATE, alarm.rate)
        .putExtra(WearAlertSync.EXTRA_PRESENTED_AT_MS, System.currentTimeMillis())
        .putExtra(EXTRA_ID, alarm.id)
        .putExtra(EXTRA_CUSTOM, alarm.custom)
        .putExtra(EXTRA_SNOOZE, alarm.snoozeMinutes)
        // the phone's test: its sample number, not the live reading over it ([AlarmContent], as upstream's own screen)
        .putExtra(Notify.EXTRA_ALARM_TEST, alarm.test)
        .also {
            // a test or a custom alert: upstream's code then neither takes an old acknowledgement of the kind for its
            // end nor, on their screen, acknowledges the real alert (a custom alert of an id nobody knows)
            if (!alarm.ordinary) it.putExtra(Notify.EXTRA_CUSTOM_ALERT_ID, "mod:${alarm.id}")
        }

    /** As upstream's `Notify.launchOrQueueAlarmActivityResult`: at once, and through the exact alarm as well. */
    private fun showScreen(app: Context, alarm: AlarmRelayMessages.Alarm) {
        try {
            app.startActivity(screenIntent(app, alarm))
        } catch (t: Throwable) {
            ModWatchLog.w("phone alarm: screen not started: ${t.javaClass.simpleName}")
        }
        try {
            app.getSystemService(AlarmManager::class.java)?.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP, System.currentTimeMillis(),
                PendingIntent.getBroadcast(
                    app, REQUEST, launch(app).putExtras(extras(alarm)),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        } catch (t: Throwable) {
            ModWatchLog.w("phone alarm: screen not queued: ${t.javaClass.simpleName}")
        }
    }

    private fun launch(app: Context): Intent =
        Intent(app, AlarmLaunchReceiver::class.java).setAction(AlarmLaunchReceiver.ACTION_LAUNCH_ALARM_ACTIVITY)
            .setData(android.net.Uri.parse("mod://phone-alarm")) // never upstream's own queued launch

    private fun cancelLaunch(app: Context) {
        try {
            val pending = PendingIntent.getBroadcast(
                app, REQUEST, launch(app), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            ) ?: return
            app.getSystemService(AlarmManager::class.java)?.cancel(pending)
            pending.cancel()
        } catch (t: Throwable) {
            ModWatchLog.w("phone alarm: queued screen not cancelled: ${t.javaClass.simpleName}")
        }
    }

    /** Our alarm screen shows [intent]'s alarm: the other ways to it are not needed. */
    internal fun onScreen(context: Context, intent: Intent) {
        val app = context.applicationContext ?: context
        if (!isGoing(intent)) return
        cancelLaunch(app)
        app.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    /** The alarm's buttons are somewhere: on the screen, else in the notification, posted now if it is not there. */
    private fun buttonsThere(app: Context) {
        val alarm = rules.current ?: return
        if (AlarmScreens.phoneAlarmShown(alarm.id)) return
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        if (try { manager.activeNotifications.any { it.id == NOTIFICATION_ID } } catch (_: Throwable) { false }) return
        try {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, app.getString(R.string.mod_watch_alarm_channel), NotificationManager.IMPORTANCE_HIGH)
                    .apply {
                        setSound(null, null)
                        enableVibration(false)
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    },
            )
            manager.notify(NOTIFICATION_ID, notification(app, alarm))
            ModWatchLog.i("phone alarm: notification")
        } catch (t: Throwable) {
            ModWatchLog.w("phone alarm: no notification: ${t.javaClass.simpleName}")
        }
    }

    private fun notification(app: Context, alarm: AlarmRelayMessages.Alarm): Notification {
        val content = screenIntent(app, alarm)
        val ui = AlarmContent.build(app, content).ui
        val open = PendingIntent.getActivity(
            app, REQUEST, content, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.mod_watch_snooze)
            .setContentTitle("${ui.label} ${ui.value}")
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .addAction(button(app, alarm, AlarmRelayMessages.ACTION_SNOOZE, ui.snoozeText))
            .addAction(button(app, alarm, AlarmRelayMessages.ACTION_DISMISS, ui.dismissText))
            .build()
    }

    private fun button(app: Context, alarm: AlarmRelayMessages.Alarm, action: Int, text: String): Notification.Action =
        Notification.Action.Builder(
            null as android.graphics.drawable.Icon?, text,
            PendingIntent.getBroadcast(
                app, REQUEST + action,
                Intent(app, PhoneAlarmReceiver::class.java).putExtra(EXTRA_ID, alarm.id).putExtra(PhoneAlarmReceiver.EXTRA_ACTION, action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        ).build()

    // ------------------------------------------------------------------ the end

    private fun finish(app: Context, why: String) {
        val alarm = rules.finish() ?: return
        ModWatchLog.i("phone alarm: over ($why)")
        keep(app, alarm)
        hush(app, alarm.id)
    }

    /** No alarm goes on here any more, the last one was [id]. */
    private fun hush(app: Context, id: Long) {
        shown = null
        buzz.stop()
        close(app, id)
        sleep()
    }

    /** The screen, the queued screen and the notification of the alarm [id] go. */
    private fun close(app: Context, id: Long) {
        cancelLaunch(app)
        try {
            app.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        } catch (_: Throwable) {
        }
        AlarmScreens.closePhoneAlarm(id)
    }

    /**
     * "Snooze" or "Dismiss" ([action]) of the phone's alarm [id]; main thread. False - it is not going on any more. One
     * that rang last more than [PhoneAlarmRules.MAX_RING_AGE_MS] ago (the phone is gone since) only closes: upstream's
     * acknowledgement would silence the next alarm instead of this one.
     */
    fun act(context: Context, id: Long, action: Int): Boolean {
        val app = context.applicationContext ?: context
        val alarm = rules.current
        if (alarm == null || alarm.id != id) {
            ModWatchLog.i("phone alarm: late button")
            close(app, id)
            return false
        }
        val rangAt = shown?.second
        if (rangAt == null || SystemClock.elapsedRealtime() - rangAt > PhoneAlarmRules.MAX_RING_AGE_MS) {
            finish(app, "closed, an old one")
            return false
        }
        val snooze = action == AlarmRelayMessages.ACTION_SNOOZE
        finish(app, if (snooze) "snoozed here" else "dismissed here")
        if (alarm.ordinary) {
            AlertActions.handle(alarm.kind, null, if (snooze) alarm.snoozeMinutes else null)
        } else {
            awakeForMessage(app)
            val data = AlarmRelayMessages.encodeAct(AlarmRelayMessages.Act(id, action, alarm.snoozeMinutes))
            act(app, data)
            for (delay in ACT_AGAIN_MS) main.postDelayed({ if (!rules.isEndedByPhone(id)) act(app, data) }, delay)
        }
        return true
    }

    /**
     * Our hardware "Snooze alarm" button: the phone's alarm here is snoozed; its kind, `null` - none. Main thread. Only
     * one that rang within [PhoneAlarmRules.SNOOZE_MS] (the minute of silence between two vibrations counted): about an
     * older one the phone, which the button asks as well, knows better - snoozing an alert that is over would silence
     * its next real one.
     */
    fun snoozeGoing(context: Context): Int? {
        val alarm = rules.current?.takeIf { rangWithin(it.kind, PhoneAlarmRules.SNOOZE_MS) } ?: return null
        return if (act(context, alarm.id, AlarmRelayMessages.ACTION_SNOOZE)) alarm.kind else null
    }

    /** Upstream's acknowledgement of the alarm's kind, made here or on the phone: the alarm is over. */
    private fun listenToAcks(app: Context) {
        if (ackListener != null) return
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            main.post {
                val alarm = rules.current ?: return@post
                if (!alarm.ordinary || (key != null && key != ACK_AT + alarm.kind)) return@post
                if (acknowledgedSince(app, alarm)) finish(app, "acknowledged")
            }
        }
        ackListener = listener
        try {
            app.getSharedPreferences(ACK_PREFS, Context.MODE_PRIVATE).registerOnSharedPreferenceChangeListener(listener)
        } catch (t: Throwable) {
            ackListener = null
            ModWatchLog.w("phone alarm: acknowledgements not heard: ${t.javaClass.simpleName}")
        }
    }

    private fun acknowledgedSince(app: Context, alarm: AlarmRelayMessages.Alarm): Boolean = try {
        val prefs = app.getSharedPreferences(ACK_PREFS, Context.MODE_PRIVATE)
        PhoneAlarmRules.acknowledges(
            atMs = prefs.getLong(ACK_AT + alarm.kind, 0L),
            untilMs = prefs.getLong(ACK_UNTIL + alarm.kind, 0L),
            alarmId = alarm.id,
        )
    } catch (_: Throwable) {
        false
    }

    // ------------------------------------------------------------------ questions

    /** [intent] (of an alarm screen) is the phone's alarm. */
    fun isPhoneAlarm(intent: Intent): Boolean = intent.getLongExtra(EXTRA_ID, 0L) > 0L

    /** The phone's alarm of [intent] is going on. Main thread. */
    fun isGoing(intent: Intent): Boolean = rules.current?.id == intent.getLongExtra(EXTRA_ID, 0L)

    /** The phone's alarm of [kind] rang here a moment ago: the watch's own one is the same. Any thread. */
    fun ringsHere(kind: Int): Boolean = rangWithin(kind, PhoneAlarmRules.BUZZ_MS)

    private fun rangWithin(kind: Int, ms: Long): Boolean =
        shown?.let { it.first == kind && SystemClock.elapsedRealtime() - it.second < ms } ?: false

    // ------------------------------------------------------------------ the rest

    /** The last alarm that is over or has vibrated out: after a restart of our process it does not vibrate again. */
    private fun keep(app: Context, alarm: AlarmRelayMessages.Alarm) {
        try {
            app.getSharedPreferences(KEPT_PREFS, Context.MODE_PRIVATE).edit()
                .putLong(KEY_ID, alarm.id).putLong(KEY_RING, alarm.ringAtMs).apply()
        } catch (_: Throwable) {
        }
    }

    private var restored = false

    private fun restoreKept(app: Context) {
        if (restored) return
        restored = true
        try {
            val prefs = app.getSharedPreferences(KEPT_PREFS, Context.MODE_PRIVATE)
            rules.restore(prefs.getLong(KEY_ID, 0L), prefs.getLong(KEY_RING, 0L))
        } catch (_: Throwable) {
        }
    }

    /** Any thread: a message has [MESSAGE_WAKE_MS] to get through. */
    @Synchronized
    private fun awakeForMessage(app: Context) {
        try {
            val lock = messageLock ?: newLock(app, "JugglucoNGmod:phonealarmmsg")?.also { messageLock = it } ?: return
            lock.acquire(MESSAGE_WAKE_MS)
        } catch (t: Throwable) {
            ModWatchLog.w("phone alarm: not kept awake: ${t.javaClass.simpleName}")
        }
    }

    /** For one vibration; [sleep] lets go sooner. */
    @Synchronized
    private fun awakeForBuzz(app: Context) {
        try {
            val lock = buzzLock ?: newLock(app, "JugglucoNGmod:phonealarm")?.also { buzzLock = it } ?: return
            lock.acquire(PhoneAlarmRules.BUZZ_MS + 30_000L)
        } catch (t: Throwable) {
            ModWatchLog.w("phone alarm: not kept awake: ${t.javaClass.simpleName}")
        }
    }

    private fun newLock(app: Context, tag: String): PowerManager.WakeLock? =
        app.getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag)
            ?.apply { setReferenceCounted(false) }

    /** The vibration is over. */
    @Synchronized
    private fun sleep() = letGo(buzzLock)

    private fun letGo(lock: PowerManager.WakeLock?) {
        try {
            lock?.takeIf { it.isHeld }?.release()
        } catch (_: Throwable) {
        }
    }

    private val announced = AtomicBoolean(false)

    /** Declares [AlarmRelayMessages.CAPABILITY_ALARM], once a process, as `PhoneForecastStore.announce`. */
    fun announce(context: Context) {
        if (!announced.compareAndSet(false, true)) return
        try {
            Wearable.getCapabilityClient(context).addLocalCapability(AlarmRelayMessages.CAPABILITY_ALARM)
                .addOnSuccessListener { ModWatchLog.i("alarm capability added") }
                .addOnFailureListener { e ->
                    val code = (e as? ApiException)?.statusCode
                    if (code != WearableStatusCodes.DUPLICATE_CAPABILITY) {
                        announced.set(false)
                        ModWatchLog.w("alarm capability not added: ${code ?: e.javaClass.simpleName}")
                    }
                }
        } catch (t: Throwable) {
            announced.set(false)
            ModWatchLog.w("alarm capability not added: ${t.javaClass.simpleName}")
        }
    }

    internal fun resetForTest() {
        main.removeCallbacksAndMessages(null)
        buzz.stop()
        rules.resetForTest()
        shown = null
        ackListener = null
        restored = false
        sleep()
        letGo(messageLock)
        // (of the application of the test before)
        buzzLock = null
        messageLock = null
    }
}

/** The two buttons of the phone's alarm in its notification; declared only in Common/src/wearMod/AndroidManifest.xml. */
class PhoneAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            PhoneAlarm.act(context, intent.getLongExtra(PhoneAlarm.EXTRA_ID, 0L), intent.getIntExtra(EXTRA_ACTION, 0))
        } catch (t: Throwable) {
            ModWatchLog.w("phone alarm button failed: ${t.javaClass.simpleName}")
        }
    }

    companion object {
        const val EXTRA_ACTION = "mod_phone_alarm_action"
    }
}

/**
 * Which messages of the phone are an alarm here (pure, tested; main thread): a number that is over never rings again -
 * a late "alarm" after its "over" or after the button; the same ring twice (the phone sends until it hears "got it") is
 * one ring; a ring older than [MAX_RING_AGE_MS] is none.
 */
internal class PhoneAlarmRules {

    enum class Change { NOTHING, NEW, RING }

    /** The phone's alarm going on here (it may have stopped vibrating after [BUZZ_MS]). */
    var current: AlarmRelayMessages.Alarm? = null
        private set

    /** Numbers that are over, the newest last. */
    private val over = ArrayDeque<Long>()
    private val overByPhone = ArrayDeque<Long>()

    private var lastId = 0L
    private var lastRingAtMs = 0L

    /** The last alarm before a restart of the process: rung already. */
    fun restore(id: Long, ringAtMs: Long) {
        if (lastId == 0L) {
            lastId = id
            lastRingAtMs = ringAtMs
        }
    }

    fun onAlarm(alarm: AlarmRelayMessages.Alarm): Change {
        if (alarm.id in over) return Change.NOTHING
        val c = current
        // an older alarm late on its way: the newer one stays (much older - the phone's clock was set back)
        if (c != null && alarm.id < c.id && c.id - alarm.id < CLOCK_JUMP_MS) return Change.NOTHING
        val rung = alarm.id == lastId && alarm.ringAtMs <= lastRingAtMs
        val stale = alarm.sentAtMs - alarm.ringAtMs > MAX_RING_AGE_MS
        if (c != null && c.id == alarm.id) {
            if (rung || stale) return Change.NOTHING
            current = alarm
            lastRingAtMs = alarm.ringAtMs
            return Change.RING
        }
        if (stale || rung) return Change.NOTHING
        // the alarm before it is over for good
        if (c != null) forget(c.id)
        current = alarm
        lastId = alarm.id
        lastRingAtMs = alarm.ringAtMs
        return Change.NEW
    }

    /** The number [id] is over. */
    fun forget(id: Long) = add(over, id)

    fun endedByPhone(id: Long) = add(overByPhone, id)

    fun isEndedByPhone(id: Long): Boolean = id in overByPhone

    /** The phone's "over" of [id] is about the alarm going on here: its number, or a later one of the same alarm. */
    fun endedBy(id: Long): Boolean = current?.let { id - it.id in 0 until CLOCK_JUMP_MS } ?: false

    /** The alarm going on is over: returns it. */
    fun finish(): AlarmRelayMessages.Alarm? {
        val c = current ?: return null
        current = null
        forget(c.id)
        return c
    }

    /** The alarm going on goes, as if it had never come: the phone may send it again. */
    fun drop() {
        current = null
        lastId = 0L
        lastRingAtMs = 0L
    }

    private fun add(list: ArrayDeque<Long>, id: Long) {
        if (id in list) return
        list.addLast(id)
        while (list.size > KEPT) list.removeFirst()
    }

    fun resetForTest() {
        current = null
        over.clear()
        overByPhone.clear()
        lastId = 0L
        lastRingAtMs = 0L
    }

    companion object {
        /** The vibration without a reaction (the owner, 11.12): 5 minutes from the phone's last ring. */
        const val BUZZ_MS = 5 * 60_000L

        /** A ring older than this when it was sent is no alarm any more. */
        const val MAX_RING_AGE_MS = 30 * 60_000L

        /** The hardware button snoozes an alarm that rang this lately: 5 minutes of vibration, one of silence. */
        const val SNOOZE_MS = 7 * 60_000L

        const val CLOCK_JUMP_MS = 60 * 60_000L

        private const val KEPT = 16

        /** The two clocks differ by no more than this. */
        private const val CLOCK_SLACK_MS = 10_000L

        /**
         * The acknowledgement made at [atMs] (upstream's; a "cancellation" - [untilMs] the same - is none) belongs to
         * the alarm [alarmId] - the phone time it began - and not to one before it.
         */
        fun acknowledges(atMs: Long, untilMs: Long, alarmId: Long): Boolean =
            atMs > 0L && untilMs > atMs && atMs >= alarmId - CLOCK_SLACK_MS
    }
}
