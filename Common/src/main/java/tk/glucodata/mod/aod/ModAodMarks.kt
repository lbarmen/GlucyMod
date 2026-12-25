package tk.glucodata.mod.aod

/**
 * JugglucoNGmod, build 48 (the owner, 25.12): the two marks of the always-on block - a red "!" next to the pump's data
 * while the pump needs the person's hands, a white drop left of the number while a calibration is due and the glucose is
 * steady. The phone's code installs who answers ([pumpNeedsHands], [calibrationDue]); asked at every drawing (each
 * reading and each minute), so a mark never outlives its cause. null - no such mark (the watch builds, no pump). Code
 * shared by every build, as `ModReservoirNow`: the shared code never calls into the phone's.
 */
object ModAodMarks {

    /** The pump's data cannot come back without the person: Bluetooth to restart, Bluetooth off, the pairing lost. */
    @Volatile
    var pumpNeedsHands: (() -> Boolean)? = null

    /** A calibration is asked for and now is the moment: steady glucose. Given the drawing's wall clock. */
    @Volatile
    var calibrationDue: ((Long) -> Boolean)? = null

    internal fun pump(): Boolean = try {
        pumpNeedsHands?.invoke() == true
    } catch (_: Throwable) {
        false
    }

    internal fun calibration(nowMs: Long): Boolean = try {
        calibrationDue?.invoke(nowMs) == true
    } catch (_: Throwable) {
        false
    }
}
