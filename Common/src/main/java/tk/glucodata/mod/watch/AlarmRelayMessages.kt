package tk.glucodata.mod.watch

import java.nio.ByteBuffer

/**
 * JugglucoNGmod, alarms together (build 43): the phone's alarms on the watch - paths, the capability and the byte format.
 * The phone decides about an alarm and tells the watch; the watch vibrates until somebody stops it. Versions and the
 * rule "a reader takes the fields it knows and ignores a longer tail" are [ModWatchMessages]'.
 *
 * - [PATH_ALARM] phone -> watch: an alarm goes on ([Alarm]), it is over ([End]), or the answer "no alarm" to a question
 *   ([None]).
 * - [PATH_GOT] watch -> phone: the alarm or its end arrived ([Got]); without it the phone sends again.
 * - [PATH_ASK] watch -> phone: "my own calculation wants an alarm of this kind" ([Ask]).
 * - [PATH_ACT] watch -> phone: "snooze" or "dismiss" of a test or a custom alarm ([Act]); an ordinary alarm is
 *   acknowledged by upstream's own `/alertack`.
 */
object AlarmRelayMessages {

    const val PATH_ALARM = "/mod/alarm"
    const val PATH_GOT = "/mod/alarm/got"
    const val PATH_ASK = "/mod/alarm/ask"
    const val PATH_ACT = "/mod/alarm/act"

    /** Added by our watch app at run time, as [ModWatchMessages.CAPABILITY_FORECAST]: it takes [PATH_ALARM]. */
    const val CAPABILITY_ALARM = "jugglucomod_alarm"

    const val WHAT_ALARM = 1
    const val WHAT_END = 2
    const val WHAT_NONE = 3

    const val ACTION_SNOOZE = 1
    const val ACTION_DISMISS = 2

    const val DEFAULT_SNOOZE_MINUTES = 15
    const val MAX_SNOOZE_MINUTES = 24 * 60

    /** The longest value, text and custom alert id a message carries, characters. */
    const val MAX_TEXT = 120

    private const val FLAG_TEST = 1
    private const val FLAG_CUSTOM = 2
    private const val FLAG_QUIET = 4

    /** What a [PATH_ALARM] message says. [kind] - the alert kind (AlertType id); a custom alert's is LOW or HIGH. */
    sealed class Message {
        abstract val kind: Int
    }

    /**
     * An alarm goes on. [id] - its number, the phone time it began; [ringAtMs] - the phone time of its last ring (the
     * first one or a repeat); [sentAtMs] - the phone time of this message; [test] - started by the phone's test button;
     * [custom] - a custom alert; [quiet] - the phone's quiet window also takes the vibration away;
     * [snoozeMinutes] - what a plain "Snooze" does; [rate] - mg/dL per minute (NaN - none); [value] - the glucose as
     * the phone's alarm shows it; [text] - the alarm's message.
     */
    data class Alarm(
        override val kind: Int,
        val id: Long,
        val ringAtMs: Long,
        val sentAtMs: Long,
        val test: Boolean,
        val custom: Boolean,
        val quiet: Boolean,
        val snoozeMinutes: Int,
        val rate: Float,
        val value: String,
        val text: String,
    ) : Message() {
        /** Acknowledged by upstream's `/alertack`; a test or a custom alarm is not ([PATH_ACT]). */
        val ordinary: Boolean get() = !test && !custom
    }

    /** The alarm [id] is over: acknowledged, snoozed or its reason is gone. */
    data class End(override val kind: Int, val id: Long) : Message()

    /** The answer to an [Ask] when no alarm goes on on the phone; [sentAtMs] - the phone time of this message. */
    data class None(override val kind: Int, val sentAtMs: Long) : Message()

    /** [what] - [WHAT_ALARM] or [WHAT_END] of the alarm [id]; [ringAtMs] - the ring of that alarm message (0 for an end). */
    data class Got(val what: Int, val id: Long, val ringAtMs: Long)

    data class Ask(val kind: Int)

    data class Act(val id: Long, val action: Int, val snoozeMinutes: Int)

    /** what, kind, id (of a [None]: when it was sent). */
    private const val HEAD_BYTES = 1 + Int.SIZE_BYTES + Long.SIZE_BYTES

    /** ring time, send time, flags, snooze minutes, rate; then three texts. */
    private const val ALARM_BYTES = Long.SIZE_BYTES + Long.SIZE_BYTES + 1 + Short.SIZE_BYTES + Float.SIZE_BYTES

    fun encode(message: Message): ByteArray = when (message) {
        is Alarm -> {
            val value = text(message.value)
            val text = text(message.text)
            ModWatchMessages.allocate(HEAD_BYTES + ALARM_BYTES + 2 * Short.SIZE_BYTES + value.size + text.size)
                .head(WHAT_ALARM, message.kind, message.id)
                .putLong(message.ringAtMs)
                .putLong(message.sentAtMs)
                .put(((if (message.test) FLAG_TEST else 0) or (if (message.custom) FLAG_CUSTOM else 0) or
                    (if (message.quiet) FLAG_QUIET else 0)).toByte())
                .putShort(message.snoozeMinutes.coerceIn(1, MAX_SNOOZE_MINUTES).toShort())
                .putFloat(message.rate)
                .putText(value)
                .putText(text)
                .array()
        }
        is End -> ModWatchMessages.allocate(HEAD_BYTES).head(WHAT_END, message.kind, message.id).array()
        is None -> ModWatchMessages.allocate(HEAD_BYTES).head(WHAT_NONE, message.kind, message.sentAtMs).array()
    }

    /** The message in [data]; `null` when anything is off: a part this code does not know, an unknown kind, a cut. */
    fun decode(data: ByteArray?): Message? {
        val body = ModWatchMessages.open(data, HEAD_BYTES) ?: return null
        val what = body.get().toInt()
        val kind = body.int
        val id = body.long
        if (!ModWatchMessages.isStandardKind(kind)) return null
        return when (what) {
            WHAT_NONE -> None(kind, id)
            WHAT_END -> if (id > 0L) End(kind, id) else null
            WHAT_ALARM -> {
                if (id <= 0L || body.remaining() < ALARM_BYTES) return null
                val ringAt = body.long
                val sentAt = body.long
                val flags = body.get().toInt()
                val snooze = body.short.toInt()
                val rate = body.float
                val value = readText(body) ?: return null
                val text = readText(body) ?: return null
                if (ringAt <= 0L || sentAt <= 0L) return null
                Alarm(
                    kind, id, ringAt, sentAt,
                    test = flags and FLAG_TEST != 0,
                    custom = flags and FLAG_CUSTOM != 0,
                    quiet = flags and FLAG_QUIET != 0,
                    snoozeMinutes = if (snooze in 1..MAX_SNOOZE_MINUTES) snooze else DEFAULT_SNOOZE_MINUTES,
                    rate = if (rate.isFinite()) rate else Float.NaN,
                    value = value,
                    text = text,
                )
            }
            else -> null
        }
    }

    fun encodeGot(got: Got): ByteArray =
        ModWatchMessages.allocate(1 + 2 * Long.SIZE_BYTES).put(got.what.toByte()).putLong(got.id).putLong(got.ringAtMs).array()

    fun decodeGot(data: ByteArray?): Got? {
        val body = ModWatchMessages.open(data, 1 + 2 * Long.SIZE_BYTES) ?: return null
        val what = body.get().toInt()
        val id = body.long
        val ringAt = body.long
        return if ((what == WHAT_ALARM || what == WHAT_END) && id > 0L) Got(what, id, ringAt) else null
    }

    fun encodeAsk(ask: Ask): ByteArray = ModWatchMessages.allocate(Int.SIZE_BYTES).putInt(ask.kind).array()

    fun decodeAsk(data: ByteArray?): Ask? {
        val kind = (ModWatchMessages.open(data, Int.SIZE_BYTES) ?: return null).int
        return if (ModWatchMessages.isStandardKind(kind)) Ask(kind) else null
    }

    fun encodeAct(act: Act): ByteArray =
        ModWatchMessages.allocate(Long.SIZE_BYTES + 1 + Short.SIZE_BYTES)
            .putLong(act.id)
            .put(act.action.toByte())
            .putShort(act.snoozeMinutes.coerceIn(1, MAX_SNOOZE_MINUTES).toShort())
            .array()

    fun decodeAct(data: ByteArray?): Act? {
        val body = ModWatchMessages.open(data, Long.SIZE_BYTES + 1 + Short.SIZE_BYTES) ?: return null
        val id = body.long
        val action = body.get().toInt()
        val minutes = body.short.toInt()
        if (id <= 0L || (action != ACTION_SNOOZE && action != ACTION_DISMISS)) return null
        return Act(id, action, if (minutes in 1..MAX_SNOOZE_MINUTES) minutes else DEFAULT_SNOOZE_MINUTES)
    }

    private fun ByteBuffer.head(what: Int, kind: Int, id: Long): ByteBuffer = put(what.toByte()).putInt(kind).putLong(id)

    private fun text(text: String): ByteArray = text.take(MAX_TEXT).toByteArray(Charsets.UTF_8)

    private fun ByteBuffer.putText(bytes: ByteArray): ByteBuffer = putShort(bytes.size.toShort()).put(bytes)

    private fun readText(body: ByteBuffer): String? {
        if (body.remaining() < Short.SIZE_BYTES) return null
        val size = body.short.toInt()
        if (size < 0 || size > body.remaining()) return null
        val bytes = ByteArray(size)
        body.get(bytes)
        return String(bytes, Charsets.UTF_8)
    }
}
