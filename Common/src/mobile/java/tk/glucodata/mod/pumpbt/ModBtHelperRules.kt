package tk.glucodata.mod.pumpbt

/**
 * JugglucoNGmod, pump pairing insurance (Bluetooth helper, step 1): the helper's protocol and the pure decisions of the
 * pump window's item - no Android here, so JVM tests reach all of it ([ModBtHelper] does the Android side).
 *
 * The helper (`mod/bthelper`, package [PACKAGE], targetSdk 30) may still turn Bluetooth off and on; JugglucoNGmod
 * (target 36) may not. It is bound with an explicit component and answers two binder calls. The numbers are the same as
 * in `mod/bthelper/src/main/java/tk/glucodata/ng/mod/bthelper/Protocol.java`: change both together and never give an
 * old number a new meaning (an older JugglucoNGmod may meet a newer helper, and the other way round).
 */
internal object ModBtHelperRules {

    const val PACKAGE = "tk.glucodata.ng.mod.bthelper"
    const val SERVICE = "tk.glucodata.ng.mod.bthelper.RestartService"
    /** The signed helper inside the phone `mod` APK (mod/mod-init.gradle); no such asset - not a `mod` build. */
    const val ASSET = "mod_bthelper.apk"

    const val DESCRIPTOR = "tk.glucodata.ng.mod.bthelper.IRestart"
    const val CODE_RESTART = 1 // IBinder.FIRST_CALL_TRANSACTION
    const val CODE_STATUS = 2

    // answers (the first int of every reply)
    const val OK = 0
    const val BUSY = 1
    const val DISABLE_REFUSED = 2
    const val NO_BLUETOOTH = 3
    const val WAS_OFF = 4
    const val NOT_OURS = 5

    // outcomes of one off-and-on cycle in the helper's STATUS
    const val RUNNING = 0
    const val DONE_OK = 1
    const val NOT_OFF = 2
    const val NOT_ON = 3
    const val REFUSED = 4
    const val ENABLE_REFUSED = 5

    /** The STATUS layouts this build understands. */
    const val STATUS_FORMAT = 1
    const val RECORD_LONGS = 6
    const val MAX_RECORDS = 10

    /** The check gives up waiting for Bluetooth after this long (the helper waits 15 s for off and 15 s for on). */
    const val CHECK_TIMEOUT_MS = 40_000L
    /** "Insurance check in 60 s" (for a try with the phone locked in a pocket). */
    const val DELAYED_CHECK_MS = 60_000L
    /** After Bluetooth is on again the bonded devices are read this much later. */
    const val BOND_READ_DELAY_MS = 1_000L

    /** What the pump window's item says of the helper. */
    enum class Kind {
        /** No helper in this APK's assets: not a `mod` build - the item is not shown. */
        NONE,
        NOT_INSTALLED,
        /** Ours and at least as new as the one inside this APK. */
        WORKS,
        /** Ours, older than the one inside this APK. */
        UPDATE,
        /** Signed with another key: never used. */
        FOREIGN,
    }

    enum class Button { NONE, INSTALL, UPDATE, DELETE }

    /**
     * [bundled] - versionCode inside this APK (null - none), [installed] - of the installed helper (null - none);
     * [sameContent] - the installed APK has the same bytes as the one inside (false with the same versionCode: a changed
     * helper whose versionCode was not raised - it still has to reach the phone, critic 05.12).
     */
    fun kind(bundled: Long?, installed: Long?, ours: Boolean, sameContent: Boolean = true): Kind = when {
        bundled == null -> Kind.NONE
        installed == null -> Kind.NOT_INSTALLED
        !ours -> Kind.FOREIGN
        installed < bundled -> Kind.UPDATE
        installed == bundled && !sameContent -> Kind.UPDATE
        else -> Kind.WORKS
    }

    fun button(kind: Kind): Button = when (kind) {
        Kind.NOT_INSTALLED -> Button.INSTALL
        Kind.UPDATE -> Button.UPDATE
        Kind.FOREIGN -> Button.DELETE
        Kind.NONE, Kind.WORKS -> Button.NONE
    }

    /** "Check now" and the delayed check: an installed helper of ours (an older one works too) with Bluetooth on. */
    fun canCheck(kind: Kind, bluetoothOn: Boolean): Boolean = installedOurs(kind) && bluetoothOn

    fun installedOurs(kind: Kind): Boolean = kind == Kind.WORKS || kind == Kind.UPDATE

    /**
     * One ordinary notification per new helper version inside the APK: an update is due and this [bundled] version was
     * not told yet ([lastNotified] - the version told last, 0 - none).
     */
    fun shouldNotify(kind: Kind, bundled: Long?, lastNotified: Long): Boolean =
        kind == Kind.UPDATE && bundled != null && bundled > lastNotified

    /** Certificates (their SHA-256 in hex) of two packages are the same signer: both known and equal. */
    fun sameSigners(a: Set<String>, b: Set<String>): Boolean = a.isNotEmpty() && a == b

    // MARK: - STATUS

    data class Restart(
        /** Wall clock of the request, ms. */
        val requestAtMs: Long,
        /** disable(): 1 true, 0 false, -1 not called. */
        val disable: Int,
        /** ms from the request until off; -1 - never. */
        val offAfterMs: Long,
        /** enable(): 1 true, 0 false, -1 not called. */
        val enable: Int,
        /** ms from the request until on again; -1 - never. */
        val onAfterMs: Long,
        val outcome: Int,
    )

    data class Status(val format: Int, val version: Long, val running: Boolean, val restarts: List<Restart>)

    sealed class Parsed {
        data class Ok(val status: Status) : Parsed()

        /** A layout this build does not know: the helper is newer - update JugglucoNGmod. */
        data class Newer(val format: Long) : Parsed()

        /** Nothing readable (short, negative counts). */
        data object Broken : Parsed()
    }

    /** STATUS's long[]: [format, versionCode, running, n, n × [RECORD_LONGS] record longs, newest first]. */
    fun parseStatus(a: LongArray?): Parsed {
        if (a == null || a.isEmpty()) return Parsed.Broken
        val format = a[0]
        if (format != STATUS_FORMAT.toLong()) return if (format > STATUS_FORMAT) Parsed.Newer(format) else Parsed.Broken
        if (a.size < 4) return Parsed.Broken
        val n = a[3]
        if (n < 0 || n > MAX_RECORDS || a.size < 4 + n * RECORD_LONGS) return Parsed.Broken
        val restarts = (0 until n.toInt()).map { i ->
            val o = 4 + i * RECORD_LONGS
            Restart(a[o], a[o + 1].toInt(), a[o + 2], a[o + 3].toInt(), a[o + 4], a[o + 5].toInt())
        }
        return Parsed.Ok(Status(format.toInt(), a[1], a[2] != 0L, restarts))
    }

    /** The helper's side of [parseStatus] (Protocol.java writes the same; the tests use it). */
    fun encodeStatus(version: Long, running: Boolean, restarts: List<Restart>): LongArray {
        val out = LongArray(4 + restarts.size * RECORD_LONGS)
        out[0] = STATUS_FORMAT.toLong()
        out[1] = version
        out[2] = if (running) 1 else 0
        out[3] = restarts.size.toLong()
        restarts.forEachIndexed { i, r ->
            val o = 4 + i * RECORD_LONGS
            out[o] = r.requestAtMs
            out[o + 1] = r.disable.toLong()
            out[o + 2] = r.offAfterMs
            out[o + 3] = r.enable.toLong()
            out[o + 4] = r.onAfterMs
            out[o + 5] = r.outcome.toLong()
        }
        return out
    }

    // MARK: - The result of a check

    /** How a check ended, for the item's line (the journal gets the numbers). */
    enum class Verdict {
        /** Off and on again, the pump still among the bonded devices. */
        OK,
        /** Off and on again; the pump's pairing not known (no pump address kept, the bonded list not read). */
        OK_NO_PUMP,
        /** Off and on again, but the pump is no longer among the bonded devices. */
        OK_BOND_LOST,
        NOT_OFF,
        NOT_ON,
        REFUSED,
        BUSY,
        NO_BLUETOOTH,
        WAS_OFF,
        NOT_OURS,
        /** No answer: not bound, gone during the call, an unknown answer. */
        NO_ANSWER,
    }

    /**
     * The check's verdict: [answer] of RESTART (null - none), when Bluetooth went off and on again (ms from the request,
     * null - not seen within [CHECK_TIMEOUT_MS]) and [bonded] (null - not known: no address, no permission).
     */
    fun verdict(answer: Int?, offAfterMs: Long?, onAfterMs: Long?, bonded: Boolean?): Verdict = when (answer) {
        null -> Verdict.NO_ANSWER
        OK -> when {
            offAfterMs == null -> Verdict.NOT_OFF
            onAfterMs == null -> Verdict.NOT_ON
            bonded == false -> Verdict.OK_BOND_LOST
            bonded == null -> Verdict.OK_NO_PUMP
            else -> Verdict.OK
        }
        BUSY -> Verdict.BUSY
        DISABLE_REFUSED -> Verdict.REFUSED
        NO_BLUETOOTH -> Verdict.NO_BLUETOOTH
        WAS_OFF -> Verdict.WAS_OFF
        NOT_OURS -> Verdict.NOT_OURS
        else -> Verdict.NO_ANSWER
    }

    fun answerName(answer: Int?): String = when (answer) {
        null -> "no answer"
        OK -> "accepted"
        BUSY -> "busy"
        DISABLE_REFUSED -> "disable() refused"
        NO_BLUETOOTH -> "no Bluetooth"
        WAS_OFF -> "Bluetooth was off - left off"
        NOT_OURS -> "not our signature"
        else -> "unknown answer $answer"
    }

    fun outcomeName(outcome: Int): String = when (outcome) {
        RUNNING -> "running"
        DONE_OK -> "ok"
        NOT_OFF -> "not off within 15 s"
        NOT_ON -> "not on within 15 s"
        REFUSED -> "refused"
        ENABLE_REFUSED -> "enable() refused"
        else -> "outcome $outcome"
    }

    /**
     * The journal line of a check (prefix `helper:`); [delayed] - the 60 s check; [label] - another name for it (the
     * automatic restarts of step 2), null - "check" / "check after 60 s".
     */
    fun checkLine(answer: Int?, offAfterMs: Long?, onAfterMs: Long?, bonded: Boolean?, delayed: Boolean, label: String? = null): String {
        val what = label ?: if (delayed) "check after 60 s" else "check"
        if (answer != OK) return "helper: $what - ${answerName(answer)}"
        val off = offAfterMs?.let { "off after $it ms" } ?: "not off within ${CHECK_TIMEOUT_MS / 1000} s"
        val on = when {
            offAfterMs == null -> null
            onAfterMs != null -> "on after $onAfterMs ms"
            else -> "not on again within ${CHECK_TIMEOUT_MS / 1000} s"
        }
        val bond = when (bonded) {
            true -> "the pump is still bonded"
            false -> "the pump is NOT among the bonded devices"
            null -> "pump bond not known"
        }
        return "helper: $what - " + listOfNotNull(off, on, bond).joinToString(", ")
    }

    /** The journal line of the helper's STATUS: its version and its own record of the last cycle. */
    fun statusLine(parsed: Parsed, time: (Long) -> String): String = when (parsed) {
        is Parsed.Broken -> "helper: status not readable"
        is Parsed.Newer -> "helper: status format ${parsed.format} is newer than this JugglucoNGmod - update JugglucoNGmod"
        is Parsed.Ok -> {
            val s = parsed.status
            val last = s.restarts.firstOrNull()
            "helper: version ${s.version}" + (if (s.running) ", a cycle is running" else "") + ", " +
                if (last == null) {
                    "no cycle recorded"
                } else {
                    "its last cycle ${time(last.requestAtMs)}: ${outcomeName(last.outcome)}" +
                        (if (last.offAfterMs >= 0) ", off after ${last.offAfterMs} ms" else "") +
                        (if (last.onAfterMs >= 0) ", on after ${last.onAfterMs} ms" else "") +
                        " (${s.restarts.size} recorded)"
                }
        }
    }

    // MARK: - Step 2: the automatic restart, the daily check, the notices

    /**
     * The paired pump (bonded) connected to our GATT server, and this long after its connection it is still connected,
     * has not encrypted the link and has asked our server nothing (the sign of
     * [tk.glucodata.mod.pumpbt.ble.PumpLinkRules.pumpHeld]): the helper restarts Bluetooth. Android removes the bond at
     * 30 s; the helper's "off" came 0.7-2.4 s after the request on the phone (06.12). Decision of the owner, 06.12.
     */
    const val AUTO_RESTART_MS = 25_000L

    /**
     * The link's wake hold from the pump's connection when the automatic restart is ready: [AUTO_RESTART_MS] and a
     * margin; the restart takes its own hold (up to [CHECK_TIMEOUT_MS] + 20 s) before the link lets go of this one.
     */
    const val AUTO_WAKE_MS = AUTO_RESTART_MS + 5_000L

    /** Android erases the pairing of a bonded device that has not encrypted this long after connecting. */
    const val BOND_ERASE_MS = 30_000L

    /**
     * The helper is bound in advance this long after the paired pump's connection when the pump has not secured the
     * link yet (a normal connection secures it within seconds): its process is up by [AUTO_RESTART_MS], so the restart
     * does not wait for a cold start of the helper (critic of step 2, 06.12).
     */
    const val PREBIND_AT_MS = 15_000L

    /** A binding in advance is let go after this long at the latest (the window ends at [BOND_ERASE_MS]). */
    const val PREBIND_LIMIT_MS = BOND_ERASE_MS - PREBIND_AT_MS + 5_000L

    /**
     * Loop guard: automatic restarts not more often than this - a guard against a fault in the code, not against a real
     * cycle. 20 s since 13.12 (60 s from 06.12): a restart needs the pump to come back and hold [AUTO_RESTART_MS] without
     * encrypting, so a real cycle is about 30 s at the least and the gap never stops one. With 60 s, on 13.12 the third
     * restart of a weak-signal spell came 57 s after the second, was refused, and Android erased the pairing; in 4 of the
     * week's 7 restarts the next connection's check would also have come within 60 s. Two at once are kept apart by
     * `busy` anyway. Loops are stopped by [AUTO_LOOP_LIMIT] in a row → [AUTO_PAUSE_MS].
     */
    const val AUTO_MIN_GAP_MS = 20_000L

    /**
     * This many restarts for a held pump, and it never encrypted between them: the automatic restart rests [AUTO_PAUSE_MS].
     * 10 since 13.12 (the owner's decision; 3 until then): a cycle "restart → the pump back → 25 s" takes 40-80 s, so 10
     * cover about 7-13 min of a weak signal (13.12 needed 4-5 in about 8 min). A restart costs about 1.5 s without
     * Bluetooth, a miss costs the pairing. The worst case stays bounded: after 10 the rest, the next hung connection
     * erases the pairing, and an unpaired pump gets no restart at all.
     */
    const val AUTO_LOOP_LIMIT = 10
    const val AUTO_PAUSE_MS = 60 * 60_000L

    /** "The insurance did not work" notice: not more often than this. */
    const val FAIL_NOTICE_GAP_MS = 60 * 60_000L

    /** "The helper is on line" (STATUS only, Bluetooth untouched) this often; its notice too. */
    const val DAILY_MS = 24 * 60 * 60_000L

    /** The daily check gives up waiting for the helper's answer after this long. */
    const val DAILY_TIMEOUT_MS = 15_000L

    /** Another app's server still in front of ours after its first re-check: one restart a day at most... */
    const val FRONT_GAP_MS = DAILY_MS

    /** ...and one more within this long after an app update (once per update). */
    const val UPDATE_PENDING_MS = 10 * 60_000L

    /** What started a restart cycle of the helper. */
    enum class Mode {
        /** "Check now". */
        MANUAL,

        /** "Insurance check in 60 s". */
        DELAYED,

        /** The pump held [AUTO_RESTART_MS] without encrypting. */
        AUTO,

        /** Another app's server in front of ours (after an app update, or once a day). */
        FRONT,
    }

    /** The journal's name of a cycle of [mode]. */
    fun label(mode: Mode): String = when (mode) {
        Mode.MANUAL -> "check"
        Mode.DELAYED -> "check after 60 s"
        Mode.AUTO -> "auto restart"
        Mode.FRONT -> "auto restart for the server in front"
    }

    fun automatic(mode: Mode): Boolean = mode == Mode.AUTO || mode == Mode.FRONT

    /** The loop guard, kept in the helper's state file. */
    data class AutoGuard(
        /** Wall clock of the last automatic restart (any cause); null - none. */
        val lastAtMs: Long? = null,
        /** Restarts for a held pump since the pump last encrypted. */
        val inRow: Int = 0,
        /** The automatic restart for a held pump rests until then (wall clock); null - not resting. */
        val pausedUntilMs: Long? = null,
    )

    /** Whether an automatic restart goes now, or why not. */
    enum class Auto {
        GO,

        /** A pairing is under way (pairing mode or a device whose pairing the screen shows): a new pump, not ours. */
        PAIRING,

        /** The switch "Restart Bluetooth automatically" is off. */
        SWITCH_OFF,

        /** No helper installed and none seen before (or not a `mod` build): the person did not set the insurance up. */
        NOT_INSTALLED,

        /** No helper installed now, but one of ours was installed before: it was removed. */
        HELPER_GONE,

        FOREIGN,
        BLUETOOTH_OFF,

        /** A check or a restart runs or waits already. */
        BUSY,

        /** Resting after [AUTO_LOOP_LIMIT] restarts in a row (until [AutoGuard.pausedUntilMs]). */
        PAUSED,

        /** [AUTO_LOOP_LIMIT] restarts in a row and the pump never encrypted between them: the rest starts now. */
        LOOP_STOP,

        /** The last automatic restart was less than [AUTO_MIN_GAP_MS] ago. */
        TOO_SOON,
    }

    /** ms from [atMs] to [nowMs]; null - none, or the clock went back (counts as long ago). */
    fun since(nowMs: Long, atMs: Long?): Long? = atMs?.let { nowMs - it }?.takeIf { it >= 0 }

    /** Resting now: until a time that is still ahead and not further than one rest (a clock moved forward ends it). */
    fun resting(g: AutoGuard, nowMs: Long): Boolean {
        val until = g.pausedUntilMs ?: return false
        return until > nowMs && until - nowMs <= AUTO_PAUSE_MS
    }

    /**
     * An automatic restart now? [pairing] - pairing mode or a pairing shown; [switchOn] - the page's switch;
     * [everInstalled] - a helper of ours was seen installed before; [busy] - a check or restart runs or waits; [front] -
     * for another app's server in front ([Mode.FRONT]): not counted by the loop guard and not stopped by its rest (it
     * has its own daily limit, [frontRestartDue]), but kept [AUTO_MIN_GAP_MS] from any other automatic restart.
     */
    fun autoDecide(
        pairing: Boolean, switchOn: Boolean, kind: Kind, everInstalled: Boolean, bluetoothOn: Boolean, busy: Boolean,
        nowMs: Long, guard: AutoGuard, front: Boolean = false,
    ): Auto = when {
        pairing -> Auto.PAIRING
        kind == Kind.NONE -> Auto.NOT_INSTALLED
        !switchOn -> Auto.SWITCH_OFF
        kind == Kind.NOT_INSTALLED -> if (everInstalled) Auto.HELPER_GONE else Auto.NOT_INSTALLED
        kind == Kind.FOREIGN -> Auto.FOREIGN
        !bluetoothOn -> Auto.BLUETOOTH_OFF
        busy -> Auto.BUSY
        !front && resting(guard, nowMs) -> Auto.PAUSED
        !front && guard.inRow >= AUTO_LOOP_LIMIT -> Auto.LOOP_STOP
        since(nowMs, guard.lastAtMs)?.let { it < AUTO_MIN_GAP_MS } == true -> Auto.TOO_SOON
        else -> Auto.GO
    }

    /** The guard after an automatic restart began now ([front] ones are not counted in a row). */
    fun afterAuto(g: AutoGuard, nowMs: Long, front: Boolean): AutoGuard =
        g.copy(lastAtMs = nowMs, inRow = if (front) g.inRow else g.inRow + 1)

    /**
     * The guard after a [Auto.GO]: counted only when the cycle really [started] (a check that runs already refuses
     * it - then nothing changes, critic of step 2).
     */
    fun afterAttempt(g: AutoGuard, nowMs: Long, front: Boolean, started: Boolean): AutoGuard =
        if (started) afterAuto(g, nowMs, front) else g

    /**
     * When the link checks the paired pump for the automatic restart, ms from now; null - not at all: [sinceConnectedMs]
     * is [BOND_ERASE_MS] or more (a connection time left over from a closed server, or too late to help).
     */
    fun autoCheckDelay(sinceConnectedMs: Long): Long? =
        if (sinceConnectedMs >= BOND_ERASE_MS) null else (AUTO_RESTART_MS - sinceConnectedMs).coerceAtLeast(0L)

    /** When the helper is bound in advance, ms from now; null - not (the restart's own moment is here already). */
    fun prebindDelay(sinceConnectedMs: Long): Long? =
        if (sinceConnectedMs >= AUTO_RESTART_MS) null else (PREBIND_AT_MS - sinceConnectedMs).coerceAtLeast(0L)

    /** Another app's server in front gets its restart with our helper installed and the switch on (resting or not). */
    fun frontReady(kind: Kind, switchOn: Boolean): Boolean = installedOurs(kind) && switchOn

    /** [Auto.LOOP_STOP]: the rest starts now and the count starts again. */
    fun pauseNow(g: AutoGuard, nowMs: Long): AutoGuard = g.copy(inRow = 0, pausedUntilMs = nowMs + AUTO_PAUSE_MS)

    /** The pump encrypted: the count starts again and a rest ends (the pump comes through again). */
    fun afterEncryption(g: AutoGuard): AutoGuard = g.copy(inRow = 0, pausedUntilMs = null)

    /** Why the insurance did not work, for the notice. */
    enum class Fail { HELPER_GONE, FOREIGN, REFUSED, NO_ANSWER, NOT_OFF, NO_BLUETOOTH }

    /** A skipped automatic restart that deserves the notice: the helper was removed or is not ours. */
    fun failOf(auto: Auto): Fail? = when (auto) {
        Auto.HELPER_GONE -> Fail.HELPER_GONE
        Auto.FOREIGN -> Fail.FOREIGN
        else -> null
    }

    /**
     * A finished automatic restart that deserves the notice. Not: done (with or without the bond), Bluetooth not on
     * again (the notice of step 1 with Android's "turn Bluetooth on?" window goes instead), Bluetooth was busy or off.
     */
    fun failOf(v: Verdict): Fail? = when (v) {
        Verdict.NOT_OFF -> Fail.NOT_OFF
        Verdict.REFUSED -> Fail.REFUSED
        Verdict.NO_ANSWER -> Fail.NO_ANSWER
        Verdict.NOT_OURS -> Fail.FOREIGN
        Verdict.NO_BLUETOOTH -> Fail.NO_BLUETOOTH
        Verdict.OK, Verdict.OK_NO_PUMP, Verdict.OK_BOND_LOST, Verdict.NOT_ON, Verdict.BUSY, Verdict.WAS_OFF -> null
    }

    /** A notice told last at [lastAtMs] may be told again now: never told, the clock went back, or [gapMs] passed. */
    fun noticeDue(lastAtMs: Long?, nowMs: Long, gapMs: Long): Boolean = since(nowMs, lastAtMs)?.let { it >= gapMs } ?: true

    /** The daily "helper on line" check: an installed helper (ours or not - not ours is told) and a day since the last. */
    fun dailyDue(kind: Kind, lastAtMs: Long?, nowMs: Long): Boolean =
        (kind == Kind.WORKS || kind == Kind.UPDATE || kind == Kind.FOREIGN) && dailyTimeDue(lastAtMs, nowMs)

    /** The watchdog's first question, before anything is read about the helper: a day since the last daily check. */
    fun dailyTimeDue(lastAtMs: Long?, nowMs: Long): Boolean = noticeDue(lastAtMs, nowMs, DAILY_MS)

    /** The daily check passed: our helper answered STATUS (a newer format also counts - it answered). */
    fun dailyAnswered(answer: Int?, parsed: Parsed?): Boolean = answer == OK && parsed != null && parsed !is Parsed.Broken

    /** The journal line of the daily check; [batteryFree] - the helper is exempt from battery optimization (null - not known). */
    fun dailyLine(answer: Int?, parsed: Parsed?, batteryFree: Boolean?): String {
        val battery = when (batteryFree) {
            true -> "battery unrestricted"
            false -> "battery restricted"
            null -> "battery not known"
        }
        if (!dailyAnswered(answer, parsed)) {
            val why = if (answer == OK) "its status not readable" else answerName(answer)
            return "helper: daily check - NOT answered ($why), $battery"
        }
        return when (parsed) {
            is Parsed.Ok -> "helper: daily check - answered, version ${parsed.status.version}, $battery"
            is Parsed.Newer -> "helper: daily check - answered with a newer status format ${parsed.format} (update JugglucoNGmod), $battery"
            else -> "helper: daily check - answered, $battery"
        }
    }

    /** "Just updated" for the front restart: an app update less than [UPDATE_PENDING_MS] ago. */
    fun updatedRecently(updatedAtMs: Long?, nowMs: Long): Boolean = since(nowMs, updatedAtMs)?.let { it < UPDATE_PENDING_MS } == true

    /** Another app's server still in front: a restart for it is due - once per app update, otherwise once a day. */
    fun frontRestartDue(updatedRecently: Boolean, lastFrontAtMs: Long?, nowMs: Long): Boolean =
        updatedRecently || noticeDue(lastFrontAtMs, nowMs, FRONT_GAP_MS)

    /**
     * The journal line of an automatic restart's decision: [sinceConnectedMs] - since the pump connected (null - not a
     * held pump: the server in front or a trial command); [time] - wall clock to text.
     */
    fun autoLine(auto: Auto, mode: Mode, sinceConnectedMs: Long?, guard: AutoGuard, nowMs: Long, time: (Long) -> String): String {
        val cause = when {
            mode == Mode.FRONT -> "another app's server still lies in front of ours"
            sinceConnectedMs != null -> "the pump has not secured the link (no encryption, no SAKE subscription) $sinceConnectedMs ms after connecting"
            else -> "asked by a trial command"
        }
        if (auto == Auto.GO) return "helper: ${label(mode)} - $cause: the helper turns Bluetooth off and on"
        val why = when (auto) {
            Auto.GO -> ""
            Auto.PAIRING -> "a pairing is under way"
            Auto.SWITCH_OFF -> "switched off on the page Pairing insurance"
            Auto.NOT_INSTALLED -> "no helper installed"
            Auto.HELPER_GONE -> "the helper was removed"
            Auto.FOREIGN -> "the helper is signed with another key"
            Auto.BLUETOOTH_OFF -> "Bluetooth is off or turning off"
            Auto.BUSY -> "a check or a restart runs already"
            Auto.PAUSED -> "resting until ${guard.pausedUntilMs?.let(time) ?: "?"} after $AUTO_LOOP_LIMIT restarts the pump did not come through"
            Auto.LOOP_STOP -> "$AUTO_LOOP_LIMIT restarts in a row and the pump never encrypted between them - resting ${AUTO_PAUSE_MS / 60_000} min"
            Auto.TOO_SOON -> "the last one was ${(since(nowMs, guard.lastAtMs) ?: 0L) / 1000} s ago (not more often than every ${AUTO_MIN_GAP_MS / 1000} s)"
        }
        return "helper: ${label(mode)} not done - $cause, but $why"
    }

    /**
     * The timing line of an automatic restart for a held pump, all from the pump's connection: [toRequestMs] - until
     * RESTART was sent to the helper (null - never sent), [toOffMs] - until Bluetooth was off (null - not seen);
     * [prebound] - the helper was bound in advance ([PREBIND_AT_MS]).
     */
    fun timingLine(mode: Mode, toRequestMs: Long?, toOffMs: Long?, prebound: Boolean): String =
        "helper: ${label(mode)} - from the pump's connection: " +
            (toRequestMs?.let { "the helper asked after $it ms" } ?: "the helper never asked") + ", " +
            (toOffMs?.let { "Bluetooth off after $it ms" } ?: "Bluetooth not seen off") +
            " (Android erases the pairing at $BOND_ERASE_MS ms; helper " + (if (prebound) "bound in advance" else "bound at the restart") + ")"
}
