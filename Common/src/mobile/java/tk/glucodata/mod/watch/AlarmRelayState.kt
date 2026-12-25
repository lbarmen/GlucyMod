package tk.glucodata.mod.watch

/**
 * JugglucoNGmod, alarms together (build 43): which alarm of the phone the watch repeats now (pure, tested; used on the
 * main thread by [AlarmRelay]). One alarm at a time, the newest - as upstream's own alarm window and notification.
 *
 * An alarm gets a number when it begins - the phone time, never one given before. A repeat of the same alarm (upstream's
 * retry, or its sound starting again) is a new ring under the same number: the watch counts its 5 minutes from it. An
 * alarm nobody stopped gets a new number every [RECALL_MS] ([onRecall]): the watch, silent by then, vibrates again.
 */
class AlarmRelayState {

    /**
     * The alarm going on. [custom] - a custom alert's id; [quiet] - as last told to the watch; [begunAtMs] - its first
     * number, whatever number it has now; [resumed] - it goes on again after another one took its place ([onIdle]).
     */
    data class Going(
        val id: Long,
        val kind: Int,
        val custom: String?,
        val test: Boolean,
        val ringAtMs: Long,
        val value: String = "",
        val text: String = "",
        val rate: Float = Float.NaN,
        val quiet: Boolean = false,
        val begunAtMs: Long = id,
        val resumed: Boolean = false,
    ) {
        val ordinary: Boolean get() = custom == null && !test
    }

    /** What upstream's alarm intent says. [presentedAtMs] - when they built it. */
    data class Ring(
        val kind: Int,
        val custom: String?,
        val test: Boolean,
        val presentedAtMs: Long,
        val value: String = "",
        val text: String = "",
        val rate: Float = Float.NaN,
    )

    /**
     * An ordinary alarm whose place another one took that says nothing about its reason ([takesPlaceOnly]): upstream
     * shows it no more, and its reason may still be there.
     */
    data class Displaced(val kind: Int, val begunAtMs: Long, val value: String, val text: String, val rate: Float)

    var going: Going? = null
        private set

    /** To go on again once nothing else does ([onIdle]). */
    var displaced: Displaced? = null
        private set

    /** When the last alarm was over. */
    var endedAtMs = 0L
        private set

    private var lastId = 0L

    /** The kind still found going on after its alarm was declared over: not a new alarm until it is gone once. */
    private var mutedKind: Int? = null

    /** The sound of the alarm going on was on at the last look; `null` - not looked yet. */
    private var soundWas: Boolean? = null

    /** Upstream opened its alarm window (or built its notification) for [ring]: true - the watch is to be told. */
    fun onRing(ring: Ring): Boolean {
        val g = going
        if (g != null && g.kind == ring.kind && g.custom == ring.custom && g.test == ring.test) {
            if (!newRing(g.ringAtMs, ring.presentedAtMs)) return false
            going = g.copy(ringAtMs = ring.presentedAtMs, value = ring.value, text = ring.text, rate = ring.rate)
            return true
        }
        begin(ring)
        return true
    }

    /**
     * The ordinary alert of kind [kind] is going on ([OngoingAlert.find], `null` - none): true when it is an alarm the
     * window told nothing about (delivery "notification only").
     */
    fun onFound(kind: Int?, nowMs: Long): Boolean {
        if (kind != mutedKind) mutedKind = null
        if (kind == null || kind == mutedKind) return false
        val g = going
        if (g != null && g.custom == null && g.kind == kind) return false
        begin(Ring(kind, null, false, nowMs))
        return true
    }

    /** The phone's sound for the alarm going on is [on] now: true when it started again - a ring. */
    fun onSound(on: Boolean, nowMs: Long): Boolean {
        val g = going ?: return false
        val started = on && soundWas == false && nowMs - g.ringAtMs >= SOUND_RING_GAP_MS
        soundWas = on
        if (started) going = g.copy(ringAtMs = nowMs)
        return started
    }

    /** The quiet window takes the vibration away ([quiet]) or no longer does: true - it came back, a ring. */
    fun onQuiet(quiet: Boolean, nowMs: Long): Boolean {
        val g = going ?: return false
        if (g.quiet == quiet) return false
        going = if (quiet) g.copy(quiet = true) else g.copy(quiet = false, ringAtMs = maxOf(nowMs, g.ringAtMs + 1))
        return !quiet
    }

    /**
     * The alarm goes on and the watch was told last [RECALL_MS] ago (5 minutes of vibration and a minute of silence):
     * true - the watch is to be told again, under a new number. Not for a custom alert and "signal restored" (they
     * last as long as the phone rings), not in the quiet window, and for the kinds upstream never ends only
     * [MAX_RING_AGE_MS] long.
     */
    fun onRecall(nowMs: Long): Boolean {
        val g = going ?: return false
        if (!recalls(g, nowMs) || g.quiet) return false
        if (nowMs - g.ringAtMs < RECALL_MS && g.ringAtMs - nowMs <= CLOCK_JUMP_MS) return false
        val id = maxOf(nowMs, lastId + 1)
        lastId = id
        going = g.copy(id = id, ringAtMs = nowMs)
        return true
    }

    /**
     * Nothing goes on at [nowMs]: true - the alarm that lost its place goes on again, under a new number, when [alive]
     * says its reason is still there; it is forgotten otherwise. Not sooner than [RESUME_MS] after the last end.
     */
    fun onIdle(nowMs: Long, alive: (Displaced) -> Boolean): Boolean {
        val d = displaced ?: return false
        if (going != null || nowMs - endedAtMs in 0 until RESUME_MS) return false
        displaced = null
        if (!alive(d)) return false
        // what was muted stays so: the alarm that took the place may still be found (its sound, its mark)
        val muted = mutedKind
        begin(Ring(d.kind, null, false, nowMs, d.value, d.text, d.rate))
        mutedKind = muted
        going = going?.copy(begunAtMs = d.begunAtMs, resumed = true)
        return true
    }

    /** The alarm going on is over at [nowMs]; [stillFound] - [OngoingAlert.find] at that moment. Returns it. */
    fun end(stillFound: Int?, nowMs: Long): Going? {
        val g = going ?: return null
        going = null
        soundWas = null
        endedAtMs = nowMs
        // (a test: what is found now is the real alert that took its place)
        mutedKind = if (stillFound != null && stillFound == g.kind && g.custom == null && !g.test) g.kind else null
        return g
    }

    internal fun resetForTest() {
        going = null
        displaced = null
        mutedKind = null
        soundWas = null
        endedAtMs = 0L
        lastId = 0L
    }

    private fun begin(ring: Ring) {
        val before = going
        if (before != null && before.ordinary && takesPlaceOnly(ring, before.kind)) {
            displaced = Displaced(before.kind, before.begunAtMs, before.value, before.text, before.rate)
        } else if (ring.custom == null && !ring.test && ring.kind !in KINDS_OVER_OTHERS) {
            displaced = null
        }
        val id = maxOf(ring.presentedAtMs, lastId + 1)
        lastId = id
        mutedKind = null
        soundWas = null
        going = Going(id, ring.kind, ring.custom, ring.test, ring.presentedAtMs, ring.value, ring.text, ring.rate)
    }

    companion object {
        /** Intents for one delivery (the window, its backup, the notification) come within about 2 s of each other. */
        const val RING_GAP_MS = 5_000L

        /** A sound that starts this long after the last ring is a repeat; sooner - that ring's own, delayed. */
        const val SOUND_RING_GAP_MS = 8_000L

        /** An intent this much older than the last ring: the phone's clock was set back, it is a ring. */
        const val CLOCK_JUMP_MS = 10 * 60_000L

        /** An alarm whose last ring is older goes to no watch any more (a watch that came back). */
        const val MAX_RING_AGE_MS = 30 * 60_000L

        /** The watch vibrates 5 minutes, is silent for one, and is told again. */
        const val RECALL_MS = 6 * 60_000L

        /** Between an end and the alarm that goes on again: "signal restored" may come right behind a loss. */
        const val RESUME_MS = 8_000L

        /** Signal loss, missed reading, sensor expiry, "signal restored": not about the glucose. */
        private val KINDS_OVER_OTHERS = setOf(4, 9, 11, 14)

        /** Low, very low: these come back from behind a custom alert or a test as well. */
        private val KINDS_LOW = setOf(0, 5)

        /** Sensor expiry, falling fast, rising fast: upstream resets their episodes late or never. */
        private val KINDS_WITHOUT_END = setOf(11, 12, 13)

        /** The watch is told again about [g] while it goes on. */
        fun recalls(g: Going): Boolean = g.custom == null && g.kind != 14

        /** The same at [nowMs], the kinds upstream never ends counted. */
        fun recalls(g: Going, nowMs: Long): Boolean =
            recalls(g) && !(g.kind in KINDS_WITHOUT_END && nowMs - g.begunAtMs >= MAX_RING_AGE_MS)

        /** [ring] takes the place of an ordinary alarm of [kind] without being news about its reason. */
        private fun takesPlaceOnly(ring: Ring, kind: Int): Boolean =
            if (ring.custom != null || ring.test) kind in KINDS_LOW
            else ring.kind in KINDS_OVER_OTHERS && kind !in KINDS_OVER_OTHERS

        fun newRing(lastRingAtMs: Long, presentedAtMs: Long): Boolean =
            presentedAtMs - lastRingAtMs >= RING_GAP_MS || lastRingAtMs - presentedAtMs > CLOCK_JUMP_MS
    }
}

/**
 * The message the watch is to get - an alarm or its end - and when to send it again (pure, tested): until the watch's
 * "got it" ([AlarmRelayMessages.Got]), after [RETRY_MS] (an end - the first [END_RETRIES] of them); then once at every
 * look, an alarm while it goes on, an end as long as [AlarmRelay] says.
 */
class AlarmOutbox {

    var message: AlarmRelayMessages.Message? = null
        private set

    var delivered = false
        private set

    private var attempts = 0

    fun put(message: AlarmRelayMessages.Message) {
        this.message = message
        delivered = false
        attempts = 0
    }

    /** One send was made: how long until the next one, `null` - none by the clock. */
    fun sent(): Long? {
        if (delivered) return null
        val wait = RETRY_MS.getOrNull(attempts) ?: return null
        if (message is AlarmRelayMessages.End && attempts >= END_RETRIES) return null
        attempts++
        return wait
    }

    /** All timed sends are made and the watch has not answered: the message may go once more now. */
    fun dueAtLook(): Boolean = !delivered && when (message) {
        is AlarmRelayMessages.Alarm -> attempts >= RETRY_MS.size
        is AlarmRelayMessages.End -> attempts >= END_RETRIES
        else -> false
    }

    /** The watch's answer: true when it is about the message here. */
    fun got(got: AlarmRelayMessages.Got): Boolean {
        val match = when (val m = message) {
            is AlarmRelayMessages.Alarm -> got.what == AlarmRelayMessages.WHAT_ALARM && got.id == m.id && got.ringAtMs == m.ringAtMs
            is AlarmRelayMessages.End -> got.what == AlarmRelayMessages.WHAT_END && got.id == m.id
            else -> false
        }
        if (match) delivered = true
        return match
    }

    companion object {
        val RETRY_MS = listOf(3_000L, 6_000L, 12_000L, 30_000L, 60_000L)
        const val END_RETRIES = 3
    }
}
