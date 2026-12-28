package tk.glucodata.mod.calreminder

import tk.glucodata.Applic
import tk.glucodata.CurrentDisplaySource
import tk.glucodata.DisplayTrendSource
import tk.glucodata.WidgetDisplaySource
import tk.glucodata.data.calibration.CalibrationManager
import tk.glucodata.drivers.ManagedSensorRuntime
import tk.glucodata.drivers.ManagedSensorUiFamily
import tk.glucodata.drivers.sibionics.SibionicsConstants
import tk.glucodata.logic.TrendEngine
import kotlin.math.abs

/**
 * JugglucoNGmod, calibration reminder: everything read from upstream, read only, through their open functions. Run on
 * our own thread only: the first look at the calibrations reads their database and waits for it.
 */
internal object CalReminderInputs {

    /** The three GS1 variants of upstream's driver (EU, the Russian Hematonix, CN); not Sibionics 2 or GS3. */
    private val GS1_MODELS = setOf(
        SibionicsConstants.Variant.EU.displayLabel,
        SibionicsConstants.Variant.HEMATONIX.displayLabel,
        SibionicsConstants.Variant.CHINESE.displayLabel,
    )

    /** The main sensor as their notification and widget see it. */
    data class Sensor(
        val serial: String,
        /** A GS1 that folds calibration in, calibration on for the sensor, not raw mode. */
        val ok: Boolean,
        /** -1 - not known yet (start time 0 before the first index). */
        val ageHours: Int,
        /** Short code for the log: why not ok. */
        val why: String,
    )

    fun isMmol(): Boolean = Applic.unit == 1

    fun toMmol(value: Float): Double =
        if (isMmol()) value.toDouble() else value.toDouble() / CalReminderPolicy.MGDL_PER_MMOL

    fun sensor(): Sensor? {
        val id = WidgetDisplaySource.resolveActiveSensorSerial() ?: return null
        val ui = ManagedSensorRuntime.resolveUiSnapshot(id) ?: return null
        val serial = ui.serial.takeIf { it.isNotBlank() } ?: return null
        val raw = ui.viewMode == 1 || ui.viewMode == 3
        val why = when {
            ui.uiFamily != ManagedSensorUiFamily.SIBIONICS || ui.vendorModel !in GS1_MODELS -> "not gs1"
            raw -> "raw mode"
            !ManagedSensorRuntime.integratesUserCalibration(serial, false) -> "not integrated"
            !CalibrationManager.isEnabledForMode(false, serial) -> "calibration off"
            else -> ""
        }
        return Sensor(serial, why.isEmpty(), ui.sensorAgeHours, why)
    }

    /**
     * The sensor's enabled calibrations of the auto lane, in mmol/L. Journal-derived points count only while upstream
     * calibrates by them: "calibrate from journal" or, since their 1.3.4, automatic calibration by a connected glucose
     * meter (one excludes the other; both off by default).
     */
    fun points(serial: String): List<CalPoint> {
        // the list first: it loads upstream's calibration state, the switch is read after it (critic 06.12)
        val visible = CalibrationManager.getVisibleCalibrations(false, serial)
        val fromJournal = CalibrationManager.calibrateFromJournal.value || CalibrationManager.autoMeterCalibration.value
        return visible
            .filter { it.journalEntryId == null || fromJournal }
            .map {
                CalPoint(
                    id = it.id.toLong(),
                    timeMs = it.timestamp,
                    fingerMmol = toMmol(it.userValue),
                    screenMmol = if (it.sensorValue > 0f) toMmol(it.sensorValue) else 0.0,
                    manual = it.journalEntryId == null && !it.isRawMode,
                )
            }
    }

    /** The largest calibration id of any sensor now: points above it are new. */
    fun idMark(): Long = CalibrationManager.getCachedCalibrations().maxOfOrNull { it.id.toLong() } ?: 0L

    /** The current reading and whether it is steady by the author's badge rule. */
    data class Reading(val mmol: Double, val steady: Boolean, val why: String)

    /** Readings the trend must have in its window, or a flat "0" from too little data would pass for steady. */
    private const val MIN_TREND_POINTS = 3
    private const val TREND_LOOK_MS = 12L * CalReminderPolicy.MINUTE_MS
    private const val HISTORY_MS = 30L * CalReminderPolicy.MINUTE_MS
    private const val FRESH_MS = 5L * CalReminderPolicy.MINUTE_MS

    /**
     * The heavy part: the current reading (as their screen shows it, at most 5 minutes old) and the speed by their
     * `TrendEngine` over their display history - the same computation as the "Conditions optimal" badge of their
     * calibration sheet. null - no fresh reading.
     */
    fun reading(serial: String, nowMs: Long): Reading? {
        val current = CurrentDisplaySource.resolveCurrent(FRESH_MS, serial, DisplayTrendSource.TREND_WINDOW_MS) ?: return null
        if (nowMs - current.timeMillis > FRESH_MS) return null
        val value = current.primaryValue
        if (!(value > 0f) || !value.isFinite()) return null
        val mmol = toMmol(value)
        val history = WidgetDisplaySource.resolveChartHistory(current, HISTORY_MS).filter { it.timestamp <= nowMs }
        val recent = history.count { nowMs - it.timestamp <= TREND_LOOK_MS && it.value > 0f }
        if (recent < MIN_TREND_POINTS) return Reading(mmol, false, "few readings")
        val trend = TrendEngine.calculateTrend(history, false, isMmol())
        val steady = abs(trend.velocity) < CalReminderPolicy.STEADY_MGDL_PER_MIN
        return Reading(mmol, steady, if (steady) "" else "moving")
    }
}
