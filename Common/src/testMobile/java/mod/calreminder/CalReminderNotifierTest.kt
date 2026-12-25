package mod.calreminder

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tk.glucodata.mod.calreminder.CalDecision
import tk.glucodata.mod.calreminder.CalKind
import tk.glucodata.mod.calreminder.CalLevel
import tk.glucodata.mod.calreminder.CalReminderNotifier
import tk.glucodata.mod.calreminder.CalReminderPolicy.MINUTE_MS
import tk.glucodata.mod.calreminder.CalReminderPolicy.PENDING_MS
import tk.glucodata.mod.calreminder.CalResult
import tk.glucodata.mod.notify.ModTopNotify

/**
 * JugglucoNGmod, calibration reminder: its notification at the top (build 48) - the channel in place of the old one, one
 * hour from the showing however often it is lifted, the result in its place, the example. Made-up values only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class CalReminderNotifierTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    private fun shown(id: Int = CalReminderNotifier.ID): Notification? = nm.activeNotifications.firstOrNull { it.id == id }?.notification

    private val check = CalDecision.Remind(CalKind.CHECK, CalLevel.MID, 3)

    @Before
    fun setUp() {
        shadowOf(nm).setNotificationsEnabled(true)
        nm.cancelAll()
    }

    @After
    fun tearDown() = nm.cancelAll()

    @Test
    fun theReminderIsAtTheTopWithItsButtonsForAnHour() {
        assertTrue(CalReminderNotifier.postReminder(app, check, 6.2))
        val n = shown()!!
        assertEquals(ModTopNotify.CALIBRATION, n.channelId)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, nm.getNotificationChannel(n.channelId)!!.importance)
        assertEquals("it sounds", Notification.GROUP_ALERT_ALL, n.groupAlertBehavior)
        assertEquals(PENDING_MS, n.timeoutAfter)
        assertEquals("Later, 2 h", n.actions[0].title.toString())
        assertEquals("Not today", n.actions[1].title.toString())
        assertNotNull(n.deleteIntent)
        assertNotNull("since", n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        // lifted: the hour goes on, the swipe still tells
        val buttons = n.actions.size
        ModTopNotify.lift(app, n.`when` + 20 * MINUTE_MS)
        val lifted = shown()!!
        assertEquals(PENDING_MS - 20 * MINUTE_MS, lifted.timeoutAfter)
        assertEquals(buttons, lifted.actions.size)
        assertNotNull(lifted.deleteIntent)
    }

    @Test
    fun theResultTakesItsPlaceSilently() {
        CalReminderNotifier.postReminder(app, check, 6.2)
        assertTrue(CalReminderNotifier.postResult(app, CalResult.Fine(6.2, 6.0)))
        assertEquals(1, nm.activeNotifications.size)
        val n = shown()!!
        assertEquals("Calibration result", n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(Notification.GROUP_ALERT_SUMMARY, n.groupAlertBehavior)
        assertTrue(n.actions.isNullOrEmpty())
        assertEquals(PENDING_MS, n.timeoutAfter)
    }

    @Test
    fun theExampleIsAtTheTopTooAndDoesNotReplaceTheReminder() {
        CalReminderNotifier.postReminder(app, check, 6.2)
        assertTrue(CalReminderNotifier.postReminder(app, check, 6.2, sample = true))
        assertNotNull(shown())
        assertEquals(ModTopNotify.CALIBRATION, shown(CalReminderNotifier.ID_SAMPLE)!!.channelId)
    }

    @Test
    fun theOldChannelGoesAndTurnedOffStaysOff() {
        nm.createNotificationChannel(NotificationChannel("mod_calreminder", "Old", NotificationManager.IMPORTANCE_NONE))
        assertFalse(CalReminderNotifier.postReminder(app, check, 6.2))
        assertNull(shown())
        assertNull(nm.getNotificationChannel("mod_calreminder"))
        assertTrue(ModTopNotify.off(app, ModTopNotify.CALIBRATION))
    }
}
