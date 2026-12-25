package tk.glucodata.mod.carelink

/** What a check does with a notification whose cause holds now ([NotifyRepeatRules.step]). */
internal enum class NotifyStep {
    /** Not shown in this case yet: show it. */
    POST,

    /** Shown, and the person's interval has passed since: show it again, with its sound. */
    REPEAT,

    /** Shown, not time yet (or the repeat is off): leave it. */
    KEEP,
}

/** A watchdog round over the helper's "Bluetooth is off" case ([NotifyRepeatRules.bluetoothOffRound]). */
internal enum class BtOffRound {
    /** No case open, or not time yet. */
    NONE,

    /** Bluetooth is on again: the case is over, its notification goes. */
    CLOSE,

    /** Still off and the interval has passed: shown again. */
    REPEAT,
}

/**
 * JugglucoNGmod, repeat of the important pump notifications (owner's decision 07.12: "a setting for repeated
 * notifications - how many minutes or hours apart"; one setting in the pump window, 1 h by default). Four notifications
 * follow it while their cause holds: "no pump data" and "pump records are not saved" ([CareLinkNotifier]), "the phone
 * forgot the pump" ([tk.glucodata.mod.pumpbt.PumpBtSource]) and the helper's "Bluetooth is off"
 * ([tk.glucodata.mod.pumpbt.ModBtHelper]). A repeat is the notification posted anew (the old one taken away first, so it
 * sounds again), counted from the time it was last shown - swiped or not. The cause gone - no repeats, as before. Off -
 * shown once per case, as before 07.12 (the helper's notice: once until Bluetooth is seen on again). The checks come
 * with the watchdog's round every 5 min, a pump cycle and a change of the setting: ±5 min is the accuracy. Nights have
 * no rule of their own - the phone's "Do not disturb" gives the quiet (decision of 07.12). Pure: no Android,
 * no clock of its own.
 */
internal object NotifyRepeatRules {

    /** Not repeated: shown once per case. */
    const val OFF = 0

    /** The pump window's choices, minutes: off, 15 min, 30 min, 1 h, 2 h, 4 h. */
    val CHOICES_MIN = listOf(OFF, 15, 30, 60, 120, 240)

    const val DEFAULT_MIN = 60

    /**
     * A round may come a little before the full interval (rounds every 5 min, the alarm's own drift): within this it
     * counts, so that a 1 h repeat comes after 60 min rather than 65.
     */
    const val EARLY_MS = 60_000L

    /** A stored value as it acts: one of [CHOICES_MIN], anything else - [DEFAULT_MIN]. */
    fun valid(min: Int): Int = if (min in CHOICES_MIN) min else DEFAULT_MIN

    /**
     * The notification last shown at [shownAtMs] (its cause still holding) is due again at [nowMs]. Never with the
     * repeat off or without a time (a mark of an older build - the caller marks it now). A time in the future (the
     * phone's clock set back) counts as long ago.
     */
    fun repeatDue(shownAtMs: Long?, nowMs: Long, repeatMin: Int): Boolean {
        if (repeatMin <= OFF || shownAtMs == null) return false
        val since = nowMs - shownAtMs
        return since < 0L || since >= repeatMin * 60_000L - EARLY_MS
    }

    /** The cause holds now: [shown] - its notification was shown in this case, last at [shownAtMs]. */
    fun step(shown: Boolean, shownAtMs: Long?, nowMs: Long, repeatMin: Int): NotifyStep = when {
        !shown -> NotifyStep.POST
        repeatDue(shownAtMs, nowMs, repeatMin) -> NotifyStep.REPEAT
        else -> NotifyStep.KEEP
    }

    /**
     * A helper cycle ended with Bluetooth off: show "Bluetooth is off"? [caseAtMs] - the notice last shown in the
     * open case (null - none); [onSeen] - Bluetooth was seen on since (now, or before this cycle turned it off): the
     * old case is over and this is a new one, told at once.
     */
    fun bluetoothOffAfterCheck(caseAtMs: Long?, onSeen: Boolean, nowMs: Long, repeatMin: Int): Boolean {
        val open = if (onSeen) null else caseAtMs
        return step(open != null, open, nowMs, repeatMin) != NotifyStep.KEEP
    }

    /** The watchdog's round: [caseAtMs] - the open case's last notice (null - none); [bluetoothOn] - now. */
    fun bluetoothOffRound(caseAtMs: Long?, bluetoothOn: Boolean, nowMs: Long, repeatMin: Int): BtOffRound = when {
        caseAtMs == null -> BtOffRound.NONE
        bluetoothOn -> BtOffRound.CLOSE
        repeatDue(caseAtMs, nowMs, repeatMin) -> BtOffRound.REPEAT
        else -> BtOffRound.NONE
    }
}
