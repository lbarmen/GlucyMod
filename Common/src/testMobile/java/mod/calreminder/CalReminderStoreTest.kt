package mod.calreminder

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import tk.glucodata.mod.calreminder.CalLevel
import tk.glucodata.mod.calreminder.CalReminderPolicy
import tk.glucodata.mod.calreminder.CalReminderSettings
import tk.glucodata.mod.calreminder.CalReminderStore
import tk.glucodata.mod.calreminder.CalSensorState

/** JugglucoNGmod, calibration reminder: our own file - settings round trip, the state kept with the sensor serial. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CalReminderStoreTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun settingsDefaultThenRoundTrip() {
        assertEquals(CalReminderSettings.DEFAULT, CalReminderStore.settings(context))
        val s = CalReminderSettings(enabled = false, checkDays = 1, startHour = 22, endHour = 7, lowMaxTenths = 55,
            okTenths = 10, levelValidDays = 10, stableMinutes = 20, secondPoint = false)
        CalReminderStore.saveSettings(context, s)
        assertEquals(s, CalReminderStore.settings(context))
    }

    @Test
    fun damagedValueFallsBack() {
        context.getSharedPreferences(CalReminderStore.FILE, Context.MODE_PRIVATE).edit().putInt("c.checkDays", 6).commit()
        assertEquals(3, CalReminderStore.settings(context).checkDays)
    }

    @Test
    fun stateIsKeptWithTheSerial() {
        val t = 100L * CalReminderPolicy.DAY_MS
        CalReminderStore.update(context, "AAA") {
            it.shown(tk.glucodata.mod.calreminder.CalKind.LEVEL, CalLevel.LOW, t, 9)
                .copy(snoozeUntilMs = t + 1, secondLevel = CalLevel.HIGH, secondUntilMs = t + 2)
        }
        // a restart reads it back
        val read = CalReminderStore.state(context, "AAA")
        assertEquals("AAA", read.sensor)
        assertEquals(t, read.lastShownMs)
        assertEquals(t, read.lowAskedMs)
        assertEquals(t + 1, read.snoozeUntilMs)
        assertEquals(9L, read.pendingIdMark)
        assertEquals(CalLevel.HIGH, read.secondLevel)
        // another sensor starts from zero
        assertEquals(CalSensorState(sensor = "BBB"), CalReminderStore.state(context, "BBB"))
        CalReminderStore.update(context, "BBB") { it.copy(lastShownMs = 5) }
        assertEquals(CalSensorState(sensor = "AAA"), CalReminderStore.state(context, "AAA"))
    }

    @Test
    fun howManyRepeatsIsKeptAndAnOlderFileReadsAsThree() {
        // a file of an older build: settings without the field
        context.getSharedPreferences(CalReminderStore.FILE, Context.MODE_PRIVATE).edit()
            .putBoolean("c.enabled", true).putInt("c.repeatMinutes", 30).commit()
        assertEquals(3, CalReminderStore.settings(context).maxRepeats)
        CalReminderStore.saveSettings(context, CalReminderStore.settings(context).copy(maxRepeats = 0))
        assertEquals(0, CalReminderStore.settings(context).maxRepeats)
        CalReminderStore.saveSettings(context, CalReminderStore.settings(context).copy(maxRepeats = 5))
        assertEquals(5, CalReminderStore.settings(context).maxRepeats)
        assertEquals(30, CalReminderStore.settings(context).repeatMinutes)
    }

    @Test
    fun anUnansweredReminderAndTheRepeatSettingOutliveARestart() {
        // 07.12: the repeat of a reminder nobody answered
        assertEquals(60, CalReminderStore.settings(context).repeatMinutes)
        CalReminderStore.saveSettings(context, CalReminderSettings(repeatMinutes = 120))
        assertEquals(120, CalReminderStore.settings(context).repeatMinutes)
        val t = 100L * CalReminderPolicy.DAY_MS
        val s = CalReminderStore.settings(context)
        CalReminderStore.update(context, "AAA") {
            tk.glucodata.mod.calreminder.CalReminderRepeat.unanswered(
                s, it.shown(tk.glucodata.mod.calreminder.CalKind.LEVEL, CalLevel.HIGH, t, 9),
            )
        }
        val read = CalReminderStore.state(context, "AAA")
        assertEquals(t, read.unansweredMs)
        assertEquals(0L, read.pendingSinceMs)
        assertEquals(9L, read.pendingIdMark)
        assertEquals(tk.glucodata.mod.calreminder.CalKind.LEVEL, read.shownKind)
        assertEquals(CalLevel.HIGH, read.shownLevel)
    }
}
