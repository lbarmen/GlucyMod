package tk.glucodata.mod.nightscout

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import tk.glucodata.Log
import tk.glucodata.Natives

/**
 * JugglucoNGmod, Nightscout: boluses, meals, the pump's basal and notes go out as soon as the server answers again.
 *
 * Upstream loses nothing in an outage: an entry stays in the journal unsent for 30 days. But after a failed pass its
 * uploader thread holds the treatments back for 15 min, then 30, 60, 120 and 240, whatever the reason of the failure,
 * while glucose is tried again with every reading. So after an outage of hours all the readings came at once, and the
 * doses and the basal up to four hours later (the owner, 24.12).
 *
 * That hold stays upstream's: it is right for an entry the server refuses. This only ends it early
 * (`MOD-HOOK:ns-retry-gate`) in two cases:
 *  - the server takes a glucose upload after one it did not take: the treatments go right after the readings;
 *  - the write itself got no answer: again in 1, 2, 4, then every 5 min (the way without a sensor: no glucose uploads).
 * A pass that goes early starts upstream's delays anew, or the early tries of an outage would drive them to 240 min and
 * the first refusal after it would cost four hours. When anything here fails, upstream's own hold is all there is.
 */
internal class TreatmentRetryRules {

    /** Times are `elapsedRealtime`; null - never. */
    private var failedAt: Long? = null
    private var retryAt: Long? = null
    private var unanswered = 0
    private var unansweredThere = 0

    private var glucoseTakenAt: Long? = null
    private var glucoseMissed = false
    private var backAt: Long? = null
    private var backUsedAt: Long? = null

    /**
     * A journal entry was not accepted. The delay to its next try when there was no answer, null for a refusal. No
     * answer time after time from a server that takes the glucose meanwhile (a 500 for this one entry) is a refusal too
     * (writes that went well in between are not seen here: at worst a stray timeout waits upstream's 15 min).
     */
    @Synchronized
    fun writeFailed(code: Int, now: Long): Long? {
        val since = failedAt?.let { now - it } ?: Long.MAX_VALUE
        failedAt = now
        if (since > THERE_RESET_MS || !serverThere(now)) unansweredThere = 0
        if (isOutage(code) && serverThere(now)) unansweredThere++
        if (!isOutage(code) || unansweredThere > MAX_UNANSWERED_THERE) {
            unanswered = 0
            retryAt = null
            return null
        }
        unanswered = if (since <= SAME_OUTAGE_MS) unanswered + 1 else 1
        val delay = minOf(FIRST_RETRY_MS shl minOf(unanswered - 1, 10), MAX_RETRY_MS)
        retryAt = now + delay
        return delay
    }

    /** The next pass may go at once: what made this one fail is repaired. */
    @Synchronized
    fun retryNow(now: Long) {
        retryAt = now
    }

    /**
     * What the server said to a glucose upload. Only a taken one means that it is back: a proxy in front of a Nightscout
     * that is still starting answers too (404, 502).
     */
    @Synchronized
    fun glucoseAnswered(code: Int, now: Long) {
        when {
            code == INVALID_URL -> return
            !isTaken(code) -> glucoseMissed = true
            else -> {
                glucoseTakenAt = now
                if (glucoseMissed) {
                    glucoseMissed = false
                    backAt = now
                    unanswered = 0 // an answer lost now is a new trouble: again in 1 min, not in 5
                }
            }
        }
    }

    /**
     * Does a failed try of a deletion count? Upstream drops a deletion after 20; an outage must not use them up, nor a
     * server that asks for patience (408, 425, 429). A 5xx from a server that takes the glucose meanwhile counts.
     */
    @Synchronized
    fun deletionTryCounts(code: Int, now: Long): Boolean = !isOutage(code) || (code in 500..599 && serverThere(now))

    private fun serverThere(now: Long): Boolean =
        !glucoseMissed && glucoseTakenAt?.let { now - it <= THERE_MS } == true

    /**
     * May the treatments go although upstream's hold is not over? Asked only when a yes is followed by a pass, so a yes
     * uses up the retry. After the return of the server the yes is repeated every 5 min for a while, until a pass gets
     * through (then nobody asks) or an entry is refused: an entry refused during the outage (a proxy's 404) is held by
     * upstream for up to 30 min of its own and must still go after that.
     */
    @Synchronized
    fun due(now: Long): Boolean {
        val back = backAt
        if (back != null && now - back <= BACK_WINDOW_MS && (failedAt ?: Long.MIN_VALUE) < back &&
            (backUsedAt?.let { now - it >= MAX_RETRY_MS } ?: true)
        ) {
            backUsedAt = now
            retryAt = null
            return true
        }
        val at = retryAt ?: return false
        if (now < at) return false
        retryAt = null
        return true
    }

    companion object {
        /** NightPost.ERROR_INVALID_URL: nothing was sent, a matter of the settings. */
        private const val INVALID_URL = -2
        private const val MINUTE_MS = 60_000L
        const val FIRST_RETRY_MS = MINUTE_MS
        const val MAX_RETRY_MS = 5 * MINUTE_MS

        /** Failures further apart than this are not one outage: the delays start again. */
        const val SAME_OUTAGE_MS = 15 * MINUTE_MS

        /** Longer than upstream's longest hold of one entry (30 min). */
        const val BACK_WINDOW_MS = 35 * MINUTE_MS

        /** Glucose taken this long ago: the server is there (readings go every 1 to 5 min; a missed one ends it at once). */
        const val THERE_MS = 12 * MINUTE_MS

        /** So many writes without an answer from a server that is there are a refusal. */
        const val MAX_UNANSWERED_THERE = 6

        /** Longer than upstream's longest hold of a pass (240 min): only a new trouble starts that count anew. */
        const val THERE_RESET_MS = 300 * MINUTE_MS

        /**
         * No answer from Nightscout itself: no network, a timeout, no token to be had (codes below 0), or a proxy or a
         * server that is not ready (408, 425, 429, 5xx). It says nothing about the entry.
         */
        fun isOutage(code: Int): Boolean =
            (code <= 0 && code != INVALID_URL) || code == 408 || code == 425 || code == 429 || code in 500..599

        /** As upstream's uploader: 409 is a reading the server already has. */
        fun isTaken(code: Int): Boolean = code == 200 || code == 201 || code == 409
    }
}

object ModTreatmentRetry {

    private const val TAG = "ModNsRetry"

    /** Replaced by tests only. */
    @Volatile
    internal var rules = TreatmentRetryRules()
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val wake = Runnable {
        runCatching { Natives.waketreatments() }.onFailure { Log.stack(TAG, "wake failed", it) }
    }

    /**
     * An entry was not accepted with [code] (from `ModTreatmentRepair`, `MOD-HOOK:ns-retry-hold`). True - a refusal:
     * upstream's hold of this one entry applies. False - no answer: the entry is not held, the pass is asked again soon.
     */
    @JvmStatic
    fun writeFailed(code: Int): Boolean {
        val delay = rules.writeFailed(code, SystemClock.elapsedRealtime()) ?: return true
        Log.i(TAG, "treatments: no answer ($code), again in ${delay / 1000} s or when the server is back")
        wakeIn(delay)
        return false
    }

    /** The entry that stopped the pass can go now. */
    @JvmStatic
    fun retryNow() {
        rules.retryNow(SystemClock.elapsedRealtime())
        wakeIn(0L)
    }

    /**
     * `MOD-HOOK:ns-retry-delete`: how much a try of a deletion that ended with [code] adds to upstream's count, 1 or 0.
     * A try that does not count also asks for the next pass: a failed deletion alone wakes nobody. One that counts does
     * not, or the 20 tries would be over in an hour and a half.
     */
    @JvmStatic
    fun deletionTries(code: Int): Int {
        if (rules.deletionTryCounts(code, SystemClock.elapsedRealtime())) return 1
        wakeIn(TreatmentRetryRules.MAX_RETRY_MS)
        return 0
    }

    /** `MOD-HOOK:ns-retry-glucose`: every upload of the native uploader (glucose), its thread. */
    @JvmStatic
    fun glucoseAnswered(code: Int) {
        rules.glucoseAnswered(code, SystemClock.elapsedRealtime())
    }

    /** `MOD-HOOK:ns-retry-due`, asked by the native uploader; must not throw into it. */
    @JvmStatic
    fun due(): Boolean =
        runCatching { rules.due(SystemClock.elapsedRealtime()) }.getOrDefault(false)
            .also { if (it) Log.i(TAG, "treatments go before upstream's hold is over") }

    /** One wake at a time, the latest wins. A phone asleep runs it late; the next journal change or reading asks too. */
    private fun wakeIn(delayMs: Long) {
        handler.removeCallbacks(wake)
        handler.postDelayed(wake, delayMs)
    }
}
