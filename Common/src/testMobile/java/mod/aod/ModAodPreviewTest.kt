package mod.aod

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tk.glucodata.GlucoseRangeColors
import tk.glucodata.R
import tk.glucodata.mod.aod.ModAodBlock
import tk.glucodata.mod.aod.ModAodDrift
import tk.glucodata.mod.aod.ModAodPainter
import tk.glucodata.mod.aod.ModAodPalette
import tk.glucodata.mod.aod.ModAodPlot
import tk.glucodata.mod.aod.ModAodPoint
import tk.glucodata.mod.aod.ModAodStyle
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/**
 * JugglucoNGmod phone AOD (part 1, the owner's variant B): the block on a phone screen of 411 x 914 dp (an estimate -
 * the phone's model is not recorded) at upstream's "Bottom" position (`AODOverlayService`: gravity BOTTOM, y = 100 px)
 * with the sizes their AOD screen saves (text 1.5, chart 1.5). Made-up readings; PNGs only when MOD_AOD_PREVIEW_DIR
 * is set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "ru-w411dp-h914dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModAodPreviewTest {

    private val ctx: Application get() = RuntimeEnvironment.getApplication()
    private val dm get() = ctx.resources.displayMetrics
    private val zone = ZoneId.of("UTC")
    private val ru = Locale("ru")
    private val min = 60_000L
    private val now = ZonedDateTime.of(2026, 11, 26, 13, 7, 20, 0, zone).toInstant().toEpochMilli()

    private val textScale = 1.5f
    private val chartScale = 1.5f

    private class Range(val low: Float, val high: Float, val veryLow: Float, val veryHigh: Float, val isMmol: Boolean)
    private val mmol = Range(3.9f, 10f, 3.0f, 13.9f, true)
    private val mgdl = Range(70f, 180f, 54f, 250f, false)

    /** One case: readings, the arrow's rate (mg/dL a minute), the forecast, or the "no new value" text. */
    private class Case(
        val name: String,
        val readings: List<ModAodPoint>,
        val rate: Float,
        val forecast: List<ModAodPoint>,
        val range: Range,
        val stale: String? = null,
        val palette: ModAodPalette = ModAodStyle.ON_BLACK,
        /** The pump's part of the small line (ModPumpIobLine), 03.12: with the reservoir. */
        val pump: String? = null,
        /** The marks (ModAodMarks), 25.12: the pump needs the person, a calibration is due. */
        val alert: Boolean = false,
        val drop: Boolean = false,
    )

    /** 3 h of one made-up reading a minute ending a minute before now, shaped by [shape] over 0..1 of the time. */
    private fun curve(shape: (Double) -> Double, skip: (Double) -> Boolean = { false }, end: Long = now - min) =
        (0..180).mapNotNull { i ->
            val t = i / 180.0
            if (skip(t)) null else ModAodPoint(end - (180 - i) * min, shape(t).toFloat())
        }

    private fun forecastFrom(last: ModAodPoint, step: Float, bend: Float) =
        (1..6).map { k -> ModAodPoint(last.timeMs + k * 5 * min, last.value + step * k - bend * k * k) }

    private fun ramp(t: Double, from: Double) = ((t - from) / (1 - from)).coerceIn(0.0, 1.0)

    /** A rise above the range an hour and a half ago, back, rising again for the last 36 minutes. */
    private val mainShape: (Double) -> Double = { t ->
        6.8 + 4.6 * exp(-((t - 0.42) / 0.13).let { it * it }) + 1.3 * ramp(t, 0.8) + 0.15 * sin(t * 40) * (1 - ramp(t, 0.8))
    }

    private val cases: List<Case> by lazy {
        val main = curve(mainShape)
        val high = curve({ t -> 8.2 + 6.4 * t * t + 0.12 * sin(t * 30) })
        val low = curve({ t -> 7.4 - 4.2 * t + 0.15 * sin(t * 25) })
        val gap = curve(mainShape, skip = { it in 0.45..0.68 })
        val staleEnd = now - 26 * min
        val stale = curve(mainShape, end = staleEnd)
        val staleText = ctx.getString(R.string.nonewvalue) +
            DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(staleEnd).atZone(zone))
        val mg = main.map { it.copy(value = it.value * 18f) }
        val steady = curve({ t -> 6.6 + 1.6 * exp(-((t - 0.3) / 0.12).let { it * it }) + 0.08 * sin(t * 40) })
        listOf(
            Case("1 in range, rising", main, 0.65f, forecastFrom(main.last(), 0.22f, 0.015f), mmol),
            Case("2 high, fast rise, forecast", high, 2.6f, forecastFrom(high.last(), 0.6f, 0.02f), mmol),
            Case("3 low, falling", low, -1.6f, forecastFrom(low.last(), -0.2f, -0.012f), mmol),
            Case("4 sensor gap of 40 min", gap, 0.65f, forecastFrom(gap.last(), 0.22f, 0.015f), mmol),
            Case("5 no new value for 26 min", stale, Float.NaN, emptyList(), mmol, stale = staleText),
            Case("6 mg/dL", mg, 0.65f, forecastFrom(mg.last(), 4f, 0.27f), mgdl),
            Case("7 lock screen over a light wallpaper", main, 0.65f, forecastFrom(main.last(), 0.22f, 0.015f), mmol,
                palette = ModAodStyle.ON_LIGHT),
            Case("8 the pump: active insulin and reservoir", main, 0.65f, forecastFrom(main.last(), 0.22f, 0.015f), mmol,
                pump = "АИ 2,4 · Рез 85"),
            Case("9 the pump's last reading 40 min ago", main, 0.65f, forecastFrom(main.last(), 0.22f, 0.015f), mmol,
                pump = "АИ 2,4 · Рез 85 (16:40)"),
            Case("10 the pump needs the person", main, 0.65f, forecastFrom(main.last(), 0.22f, 0.015f), mmol,
                pump = "АИ 2,4 · Рез 85", alert = true),
            Case("11 a calibration is due", steady, 0.05f, forecastFrom(steady.last(), 0.02f, 0f), mmol,
                pump = "АИ 2,4 · Рез 85", drop = true),
            Case("12 both marks", steady, 0.05f, forecastFrom(steady.last(), 0.02f, 0f), mmol,
                pump = "АИ 2,4 · Рез 85 (16:40)", alert = true, drop = true),
            Case("13 the pump needs the person, no pump data", main, 0.65f, forecastFrom(main.last(), 0.22f, 0.015f), mmol,
                alert = true),
            Case("14 the same with no new value", stale, Float.NaN, emptyList(), mmol, stale = staleText, alert = true),
            Case("15 both marks over a light wallpaper", steady, 0.05f, forecastFrom(steady.last(), 0.02f, 0f), mmol,
                palette = ModAodStyle.ON_LIGHT, pump = "АИ 2,4 · Рез 85", alert = true, drop = true),
        )
    }

    private fun zoneColor(range: Range, palette: ModAodPalette): (Float) -> Int = { v ->
        GlucoseRangeColors.colorForValue(
            v, range.low, range.high, range.veryLow, range.veryHigh,
            GlucoseRangeColors.inRange(palette.darkTheme), palette.darkTheme, range.isMmol,
        )
    }

    private fun numberSize() = 22f * 2f * dm.density * textScale

    private fun valueText(case: Case) = String.format(ru, if (case.range.isMmol) "%.1f" else "%.0f", case.readings.last().value)

    private fun pumpPart(case: Case) = ModAodBlock.pumpPart(case.pump, case.alert, ctx.getString(R.string.mod_aod_pump))

    private fun block(case: Case, minute: Long? = null): Bitmap {
        val last = case.readings.last()
        val sub = if (case.stale == null) {
            val before = case.readings.last { it.timeMs <= last.timeMs - 5 * min }
            // upstream's text for a change, as their DisplayDeltaSource gives it to the block
            val delta = tk.glucodata.GlucoseDelta.format(last.value - before.value, case.range.isMmol)
            ModAodBlock.subLine(delta, ModAodBlock.readingTime(last.timeMs, zone, "HH:mm", ru), pumpPart(case))
        } else pumpPart(case)
        val value = ModAodPainter.Value(valueText(case).takeIf { case.stale == null }, case.rate, sub, case.stale, case.alert, case.drop)
        val plot = ModAodPlot.plot(case.readings, now, case.range.low, case.range.high, case.range.isMmol, case.forecast)
        return ModAodPainter(dm.density, dm.scaledDensity).blockBitmap(
            dm.widthPixels, numberSize(), (200 * dm.density * chartScale).toInt(), value, plot, case.range.isMmol,
            case.palette, zoneColor(case.range, case.palette), zone, true, ru, minute,
        )
    }

    /** The first and the last row with anything drawn. */
    private fun litRows(bmp: Bitmap): Pair<Int, Int> {
        var first = -1
        var last = -1
        val row = IntArray(bmp.width)
        for (y in 0 until bmp.height) {
            bmp.getPixels(row, 0, bmp.width, 0, y, bmp.width, 1)
            if (row.any { Color.alpha(it) != 0 }) {
                if (first < 0) first = y
                last = y
            }
        }
        return first to last
    }

    private val minuteNow get() = now / min
    private fun drift(minute: Long) = ModAodDrift.at(minute, dm.density, 2f * ModAodStyle.RANGE_DASH_DP * dm.density)

    @Test
    fun theDriftMovesTheWholeBlockDownInsideItsRoomAndCutsNothing() {
        val case = cases.first()
        val plain = block(case)
        val (top0, bottom0) = litRows(plain)
        val room = ModAodDrift.span(ModAodDrift.DRIFT_DP, dm.density)
        val atTop = Math.floorDiv(minuteNow, 2L * room) * 2L * room
        for ((minute, y) in listOf(atTop to 0, atTop + room to room)) {
            assertEquals(y, drift(minute).y)
            val bmp = block(case, minute)
            assertEquals("the same height at every minute", plain.height + room, bmp.height)
            val (top, bottom) = litRows(bmp)
            assertEquals("top at drift $y", top0 + y, top)
            // a block cut at the bottom would end on the bitmap's last row, short of bottom0 + y
            assertEquals("bottom at drift $y", bottom0 + y, bottom)
        }
    }

    @Test
    fun atEveryEndOfTheDriftEveryCaseKeepsItsMarginsAndStaysBelowSamsungsClock() {
        val room = ModAodDrift.span(ModAodDrift.DRIFT_DP, dm.density)
        val number = ModAodDrift.span(ModAodDrift.NUMBER_DRIFT_DP, dm.density)
        val minutes = (minuteNow until minuteNow + 4L * room * number).map { it to drift(it) }
        val ends = listOf<(ModAodDrift.Offsets) -> Boolean>(
            { it.y == 0 }, { it.y == room }, { it.numberX == -number / 2 }, { it.numberX == number - number / 2 },
        ).map { end -> minutes.first { end(it.second) }.first }
        val margin = (ModAodStyle.SIDE_DP * dm.density / 2f).toInt()
        val row = IntArray(dm.widthPixels)
        for (case in cases) for (minute in ends) {
            val bmp = block(case, minute)
            assertTrue("${case.name} at $minute: reaches Samsung's clock", overlayTop(bmp) > dm.heightPixels / 3)
            if (case.palette == ModAodStyle.ON_BLACK) assertTrue("${case.name}: more than 15 % lit", meanBrightness(bmp) < 0.15)
            for (y in 0 until bmp.height) {
                bmp.getPixels(row, 0, bmp.width, 0, y, bmp.width, 1)
                for (x in row.indices) {
                    if (Color.alpha(row[x]) == 0) continue
                    assertTrue("${case.name} at $minute: lit pixel in the side margin at $x,$y", x >= margin && x < bmp.width - margin)
                }
            }
        }
    }

    @Test
    fun theTargetLinesDashesRunAlongThemOnePixelAMinute() {
        val w = dm.widthPixels
        val h = (200 * dm.density * chartScale).toInt()
        val plot = ModAodPlot.plot(emptyList(), now, mmol.low, mmol.high, true, emptyList())
        fun chart(phase: Float): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            ModAodPainter(dm.density, dm.scaledDensity).drawChart(
                Canvas(it), RectF(0f, 0f, w.toFloat(), h.toFloat()), plot, true, ModAodStyle.ON_BLACK,
                zoneColor(mmol, ModAodStyle.ON_BLACK), zone, true, ru, ModAodDrift.Offsets(0, 0, 0, 0, phase),
            )
        }
        val a = chart(0f)
        val b = chart(1f)
        // between the values at the left end and the chart's right end
        val from = (60 * dm.density).toInt()
        val to = w - (24 * dm.density).toInt()
        val ra = IntArray(w)
        var lineY = -1
        var most = -1
        for (y in 0 until h) {
            a.getPixels(ra, 0, w, 0, y, w, 1)
            val lit = (from until to).count { Color.alpha(ra[it]) > 128 }
            if (lit > most) { most = lit; lineY = y }
        }
        assertTrue("no dashed line found ($most lit)", most > (to - from) / 4)
        a.getPixels(ra, 0, w, 0, lineY, w, 1)
        val rb = IntArray(w).also { b.getPixels(it, 0, w, 0, lineY, w, 1) }
        // the dashes a pixel on: the new row at x is the old row at x + 1 (thin hour lines cross it in place)
        val shifted = (from until to).count { abs(Color.alpha(rb[it]) - Color.alpha(ra[it + 1])) <= 16 }
        val changed = (from until to).count { abs(Color.alpha(rb[it]) - Color.alpha(ra[it])) > 16 }
        assertTrue("shifted by one pixel: $shifted of ${to - from}", shifted >= (to - from) * 0.95)
        assertTrue("the dashes did not move", changed > (to - from) / 20)
    }

    /** The overlay's top on the screen: upstream's "Bottom" - gravity BOTTOM, 100 px above the bottom edge. */
    private fun overlayTop(overlay: Bitmap): Int = dm.heightPixels - 100 - overlay.height

    /** Samsung's own always-on clock, roughly where a test phone has it (26.11): the upper third. */
    private fun drawSamsungClock(canvas: Canvas, w: Int, h: Int, density: Float, color: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) }
        p.textSize = 84f * density
        val clock = "13:07"
        canvas.drawText(clock, (w - p.measureText(clock)) / 2f, h * 0.20f, p)
        p.textSize = 16f * density
        val date = DateTimeFormatter.ofPattern("EEE, d MMMM", ru).format(Instant.ofEpochMilli(now).atZone(zone))
        canvas.drawText(date, (w - p.measureText(date)) / 2f, h * 0.20f + 32f * density, p)
        p.textSize = 11f * density
        val note = "Samsung AOD clock (approx.)"
        canvas.drawText(note, (w - p.measureText(note)) / 2f, h * 0.20f + 56f * density, p)
        val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; this.color = color; strokeWidth = density
            pathEffect = DashPathEffect(floatArrayOf(6f * density, 6f * density), 0f)
        }
        canvas.drawRoundRect(RectF(24f * density, h * 0.20f - 90f * density, w - 24f * density, h * 0.20f + 66f * density), 16f * density, 16f * density, frame)
    }

    private fun screen(overlay: Bitmap, lightWallpaper: Boolean): Bitmap {
        val bmp = Bitmap.createBitmap(dm.widthPixels, dm.heightPixels, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        if (lightWallpaper) {
            canvas.drawRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), Paint().apply {
                shader = LinearGradient(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), 0xFFE8E2D0.toInt(), 0xFFB9CFD6.toInt(), Shader.TileMode.CLAMP)
            })
        } else {
            canvas.drawColor(Color.BLACK)
        }
        drawSamsungClock(canvas, dm.widthPixels, dm.heightPixels, dm.density, if (lightWallpaper) 0xFF505050.toInt() else 0xFF707070.toInt())
        canvas.drawBitmap(overlay, 0f, overlayTop(overlay).toFloat(), null)
        return bmp
    }

    /** Mean brightness of the overlay alone on black over the whole screen, 0..1 (Google's watch-face rule WO-P7: at most 15 %). */
    private fun meanBrightness(overlay: Bitmap): Double {
        var sum = 0.0
        val row = IntArray(overlay.width)
        for (y in 0 until overlay.height) {
            overlay.getPixels(row, 0, overlay.width, 0, y, overlay.width, 1)
            for (c in row) {
                sum += Color.alpha(c) / 255.0 * (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0
            }
        }
        return sum / (dm.widthPixels.toDouble() * dm.heightPixels)
    }

    @Test
    fun everyCaseStaysBelowSamsungsClockOnTheScreenAndDim() {
        for (case in cases) {
            val overlay = block(case)
            assertEquals(case.name, dm.widthPixels, overlay.width)
            assertTrue("${case.name}: reaches Samsung's clock (top at ${overlayTop(overlay)} px)", overlayTop(overlay) > dm.heightPixels / 3)
            if (case.palette == ModAodStyle.ON_BLACK) assertTrue("${case.name}: more than 15 % lit", meanBrightness(overlay) < 0.15)
        }
    }

    @Test
    fun theNumberAndTheArrowAreNeverColouredAndTheDigitsAreCentred() {
        for (case in cases.filter { it.stale == null && it.palette == ModAodStyle.ON_BLACK }) {
            val bmp = block(case)
            // the number's row: from the top to just under the digits
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = numberSize(); typeface = ModAodPainter.NUMBER_FACE }
            val digits = android.graphics.Rect().also { paint.getTextBounds("0", 0, 1, it) }
            val rowBottom = (ModAodPainter.BLOCK_TOP_DP * dm.density + digits.height()).toInt()
            var leftmost = Int.MAX_VALUE
            val row = IntArray(bmp.width)
            for (y in 0 until rowBottom) {
                bmp.getPixels(row, 0, bmp.width, 0, y, bmp.width, 1)
                for (x in row.indices) {
                    val c = row[x]
                    if (Color.alpha(c) < 200) continue
                    assertTrue("${case.name}: coloured pixel ${Integer.toHexString(c)} at $x,$y",
                        abs(Color.red(c) - Color.green(c)) <= 3 && abs(Color.green(c) - Color.blue(c)) <= 3)
                    if (x < leftmost) leftmost = x
                }
            }
            val text = valueText(case)
            // the drop hangs left of the digits by the arrow's gap and leaves them where they were
            val drop = if (case.drop) numberSize() * (ModAodPainter.ARROW_GAP_SHARE + ModAodPainter.DROP_SHARE * ModAodPainter.DROP_WIDTH) else 0f
            val expectedLeft = dm.widthPixels / 2f - paint.measureText(text) / 2f - drop
            assertTrue("${case.name}: digits not centred (left $leftmost, expected about $expectedLeft)",
                abs(leftmost - expectedLeft) < 8 * dm.density)
        }
    }

    @Test
    fun theSmallLineShrinksIntoTheBlockAtALargeTextSize() {
        // the AOD text size at 300 % (their slider goes from 50 to 600 %) and the longest small line
        val numberSize = 22f * 2f * dm.density * 3f
        val sub = "+0,9 · 17:01 · АИ 12,5 (16:40) · Рез 300 (16:20)"
        val wide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = numberSize * ModAodPainter.SUB_SHARE
            typeface = ModAodPainter.SUB_FACE
        }
        assertTrue("the line must not fit unshrunk for this test", wide.measureText(sub) > dm.widthPixels)
        val readings = listOf(ModAodPoint(now - 5 * min, 6f), ModAodPoint(now - min, 6.9f))
        val plot = ModAodPlot.plot(readings, now, mmol.low, mmol.high, true, emptyList())
        val bmp = ModAodPainter(dm.density, dm.scaledDensity).blockBitmap(
            dm.widthPixels, numberSize, 0, ModAodPainter.Value("6,9", 0f, sub), plot, true, ModAodStyle.ON_BLACK,
            zoneColor(mmol, ModAodStyle.ON_BLACK), zone, true, ru,
        )
        val margin = (ModAodStyle.SIDE_DP * dm.density / 2f).toInt()
        val digits = android.graphics.Rect().also {
            Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = numberSize; typeface = ModAodPainter.NUMBER_FACE }.getTextBounds("0", 0, 1, it)
        }
        val subTop = (ModAodPainter.BLOCK_TOP_DP * dm.density + digits.height()).toInt()
        var left = Int.MAX_VALUE
        var right = Int.MIN_VALUE
        val row = IntArray(bmp.width)
        for (y in 0 until bmp.height) {
            bmp.getPixels(row, 0, bmp.width, 0, y, bmp.width, 1)
            for (x in row.indices) {
                if (Color.alpha(row[x]) == 0) continue
                assertTrue("lit pixel in the side margin at $x,$y", x >= margin && x < bmp.width - margin)
                if (y > subTop) {
                    left = minOf(left, x)
                    right = maxOf(right, x)
                }
            }
        }
        // the whole line is drawn, shrunk to about the block's width (not cut, not tiny)
        assertTrue("small line spans $left..$right of ${bmp.width}", right - left > bmp.width * 0.6)
    }

    /** The smallest box round the pixels of rows [rows] that [lit] accepts; null - none. */
    private fun box(bmp: Bitmap, rows: IntRange, lit: (Int) -> Boolean): android.graphics.Rect? {
        var found: android.graphics.Rect? = null
        val row = IntArray(bmp.width)
        for (y in rows.first.coerceAtLeast(0)..rows.last.coerceAtMost(bmp.height - 1)) {
            bmp.getPixels(row, 0, bmp.width, 0, y, bmp.width, 1)
            for (x in row.indices) if (lit(row[x])) {
                found = (found ?: android.graphics.Rect(x, y, x + 1, y + 1)).also { it.union(x, y, x + 1, y + 1) }
            }
        }
        return found
    }

    @Test
    fun theMarksAtEveryTextSizeCutNothingAndLeaveTheNumberWhereItWas() {
        val plot = ModAodPlot.plot(emptyList(), now, mmol.low, mmol.high, true, emptyList())
        val margin = (ModAodStyle.SIDE_DP * dm.density).toInt()
        val any = { c: Int -> Color.alpha(c) > 128 }
        val red = { c: Int -> Color.alpha(c) > 200 && Color.red(c) > 200 && Color.green(c) < 120 && Color.blue(c) < 120 }
        // their slider goes from 50 to 600 %
        for (scale in listOf(0.5f, 1f, 1.5f, 2f, 3f, 6f)) for (rate in listOf(0f, Float.NaN)) {
            val size = 22f * 2f * dm.density * scale
            fun draw(alert: Boolean, drop: Boolean) = ModAodPainter(dm.density, dm.scaledDensity).blockBitmap(
                dm.widthPixels, size, 0,
                ModAodPainter.Value("8,4", rate, "+0,9 · 17:01 · АИ 2,4 · Рез 85", null, alert, drop),
                plot, true, ModAodStyle.ON_BLACK, zoneColor(mmol, ModAodStyle.ON_BLACK), zone, true, ru,
            )
            val name = "text $scale, rate $rate"
            val digits = android.graphics.Rect().also {
                Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; typeface = ModAodPainter.NUMBER_FACE }.getTextBounds("0", 0, 1, it)
            }
            val top = (ModAodPainter.BLOCK_TOP_DP * dm.density).toInt()
            val number = 0 until top + digits.height()
            // the comma's tail and the drop's own rows end above this one
            val line = (top + digits.height() + size * ModAodPainter.SUB_GAP_SHARE * 0.6f).toInt() until 10_000
            val plain = draw(alert = false, drop = false)
            val marked = draw(alert = true, drop = true)
            assertEquals("$name: height", plain.height, marked.height)
            assertEquals("$name: red without the mark", null, box(plain, 0 until plain.height, red))
            val sign = box(marked, 0 until marked.height, red) ?: throw AssertionError("$name: no red mark")
            val text = box(marked, line, any)!!
            assertTrue("$name: the mark ends the line ($sign in $text)", text.right - sign.right in 0..2) // its soft edge
            assertTrue("$name: the line in the margins ($text)", text.left >= margin - 2 && text.right <= marked.width - margin + 2)
            assertTrue("$name: the mark cut at the bottom ($sign of ${marked.height})", sign.bottom < marked.height)
            assertTrue("$name: the mark is round ($sign)", abs(sign.width() - sign.height()) <= 2)
            val was = box(plain, number, any)!!
            // the arrow included: 600 % used to push the first digit off the screen
            assertTrue("$name: the number cut ($was)", was.left >= margin - 2 && was.right <= plain.width - margin + 2)
            val now = box(marked, number, any)!!
            assertEquals("$name: right end of the number and its arrow", was.right, now.right)
            assertTrue("$name: the number's row in the margins ($now)", now.left >= margin - 2)
            // beside the digits when there is room, else the drop is the line's first sign
            if (now.left == was.left) {
                val first = box(marked, line) { any(it) && !red(it) }!!
                assertTrue("$name: no drop at all", first.left < box(draw(alert = true, drop = false), line, any)!!.left || first.left <= margin + 1)
            } else {
                assertTrue("$name: the drop too near the digits", was.left - now.left > size * ModAodPainter.DROP_SHARE * ModAodPainter.DROP_WIDTH)
            }
            if (scale <= 1.5f) assertTrue("$name: the drop belongs beside the number", now.left < was.left)
        }
    }

    @Test
    fun theSignIsWholeBelowTheLineAtEveryMinutesDrift() {
        // no chart below it, no fresh glucose, the largest text, the block at every place of the drift against burn-in
        val plot = ModAodPlot.plot(emptyList(), now, mmol.low, mmol.high, true, emptyList())
        val red = { c: Int -> Color.alpha(c) > 200 && Color.red(c) > 200 && Color.green(c) < 120 && Color.blue(c) < 120 }
        for (scale in listOf(1f, 5f, 6f)) {
            val heights = HashSet<Int>()
            for (minute in 0L until 90L step 3) for (alert in listOf(true, false)) {
                val bmp = ModAodPainter(dm.density, dm.scaledDensity).blockBitmap(
                    dm.widthPixels, 22f * 2f * dm.density * scale, 0, ModAodPainter.Value(null, Float.NaN, "Помпа", null, alert, false),
                    plot, true, ModAodStyle.ON_BLACK, zoneColor(mmol, ModAodStyle.ON_BLACK), zone, true, ru, minute = minute,
                )
                heights += bmp.height
                if (!alert) continue
                val sign = box(bmp, 0 until bmp.height, red) ?: throw AssertionError("text $scale, minute $minute: no mark")
                assertTrue("text $scale, minute $minute: cut at the bottom ($sign of ${bmp.height})", sign.bottom < bmp.height)
                assertTrue("text $scale, minute $minute: not round ($sign)", abs(sign.width() - sign.height()) <= 2)
            }
            assertEquals("text $scale: one height at every minute, with the mark and without", 1, heights.size)
        }
    }

    @Test
    fun pictures() {
        val dir = System.getenv("MOD_AOD_PREVIEW_DIR")?.takeIf { it.isNotBlank() }?.let { File(it) } ?: return
        dir.mkdirs()
        val report = StringBuilder()
        val blocks = cases.map { it to block(it) }
        for ((case, bmp) in blocks) {
            report.append(String.format(Locale.US, "%s: block %dx%d px, top %d px of %d, lit %.2f %%%n",
                case.name, bmp.width, bmp.height, overlayTop(bmp), dm.heightPixels, meanBrightness(bmp) * 100))
        }
        // the main case on the whole screen, as the owner will see it
        val (mainCase, mainBlock) = blocks.first()
        File(dir, "aod-B.png").outputStream().use { screen(mainBlock, mainCase.palette == ModAodStyle.ON_LIGHT).compress(Bitmap.CompressFormat.PNG, 100, it) }
        // every case on its screen, half size, two columns, a title over each
        val scale = 0.5f
        val gap = (20 * dm.density).toInt()
        val title = (30 * dm.density).toInt()
        val sw = (dm.widthPixels * scale).toInt()
        val shown = (dm.heightPixels * 0.62f * scale).toInt() // the lower part of the screen, where the block is
        val cols = 2
        val rows = (blocks.size + cols - 1) / cols
        val sheet = Bitmap.createBitmap(gap + cols * (sw + gap), rows * (title + shown + gap) + gap, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(0xFF202124.toInt())
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 14f * dm.density }
        blocks.forEachIndexed { i, (case, bmp) ->
            val full = screen(bmp, case.palette == ModAodStyle.ON_LIGHT)
            val left = gap + (i % cols) * (sw + gap)
            val top = gap + (i / cols) * (title + shown + gap)
            canvas.drawText(case.name, left.toFloat(), top + title - 10f * dm.density, label)
            val src = android.graphics.Rect(0, (dm.heightPixels * 0.38f).toInt(), dm.widthPixels, dm.heightPixels)
            canvas.drawBitmap(full, src, RectF(left.toFloat(), (top + title).toFloat(), (left + sw).toFloat(), (top + title + shown).toFloat()), null)
        }
        File(dir, "aod-states.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        File(dir, "aod-report.txt").writeText(report.toString())
    }
}
