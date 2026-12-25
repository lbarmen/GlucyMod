package tk.glucodata.mod.calreminder

import android.content.Context

/**
 * JugglucoNGmod, calibration reminder: our own preference file `mod_calreminder` - the settings (`c.*`) and what the
 * current sensor has been told (`s.*`, one sensor at a time: another serial starts from zero). Upstream's files are not
 * touched. Kept out of the Compose files on purpose (upstream's ArchitectureGateTests). Read-modify-write under one
 * lock: our checking thread and the notification buttons both write.
 */
object CalReminderStore {
    const val FILE = "mod_calreminder"
    private val lock = Any()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun settings(context: Context): CalReminderSettings = try {
        val p = prefs(context)
        val d = CalReminderSettings.DEFAULT
        CalReminderSettings(
            enabled = p.getBoolean("c.enabled", d.enabled),
            checkDays = p.getInt("c.checkDays", d.checkDays),
            levelPoint = p.getBoolean("c.levelPoint", d.levelPoint),
            startHour = p.getInt("c.startHour", d.startHour),
            endHour = p.getInt("c.endHour", d.endHour),
            minGapHours = p.getInt("c.minGapHours", d.minGapHours),
            lowMaxTenths = p.getInt("c.lowMax", d.lowMaxTenths),
            highMinTenths = p.getInt("c.highMin", d.highMinTenths),
            floorTenths = p.getInt("c.floor", d.floorTenths),
            ceilTenths = p.getInt("c.ceil", d.ceilTenths),
            quietSensorHours = p.getInt("c.quietHours", d.quietSensorHours),
            stableMinutes = p.getInt("c.stableMinutes", d.stableMinutes),
            okTenths = p.getInt("c.okTenths", d.okTenths),
            secondPoint = p.getBoolean("c.secondPoint", d.secondPoint),
            levelValidDays = p.getInt("c.levelValidDays", d.levelValidDays),
            repeatMinutes = p.getInt("c.repeatMinutes", d.repeatMinutes),
            maxRepeats = p.getInt("c.maxRepeats", d.maxRepeats),
        ).sanitized()
    } catch (t: Throwable) {
        CalReminderLog.w("settings not read (${t.javaClass.simpleName})")
        CalReminderSettings.DEFAULT
    }

    fun saveSettings(context: Context, s: CalReminderSettings) {
        val v = s.sanitized()
        prefs(context).edit()
            .putBoolean("c.enabled", v.enabled)
            .putInt("c.checkDays", v.checkDays)
            .putBoolean("c.levelPoint", v.levelPoint)
            .putInt("c.startHour", v.startHour)
            .putInt("c.endHour", v.endHour)
            .putInt("c.minGapHours", v.minGapHours)
            .putInt("c.lowMax", v.lowMaxTenths)
            .putInt("c.highMin", v.highMinTenths)
            .putInt("c.floor", v.floorTenths)
            .putInt("c.ceil", v.ceilTenths)
            .putInt("c.quietHours", v.quietSensorHours)
            .putInt("c.stableMinutes", v.stableMinutes)
            .putInt("c.okTenths", v.okTenths)
            .putBoolean("c.secondPoint", v.secondPoint)
            .putInt("c.levelValidDays", v.levelValidDays)
            .putInt("c.repeatMinutes", v.repeatMinutes)
            .putInt("c.maxRepeats", v.maxRepeats)
            .apply()
    }

    /** The stored state of [sensor]; another sensor's state (or none) - a fresh one for [sensor]. */
    fun state(context: Context, sensor: String): CalSensorState = synchronized(lock) {
        val stored = readState(context)
        if (stored.sensor == sensor) stored else CalSensorState(sensor = sensor)
    }

    /** The stored state, whichever sensor it is of (the buttons act on the reminder that is on screen). */
    fun currentState(context: Context): CalSensorState = synchronized(lock) { readState(context) }

    /** Changes the state of [sensor] (another sensor's state is replaced by a fresh one first). */
    fun update(context: Context, sensor: String, change: (CalSensorState) -> CalSensorState): CalSensorState =
        synchronized(lock) {
            val stored = readState(context)
            val base = if (stored.sensor == sensor) stored else CalSensorState(sensor = sensor)
            val next = change(base)
            writeState(context, next)
            next
        }

    private fun readState(context: Context): CalSensorState = try {
        val p = prefs(context)
        CalSensorState(
            sensor = p.getString("s.sensor", "") ?: "",
            lastShownMs = p.getLong("s.lastShown", 0L),
            lowAskedMs = p.getLong("s.lowAsked", 0L),
            midAskedMs = p.getLong("s.midAsked", 0L),
            highAskedMs = p.getLong("s.highAsked", 0L),
            checkShownMs = p.getLong("s.checkShown", 0L),
            snoozeUntilMs = p.getLong("s.snoozeUntil", 0L),
            pendingSinceMs = p.getLong("s.pendingSince", 0L),
            pendingIdMark = p.getLong("s.pendingIdMark", 0L),
            secondLevel = p.getString("s.secondLevel", null)?.let { name -> CalLevel.entries.firstOrNull { it.name == name } },
            secondUntilMs = p.getLong("s.secondUntil", 0L),
            shownKind = p.getString("s.shownKind", null)?.let { name -> CalKind.entries.firstOrNull { it.name == name } },
            shownLevel = p.getString("s.shownLevel", null)?.let { name -> CalLevel.entries.firstOrNull { it.name == name } },
            undoLastShownMs = p.getLong("s.undoLastShown", 0L),
            undoKindMs = p.getLong("s.undoKind", 0L),
            undoSecondLevel = p.getString("s.undoSecondLevel", null)?.let { name -> CalLevel.entries.firstOrNull { it.name == name } },
            undoSecondUntilMs = p.getLong("s.undoSecondUntil", 0L),
            unansweredMs = p.getLong("s.unanswered", 0L),
            repeatsShown = p.getInt("s.repeats", 0),
        )
    } catch (t: Throwable) {
        CalReminderLog.w("state not read (${t.javaClass.simpleName})")
        CalSensorState()
    }

    private fun writeState(context: Context, s: CalSensorState) {
        prefs(context).edit()
            .putString("s.sensor", s.sensor)
            .putLong("s.lastShown", s.lastShownMs)
            .putLong("s.lowAsked", s.lowAskedMs)
            .putLong("s.midAsked", s.midAskedMs)
            .putLong("s.highAsked", s.highAskedMs)
            .putLong("s.checkShown", s.checkShownMs)
            .putLong("s.snoozeUntil", s.snoozeUntilMs)
            .putLong("s.pendingSince", s.pendingSinceMs)
            .putLong("s.pendingIdMark", s.pendingIdMark)
            .putString("s.secondLevel", s.secondLevel?.name)
            .putLong("s.secondUntil", s.secondUntilMs)
            .putString("s.shownKind", s.shownKind?.name)
            .putString("s.shownLevel", s.shownLevel?.name)
            .putLong("s.undoLastShown", s.undoLastShownMs)
            .putLong("s.undoKind", s.undoKindMs)
            .putString("s.undoSecondLevel", s.undoSecondLevel?.name)
            .putLong("s.undoSecondUntil", s.undoSecondUntilMs)
            .putLong("s.unanswered", s.unansweredMs)
            .putInt("s.repeats", s.repeatsShown)
            .commit()
    }
}

/**
 * Our lines in upstream's debug log (`tk.glucodata.Log` goes to the shared log file). Codes and counters only - never a
 * glucose value, a finger value or a sensor serial.
 */
internal object CalReminderLog {
    private const val TAG = "ModCalRem"

    fun i(message: String) {
        try {
            tk.glucodata.Log.i(TAG, message)
        } catch (_: Throwable) {
        }
    }

    fun w(message: String) {
        try {
            tk.glucodata.Log.w(TAG, message)
        } catch (_: Throwable) {
        }
    }
}
