package tk.glucodata.mod.watch.alarm

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import tk.glucodata.mod.watch.ModWatchLog

/**
 * JugglucoNGmod, alarms together (build 43): the vibration of the phone's alarm on the watch, until it is stopped.
 *
 * Android gets a finite pattern of [AlarmPattern.CYCLE_MS] at a time and the next one when it is over: a process that
 * dies takes at most one of them with it, never an endless vibration. Upstream's patterns per kind at full strength,
 * as an alarm (`USAGE_ALARM`). The vibrator comes from a context of our own attribution: upstream's "stop" cancels the
 * vibration of their vibrator object, and ours is another. Main thread; the caller keeps the processor awake.
 */
internal class AlarmBuzz {

    private val main = Handler(Looper.getMainLooper())
    private var next: Runnable? = null
    private var vibrator: Vibrator? = null

    /** `elapsedRealtime` when the vibration ends by itself; moves forward with every ring. */
    var untilMs = 0L
        private set

    val on: Boolean get() = next != null

    /**
     * Vibrates as [kind] until [untilMs]. Before each pattern [onCycle] is called and [allowed] asked (Do not disturb
     * may come and go); [onOver] - the time is up. A second call while it is on only moves the end.
     */
    fun start(
        context: Context,
        kind: Int,
        untilMs: Long,
        allowed: () -> Boolean,
        onCycle: () -> Unit,
        onOver: () -> Unit,
    ) {
        this.untilMs = untilMs
        if (on) return
        val task = object : Runnable {
            override fun run() {
                if (next !== this) return
                val left = this@AlarmBuzz.untilMs - SystemClock.elapsedRealtime()
                if (left <= 0L) {
                    stop()
                    guarded(onOver)
                    return
                }
                guarded(onCycle)
                if (next !== this) return // stopped meanwhile
                val cycle = minOf(AlarmPattern.CYCLE_MS, left)
                if (try { allowed() } catch (_: Throwable) { true }) vibrate(context, kind, cycle)
                main.postDelayed(this, cycle)
            }
        }
        next = task
        task.run()
    }

    fun stop() {
        next?.let { main.removeCallbacks(it) }
        next = null
        try {
            vibrator?.cancel()
        } catch (t: Throwable) {
            ModWatchLog.w("alarm vibration not cancelled: ${t.javaClass.simpleName}")
        }
        vibrator = null
    }

    private fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            ModWatchLog.w("alarm vibration step failed: ${t.javaClass.simpleName}")
        }
    }

    private fun vibrate(context: Context, kind: Int, forMs: Long) {
        try {
            val v = vibrator ?: find(context)?.also { vibrator = it } ?: return
            if (!v.hasVibrator()) return
            val pattern = AlarmPattern.build(kind, forMs)
            val effect = VibrationEffect.createWaveform(pattern.timings, pattern.amplitudes, -1)
            if (Build.VERSION.SDK_INT >= 33) {
                v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(
                    effect,
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                )
            }
        } catch (t: Throwable) {
            ModWatchLog.w("alarm vibration failed: ${t.javaClass.simpleName}")
        }
    }

    private fun find(context: Context): Vibrator? {
        val own = if (Build.VERSION.SDK_INT >= 30) context.createAttributionContext(ATTRIBUTION) else context
        return if (Build.VERSION.SDK_INT >= 31) {
            own.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            own.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    companion object {
        const val ATTRIBUTION = "mod_alarm"
    }
}

/**
 * The pattern of an alert kind (pure, tested): upstream's base patterns (`Notify.vibratealarm`, private there), pauses
 * and pulses in turn, at full strength.
 */
internal object AlarmPattern {

    /** One pattern handed to Android. */
    const val CYCLE_MS = 10_000L

    class Pattern(val timings: LongArray, val amplitudes: IntArray)

    /** Pause, pulse, pause, pulse ... of one round, ms. */
    fun base(kind: Int): LongArray = when (kind) {
        0 -> longArrayOf(0, 200, 100, 200, 100, 800, 200) // low
        1 -> longArrayOf(0, 150, 100, 150, 100, 150, 100, 150, 300) // high
        5 -> longArrayOf(0, 300, 100, 300, 100, 300, 100, 1000, 200) // very low
        6 -> longArrayOf(0, 800, 200, 800, 500) // very high
        7, 8 -> longArrayOf(0, 400, 200, 400, 500) // forecast low, forecast high
        4 -> longArrayOf(0, 500, 1000, 500, 1000) // signal loss
        else -> longArrayOf(0, 500, 200, 500, 500)
    }

    /** Rounds of [kind]'s base one after another, cut at [forMs]. */
    fun build(kind: Int, forMs: Long): Pattern {
        val base = base(kind)
        val timings = ArrayList<Long>()
        val amplitudes = ArrayList<Int>()
        var total = 0L
        while (total < forMs) {
            for (i in base.indices) {
                if (total >= forMs) break
                if (base[i] == 0L) continue
                val part = minOf(base[i], forMs - total)
                timings += part
                amplitudes += if (i % 2 == 1) 255 else 0
                total += part
            }
        }
        return Pattern(timings.toLongArray(), amplitudes.toIntArray())
    }
}
