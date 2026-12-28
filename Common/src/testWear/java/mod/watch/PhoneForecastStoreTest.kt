package mod.watch

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tk.glucodata.mod.watch.HealthTick
import tk.glucodata.mod.watch.ModWatchMessages
import tk.glucodata.mod.watch.ModWatchMessages.Forecast
import tk.glucodata.mod.watch.ModWatchMessages.ForecastPoint
import tk.glucodata.mod.watch.ModWatchMessages.PumpIob
import tk.glucodata.mod.watch.ModWatchMessages.Tick
import tk.glucodata.mod.watch.ModWearListener
import tk.glucodata.mod.watch.PhoneBatteryStore
import tk.glucodata.mod.watch.PhoneForecastRule
import tk.glucodata.mod.watch.PhoneForecastRule.Use
import tk.glucodata.mod.watch.PhoneForecastStore
import tk.glucodata.mod.watch.PumpIobStore

/**
 * JugglucoNGmod, build 32: the watch side of `/mod/forecast` - the phone's line only when it starts from the reading
 * the watch shows (time and value), nothing while the matching one is on its way, the watch's own line without the
 * phone's messages, no line when the phone has the forecast off; the message kept in memory with its active insulin,
 * without a write of the file, the hand-over or the hole check. Made-up values.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhoneForecastStoreTest {

    private val now = 1_800_000_000_000L
    private val minute = 60_000L
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PhoneBatteryStore.prefs(context).edit().clear().commit()
        PhoneForecastStore.clearForTests()
        PumpIobStore.clearLiveForTests()
        HealthTick.resetForTests()
    }

    private val reading = now - 20_000L

    private fun line(base: Long = reading, value: Float = 6.4f, isMmol: Boolean = true) =
        (0..24).map { ForecastPoint(base + it * 5 * minute, value + it * 0.05f) }.let {
            Forecast(ModWatchMessages.FORECAST_ON, base + 1_000L, isMmol, ModWatchMessages.LANE_AUTO, it, PumpIob(23, 0))
        }

    private fun received(f: Forecast, at: Long = now - 18_000L) = PhoneForecastStore.Received(f, at)

    /** The watch's newest reading: its lane value and the shown number. */
    private fun watch(at: Long = reading, lane: Float = 6.4f, shown: Float = lane) =
        listOf(ForecastPoint(at, lane), ForecastPoint(at, shown))

    @Test
    fun thePhonesLineWhenItStartsFromTheReadingShown() {
        val pick = PhoneForecastRule.pick(received(line()), now, true, watch())
        assertEquals(Use.PHONE, pick.use)
        assertEquals(25, pick.points.size)
        // the value within 0.05 mmol/L (or 1 mg/dL), the time within a few seconds
        assertEquals(Use.PHONE, PhoneForecastRule.pick(received(line(value = 6.45f)), now, true, watch()).use)
        assertEquals(Use.PHONE, PhoneForecastRule.pick(received(line(base = reading + 3_000L)), now, true, watch()).use)
        val mgdl = line(value = 115f, isMmol = false)
        assertEquals(Use.PHONE, PhoneForecastRule.pick(received(mgdl), now, false, watch(lane = 116f)).use)
        // the shown number matches though the lane value does not (a recorded value): still the same reading
        assertEquals(Use.PHONE, PhoneForecastRule.pick(received(line()), now, true, watch(lane = 7.1f, shown = 6.4f)).use)
    }

    @Test
    fun anotherLaneOfTheSameReadingIsNeverDrawnTheWatchComputesItsOwn() {
        // calibrated, raw and auto share the time: the value tells them apart
        assertEquals(Use.OWN, PhoneForecastRule.pick(received(line(value = 6.6f)), now, true, watch()).use)
        assertEquals(Use.OWN, PhoneForecastRule.pick(received(line(value = 115f, isMmol = false)), now, false, watch(lane = 117f)).use)
        // other units than the face's
        assertEquals(Use.OWN, PhoneForecastRule.pick(received(line()), now, false, watch()).use)
    }

    @Test
    fun theLaneMustBeTheFacesWhateverTheValue() {
        // critic 32, M2: a raw line on an auto face, an auto line on a raw face - never, even when the values meet
        val raw = line().copy(lane = ModWatchMessages.LANE_RAW)
        assertEquals(Use.OWN, PhoneForecastRule.pick(received(raw), now, true, watch(), watchRaw = false).use)
        assertEquals(Use.PHONE, PhoneForecastRule.pick(received(raw), now, true, watch(), watchRaw = true).use)
        assertEquals(Use.OWN, PhoneForecastRule.pick(received(line()), now, true, watch(), watchRaw = true).use)
        // a calibrated line: the value decides
        val cal = line().copy(lane = ModWatchMessages.LANE_CALIBRATED)
        assertEquals(Use.PHONE, PhoneForecastRule.pick(received(cal), now, true, watch(), watchRaw = true).use)
        assertEquals(Use.OWN, PhoneForecastRule.pick(received(cal), now, true, watch(lane = 7f)).use)
    }

    @Test
    fun theDimFrameNeverWaitsItDrawsItsOwnLine() {
        // critic 32, M1: the dim face reads once a minute - a wait there could last minute after minute
        val previous = line(base = reading - minute)
        assertEquals(Use.OWN, PhoneForecastRule.pick(received(previous), now, true, watch(), mayWait = false).use)
        // the matching line is still the phone's
        assertEquals(Use.PHONE, PhoneForecastRule.pick(received(line()), now, true, watch(), mayWait = false).use)
        val code = listOf(File("src/wear/java/tk/glucodata/mod/watch/face/ModFaceRenderer.kt"),
            File("Common/src/wear/java/tk/glucodata/mod/watch/face/ModFaceRenderer.kt")).first { it.isFile }.readText()
        assertTrue(code.contains("ModFaceSource.snapshot(context, now, hours, mayWait = !inFrame)"))
    }

    @Test
    fun theWatchsReadingForTheRuleIsItsNewestWithEveryValue() {
        val lane = listOf(
            tk.glucodata.GlucosePoint(reading - minute, 6.2f, 6.0f),
            tk.glucodata.GlucosePoint(reading, 6.4f, 6.1f),
            tk.glucodata.GlucosePoint(reading - 2 * minute, 6.0f, 5.9f),
        )
        val shown = tk.glucodata.mod.watch.face.FaceReading(reading, 6.5f, "6,5", Float.NaN, 0, deltaValue = 6.4f)
        assertEquals(
            listOf(ForecastPoint(reading, 6.4f), ForecastPoint(reading, 6.5f), ForecastPoint(reading, 6.4f)),
            tk.glucodata.mod.watch.face.ModFaceSource.newestReading(lane, shown),
        )
        assertEquals(listOf(ForecastPoint(reading, 6.4f)), tk.glucodata.mod.watch.face.ModFaceSource.newestReading(lane, null))
        assertTrue(tk.glucodata.mod.watch.face.ModFaceSource.newestReading(emptyList(), null).isEmpty())
    }

    @Test
    fun noOldLineWhileTheMatchingOneIsOnItsWay() {
        // the watch has a new reading, the phone's line is of the one before: nothing (it comes in a second)
        val previous = line(base = reading - minute)
        assertEquals(Use.WAIT, PhoneForecastRule.pick(received(previous), now, true, watch()).use)
        assertTrue(PhoneForecastRule.pick(received(previous), now, true, watch()).points.isEmpty())
        // the phone's line is of a reading the watch does not have yet: nothing either
        assertEquals(Use.WAIT, PhoneForecastRule.pick(received(line(base = reading + minute)), now, true, watch()).use)
        // two readings behind - the phone is not sending for this one: the watch's own line
        assertEquals(Use.OWN, PhoneForecastRule.pick(received(line(base = reading - 2 * minute)), now, true, watch()).use)
    }

    @Test
    fun withoutThePhonesMessagesTheWatchsOwnLineAsBefore() {
        assertEquals(Use.OWN, PhoneForecastRule.pick(null, now, true, watch()).use)
        // the last message more than 3 minutes old (an older phone app, the chart's forecast off, the link down)
        assertEquals(Use.OWN, PhoneForecastRule.pick(received(line(), at = now - 3 * minute - 1), now, true, watch()).use)
        // received "in the future" (the watch's clock set back)
        assertEquals(Use.OWN, PhoneForecastRule.pick(received(line(), at = now + minute), now, true, watch()).use)
        // no reading on the watch
        assertEquals(Use.OWN, PhoneForecastRule.pick(received(line()), now, true, emptyList()).use)
    }

    @Test
    fun forecastOffOnThePhoneNoLine() {
        val off = Forecast(ModWatchMessages.FORECAST_OFF, now, true, ModWatchMessages.LANE_AUTO, emptyList(), null)
        val pick = PhoneForecastRule.pick(received(off), now, true, watch())
        assertEquals(Use.OFF, pick.use)
        assertTrue(pick.points.isEmpty())
    }

    @Test
    fun theMessageIsKeptInMemoryWithItsActiveInsulinAndWritesNothing() {
        val f = line()
        val before = PhoneForecastStore.revision.value
        assertTrue(ModWearListener.handle(context, ModWatchMessages.PATH_FORECAST, ModWatchMessages.encodeForecast(f), now))
        assertEquals(PhoneForecastStore.Received(f, now), PhoneForecastStore.latest())
        assertEquals(before + 1, PhoneForecastStore.revision.value)
        // the active insulin rides along: the face has it with every reading
        assertEquals(PumpIobStore.PumpIob(23, now), PumpIobStore.read(context))
        // nothing written to our preferences file (build 31: one write a tick)
        assertTrue(PhoneBatteryStore.prefs(context).all.isEmpty())
        // a broken one is dropped
        assertFalse(ModWearListener.handle(context, ModWatchMessages.PATH_FORECAST, byteArrayOf(1, 2, 3), now))
    }

    @Test
    fun noneInTheForecastMeansNoneAndTheNewerOfTickAndForecastWins() {
        // a tick with a number, then a forecast without one (the phone has none now)
        val tick = ModWatchMessages.encodeTick(Tick(64, false, now - minute, ModWatchMessages.REASON_CYCLE, PumpIob(30, 0)))
        ModWearListener.handle(context, ModWatchMessages.PATH_TICK, tick, now - minute)
        assertEquals(30, PumpIobStore.read(context)!!.tenths)
        ModWearListener.handle(context, ModWatchMessages.PATH_FORECAST, ModWatchMessages.encodeForecast(line().copy(iob = null)), now)
        assertNull(PumpIobStore.read(context))
        // a later tick wins again
        val later = ModWatchMessages.encodeTick(Tick(64, false, now + minute, ModWatchMessages.REASON_CYCLE, PumpIob(28, 0)))
        ModWearListener.handle(context, ModWatchMessages.PATH_TICK, later, now + minute)
        assertEquals(28, PumpIobStore.read(context)!!.tenths)
    }

    @Test
    fun anOlderForecastArrivingLaterIsDropped() {
        val newer = line()
        val older = line(base = reading - minute)
        ModWearListener.handle(context, ModWatchMessages.PATH_FORECAST, ModWatchMessages.encodeForecast(newer), now)
        assertTrue(ModWearListener.handle(context, ModWatchMessages.PATH_FORECAST, ModWatchMessages.encodeForecast(older), now + 1_000L))
        assertEquals(newer, PhoneForecastStore.latest()!!.forecast)
    }

    @Test
    fun theForecastStartsNeitherTheHandOverNorTheHoleCheck() {
        val code = listOf(File("src/wear/java/tk/glucodata/mod/watch/ModWearListener.kt"),
            File("Common/src/wear/java/tk/glucodata/mod/watch/ModWearListener.kt")).first { it.isFile }.readText()
        val branch = code.substringAfter("ModWatchMessages.PATH_FORECAST ->").substringBefore("ModWatchMessages.PATH_ALERT_EXTRAS ->")
        for (name in listOf("HealthTick", "HistoryGapFill", "NoOngoingActivity", "NoComplicationRefresh", ".edit()", "PumpIobStore.put(")) {
            assertFalse("the forecast branch calls $name", branch.substringAfter("{").let(::withoutComments).contains(name))
        }
        // build 32 (critic of build 31, item 5): the tick's write is guarded as a whole
        assertTrue(code.contains("try {\n                        val edit = PhoneBatteryStore.prefs(context).edit()"))
    }

    @Test
    fun theFaceUsesTheRuleAndIsWokenByTheForecast() {
        fun read(path: String) = listOf(File("src/$path"), File("Common/src/$path")).first { it.isFile }.readText()
        val source = withoutComments(read("wear/java/tk/glucodata/mod/watch/face/ModFaceSource.kt"))
        assertTrue(source.contains("PhoneForecastRule.pick(PhoneForecastStore.latest()"))
        // our own line only when the rule says so
        assertEquals(1, Regex("WearPrediction\\.forecast\\(").findAll(source).count())
        assertTrue(source.contains("PhoneForecastRule.Use.OWN -> if (guard { WearPrediction.isEnabled() } == true)"))
        val renderer = withoutComments(read("wear/java/tk/glucodata/mod/watch/face/ModFaceRenderer.kt"))
        assertTrue(renderer.contains("PhoneForecastStore.revision.drop(1).collect { request() }"))
    }

    private fun withoutComments(code: String) =
        code.replace(Regex("""/\*[\s\S]*?\*/"""), "").replace(Regex("""//[^\n]*"""), "")
}
