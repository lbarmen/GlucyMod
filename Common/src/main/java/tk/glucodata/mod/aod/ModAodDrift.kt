package tk.glucodata.mod.aod

import kotlin.math.roundToInt

/**
 * JugglucoNGmod, phone always-on display: a slow drift against burn-in (the owner, 04.12: "±8 dp"), on top of
 * upstream's burn-in steps (`AODOverlayService.BURN_IN_STEPS_DP`: the whole overlay jumps up to 4 dp a minute round a
 * small ellipse, back to its start each time the overlay goes up).
 *
 * The dashed target lines and their values stand on the same pixels all day: with upstream's steps alone the most
 * used point of a target line is lit a quarter of the time (a script, 04.12). The drift moves one pixel a minute by
 * the wall clock, so it goes on across screen-offs, and a pixel a minute is far below what upstream's steps already
 * jump (8 to 11 px on the phone): the whole block up and down by [DRIFT_DP] each way, the number with its arrow and
 * small line sideways by [NUMBER_DRIFT_DP] each way, the target lines' values right by up to [LABEL_DRIFT_DP], and the
 * target lines' dashes along the line, back after one dash and one gap. With them that point is lit about 6 % of the
 * time (the same script).
 *
 * Pure values; the painter turns them into its picture. A new picture is drawn every minute anyway (the minute is in
 * `ModAodBlock.DrawKey`), so the drift draws nothing extra.
 */
object ModAodDrift {

    /** The whole block up and down, each way (the owner, 04.12). */
    const val DRIFT_DP = 8f

    /**
     * The number, its arrow and the small line sideways, each way. Not [DRIFT_DP]: the two periods differ, so the
     * number walks over an area instead of along one slanted line.
     */
    const val NUMBER_DRIFT_DP = 7f

    /** The target lines' values, right of the chart's left edge, at most. */
    const val LABEL_DRIFT_DP = 6f

    /**
     * The drift in one minute, px: the block [y] down inside its extra height [room] (so it is never cut), the number
     * [numberX] sideways, the target lines' values [labelX] right, the target lines' dashes [dashPhase] along the line.
     */
    data class Offsets(val room: Int, val y: Int, val numberX: Int, val labelX: Int, val dashPhase: Float)

    /** No drift: the block as before 04.12. */
    val NONE = Offsets(0, 0, 0, 0, 0f)

    /** One pixel a minute from 0 up to [span] and back down; [span] <= 0 - always 0. Any [minute], negative too. */
    fun triangle(minute: Long, span: Int): Int {
        if (span <= 0) return 0
        val k = Math.floorMod(minute, 2L * span).toInt()
        return if (k <= span) k else 2 * span - k
    }

    /** The full travel, whole px, of a drift of [dp] each way on a screen of [density] px per dp. */
    fun span(dp: Float, density: Float): Int = (2f * dp * density).roundToInt().coerceAtLeast(0)

    /**
     * The drift at [minute] (minutes since the epoch: the wall clock, not the overlay's session) on a screen of
     * [density] px per dp; [dashPeriodPx] - one dash and one gap of the target lines.
     */
    fun at(minute: Long, density: Float, dashPeriodPx: Float): Offsets {
        val room = span(DRIFT_DP, density)
        val number = span(NUMBER_DRIFT_DP, density)
        val label = (LABEL_DRIFT_DP * density).roundToInt().coerceAtLeast(0)
        return Offsets(
            room = room,
            y = triangle(minute, room),
            numberX = triangle(minute + number / 2, number) - number / 2,
            labelX = triangle(minute, label),
            dashPhase = dashPhase(minute, dashPeriodPx),
        )
    }

    /** One pixel a minute along the line, back to 0 after [periodPx]; [periodPx] <= 0 - always 0. */
    fun dashPhase(minute: Long, periodPx: Float): Float {
        if (periodPx <= 0f) return 0f
        val p = periodPx.toDouble()
        val phase = (((minute.toDouble() % p) + p) % p).toFloat()
        return if (phase >= periodPx) 0f else phase // a float rounded up to the period is its start
    }
}
