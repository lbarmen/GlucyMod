package mod.watch.alarm

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.Vibrator
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowVibrator
import tk.glucodata.alerts.AlertType
import tk.glucodata.mod.watch.alarm.AlarmBuzz
import tk.glucodata.mod.watch.alarm.AlarmPattern

/**
 * JugglucoNGmod, alarms together (build 43): the vibration of the phone's alarm on the watch - the patterns
 * ([AlarmPattern], upstream's own) and their repetition until stopped ([AlarmBuzz]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AlarmBuzzTest {

    private lateinit var context: Context
    private val buzz = AlarmBuzz()
    private var cycles = 0
    private var over = 0
    private var allowed = true

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ShadowVibrator.reset()
        vibrator().setHasVibrator(true)
    }

    @After
    fun tearDown() = buzz.stop()

    private fun vibrator(): ShadowVibrator = shadowOf(context.getSystemService(Vibrator::class.java))

    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    private fun start(forSeconds: Long, kind: Int = 0) = buzz.start(
        context, kind, SystemClock.elapsedRealtime() + forSeconds * 1000L,
        allowed = { allowed }, onCycle = { cycles++ }, onOver = { over++ },
    )

    // ------------------------------------------------------------------ the pattern

    @Test
    fun aPatternIsAsLongAsAskedAndTakesTurns() {
        for (type in AlertType.entries) for (forMs in listOf(1L, 150L, 999L, 4_321L, AlarmPattern.CYCLE_MS, 60_000L)) {
            val p = AlarmPattern.build(type.id, forMs)
            val what = "${type.name} $forMs"
            assertEquals(what, forMs, p.timings.sum())
            assertEquals(what, p.timings.size, p.amplitudes.size)
            assertTrue(what, p.timings.all { it > 0L })
            assertTrue(what, p.amplitudes.all { it == 0 || it == 255 })
            // a pulse first, then a pause and a pulse in turn
            p.amplitudes.forEachIndexed { i, a -> assertEquals("$what step $i", if (i % 2 == 0) 255 else 0, a) }
        }
    }

    @Test
    fun aPatternRepeatsItsRoundsAtFullStrength() {
        val p = AlarmPattern.build(AlertType.SENSOR_EXPIRY.id, 3_400L)
        assertArrayEquals(longArrayOf(500, 200, 500, 500, 500, 200, 500, 500), p.timings)
        assertArrayEquals(intArrayOf(255, 0, 255, 0, 255, 0, 255, 0), p.amplitudes)
    }

    @Test
    fun thePatternsAreUpstreams() {
        val notify = listOf(File("src/main/java/tk/glucodata/Notify.java"), File("Common/src/main/java/tk/glucodata/Notify.java"))
            .first { it.isFile }.readText()
        val body = notify.substringAfter("private void vibratealarm(int kind, String hapticProfileName, int durationSeconds, int soundDelayLeadInSeconds) {")
            .substringBefore("void stopvibratealarm()")
        fun numbers(list: String) = list.split(",").map { it.trim().toLong() }.toLongArray()
        val perKind = HashMap<Int, LongArray>()
        for (m in Regex("""if \((kind == \d+(?: \|\| kind == \d+)*)\) \{[^\n]*\n\s*timings = new long\[] \{([^}]*)}""").findAll(body)) {
            for (kind in Regex("""\d+""").findAll(m.groupValues[1])) perKind[kind.value.toInt()] = numbers(m.groupValues[2])
        }
        val rest = numbers(Regex("""\} else \{[^\n]*\n\s*timings = new long\[] \{([^}]*)}""").find(body)!!.groupValues[1])
        assertEquals("their kinds with a pattern of their own", setOf(0, 1, 4, 5, 6, 7, 8), perKind.keys)
        for (type in AlertType.entries) {
            assertArrayEquals(type.name, perKind[type.id] ?: rest, AlarmPattern.base(type.id))
        }
    }

    // ------------------------------------------------------------------ the vibration

    @Test
    fun itVibratesUntilItsTimeIsUp() {
        start(forSeconds = 125)
        assertTrue(buzz.on)
        assertTrue(vibrator().isVibrating)
        assertEquals("one finite pattern at a time", AlarmPattern.CYCLE_MS, vibrator().pattern.sum())
        assertEquals(-1, vibrator().repeat)
        assertEquals(VibrationAttributes.USAGE_ALARM,
            (vibrator().vibrationAttributesFromLastVibration as VibrationAttributes).usage)
        for (second in 1..124) {
            pass(1)
            assertTrue("second $second", vibrator().isVibrating)
        }
        // the last pattern is cut at the end
        assertEquals(5_000L, vibrator().pattern.sum())
        assertEquals(13, cycles)
        assertEquals(0, over)
        pass(1)
        assertFalse(vibrator().isVibrating)
        assertFalse(buzz.on)
        assertEquals(1, over)
        pass(60)
        assertEquals(13, cycles)
        assertEquals(1, over)
    }

    @Test
    fun stoppedItIsSilentAtOnce() {
        start(forSeconds = 60)
        pass(3)
        buzz.stop()
        assertFalse(vibrator().isVibrating)
        assertTrue(vibrator().isCancelled)
        assertFalse(buzz.on)
        pass(60)
        assertFalse(vibrator().isVibrating)
        assertEquals(1, cycles)
        assertEquals(0, over)
        // and starts again
        start(forSeconds = 60)
        assertTrue(vibrator().isVibrating)
    }

    @Test
    fun aSecondStartMovesTheEndOnly() {
        start(forSeconds = 30)
        pass(25)
        start(forSeconds = 30)
        assertEquals(3, cycles)
        pass(29)
        assertTrue(vibrator().isVibrating)
        pass(2)
        assertFalse(vibrator().isVibrating)
        assertEquals(1, over)
    }

    @Test
    fun notAllowedItIsSilentUntilItIsAllowedAgain() {
        allowed = false
        start(forSeconds = 60)
        assertTrue(buzz.on)
        assertFalse(vibrator().isVibrating)
        pass(15)
        assertFalse(vibrator().isVibrating)
        allowed = true
        pass(5)
        assertTrue(vibrator().isVibrating)
        allowed = false
        pass(10)
        assertFalse(vibrator().isVibrating)
        assertTrue(buzz.on)
    }

    @Test
    fun aFailureOfTheCallersNeverSilencesIt() {
        buzz.start(
            context, 0, SystemClock.elapsedRealtime() + 30_000L,
            allowed = { throw IllegalStateException("made-up") }, onCycle = { throw IllegalStateException("made-up") },
            onOver = { throw IllegalStateException("made-up") },
        )
        assertTrue(vibrator().isVibrating)
        pass(29)
        assertTrue(vibrator().isVibrating)
        pass(2)
        assertFalse(buzz.on)
    }

    @Test
    fun stoppedFromItsOwnStepItDoesNotVibrate() {
        buzz.start(
            context, 0, SystemClock.elapsedRealtime() + 30_000L,
            allowed = { true }, onCycle = { if (++cycles == 2) buzz.stop() }, onOver = { over++ },
        )
        assertTrue(vibrator().isVibrating)
        pass(10)
        assertFalse(vibrator().isVibrating)
        assertFalse(buzz.on)
        pass(60)
        assertEquals(2, cycles)
        assertEquals(0, over)
    }

    @Test
    fun aWatchWithoutAVibratorIsNoFailure() {
        vibrator().setHasVibrator(false)
        start(forSeconds = 20)
        assertTrue(buzz.on)
        assertFalse(vibrator().isVibrating)
        pass(21)
        assertEquals(1, over)
    }
}
