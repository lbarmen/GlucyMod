package tk.glucodata.mod.watch

/**
 * JugglucoNGmod, alarms together (build 43): "the phone decides about the alarms" as upstream's code asks it - one line
 * in their `WearAlertSync.isSuppressed` (MOD-HOOK:alarm-lead), which all three ways to an alarm ask: `AlertStateTracker
 * .shouldTrigger`, `Notify.deliverInitialAlert` and `Notify.lossofsignalalarm`.
 *
 * On the phone nothing registers a [Gate], so nothing is ever held. On the watch `PhoneLead` does: an alarm the watch's
 * own calculation wants is held while the phone leads, and the phone is asked. Called under upstream's locks: the gate
 * answers at once - no waiting, and of upstream's code only the kept acknowledgements are read. Never throws: a failure
 * of ours holds nothing.
 */
object PhoneLeads {

    /** Whether the alert of kind [kind] (AlertType id) is held: the phone decides about it. */
    fun interface Gate {
        fun holds(kind: Int): Boolean
    }

    @Volatile
    private var gate: Gate? = null

    /** The watch's gate (`null` - none, nothing is held). */
    fun register(gate: Gate?) {
        this.gate = gate
    }

    @JvmStatic
    fun holds(kind: Int): Boolean {
        val g = gate ?: return false
        return try {
            g.holds(kind)
        } catch (_: Throwable) {
            false
        }
    }
}
