package tk.glucodata.mod.carelink

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import tk.glucodata.R
import tk.glucodata.mod.notify.ModTopNotify

/**
 * JugglucoNGmod, pump data (stage 4c, 4e; part D1 - the CareLink cloud left the app): two notifications on channel
 * [CHANNEL], both the Bluetooth pump source's ([PumpSourceSwitch]).
 * - "No pump data for over N min" (N - the threshold, not the age at the moment of showing: the notification is not
 *   updated, a frozen age would understate it hours later; critic of the texts 4d, B2): the newest pump data is older
 *   than the warning threshold ([CareLinkSettings.warnAfterMin], 30 min by default, at least
 *   [BLUETOOTH_MIN_WARN_MIN]) while the source is on; once, until the data comes back, then it goes away by itself.
 * - "Pump records are not saved": the journal or basal write has failed cycle after cycle for longer than the same
 *   threshold (critic 4d2, C3: since a failed write moves the data time, "no data" no longer covers it); goes away
 *   after a cycle that wrote fine.
 * A tap opens the pump window (in a build without it - the app). Nothing personal in the text. With the app's
 * notifications or our channel turned off nothing is posted and nothing is marked shown (critic 4d, N6): the next
 * check posts once they are on again.
 * Since 07.12 both come again, with their sound, every "Repeat notification" interval of the pump window while their
 * cause holds ([NotifyRepeatRules]; 1 h by default, off - once as before); the time of the last showing is kept in
 * [CareLinkStateStore], so a restart of the app does not start the interval anew. The watchdog's round
 * ([watchdogRound]) checks the repeats between pump cycles.
 * Since build 48 both stay at the top ([ModTopNotify]), "since ..." in the header in place of the clock.
 */
object CareLinkNotifier {

    /** The pump's important warnings, kept at the top ([ModTopNotify], build 48). */
    const val CHANNEL = ModTopNotify.PUMP

    /** The pump's only channel before build 48; now "Pump: other" - service messages of ordinary importance. */
    const val OTHER_CHANNEL = "mod_carelink"

    internal const val ID_NO_DATA = 1_947_002
    internal const val ID_WRITE_FAIL = 1_947_003

    /** The default warning threshold (the pump window offers 20/30/60 min). */
    const val NO_DATA_MS = CareLinkSettings.DEFAULT_WARN_MIN * 60_000L

    /** No data ever since the source was turned on: "no data" comes this much later than the threshold. */
    internal const val FIRST_DATA_MARGIN_MS = 10 * 60_000L

    /**
     * The lowest "no data" threshold while the Bluetooth pump source is on (critic B2c, C2): the pump brings data about
     * every 8 min (journal of the trial, 27.11) and the watchdog checks every 5 min, so 20 min means two reads missed in
     * a row; a lower threshold stored earlier would warn and take it back cycle after cycle. A higher one is kept.
     */
    internal const val BLUETOOTH_MIN_WARN_MIN = 20

    /**
     * The threshold in force for "no data" and "not saved": the stored one, at least [BLUETOOTH_MIN_WARN_MIN] - a stored
     * 5/10/15 acts as 20, as the pump window shows it (joint review 3, N-1).
     */
    internal fun warnMinInForce(settings: CareLinkSettings): Int = maxOf(settings.warnAfterMin, BLUETOOTH_MIN_WARN_MIN)

    /**
     * After a pump cycle: check the writes and the data age. Each step on its own (critic 4d2, N2): a failure in the
     * write check must not skip the "no data" check.
     */
    fun afterPoll(context: Context, state: CareLinkState, nowMs: Long) {
        val app = context.applicationContext
        try {
            checkWrites(app, state, nowMs)
        } catch (t: Throwable) {
            CareLinkLog.w("write check failed (${t.javaClass.simpleName})")
        }
        checkNoData(app, state, nowMs) // has its own try
    }

    /**
     * "Pump records are not saved": a cycle that wrote fine clears the mark and the notification; a write error starts
     * the clock (first failing cycle) or, past the threshold, shows the notification (repeats - [showOrRepeat]). A cycle with nothing to write
     * keeps the write error in the state while the clock runs (critic 4d, N1; 4d2, N1). Source off meanwhile - nothing
     * (critic 4d, N2). Marked shown while the notifications are off - the mark goes (critic 4d2, N4, see [blocked]).
     * Alive while the Bluetooth pump source is on.
     */
    internal fun checkWrites(context: Context, state: CareLinkState, nowMs: Long) {
        synchronized(checkLock) { writesLocked(context.applicationContext, state, nowMs) }
    }

    /** [checkWrites] under [checkLock]. */
    private fun writesLocked(app: Context, state: CareLinkState, nowMs: Long) {
        if (!PumpSourceSwitch.bluetoothOn(app)) return
        val store = CareLinkStateStore(app)
        when {
            state.status == CareLinkStatus.OK -> {
                if (store.writeFailSinceMs != null) store.writeFailSinceMs = null
                if (store.writeFailShown) {
                    cancel(app, ID_WRITE_FAIL)
                    store.writeFailShown = false
                }
                if (store.writeFailShownAtMs != null) store.writeFailShownAtMs = null
            }
            // shown already: repeated until a cycle writes fine, whatever else the last cycle ended with (critic 07.12;
            // today a failed cycle always carries WRITE - the only kind -, so this only guards a kind added later)
            state.status != CareLinkStatus.OK &&
                (state.lastError?.kind == CareLinkErrorKind.WRITE || store.writeFailShown) -> {
                val since = store.writeFailSinceMs ?: nowMs.also { store.writeFailSinceMs = it }
                val minutes = ((nowMs - since) / 60_000L).toInt()
                val settings = CareLinkSettings(app)
                if (nowMs - since < warnMinInForce(settings) * 60_000L) return
                if (!showOrRepeat(app, ID_WRITE_FAIL, store.writeFailShown, store.writeFailShownAtMs, nowMs, settings) {
                        store.writeFailShownAtMs = nowMs
                    }) return
                val posted = post(app, ID_WRITE_FAIL, app.getString(R.string.mod_carelink_write_fail_title),
                    app.getString(R.string.mod_carelink_write_fail_text, minutes), nowMs, since)
                if (posted != store.writeFailShown) store.writeFailShown = posted
                if (posted) store.writeFailShownAtMs = nowMs else if (store.writeFailShownAtMs != null) store.writeFailShownAtMs = null
            }
        }
    }

    /**
     * "No pump data for over N min": shown (and repeated - [showOrRepeat]) when the newest pump data is older than the warning threshold while
     * the Bluetooth pump source is on; taken away when data is fresh again or the source is off. Called after every
     * pump cycle, by the source's watchdog without a cycle and by the pump window when the threshold changes. The base
     * is the newest data or, when none has come since the source was turned on, that moment
     * ([PumpSourceSwitch.onSinceMs]) 10 min later ([FIRST_DATA_MARGIN_MS]) - older data does not make the source's first
     * minutes "no data". The threshold is read each time and is at least [BLUETOOTH_MIN_WARN_MIN] (the title names the
     * threshold in force).
     */
    fun checkNoData(context: Context, state: CareLinkState = CareLinkStateStore(context).read(),
                    nowMs: Long = CareLinkClock.now()) {
        val app = context.applicationContext
        try {
            synchronized(checkLock) { noDataLocked(app, state, nowMs) }
        } catch (t: Throwable) {
            CareLinkLog.w("no-data check failed (${t.javaClass.simpleName})")
        }
    }

    /** [checkNoData] under [checkLock]. */
    private fun noDataLocked(app: Context, state: CareLinkState, nowMs: Long) {
        val store = CareLinkStateStore(app)
        val settings = CareLinkSettings(app)
        val live = PumpSourceSwitch.bluetoothOn(app)
        val last = if (!live) null else
            listOfNotNull(state.lastDataAtMs, PumpSourceSwitch.onSinceMs(app)?.plus(FIRST_DATA_MARGIN_MS)).maxOrNull()
        val warnMin = warnMinInForce(settings)
        val stale = live && last != null && nowMs - last >= warnMin * 60_000L
        if (stale) {
            if (!showOrRepeat(app, ID_NO_DATA, store.noDataShown, store.noDataShownAtMs, nowMs, settings) {
                    store.noDataShownAtMs = nowMs
                }) return
            // "since": the newest data, or the source turned on after it - without the margin, a real moment
            val since = listOfNotNull(state.lastDataAtMs, PumpSourceSwitch.onSinceMs(app)).maxOrNull()
            val posted = post(app, ID_NO_DATA, app.getString(R.string.mod_carelink_no_data_title, warnMin),
                app.getString(R.string.mod_carelink_no_data_text), nowMs, since)
            if (posted != store.noDataShown) store.noDataShown = posted
            if (posted) store.noDataShownAtMs = nowMs else if (store.noDataShownAtMs != null) store.noDataShownAtMs = null
        } else {
            if (store.noDataShown) {
                cancel(app, ID_NO_DATA)
                store.noDataShown = false
            }
            if (store.noDataShownAtMs != null) store.noDataShownAtMs = null
        }
    }

    /**
     * The watchdog's round (every 5 min, no pump cycle needed; also a change of "Repeat notification"): "no data" as
     * [checkNoData]; "not saved" only while it is shown - its repeat, with the cause as the last cycle left it (its
     * first showing still waits for a cycle). Each on its own. The state is read under [checkLock]: a pump cycle's
     * checks at the same moment run before or after, never beside (critic 07.12: two sounds at once).
     */
    fun watchdogRound(context: Context, nowMs: Long = CareLinkClock.now()) {
        val app = context.applicationContext
        synchronized(checkLock) {
            val state = try {
                CareLinkStateStore(app).read()
            } catch (t: Throwable) {
                CareLinkLog.w("state not read for the round (${t.javaClass.simpleName})")
                return
            }
            try {
                if (CareLinkStateStore(app).writeFailShown) checkWrites(app, state, nowMs)
            } catch (t: Throwable) {
                CareLinkLog.w("write repeat check failed (${t.javaClass.simpleName})")
            }
            checkNoData(app, state, nowMs) // has its own try; the lock is re-entrant
        }
    }

    /**
     * One lock for [checkWrites], [checkNoData] and [watchdogRound]: the pump cycle (its own thread) and the watchdog's
     * round may come at the same moment, and both would see "due" and post - two sounds (critic 07.12).
     */
    private val checkLock = Any()

    /**
     * The cause of notification [id] holds: post it now? Not shown yet - yes; shown, but the notifications or our
     * channel are off - yes (Android removed it: the post fails and the mark goes, [blocked]); shown and the person's
     * interval passed ([NotifyRepeatRules], swiped or not) - yes, the shown one taken away first, so that the new one
     * sounds ([post] alerts only once per notification); else no. A mark of an older build without a time gets the
     * time now ([markNow]) and waits a full interval.
     */
    private inline fun showOrRepeat(
        app: Context, id: Int, shown: Boolean, shownAtMs: Long?, nowMs: Long, settings: CareLinkSettings,
        markNow: () -> Unit,
    ): Boolean {
        if (shown && blocked(app)) return true
        return when (NotifyRepeatRules.step(shown, shownAtMs, nowMs, settings.repeatMin)) {
            NotifyStep.POST -> true
            NotifyStep.REPEAT -> {
                cancel(app, id)
                CareLinkLog.i("notification shown again: " + if (id == ID_NO_DATA) "no pump data" else "records not saved")
                true
            }
            NotifyStep.KEEP -> {
                if (shownAtMs == null) markNow()
                false
            }
        }
    }

    /** Every notification of the channel goes away, with its marks and clock. */
    fun cancelAll(context: Context) {
        val app = context.applicationContext
        try {
            cancel(app, ID_NO_DATA)
            cancel(app, ID_WRITE_FAIL)
            CareLinkStateStore(app).apply {
                noDataShown = false
                writeFailShown = false
                writeFailSinceMs = null
                noDataShownAtMs = null
                writeFailShownAtMs = null
            }
        } catch (t: Throwable) {
            CareLinkLog.w("notifications not removed (${t.javaClass.simpleName})")
        }
    }

    /** [sinceMs] - when the cause began. false - not shown (notifications off for the app, our channel off, or refused). */
    private fun post(app: Context, id: Int, title: String, text: String, nowMs: Long, sinceMs: Long?): Boolean {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return false
        if (!nm.areNotificationsEnabled()) {
            CareLinkLog.i("notification not shown: notifications are off")
            return false
        }
        if (!ensureChannel(app)) return false // logged there; the next check tries again
        if (channelOff(app)) {
            CareLinkLog.i("notification not shown: the pump channel is off")
            return false
        }
        val tap = tapIntent(app)?.let {
            PendingIntent.getActivity(app, id, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val n = NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.novalue)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .apply { if (tap != null) setContentIntent(tap) }
            .let { ModTopNotify.onTop(app, it, CHANNEL, id, nowMs, sinceMs) }
            .build()
        return try {
            nm.notify(id, n)
            true
        } catch (e: SecurityException) {
            CareLinkLog.w("notification refused (${e.javaClass.simpleName})")
            false
        }
    }

    /** The pump window when this build has it (the `mod` manifest), else the app's main window. */
    internal fun tapIntent(app: Context): Intent? =
        tk.glucodata.mod.pumpbt.PumpBtActivity.intentIfDeclared(app)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            ?: app.packageManager.getLaunchIntentForPackage(app.packageName)

    /**
     * The person turned channel [CHANNEL] off in the system (critic 4d, N6): Android then drops our notifications
     * silently. Not made yet (right after the update to build 48) - as its old channel, whose choice it will take over;
     * false when there is neither (it is made on and so not off).
     */
    internal fun channelOff(context: Context): Boolean {
        val nm = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return false
        return ModTopNotify.off(context, if (nm.getNotificationChannel(CHANNEL) != null) CHANNEL else OTHER_CHANNEL)
    }

    /**
     * The app's notifications or our channel are off. A notification marked shown is then gone (Android removes it):
     * the checks drop the mark, so the first check after they are on again posts it (critic 4d2, N4). A swipe or a tap
     * keeps the mark - posted again only as the repeat of "Repeat notification" ([showOrRepeat]), or not at all with
     * the repeat off, until the cause goes.
     */
    private fun blocked(app: Context): Boolean {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return false
        return !nm.areNotificationsEnabled() || channelOff(app)
    }

    private fun cancel(app: Context, id: Int) {
        app.getSystemService(NotificationManager::class.java)?.cancel(id)
    }

    /**
     * Creates channel [CHANNEL] if it is not there, with the person's choice on the old one ([ModTopNotify.taken]).
     * Internal for the pump window: its "sound and vibration" button opens the channel's system screen, which needs the
     * channel to exist first (critic of the joints, N4). An old channel is renamed at the same moment, or the phone's
     * settings would show two channels called "Pump". false - could not be made.
     */
    internal fun ensureChannel(context: Context): Boolean {
        val app = context.applicationContext
        val made = topChannel(app)
        if (app.getSystemService(NotificationManager::class.java)?.getNotificationChannel(OTHER_CHANNEL) != null) otherChannel(app)
        return made
    }

    /**
     * Creates [OTHER_CHANNEL] if it is not there, for the service messages. [CHANNEL] first: it takes over the person's
     * choice on the pump's old channel, and must not take one made later on "Pump: other".
     */
    internal fun ensureOtherChannel(context: Context) {
        val app = context.applicationContext
        topChannel(app)
        otherChannel(app)
    }

    /** The person turned [OTHER_CHANNEL] off in the system; false when it is not made yet. */
    internal fun otherChannelOff(context: Context): Boolean = ModTopNotify.off(context, OTHER_CHANNEL)

    private fun topChannel(app: Context): Boolean = ModTopNotify.ensureChannel(
        app, CHANNEL, app.getString(R.string.mod_carelink_channel_name), app.getString(R.string.mod_carelink_channel_description),
        silentByDefault = false, oldId = OTHER_CHANNEL, deleteOld = false,
    )

    private fun otherChannel(app: Context) {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        val name = app.getString(R.string.mod_carelink_other_channel_name)
        val description = app.getString(R.string.mod_carelink_other_channel_description)
        val existing = nm.getNotificationChannel(OTHER_CHANNEL)
        // a channel made by an older build keeps the old name and text: made again with the same id, Android takes
        // the new name and description and keeps the person's importance and sound (joint review 3, N-2)
        if (existing != null && existing.name?.toString() == name && existing.description == description) return
        nm.createNotificationChannel(
            NotificationChannel(OTHER_CHANNEL, name, NotificationManager.IMPORTANCE_DEFAULT).apply { this.description = description },
        )
    }
}
