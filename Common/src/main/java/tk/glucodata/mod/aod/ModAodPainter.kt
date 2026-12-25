package tk.glucodata.mod.aod

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import tk.glucodata.TrendArrowAngle

/**
 * JugglucoNGmod, phone always-on display (part 1): paints the block as the watch face's dim mode on a transparent
 * bitmap (the overlay lies over the black always-on screen): the number centred with the arrow right of it, the change
 * and the age small under it, the chart below - no background, band or grid. No data reading here: the caller hands
 * over the plot and the texts; [zoneColor] gives upstream's range colour of a value.
 *
 * [density] and [scaledDensity] are the screen's (px per dp and per sp). One painter per caller thread.
 */
class ModAodPainter(private val density: Float, private val scaledDensity: Float = density) {

    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bounds = Rect()
    private val path = Path()
    private val forecastDash = DashPathEffect(floatArrayOf(dp(ModAodStyle.FORECAST_DASH_DP), dp(ModAodStyle.FORECAST_GAP_DP)), 0f)

    private fun dp(v: Float) = v * density
    private fun sp(v: Float) = v * scaledDensity

    /** The height of the hour labels' row under the chart. */
    private fun hourRowPx(): Float = sp(ModAodStyle.LABEL_SP) * 1.5f

    /**
     * What the block shows above the chart: the number [text] (null - none), the trend [rate] (upstream's mg/dL a
     * minute; NaN - no arrow) and a small [sub] line under it ("+0,2 · 17:01 · IOB 2,4"); [stale] in place of the number
     * and the arrow when there is no fresh value ("No new value since 14:32"). The marks (build 48, [ModAodMarks]):
     * [pumpAlert] - a red "!" right after the small line, which then ends with the pump's part; [drop] - a white drop
     * left of a fresh number.
     */
    data class Value(
        val text: String?,
        val rate: Float,
        val sub: String?,
        val stale: String? = null,
        val pumpAlert: Boolean = false,
        val drop: Boolean = false,
    )

    /** One dash and one gap of the target lines, px. */
    private fun rangeDashPeriod(): Float = 2f * dp(ModAodStyle.RANGE_DASH_DP)

    /**
     * The block on one transparent bitmap [width] wide: the digits [numberSizePx] large, centred on the screen, the
     * arrow right of them; the chart [chartHeight] high below ([chartHeight] 0 - no chart). [minute] (minutes since the
     * epoch) puts in the slow drift against burn-in of that minute ([ModAodDrift]): the bitmap is taller by the drift's
     * room at every minute, so upstream's window keeps one height; null - no drift and no room.
     */
    fun blockBitmap(
        width: Int,
        numberSizePx: Float,
        chartHeight: Int,
        value: Value,
        plot: ModAodPlot.Plot,
        isMmol: Boolean,
        palette: ModAodPalette,
        zoneColor: (Float) -> Int,
        zone: ZoneId,
        hour24: Boolean,
        locale: Locale = Locale.getDefault(),
        minute: Long? = null,
    ): Bitmap {
        val drift = if (minute == null) ModAodDrift.NONE else ModAodDrift.at(minute, density, rangeDashPeriod())
        val subSize = numberSizePx * SUB_SHARE
        val topPad = dp(BLOCK_TOP_DP)
        setText(numberSizePx, palette.value, NUMBER_FACE)
        text.getTextBounds("0", 0, 1, bounds)
        val digitsHeight = bounds.height().toFloat()
        setText(subSize, palette.secondary, SUB_FACE)
        text.getTextBounds("0", 0, 1, bounds)
        val subHeight = bounds.height().toFloat()
        val subGap = numberSizePx * SUB_GAP_SHARE
        val valueBottom = topPad + digitsHeight + subGap + subHeight
        val chartTop = valueBottom + dp(CHART_GAP_DP)
        // without the chart the line is the last: room under it for the red sign's lower edge, there or not - one height
        val height = if (chartHeight > 0) chartTop + chartHeight else valueBottom + maxOf(dp(BLOCK_TOP_DP), subSize * MARK_BELOW_SHARE)
        val bmp = Bitmap.createBitmap(width.coerceAtLeast(1), ceil(height).toInt().coerceAtLeast(1) + drift.room, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.translate(0f, drift.y.toFloat())
        drawValue(canvas, width, topPad, digitsHeight, subGap, subHeight, numberSizePx, subSize, value, palette, drift.numberX.toFloat())
        if (chartHeight > 0) {
            drawChart(canvas, RectF(0f, chartTop, width.toFloat(), chartTop + chartHeight), plot, isMmol, palette, zoneColor, zone, hour24, locale, drift)
        }
        return bmp
    }

    private fun drawValue(
        canvas: Canvas,
        width: Int,
        topPad: Float,
        digitsHeight: Float,
        subGap: Float,
        subHeight: Float,
        numberSizePx: Float,
        subSize: Float,
        value: Value,
        palette: ModAodPalette,
        shiftX: Float = 0f,
    ) {
        // the centre, moved sideways by the drift ([shiftX]); every text stays inside the side margins
        val cx = width / 2f + shiftX
        val numberText = value.text
        val baseline = topPad + digitsHeight
        val subBaseline = baseline + subGap + subHeight
        if (value.stale != null || numberText.isNullOrEmpty()) {
            // no fresh value: the text in the number's place, smaller, grey; no arrow, change or age
            value.stale?.let { s ->
                setFitted(s, subSize * STALE_SHARE, palette.secondary, width, SUB_FACE)
                text.getTextBounds(s, 0, s.length, bounds)
                canvas.drawText(s, centredLeft(text.measureText(s), cx, width), topPad + digitsHeight / 2f - bounds.exactCenterY(), text)
            }
            // the small line stands here only for the pump's mark ("Pump !")
            if (value.pumpAlert) drawSub(canvas, value.sub, cx, width, subBaseline, subSize, palette, alert = true, drop = false)
            return
        }
        val hasArrow = value.rate.isFinite()
        val maxRight = width - dp(ModAodStyle.SIDE_DP)
        // their text size goes up to 600 %: the number and its arrow, wider than the screen, are shrunk, never cut - ",4"
        // must not stand there for 8,4
        setText(numberSizePx, palette.value, NUMBER_FACE)
        val fullWidth = text.measureText(numberText) + if (hasArrow) numberSizePx * (ARROW_GAP_SHARE + ARROW_SHARE) else 0f
        val room = maxRight - dp(ModAodStyle.SIDE_DP)
        val size = if (fullWidth > room && room > 0f) numberSizePx * room / fullWidth else numberSizePx
        setText(size, palette.value, NUMBER_FACE)
        val numberWidth = text.measureText(numberText)
        val arrowSize = size * ARROW_SHARE
        val arrowGap = size * ARROW_GAP_SHARE
        // the digits centred; the arrow hangs right of them; all pushed left only when the arrow would reach the margin
        fun numberLeft(centre: Float): Float {
            val l = (centre - numberWidth / 2f).coerceAtLeast(dp(ModAodStyle.SIDE_DP))
            val groupRight = l + numberWidth + if (hasArrow) arrowGap + arrowSize else 0f
            return if (groupRight > maxRight) l - (groupRight - maxRight) else l
        }
        val numberLeft = numberLeft(cx)
        val middle = baseline - digitsHeight / 2f
        canvas.drawText(numberText, numberLeft, middle + digitsHeight / 2f * size / numberSizePx, text)
        if (hasArrow) {
            drawArrow(canvas, numberLeft + numberWidth + arrowGap, middle - arrowSize / 2f, arrowSize, value.rate, palette.value)
        }
        // the drop hangs left of the digits as the arrow hangs right; a large text size leaves no room there, then it is
        // small in the line below. Room is judged with the drift at its left end, or the drop would jump there and back
        val dropHeight = size * DROP_SHARE
        val dropWidth = dropHeight * DROP_WIDTH
        val beside = numberLeft(width / 2f - dp(ModAodDrift.NUMBER_DRIFT_DP)) - arrowGap - dropWidth >= dp(ModAodStyle.SIDE_DP)
        if (value.drop && beside) drawDrop(canvas, numberLeft - arrowGap - dropWidth, middle - dropHeight / 2f, dropHeight, palette.value)
        drawSub(canvas, value.sub, cx, width, subBaseline, subSize, palette, value.pumpAlert, value.drop && !beside)
    }

    /**
     * The small line [s] on [baseline]; the [drop] before it and the red "!" ([alert]) after it belong to the line: the
     * whole is centred on [cx] and, wider than the screen (a large AOD text size makes "+0,9 · 17:01 · IOB 2,4 (16:40)"
     * so), shrunk together, not cut.
     */
    private fun drawSub(
        canvas: Canvas, s: String?, cx: Float, width: Int, baseline: Float, size: Float, palette: ModAodPalette, alert: Boolean, drop: Boolean,
    ) {
        val line = s.orEmpty()
        if (line.isEmpty() && !alert && !drop) return
        val gap = if (line.isEmpty()) 0f else MARK_GAP
        // in shares of the line's size, so they shrink with it
        val dropShare = if (drop) SUB_DROP_SHARE * DROP_WIDTH + gap else 0f
        val alertShare = if (alert) ALERT_SHARE + gap else 0f
        setText(size, palette.secondary, SUB_FACE)
        val full = text.measureText(line) + size * (dropShare + alertShare)
        val maxWidth = width - 2 * dp(ModAodStyle.SIDE_DP)
        val fitted = if (full > maxWidth && maxWidth > 0f) size * maxWidth / full else size
        setText(fitted, palette.secondary, SUB_FACE)
        text.getTextBounds("0", 0, 1, bounds)
        val middle = baseline - bounds.height() / 2f
        val lineWidth = text.measureText(line)
        val left = centredLeft(lineWidth + fitted * (dropShare + alertShare), cx, width)
        if (drop) drawDrop(canvas, left, middle - fitted * SUB_DROP_SHARE / 2f, fitted * SUB_DROP_SHARE, palette.value)
        val textLeft = left + fitted * dropShare
        canvas.drawText(line, textLeft, baseline, text)
        if (alert) drawAlert(canvas, textLeft + lineWidth + fitted * gap, middle, fitted * ALERT_SHARE, palette)
    }

    /** The red "!": the sign on a filled disc [size] across - a bare thin sign is easy to miss on the dim screen. */
    private fun drawAlert(canvas: Canvas, left: Float, middle: Float, size: Float, palette: ModAodPalette) {
        val cx = left + size / 2f
        fill.color = palette.alert
        canvas.drawCircle(cx, middle, size / 2f, fill)
        fill.color = palette.alertSign
        val half = size * 0.085f
        canvas.drawRoundRect(RectF(cx - half, middle - size * 0.31f, cx + half, middle + size * 0.09f), half, half, fill)
        canvas.drawCircle(cx, middle + size * 0.25f, size * 0.1f, fill)
    }

    /** A drop [height] high: a round bottom drawn out to a point at the top. */
    private fun drawDrop(canvas: Canvas, left: Float, top: Float, height: Float, color: Int) {
        val r = height * DROP_WIDTH / 2f
        val cx = left + r
        val cy = top + height - r
        path.reset()
        path.moveTo(cx, top)
        path.cubicTo(cx + r * 0.25f, top + (cy - top) * 0.4f, cx + r, cy - r * 0.6f, cx + r, cy)
        path.arcTo(RectF(cx - r, cy - r, cx + r, cy + r), 0f, 180f)
        path.cubicTo(cx - r, cy - r * 0.6f, cx - r * 0.25f, top + (cy - top) * 0.4f, cx, top)
        path.close()
        fill.color = color
        canvas.drawPath(path, fill)
    }

    /** The left of a text [w] wide centred on [cx], kept inside the block's [width] less the side margins when it fits. */
    private fun centredLeft(w: Float, cx: Float, width: Int): Float {
        val side = dp(ModAodStyle.SIDE_DP)
        return (cx - w / 2f).coerceIn(side, maxOf(side, width - side - w))
    }

    /** The text paint at [size] in [face], shrunk so [s] fits the block's [width] inside the side margins. */
    private fun setFitted(s: String, size: Float, color: Int, width: Int, face: Typeface) {
        setText(size, color, face)
        val maxWidth = width - 2 * dp(ModAodStyle.SIDE_DP)
        val w = text.measureText(s)
        if (w > maxWidth && w > 0f && maxWidth > 0f) setText(size * maxWidth / w, color, face)
    }

    /**
     * The chart inside [box]: thin hour lines with their hours under the chart, the dashed target lines with their
     * values at the left end, the forecast dashed from the newest reading on, the 5-minute dots (white in the range,
     * upstream's range colour outside it). [drift] moves the target lines' dashes along them and their values right
     * ([ModAodDrift]); the rest of the drift is the caller's.
     */
    fun drawChart(
        canvas: Canvas,
        box: RectF,
        plot: ModAodPlot.Plot,
        isMmol: Boolean,
        palette: ModAodPalette,
        zoneColor: (Float) -> Int,
        zone: ZoneId,
        hour24: Boolean,
        locale: Locale = Locale.getDefault(),
        drift: ModAodDrift.Offsets = ModAodDrift.NONE,
    ) {
        val left = box.left + dp(ModAodStyle.SIDE_DP)
        val right = box.right - dp(ModAodStyle.SIDE_DP)
        val top = box.top + dp(ModAodStyle.TOP_DP)
        val labelsTop = box.bottom - hourRowPx()
        val bottom = labelsTop - dp(ModAodStyle.HOUR_GAP_DP)
        if (right <= left || bottom <= top) return
        val width = right - left
        fun x(timeMs: Long) = left + ModAodPlot.xFraction(plot, timeMs) * width
        fun y(value: Float) = top + ModAodPlot.yFraction(plot, value) * (bottom - top)

        // thin lines at full hours, their hours under the chart
        val marks = ModAodPlot.hourMarks(plot.fromMs, plot.toMs, zone, hour24)
        stroke.pathEffect = null
        stroke.strokeWidth = dp(ModAodStyle.HOUR_LINE_DP).coerceAtLeast(1f)
        stroke.color = palette.hourLine
        for (m in marks) canvas.drawLine(x(m.timeMs), top, x(m.timeMs), bottom, stroke)
        drawHourLabels(canvas, marks.map { x(it.timeMs) to it.label }, labelsTop, box.bottom, box.left, box.right, palette)

        // the target lines, dashed, the chart's full width; the dashes run along them with the drift
        val yHigh = y(plot.high)
        val yLow = y(plot.low)
        stroke.strokeWidth = dp(ModAodStyle.RANGE_LINE_DP).coerceAtLeast(1f)
        stroke.color = palette.rangeLine
        val dash = rangeDashPeriod() / 2f
        stroke.pathEffect = DashPathEffect(floatArrayOf(dash, dash), drift.dashPhase)
        for (yLine in listOf(yHigh, yLow)) canvas.drawLine(left, yLine, right, yLine, stroke)
        stroke.pathEffect = null

        // upstream's forecast, dashed and thin, from the newest reading on
        if (plot.forecast.isNotEmpty()) {
            path.reset()
            val start = plot.lastReading
            if (start != null) path.moveTo(x(start.timeMs), y(start.value))
            plot.forecast.forEachIndexed { i, p ->
                if (i == 0 && start == null) path.moveTo(x(p.timeMs), y(p.value)) else path.lineTo(x(p.timeMs), y(p.value))
            }
            stroke.strokeWidth = dp(ModAodStyle.FORECAST_LINE_DP).coerceAtLeast(1f)
            stroke.color = palette.forecast
            stroke.pathEffect = forecastDash
            canvas.drawPath(path, stroke)
            stroke.pathEffect = null
        }

        // the 5-minute dots; closer dots (a long forecast) are smaller so they never run into each other
        val step = width * ModAodPlot.BUCKET_MS / (plot.toMs - plot.fromMs).coerceAtLeast(1L)
        val radius = minOf(dp(ModAodStyle.DOT_RADIUS_DP), step * 0.42f).coerceAtLeast(1.2f)
        for (dot in plot.dots) {
            fill.color = ModAodStyle.dotColor(dot.value, plot.low, plot.high, palette, zoneColor)
            canvas.drawCircle(x(dot.timeMs), y(dot.value), radius, fill)
        }

        // the target lines' values small at the left end, just above each line, over the dots; right by the drift
        drawRangeLabels(canvas, plot, isMmol, locale, left + drift.labelX, top, bottom, yHigh, yLow, palette)
    }

    private fun drawRangeLabels(
        canvas: Canvas,
        plot: ModAodPlot.Plot,
        isMmol: Boolean,
        locale: Locale,
        left: Float,
        top: Float,
        bottom: Float,
        yHigh: Float,
        yLow: Float,
        palette: ModAodPalette,
    ) {
        setText(sp(ModAodStyle.LABEL_SP), palette.secondary)
        text.getTextBounds("0", 0, 1, bounds)
        val capHeight = bounds.height().toFloat()
        val lift = dp(3f)
        for ((value, yLine) in listOf(plot.high to yHigh, plot.low to yLow)) {
            val label = rangeLabel(value, isMmol, locale)
            val baseline = (yLine - lift).coerceIn(top + capHeight, bottom)
            palette.labelEdge?.let { edge ->
                text.style = Paint.Style.STROKE
                text.strokeWidth = dp(ModAodStyle.LABEL_EDGE_DP)
                text.strokeJoin = Paint.Join.ROUND
                text.color = edge
                canvas.drawText(label, left, baseline, text)
            }
            text.style = Paint.Style.FILL
            text.color = palette.secondary
            canvas.drawText(label, left, baseline, text)
        }
    }

    /** The hours centred under their lines; a label that would touch the one before it or the edge is left out. */
    private fun drawHourLabels(
        canvas: Canvas,
        lines: List<Pair<Float, String>>,
        top: Float,
        bottom: Float,
        minX: Float,
        maxX: Float,
        palette: ModAodPalette,
    ) {
        if (lines.isEmpty()) return
        setText(sp(ModAodStyle.LABEL_SP), palette.hourLabel)
        text.getTextBounds("0", 0, 1, bounds)
        val baseline = (top + bottom) / 2f - bounds.exactCenterY()
        val gap = dp(4f)
        var lastRight = Float.NEGATIVE_INFINITY
        for ((x, label) in lines) {
            val w = text.measureText(label)
            val l = x - w / 2f
            if (l < minX || l + w > maxX || l < lastRight + gap) continue
            canvas.drawText(label, l, baseline, text)
            lastRight = l + w
        }
    }

    /**
     * The watch face's trend arrow (upstream's `ComplicationRenderer.drawArrow` proportions: angle from
     * `TrendArrowAngle`, a double head past 2 mg/dL/min) in a stroke that goes with the bold digits ([ARROW_STROKE]).
     */
    private fun drawArrow(canvas: Canvas, left: Float, top: Float, size: Float, rate: Float, color: Int) {
        val cx = left + size / 2f
        val cy = top + size / 2f
        val speed = abs(rate)
        val double = speed > 2f
        val scale = 1f + (speed * 0.12f).coerceAtMost(0.5f)
        val headSpan = size * 0.55f
        val headDepth = headSpan / 2f
        val gap = headDepth * 0.5f
        val length = (size * (if (double) 0.35f else 0.6f) * scale).coerceAtMost(size * (if (double) 0.42f else 0.72f))
        val total = if (double) length + gap + headDepth else length
        stroke.pathEffect = null
        stroke.strokeWidth = size * ARROW_STROKE
        stroke.color = color
        canvas.save()
        canvas.rotate(TrendArrowAngle.rotationDegrees(rate), cx, cy)
        val start = cx - total / 2f
        val tip = start + length
        path.reset()
        path.moveTo(start, cy)
        path.lineTo(tip, cy)
        path.moveTo(tip - headDepth, cy - headSpan / 2f)
        path.lineTo(tip, cy)
        path.lineTo(tip - headDepth, cy + headSpan / 2f)
        if (double) {
            val second = tip + gap + headDepth
            path.moveTo(second - headDepth, cy - headSpan / 2f)
            path.lineTo(second, cy)
            path.lineTo(second - headDepth, cy + headSpan / 2f)
        }
        canvas.drawPath(path, stroke)
        canvas.restore()
    }

    private fun setText(size: Float, color: Int, face: Typeface = Typeface.DEFAULT) {
        text.textSize = size.coerceAtLeast(1f)
        text.color = color
        text.typeface = face
        text.style = Paint.Style.FILL
    }

    companion object {
        /** The number: bold (the owner, 29.11: too dim on the phone - a thicker stroke lights more of each digit). */
        val NUMBER_FACE: Typeface = Typeface.DEFAULT_BOLD

        /** The small line and the "no new value" text: medium, between the bold number and the chart's labels. */
        val SUB_FACE: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        /** Shares of the number's size: the arrow, the space before it, the small line and its gap. */
        const val ARROW_SHARE = 0.55f
        const val ARROW_GAP_SHARE = 0.18f
        const val SUB_SHARE = 0.3f
        const val SUB_GAP_SHARE = 0.28f
        /** The "no new value" text, a share of the small line's size before it is fitted to the width. */
        const val STALE_SHARE = 1.4f
        /** The arrow's stroke, a share of its size (the watch face's dim mode: 0.07; 0.08 before 29.11): next to the bold digits. */
        const val ARROW_STROKE = 0.14f
        /** The drop: its height beside the number, a share of the number's size, and its width, a share of its height. */
        const val DROP_SHARE = 0.5f
        const val DROP_WIDTH = 0.68f
        /** The marks in the small line, shares of its size: the red "!", the small drop, the space to the text. */
        const val ALERT_SHARE = 1.2f
        const val SUB_DROP_SHARE = 1.1f
        const val MARK_GAP = 0.4f
        /** How far the "!" may hang below the line's own signs: half its height less half a digit's. */
        const val MARK_BELOW_SHARE = 0.27f
        const val BLOCK_TOP_DP = 16f
        const val CHART_GAP_DP = 20f

        /** A target line's value as the app writes values: "10.0" / "10,0" in mmol/L, "180" in mg/dL. */
        fun rangeLabel(value: Float, isMmol: Boolean, locale: Locale = Locale.getDefault()): String =
            String.format(locale, if (isMmol) "%.1f" else "%.0f", value)
    }
}
