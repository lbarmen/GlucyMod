package tk.glucodata.mod.snooze

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import tk.glucodata.CustomAlertAccess
import tk.glucodata.Log
import tk.glucodata.Notify
import tk.glucodata.WearAlertSync
import tk.glucodata.alerts.AlertActions
import tk.glucodata.alerts.AlertType
import tk.glucodata.alerts.CustomAlertConfig
import tk.glucodata.alerts.CustomAlertRepository
import tk.glucodata.alerts.SnoozeManager

/**
 * JugglucoNGmod, alert pause (build 44): puts groups of glucose alerts on pause through upstream's own snooze, and
 * takes them off. Upstream does the silencing - a snoozed alert does not sound and its episode waits; when the snooze
 * ends and glucose is still past the threshold it sounds on the next reading. Ours is only which types, until when,
 * our record of it, the notification while it lasts and our alarm at its end.
 *
 * - A type of the group that sounds now is stopped the way upstream's own buttons stop it ([AlertActions.handle] with
 *   the same minutes), so the watch learns it too; the others get a preemptive snooze ([SnoozeManager.snoozeUntil]).
 *   With build 43's logic the watch asks the phone and stays silent for a snoozed type.
 * - Custom alerts ("all" only): every enabled one gets upstream's snooze ([CustomAlertAccess.snoozeAlert]). Which custom
 *   alert sounds now upstream does not tell; its retries stop, its current ring plays out.
 * - The truth is upstream's state: our record holds the exact ends we gave; an item whose end differs or is gone was
 *   cleared or replaced by upstream's ways and is not ours any more ([SnoozePolicy.reconcile]). Checked when the window
 *   or the settings row opens, at our end alarm and at every process start (reboot, killed process).
 * Nothing personal in the log: parts, minutes and counts only.
 */
object ModSnooze {

    private const val TAG = "ModSnooze"
    private const val PREFS = "tk.glucodata.mod.snooze"
    private const val KEY_RECORD = "record"
    private const val KEY_LAST_MINUTES = "last_minutes"
    private const val KEY_CLEARED_CUSTOM = "cleared_custom"
    internal const val ACTION_END = "tk.glucodata.mod.snooze.END"
    internal const val ACTION_RESUME = "tk.glucodata.mod.snooze.RESUME"
    private const val RC_END = 1_947_305

    /** Our end alarm comes this long after the end: upstream's snooze must be over when we look. */
    private const val END_ALARM_LAG_MS = 1_000L

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun lastMinutes(context: Context): Int =
        SnoozePolicy.sanitizeMinutes(prefs(context).getInt(KEY_LAST_MINUTES, SnoozePolicy.DEFAULT_MINUTES))

    fun saveLastMinutes(context: Context, minutes: Int) {
        prefs(context).edit().putInt(KEY_LAST_MINUTES, SnoozePolicy.sanitizeMinutes(minutes)).apply()
    }

    internal fun load(context: Context): PauseRecord = SnoozePolicy.decode(prefs(context).getString(KEY_RECORD, null))

    /** At once (commit): a killed process must not leave upstream's snoozes without our record, notification, alarm. */
    private fun save(context: Context, record: PauseRecord) {
        prefs(context).edit().putString(KEY_RECORD, SnoozePolicy.encode(record)).commit()
    }

    /**
     * Custom alerts we took off the pause, with the end they had. Upstream's alert settings screen keeps its own copy
     * of the custom alert list and writes it back whole on any edit - with our old end in it. Until that end, each
     * check takes such an alert off again ([reconcileLocked]).
     */
    private fun clearedCustom(context: Context): Map<String, Long> =
        SnoozePolicy.decode(prefs(context).getString(KEY_CLEARED_CUSTOM, null)).entry(PausePart.CUSTOM)?.items.orEmpty()

    private fun saveClearedCustom(context: Context, items: Map<String, Long>) {
        val text = if (items.isEmpty()) "" else SnoozePolicy.encode(PauseRecord(listOf(
            PauseEntry(PausePart.CUSTOM, items.values.max(), items))))
        prefs(context).edit().putString(KEY_CLEARED_CUSTOM, text).commit()
    }

    /** Puts [group] on pause for [minutes] (a wheel value); a second press of a part replaces its end. */
    @Synchronized
    fun pause(context: Context, group: PauseGroup, minutes: Int): PauseRecord {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val m = SnoozePolicy.sanitizeMinutes(minutes)
        val until = SnoozePolicy.untilMs(now, m)
        val record = reconcileLocked(app, now, notify = false)
        val items = LinkedHashMap<PausePart, Map<String, Long>>()
        for (part in SnoozePolicy.parts(group)) {
            items[part] = if (part == PausePart.CUSTOM) snoozeCustom(m) else snoozeTypes(part, m, until)
        }
        // A custom alert's former end of ours (a shorter press now): their settings screen may write it back too.
        val replaced = record.entry(PausePart.CUSTOM)?.items.orEmpty()
            .filter { (id, old) -> old > now && items[PausePart.CUSTOM]?.get(id)?.let { it != old } == true }
        if (replaced.isNotEmpty()) saveClearedCustom(app, clearedCustom(app).filterValues { it > now } + replaced)
        val next = SnoozePolicy.press(record, until, items)
        save(app, next)
        schedule(app, next)
        ModSnoozeNotifier.showOngoing(app, next, now)
        Log.i(TAG, "pause ${group.name} ${m} min, types ${items.values.sumOf { it.size }}")
        return next
    }

    private fun snoozeTypes(part: PausePart, minutes: Int, until: Long): Map<String, Long> {
        val items = LinkedHashMap<String, Long>()
        for (type in SnoozePolicy.types(part)) {
            try {
                if (Notify.isPresentedStandardAlert(type.id)) {
                    // Sounding now: upstream's button path stops the sound and tells the watch.
                    AlertActions.handle(type.id, null, minutes)
                    // Upstream's path set nothing (its manual test, for one): our preemptive snooze still holds it.
                    if (SnoozeManager.getSnoozeState(type) == null) {
                        SnoozeManager.snoozeUntil(type, until, preemptive = true)
                    }
                } else {
                    // Any earlier snooze of the type (ours, the alarm screen's) gets this end. One set by upstream's
                    // button path (not preemptive: the alarm screen, the watch, our stop of a sounding alarm) also
                    // holds the watch's acknowledgement with the same end, which silences the type by itself: its
                    // cancel goes too (the watch learns it), or a shorter pause over a longer one would leave the
                    // longer silence. The new snooze first, then the cancel: no moment with neither. (Not asked
                    // through WearAlertSync.isSuppressed: build 43 gives it its own meaning, PhoneLeadsContractTest.)
                    val buttonSnooze = SnoozeManager.getSnoozeState(type)?.isPreemptive == false
                    SnoozeManager.snoozeUntil(type, until, preemptive = true)
                    if (buttonSnooze) WearAlertSync.onSnoozeCleared(type.id)
                }
                SnoozeManager.getSnoozeState(type)?.let { items[type.id.toString()] = it.snoozeUntilMillis }
            } catch (t: Throwable) {
                Log.stack(TAG, "pause ${type.name}", t)
            }
        }
        return items
    }

    private fun snoozeCustom(minutes: Int): Map<String, Long> {
        val items = LinkedHashMap<String, Long>()
        val on = try {
            CustomAlertRepository.getAll().filter { it.enabled }
        } catch (t: Throwable) {
            Log.stack(TAG, "custom alerts not read", t)
            emptyList()
        }
        for (c in on) {
            if (!CustomAlertAccess.snoozeAlert(c.id, minutes)) continue
            customById()[c.id]?.snoozedUntil?.let { items[c.id] = it }
        }
        return items
    }

    /** Takes [parts] off the pause: only what still holds our end (upstream's own snoozes stay). */
    @Synchronized
    fun resume(context: Context, parts: Collection<PausePart>): PauseRecord {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val record = reconcileLocked(app, now, notify = false)
        val customs by lazy { customById() }
        val customOff = LinkedHashMap(clearedCustom(app).filterValues { it > now })
        var cleared = 0
        for (e in record.entries.filter { it.part in parts }) {
            for ((key, until) in e.items) {
                try {
                    if (e.part == PausePart.CUSTOM) {
                        if (customs[key]?.snoozedUntil == until && CustomAlertAccess.snoozeAlert(key, 0)) {
                            cleared++
                            customOff[key] = until
                        }
                    } else {
                        val type = key.toIntOrNull()?.let(AlertType::fromId) ?: continue
                        if (SnoozeManager.getSnoozeState(type)?.snoozeUntilMillis == until) {
                            SnoozeManager.clearSnooze(type)
                            cleared++
                        }
                    }
                } catch (t: Throwable) {
                    Log.stack(TAG, "resume ${e.part.name}", t)
                }
            }
        }
        val next = record.without(parts)
        save(app, next)
        saveClearedCustom(app, customOff)
        schedule(app, next)
        if (next.isEmpty) ModSnoozeNotifier.cancelOngoing(app) else ModSnoozeNotifier.showOngoing(app, next, now)
        Log.i(TAG, "resume ${parts.joinToString { it.name }}, cleared $cleared")
        return next
    }

    /** Checks our record against upstream's state, keeps the notification and the end alarm in step with it. */
    @Synchronized
    fun reconcile(context: Context, reason: String): PauseRecord {
        val app = context.applicationContext
        val r = reconcileLocked(app, System.currentTimeMillis(), notify = true)
        Log.i(TAG, "check ($reason): parts ${r.entries.size}")
        return r
    }

    private fun reconcileLocked(app: Context, now: Long, notify: Boolean): PauseRecord {
        retakeClearedCustom(app, now)
        val before = load(app)
        if (before.isEmpty) {
            if (notify) ModSnoozeNotifier.cancelOngoing(app)
            return before
        }
        val customs by lazy { customById() }
        val r = SnoozePolicy.reconcile(before, now) { part, key ->
            if (part == PausePart.CUSTOM) {
                // switched off and on again during the pause it keeps our end: still ours, "Turn on" must reach it
                customs[key]?.snoozedUntil?.takeIf { it > now }
            } else {
                key.toIntOrNull()?.let(AlertType::fromId)?.let { SnoozeManager.getSnoozeState(it)?.snoozeUntilMillis }
            }
        }
        if (r.changed(before)) save(app, r.record)
        if (notify) {
            schedule(app, r.record)
            if (r.record.isEmpty) {
                ModSnoozeNotifier.cancelOngoing(app)
                if (SnoozePolicy.notesEnd(before, r, now)) ModSnoozeNotifier.showEnded(app)
            } else {
                ModSnoozeNotifier.showOngoing(app, r.record, now)
            }
        }
        return r.record
    }

    /** A custom alert we took off the pause that holds exactly our old end again (written back by their screen). */
    private fun retakeClearedCustom(app: Context, now: Long) {
        val cleared = clearedCustom(app)
        if (cleared.isEmpty()) return
        val keep = cleared.filterValues { it > now }
        if (keep.isNotEmpty()) {
            val customs = customById()
            for ((id, until) in keep) {
                if (customs[id]?.snoozedUntil == until && CustomAlertAccess.snoozeAlert(id, 0)) {
                    Log.i(TAG, "custom alert taken off the pause again")
                }
            }
        }
        if (keep.size != cleared.size) saveClearedCustom(app, keep)
    }

    private fun customById(): Map<String, CustomAlertConfig> = try {
        CustomAlertRepository.getAll().associateBy { it.id }
    } catch (t: Throwable) {
        Log.stack(TAG, "custom alerts not read", t)
        emptyMap()
    }

    /** Our alarm at the nearest end of a part (none without a pause). */
    private fun schedule(app: Context, record: PauseRecord) {
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            app, RC_END,
            Intent(app, ModSnoozeReceiver::class.java).setAction(ACTION_END),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val next = record.nextEndMs()
        try {
            if (next == null) {
                am.cancel(pi)
                return
            }
            val at = next + END_ALARM_LAG_MS
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        } catch (t: Throwable) {
            Log.stack(TAG, "end alarm", t)
        }
    }

    /** The settings row: what is on pause now ("No pause" / "Lows until 14:30" / ...). */
    fun rowSubtitle(context: Context): String {
        val app = context.applicationContext
        val record = try {
            reconcile(app, "row")
        } catch (t: Throwable) {
            Log.stack(TAG, "row", t)
            PauseRecord()
        }
        return ModSnoozeTexts.rowSubtitle(app, record, System.currentTimeMillis())
    }
}

/** Our end alarm and the notification's "Turn on". Only our own PendingIntents reach it (not exported). */
class ModSnoozeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        try {
            when (intent?.action) {
                ModSnooze.ACTION_END -> ModSnooze.reconcile(context, "end")
                ModSnooze.ACTION_RESUME -> ModSnooze.resume(context, PausePart.entries)
            }
        } catch (t: Throwable) {
            Log.stack("ModSnooze", "receiver", t)
        }
    }
}

/**
 * Alert pause starter: on every process start (after Application.onCreate, posted to the main thread) checks the pause
 * - after a reboot our end alarm is gone, after a killed process the notification may be stale. Not exported.
 */
class ModSnoozeStarter : ContentProvider() {
    override fun onCreate(): Boolean {
        try {
            val app = context?.applicationContext ?: return true
            Handler(Looper.getMainLooper()).post {
                try {
                    ModSnooze.reconcile(app, "start")
                } catch (t: Throwable) {
                    Log.stack("ModSnooze", "start", t)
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
