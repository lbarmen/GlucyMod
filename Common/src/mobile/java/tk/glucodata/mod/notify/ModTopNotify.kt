package tk.glucodata.mod.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.service.notification.StatusBarNotification
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import tk.glucodata.Log
import tk.glucodata.R
import tk.glucodata.mod.iob.ModPumpIobLine

/**
 * JugglucoNGmod, build 48 (the owner, 25.12): the pump's and the calibration's notifications stay at the top of the
 * ordinary ones - they got lost among the others. Android has no "always first" for an ordinary notification: calls, the
 * player and conversations keep their own places above. What an app can do, and what this does for all of ours:
 * - channels of high importance ([PUMP], [NOTICES], [CALIBRATION]). The importance of a channel cannot be raised once
 *   made, so they are new ones; the person's choice on the old channel is taken over ([taken]): turned off stays off,
 *   made silent stays silent, its sound and vibration are copied.
 * - every notification in its own group ([onTop]): Android folds four or more loose notifications of one app into one
 *   row, and with it an important one.
 * - the time: among equals the newer one is higher (from Android 15 on among all of a section, whatever their
 *   importance: there an ordinary newer one stands above until the next lift), so what still hangs gets the present
 *   time, silently, every [LIFT_MS] ([lift], from the pump's watchdog round and the calibration check). The header's
 *   clock would then claim the notification is new, so it is off and "since 14:05" stands there instead ([header]).
 *
 * A channel without sound and vibration never pops up either: Android shows a pop-up by importance alone, so such a
 * notification is posted silent ([NotificationCompat.Builder.setSilent]).
 */
internal object ModTopNotify {

    private const val TAG = "ModTopNotify"

    /** Pump warnings; before: `mod_carelink`, which keeps the service messages. */
    const val PUMP = "mod_pump_top"

    /** Pump signals, silent; before: `mod_pump_notices` with low importance - under everything, among the silent ones. */
    const val NOTICES = "mod_pump_notices_top"

    /** The calibration reminder; before: `mod_calreminder`. */
    const val CALIBRATION = "mod_calreminder_top"

    private val CHANNELS = setOf(PUMP, NOTICES, CALIBRATION)

    /** The ids of all our notifications: nothing else is ever lifted. */
    private val IDS = 1_947_000..1_947_199

    /** What still hangs is lifted this often. */
    const val LIFT_MS = 10 * 60_000L

    /** One shown this recently may still sound or stand popped up: a silent update would take its pop-up away. */
    const val NEW_MS = 60_000L

    /** Wall clock when the notification goes by itself: a lift must not start its hour anew. */
    private const val EXTRA_UNTIL = "tk.glucodata.mod.notify.UNTIL"

    /** The times behind [header], for the lift: by then the day may be over. */
    private const val EXTRA_SINCE = "tk.glucodata.mod.notify.SINCE"
    private const val EXTRA_AT = "tk.glucodata.mod.notify.AT"
    private const val EXTRA_SHOWN = "tk.glucodata.mod.notify.SHOWN"

    /** What a new channel takes over from the person's choice on the old one. */
    data class Taken(val off: Boolean, val silent: Boolean)

    /**
     * [oldImportance] - of the old channel, null - never made; [silentByDefault] - ours is made without sound. An old
     * channel below the ordinary importance has no sound, whoever set it so.
     */
    fun taken(oldImportance: Int?, silentByDefault: Boolean): Taken = when {
        oldImportance == null -> Taken(off = false, silent = silentByDefault)
        oldImportance == NotificationManager.IMPORTANCE_NONE -> Taken(off = true, silent = silentByDefault)
        else -> Taken(off = false, silent = oldImportance < NotificationManager.IMPORTANCE_DEFAULT)
    }

    /**
     * Makes channel [id] (high importance) if it is not there, with the person's choice on [oldId]; [deleteOld] - the old
     * one is no longer used and goes. An existing channel only gets a changed name or text: Android keeps the person's
     * importance and sound. false - could not be made.
     */
    fun ensureChannel(
        context: Context, id: String, name: String, description: String, silentByDefault: Boolean, oldId: String, deleteOld: Boolean,
    ): Boolean {
        return try {
            val nm = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return false
            val existing = nm.getNotificationChannel(id)
            if (existing != null) {
                if (existing.name?.toString() != name || existing.description != description) {
                    nm.createNotificationChannel(NotificationChannel(id, name, existing.importance).apply { this.description = description })
                }
                return true
            }
            val old = nm.getNotificationChannel(oldId)
            val t = taken(old?.importance, silentByDefault)
            val importance = if (t.off) NotificationManager.IMPORTANCE_NONE else NotificationManager.IMPORTANCE_HIGH
            nm.createNotificationChannel(
                NotificationChannel(id, name, importance).apply {
                    this.description = description
                    if (t.silent) {
                        setSound(null, null)
                        enableVibration(false)
                    } else if (old != null && !t.off) {
                        setSound(old.sound, old.audioAttributes)
                        // a pattern turns the vibration on, null turns it off: the switch only without a pattern
                        val pattern = old.vibrationPattern
                        if (old.shouldVibrate() && pattern != null) vibrationPattern = pattern else enableVibration(old.shouldVibrate())
                    }
                },
            )
            if (deleteOld && old != null) nm.deleteNotificationChannel(oldId)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "channel $id not made (${t.javaClass.simpleName})")
            false
        }
    }

    /** The person turned [channel] off in the system; false when it is not made yet. */
    fun off(context: Context, channel: String): Boolean = try {
        context.applicationContext.getSystemService(NotificationManager::class.java)
            ?.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE
    } catch (_: Throwable) {
        false
    }

    /**
     * What a notification [id] on [channel] (made before) needs to stay at the top: its own group, the present time
     * without a clock in the header, [header] there instead - of [sinceMs], when the cause began, of [atMs], when a text
     * names only the hour of its event, or of [shownMs], when it is told: the cause's own time is not known -, silent on a
     * channel without sound and vibration. [untilMs] - it goes by itself then, however often it is lifted.
     */
    fun onTop(
        app: Context, b: NotificationCompat.Builder, channel: String, id: Int, nowMs: Long, sinceMs: Long?,
        untilMs: Long? = null, atMs: Long? = null, shownMs: Long? = null,
    ): NotificationCompat.Builder {
        b.setPriority(NotificationCompat.PRIORITY_HIGH).setGroup("mod_top_$id").setWhen(nowMs).setShowWhen(false)
        header(app, nowMs, sinceMs, atMs, shownMs)?.let { b.setSubText(it) }
        if (sinceMs != null) b.extras.putLong(EXTRA_SINCE, sinceMs)
        if (atMs != null) b.extras.putLong(EXTRA_AT, atMs)
        if (shownMs != null) b.extras.putLong(EXTRA_SHOWN, shownMs)
        if (soundless(app, channel)) b.setSilent(true)
        if (untilMs != null) {
            b.setTimeoutAfter((untilMs - nowMs).coerceAtLeast(1L))
            b.extras.putLong(EXTRA_UNTIL, untilMs)
        }
        return b
    }

    /** [channel] has neither sound nor vibration (ours by default, or the person's choice). */
    private fun soundless(app: Context, channel: String): Boolean =
        app.getSystemService(NotificationManager::class.java)?.getNotificationChannel(channel)
            ?.let { it.sound == null && !it.shouldVibrate() } == true

    /** The clock time in the phone's own format. */
    internal fun clock(app: Context, ms: Long): String {
        val locale = Locale.getDefault()
        return ModPumpIobLine.clock(ms, ZoneId.systemDefault(), ModPumpIobLine.clockPattern(app, locale), locale)
    }

    /**
     * The header's line in place of its clock: "since 14:05", begun on another day - "since 24 Dec, 14:05"; for an event
     * at [atMs] whose text names only the hour - its day, once that is not today; told at [shownMs] - that clock time as
     * Android writes it, without "since" (nobody may take it for the time of the bolus it is about). null - nothing to add.
     */
    internal fun header(app: Context, nowMs: Long, sinceMs: Long?, atMs: Long?, shownMs: Long? = null): String? {
        val zone = ZoneId.systemDefault()
        fun date(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        fun day(ms: Long): String {
            val locale = Locale.getDefault()
            return ModPumpIobLine.clock(ms, zone, DateFormat.getBestDateTimePattern(locale, "dMMM"), locale)
        }
        fun time(ms: Long) = clock(app, ms).let { if (date(ms) == date(nowMs)) it else "${day(ms)}, $it" }
        return when {
            sinceMs != null -> app.getString(R.string.mod_top_since, time(sinceMs))
            shownMs != null -> time(shownMs)
            atMs != null && date(atMs) != date(nowMs) -> day(atMs)
            else -> null
        }
    }

    /** A notification of time [whenMs] is due for a lift; a time far ahead of the clock (it went back) too. */
    fun liftDue(whenMs: Long, nowMs: Long): Boolean = nowMs - whenMs >= LIFT_MS || whenMs - nowMs >= NEW_MS

    /**
     * Shown within [NEW_MS] of [nowMs], on either side of it: the pump's watchdog takes its time at the start of a round,
     * tells "no pump data" in the middle and lifts at the end - by then the new one is a little ahead of that time.
     */
    fun isNew(whenMs: Long, nowMs: Long): Boolean = nowMs - whenMs in -NEW_MS + 1 until NEW_MS

    /**
     * Gives the present time to our top notifications that still hang once one of them is [LIFT_MS] old: silently (a
     * lift never sounds, not even when the person swiped the notification at that very moment), text and buttons as they
     * were, "since" with its day once that is over. All of them together and in the order they stand - one lifted alone
     * would pass a newer one; one shown this minute ([NEW_MS]) is left as it is, above them. One past its own end goes.
     * Cheap when nothing hangs; any thread, never throws.
     */
    fun lift(context: Context, nowMs: Long = System.currentTimeMillis()) {
        try {
            val app = context.applicationContext
            val nm = app.getSystemService(NotificationManager::class.java) ?: return
            val ours = active(nm)
            if (ours.none { liftDue(it.notification.`when`, nowMs) }) return
            val (new, hanging) = ours.partition { isNew(it.notification.`when`, nowMs) }
            val top = new.minOfOrNull { it.notification.`when` - 1L } ?: nowMs
            hanging.sortedByDescending { it.notification.`when` }.forEachIndexed { i, sbn -> liftOne(app, nm, sbn, nowMs, top - i) }
        } catch (t: Throwable) {
            Log.w(TAG, "not lifted (${t.javaClass.simpleName})")
        }
    }

    private fun active(nm: NotificationManager): List<StatusBarNotification> =
        nm.activeNotifications.orEmpty().filter { it.id in IDS && it.notification?.channelId in CHANNELS }

    private fun liftOne(app: Context, nm: NotificationManager, sbn: StatusBarNotification, nowMs: Long, whenMs: Long) {
        val n = sbn.notification
        fun kept(key: String) = n.extras?.getLong(key, 0L)?.takeIf { it > 0L }
        val until = kept(EXTRA_UNTIL)
        // answered, replaced or swiped since the list was read (another thread): the old one must not come back over it
        if (active(nm).none { it.id == sbn.id && it.tag == sbn.tag && it.postTime == sbn.postTime }) return
        if (until != null && until <= nowMs) {
            nm.cancel(sbn.tag, sbn.id)
            return
        }
        val b = Notification.Builder.recoverBuilder(app, n)
            .setWhen(whenMs)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
        header(app, nowMs, kept(EXTRA_SINCE), kept(EXTRA_AT), kept(EXTRA_SHOWN))?.let { b.setSubText(it) }
        if (until != null) b.setTimeoutAfter(until - nowMs)
        nm.notify(sbn.tag, sbn.id, b.build())
    }
}
