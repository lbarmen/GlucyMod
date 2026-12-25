package mod.carelink

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tk.glucodata.R
import tk.glucodata.mod.carelink.CareLinkClock
import tk.glucodata.mod.carelink.CareLinkError
import tk.glucodata.mod.carelink.CareLinkErrorKind
import tk.glucodata.mod.carelink.CareLinkNotifier
import tk.glucodata.mod.carelink.CareLinkSettings
import tk.glucodata.mod.carelink.CareLinkState
import tk.glucodata.mod.carelink.CareLinkStateStore
import tk.glucodata.mod.carelink.CareLinkStatus
import tk.glucodata.mod.carelink.PumpSourceSwitch
import tk.glucodata.mod.notify.ModTopNotify

/**
 * JugglucoNGmod, repeat of the important pump notifications (07.12): "no pump data" and "pump records are not saved"
 * come again every "Repeat notification" interval while their cause holds - swiped or not, across a restart; off -
 * once; the cause gone - away and no repeats. Made-up times only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NotifyRepeatNotifierTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val now = 1_800_000_000_000L
    private val min = 60_000L

    private val store get() = CareLinkStateStore(app)
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    private fun shown(id: Int): Notification? = nm.activeNotifications.firstOrNull { it.id == id }?.notification
    private fun swipe(id: Int) = nm.cancel(id)

    private fun noData(atMin: Long) = CareLinkNotifier.checkNoData(app, store.read(), now + atMin * min)

    @Before
    fun setUp() {
        PumpSourceSwitch.override = null
        CareLinkClock.now = { now }
        // the source on 3 h ago, the last pump data now, "no data" after 30 min
        PumpSourceSwitch.set(app, true, now - 180 * min)
        CareLinkSettings(app).warnAfterMin = 30
        store.write(CareLinkState(CareLinkStatus.OK, now, now, null, null))
    }

    @After
    fun tearDown() {
        PumpSourceSwitch.set(app, false, now)
        PumpSourceSwitch.override = null
        CareLinkClock.now = { System.currentTimeMillis() }
    }

    @Test
    fun theSettingIsOneHourByDefaultAndKeepsOnlyItsChoices() {
        val s = CareLinkSettings(app)
        assertEquals(60, s.repeatMin)
        s.repeatMin = 15
        assertEquals(15, s.repeatMin)
        s.repeatMin = 0
        assertEquals(0, s.repeatMin)
        s.repeatMin = 45
        assertEquals("not a choice: the default", 60, s.repeatMin)
    }

    @Test
    fun noDataComesAgainEveryHourWhileTheDataStaysAway() {
        noData(30)
        val first = shown(CareLinkNotifier.ID_NO_DATA)
        assertNotNull(first)
        assertEquals(now + 30 * min, store.noDataShownAtMs)
        // within the hour: left as it is (not posted again)
        noData(60)
        noData(85)
        assertSame(first, shown(CareLinkNotifier.ID_NO_DATA))
        // an hour after it was shown: posted anew (the old one taken away first - so it sounds again)
        noData(90)
        val second = shown(CareLinkNotifier.ID_NO_DATA)
        assertNotNull(second)
        assertNotSame(first, second)
        assertEquals(now + 90 * min, store.noDataShownAtMs)
        // swiped: not before the hour is over, then again
        swipe(CareLinkNotifier.ID_NO_DATA)
        noData(120)
        noData(145)
        assertNull("swiped, within the hour", shown(CareLinkNotifier.ID_NO_DATA))
        noData(150)
        assertNotNull("swiped, an hour later", shown(CareLinkNotifier.ID_NO_DATA))
    }

    @Test
    fun theCauseGoneTakesItAwayAndStopsTheRepeats() {
        noData(30)
        assertNotNull(shown(CareLinkNotifier.ID_NO_DATA))
        // the data comes back
        store.write(CareLinkState(CareLinkStatus.OK, now + 40 * min, now + 40 * min, null, null))
        noData(41)
        assertNull(shown(CareLinkNotifier.ID_NO_DATA))
        assertFalse(store.noDataShown)
        assertNull(store.noDataShownAtMs)
        noData(65)
        assertNull("fresh data: nothing", shown(CareLinkNotifier.ID_NO_DATA))
        // the source off: nothing either
        store.write(CareLinkState(CareLinkStatus.OK, now + 40 * min, now + 40 * min, null, null))
        PumpSourceSwitch.set(app, false, now)
        noData(200)
        assertNull(shown(CareLinkNotifier.ID_NO_DATA))
    }

    @Test
    fun atTheTopWithTheTimeTheCauseBegan() {
        fun since(atMin: Long) = app.getString(R.string.mod_top_since, ModTopNotify.clock(app, now + atMin * min))
        fun header(id: Int) = shown(id)!!.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString()
        noData(35)
        assertEquals(ModTopNotify.PUMP, shown(CareLinkNotifier.ID_NO_DATA)!!.channelId)
        assertEquals("the last data", since(0), header(CareLinkNotifier.ID_NO_DATA))
        // the source turned on again after the last data: from that moment
        CareLinkNotifier.cancelAll(app)
        PumpSourceSwitch.set(app, false, now + 50 * min)
        PumpSourceSwitch.set(app, true, now + 50 * min)
        noData(90)
        assertEquals(since(50), header(CareLinkNotifier.ID_NO_DATA))
        // not saved: from the first failing cycle
        val failing = CareLinkState(CareLinkStatus.ERROR, now, now, CareLinkError(CareLinkErrorKind.WRITE, 0, "IOException"), null)
        CareLinkNotifier.checkWrites(app, failing, now + 60 * min)
        CareLinkNotifier.checkWrites(app, failing, now + 91 * min)
        assertEquals(ModTopNotify.PUMP, shown(CareLinkNotifier.ID_WRITE_FAIL)!!.channelId)
        assertEquals(since(60), header(CareLinkNotifier.ID_WRITE_FAIL))
    }

    @Test
    fun offShowsItOnceAsBefore() {
        CareLinkSettings(app).repeatMin = 0
        noData(30)
        assertNotNull(shown(CareLinkNotifier.ID_NO_DATA))
        swipe(CareLinkNotifier.ID_NO_DATA)
        for (m in listOf(90L, 150L, 600L)) noData(m)
        assertNull(shown(CareLinkNotifier.ID_NO_DATA))
    }

    @Test
    fun theTimeOfTheLastShowingOutlivesARestart() {
        CareLinkSettings(app).repeatMin = 30
        noData(30)
        swipe(CareLinkNotifier.ID_NO_DATA)
        // a restart of the app: everything is read again from the preference file
        val prefs = app.getSharedPreferences(CareLinkStateStore.PREFS, Context.MODE_PRIVATE)
        assertEquals(now + 30 * min, prefs.getLong("noDataShownAtMs", 0L))
        assertTrue(prefs.getBoolean("noDataShown", false))
        noData(55)
        assertNull("the interval did not start anew", shown(CareLinkNotifier.ID_NO_DATA))
        noData(60)
        assertNotNull(shown(CareLinkNotifier.ID_NO_DATA))
    }

    @Test
    fun aMarkOfAnOlderBuildWithoutTheTimeWaitsAFullInterval() {
        // shown by a build before 07.12 (only the mark), swiped since
        store.noDataShown = true
        noData(40)
        assertNull("no burst right after the update", shown(CareLinkNotifier.ID_NO_DATA))
        assertEquals(now + 40 * min, store.noDataShownAtMs)
        noData(100)
        assertNotNull(shown(CareLinkNotifier.ID_NO_DATA))
    }

    @Test
    fun notSavedComesAgainWithTheWatchdogWithoutACycle() {
        val failing = CareLinkState(CareLinkStatus.ERROR, now, now, CareLinkError(CareLinkErrorKind.WRITE, 0, "IOException"), null)
        store.write(failing)
        CareLinkNotifier.checkWrites(app, failing, now) // the first failing cycle starts the clock
        // the watchdog does not show it the first time: that waits for a cycle
        CareLinkNotifier.watchdogRound(app, now + 35 * min)
        assertNull(shown(CareLinkNotifier.ID_WRITE_FAIL))
        CareLinkNotifier.checkWrites(app, failing, now + 36 * min)
        val first = shown(CareLinkNotifier.ID_WRITE_FAIL)
        assertNotNull(first)
        assertEquals(now + 36 * min, store.writeFailShownAtMs)
        swipe(CareLinkNotifier.ID_WRITE_FAIL)
        // the watchdog's rounds: not within the hour, then again - its minutes counted anew
        CareLinkNotifier.watchdogRound(app, now + 90 * min)
        assertNull(shown(CareLinkNotifier.ID_WRITE_FAIL))
        CareLinkNotifier.watchdogRound(app, now + 96 * min)
        val again = shown(CareLinkNotifier.ID_WRITE_FAIL)
        assertNotNull(again)
        assertTrue(again!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("96"))
        // a cycle that wrote fine: away, no repeats
        val ok = CareLinkState(CareLinkStatus.OK, now + 100 * min, now + 100 * min, null, null)
        store.write(ok)
        CareLinkNotifier.checkWrites(app, ok, now + 100 * min)
        assertNull(shown(CareLinkNotifier.ID_WRITE_FAIL))
        assertNull(store.writeFailShownAtMs)
        CareLinkNotifier.watchdogRound(app, now + 200 * min)
        assertNull(shown(CareLinkNotifier.ID_WRITE_FAIL))
    }

    @Test
    fun notSavedGoesOnRepeatingUntilAWriteWorksWhateverElseFailed() {
        // critic 07.12: shown, and the next cycle ended with another failure - still repeated, until a good write
        val failing = CareLinkState(CareLinkStatus.ERROR, now, now, CareLinkError(CareLinkErrorKind.WRITE, 0, "IOException"), null)
        CareLinkNotifier.checkWrites(app, failing, now)
        CareLinkNotifier.checkWrites(app, failing, now + 30 * min)
        assertNotNull(shown(CareLinkNotifier.ID_WRITE_FAIL))
        swipe(CareLinkNotifier.ID_WRITE_FAIL)
        val other = CareLinkState(CareLinkStatus.ERROR, now + 40 * min, now, null, null)
        store.write(other)
        CareLinkNotifier.watchdogRound(app, now + 60 * min)
        assertNull(shown(CareLinkNotifier.ID_WRITE_FAIL))
        CareLinkNotifier.watchdogRound(app, now + 90 * min)
        assertNotNull("still not written: repeated", shown(CareLinkNotifier.ID_WRITE_FAIL))
    }

    @Test
    fun turningTheSourceOffForgetsTheTimes() {
        noData(30)
        CareLinkNotifier.cancelAll(app)
        assertNull(store.noDataShownAtMs)
        assertNull(store.writeFailShownAtMs)
        assertNull(shown(CareLinkNotifier.ID_NO_DATA))
    }
}
