package tk.glucodata.mod.watch

import android.content.Context
import android.content.SharedPreferences
import tk.glucodata.alerts.AlertType

/**
 * JugglucoNGmod, watch block (parts 7h, 7b): what this watch holds to in upstream's alert settings, whoever writes them.
 *
 * - An alert on the watch never sounds, it vibrates (the owner's rule) - whatever the phone has. Upstream's
 *   Notify.mksound reads two keys of the alert (`alert_<kind>_sound`, `alert_<kind>_vibration`), and their alert channels
 *   carry no sound of their own.
 * - How strong it vibrates, and that it repeats without a pause, is the phone's choice ([take]). Upstream's sync leaves the
 *   strength to each device, and the watch has no screen for it; a repeat "constantly", 0 minutes, his reader takes for
 *   "not sent" and puts 5. Both come in a small message of ours (build 52; until then in our own copy of the settings).
 *
 * The rest of the phone's settings comes complete by upstream's own sync since 1.3.4 (`WearAlertConfigSync`, path
 * `/alertconfig`) and is written at once - at every edit on the phone and whenever the watch asks. So a write that breaks
 * one of these is turned back right after it: watched from process start ([guard], from our alarm starter), looked over
 * again with every tick of the phone ([ModWearListener]), and once more just before an alarm of the watch goes
 * ([enforceFor], from PhoneLead).
 */
object WatchAlertGuard {

    /** Upstream's alert file (AlertRepository.PREFS_NAME, Notify.mksound). */
    const val ALERT_PREFS = "tk.glucodata.alerts"

    /** Ours: the phone's word of [take], by alert kind, for the life of the app. */
    private const val PHONE_PREFS = "mod_alert_extras"

    /** What is held to, by the end of upstream's key `alert_<kind>_...`. */
    private const val SOUND = "sound"
    private const val VIBRATION = "vibration"
    private const val STRENGTH = "haptic"
    private const val REPEAT = "retryInt"
    private val GUARDED = listOf(SOUND, VIBRATION, STRENGTH, REPEAT)

    private val lock = Any()

    /** Kept here: SharedPreferences holds its listeners weakly. Set only once it is registered. */
    @Volatile
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    /**
     * Watches upstream's alert file for the life of the process (registered once; a start that failed is made good by the
     * next call) and puts right what it holds now: a kind never written gets "sound off, vibration on" too - upstream's
     * default for a missing key is the native setting, which may sound. Never throws.
     */
    fun guard(context: Context) {
        val app = context.applicationContext ?: context
        try {
            synchronized(lock) {
                val prefs = app.getSharedPreferences(ALERT_PREFS, Context.MODE_PRIVATE)
                if (listener == null) {
                    // a cleared file comes as a null key: everything again
                    val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                        if (key == null || isGuardedKey(key)) enforce(app, key)
                    }
                    prefs.registerOnSharedPreferenceChangeListener(l)
                    listener = l
                }
                enforce(app, null)
            }
        } catch (t: Throwable) {
            ModWatchLog.w("alerts: the guard of the settings not started: ${t.javaClass.simpleName}")
        }
    }

    /** The guard is registered in this process. */
    fun isGuarding(): Boolean = listener != null

    /** [enforce] for alert [kind] only, just before its alarm. Never throws. */
    fun enforceFor(context: Context, kind: Int): Int = GUARDED.sumOf { enforce(context, "alert_${kind}_$it") }

    /** [key] is a value of upstream's alert file that is held to here. */
    fun isGuardedKey(key: String): Boolean =
        AlertType.settingsEntries.any { type -> GUARDED.any { key == "alert_${type.id}_$it" } }

    /**
     * Puts right what upstream's alert file has otherwise: the one [key], or everything when [key] is null. Returns how many
     * values it wrote; our own write calls the listener again and finds nothing to do. Never throws.
     */
    fun enforce(context: Context, key: String?): Int = vibrationOnly(context, key) + asOnThePhone(context, key)

    /** "Sound off" and "vibration on", also where the file says nothing. */
    private fun vibrationOnly(context: Context, key: String?): Int = write(context, key, "vibration only") { prefs, wanted, editor ->
        var n = 0
        for (type in AlertType.settingsEntries) {
            val sound = "alert_${type.id}_$SOUND"
            val vibration = "alert_${type.id}_$VIBRATION"
            if (wanted(sound) && (!prefs.contains(sound) || prefs.getBoolean(sound, true))) {
                editor.putBoolean(sound, false)
                n++
            }
            if (wanted(vibration) && !prefs.getBoolean(vibration, false)) {
                editor.putBoolean(vibration, true)
                n++
            }
        }
        n
    }

    /**
     * The strength the phone has, and a repeat without a pause here exactly when the phone has one. Any other pause is
     * upstream's to bring: his packet may be newer than our word. An alert the phone told us nothing about is left alone.
     */
    private fun asOnThePhone(context: Context, key: String?): Int = write(context, key, "strength and repeat") { prefs, wanted, editor ->
        val phone = context.getSharedPreferences(PHONE_PREFS, Context.MODE_PRIVATE)
        var n = 0
        for (type in AlertType.settingsEntries) {
            val strength = "alert_${type.id}_$STRENGTH"
            val repeat = "alert_${type.id}_$REPEAT"
            val phoneStrength = phone.getString(strength, null)
            if (phoneStrength != null && wanted(strength) && prefs.getString(strength, null) != phoneStrength) {
                editor.putString(strength, phoneStrength)
                n++
            }
            if (phone.contains(repeat) && wanted(repeat)) {
                val phoneMinutes = phone.getInt(repeat, 0)
                val minutes = if (prefs.contains(repeat)) prefs.getInt(repeat, 0) else null
                if ((phoneMinutes == 0 && minutes != 0) || (phoneMinutes > 0 && minutes == 0)) {
                    editor.putInt(repeat, phoneMinutes)
                    n++
                }
            }
        }
        n
    }

    /** One look at upstream's file: [look] puts into the editor what is to be changed and returns how much. */
    private fun write(
        context: Context, key: String?, what: String,
        look: (SharedPreferences, (String) -> Boolean, SharedPreferences.Editor) -> Int,
    ): Int = try {
        val prefs = context.getSharedPreferences(ALERT_PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        val n = look(prefs, { key == null || key == it }, editor)
        if (n > 0) {
            editor.apply()
            ModWatchLog.i("alerts: $what, $n values put right")
        }
        n
    } catch (t: Throwable) {
        ModWatchLog.w("alerts: $what not written: ${t.javaClass.simpleName}")
        0
    }

    /**
     * The phone's word for each alert kind ([ModWatchMessages.PATH_ALERT_EXTRAS]): kept, and put into upstream's file at
     * once and after every write of it that says otherwise. Returns how many values of his file changed. Never throws.
     */
    fun take(context: Context, byKind: Map<Int, ModWatchMessages.AlertExtra>): Int = try {
        val editor = context.getSharedPreferences(PHONE_PREFS, Context.MODE_PRIVATE).edit()
        for ((kind, extra) in byKind) {
            if (extra.strength != null) editor.putString("alert_${kind}_$STRENGTH", extra.strength)
            editor.putInt("alert_${kind}_$REPEAT", extra.repeatMinutes)
        }
        editor.apply()
        asOnThePhone(context, null)
    } catch (t: Throwable) {
        ModWatchLog.w("alerts: the phone's word not kept: ${t.javaClass.simpleName}")
        0
    }

    /** Tests: forgets the listener and the phone's word of an earlier test. */
    internal fun resetForTests(context: Context) {
        listener = null
        context.getSharedPreferences(PHONE_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }
}
