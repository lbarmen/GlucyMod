package mod.watch.alarm

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.VibrationAttributes
import android.os.Vibrator
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import mod.watch.OngoingAlertTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowVibrator
import tk.glucodata.CurrentDisplaySource
import tk.glucodata.Notify
import tk.glucodata.R
import tk.glucodata.WearAlertAcknowledgement
import tk.glucodata.WearAlertSync
import tk.glucodata.alerts.AlertActions
import tk.glucodata.alerts.AlertRepository
import tk.glucodata.alerts.AlertStateTracker
import tk.glucodata.alerts.AlertType
import tk.glucodata.alerts.SnoozeManager
import tk.glucodata.mod.watch.AlarmRelayMessages
import tk.glucodata.mod.watch.AlarmRelayMessages.Act
import tk.glucodata.mod.watch.AlarmRelayMessages.Alarm
import tk.glucodata.mod.watch.AlarmRelayMessages.End
import tk.glucodata.mod.watch.AlarmRelayMessages.Got
import tk.glucodata.mod.watch.AlarmRelayMessages.None
import tk.glucodata.mod.watch.SnoozeButton
import tk.glucodata.mod.watch.alarm.AlarmContent
import tk.glucodata.mod.watch.alarm.AlarmPattern
import tk.glucodata.mod.watch.alarm.AlarmScreenLayout
import tk.glucodata.mod.watch.alarm.AlarmScreens
import tk.glucodata.mod.watch.alarm.ModAlarmActivity
import tk.glucodata.mod.watch.alarm.ModAlarmScreen
import tk.glucodata.mod.watch.alarm.PhoneAlarm
import tk.glucodata.mod.watch.alarm.PhoneAlarmReceiver
import tk.glucodata.ui.AlarmActivity
import tk.glucodata.ui.AlarmActivityAccess
import tk.glucodata.ui.DisplayValues

/**
 * JugglucoNGmod, alarms together (build 43): the phone's alarm on the watch ([PhoneAlarm]) - vibration, screen,
 * notification, buttons and the end - against upstream's real acknowledgements, actions and alarm window registry. The
 * Data Layer is recorded; Notify's sound side and the natives are the sinks of [OngoingAlertTest]. Made-up values.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = PhoneAlarmTest.App::class,
    shadows = [OngoingAlertTest.AlarmSink::class, OngoingAlertTest.NativeSink::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class PhoneAlarmTest {

    /** Records the screens started. */
    class App : OngoingAlertTest.TestApplication() {
        override fun startActivity(intent: Intent) {
            started += intent
        }
    }

    companion object {
        private val started = mutableListOf<Intent>()
    }

    /** Upstream's current reading of the watch: a live 6.2 going level. */
    @Implements(value = CurrentDisplaySource::class, isInAndroidSdk = false)
    class LiveReading {
        companion object {
            @JvmStatic
            @Implementation
            fun resolveCurrent(maxAgeMillis: Long, preferredSensorId: String?, historyWindowMs: Long): CurrentDisplaySource.Snapshot? =
                CurrentDisplaySource.Snapshot(
                    timeMillis = System.currentTimeMillis(), rate = 0f, sensorId = "S", sensorGen = 0, index = 1, viewMode = 0,
                    source = "test", autoValue = 6.2f, rawValue = Float.NaN, sharedDisplayValue = 6.2f, sharedMgdl = 112,
                    isMmol = true, displayValues = DisplayValues(primaryValue = 6.2f, primaryStr = "6.2", fullFormatted = "6.2"),
                )
        }
    }

    private lateinit var app: Context
    private lateinit var realReply: (Context, String, ByteArray) -> Unit
    private lateinit var realAct: (Context, ByteArray) -> Unit
    private lateinit var realPush: (String) -> Unit

    private val replies = mutableListOf<Got>()
    private val acts = mutableListOf<Act>()

    /** The phones upstream's acknowledgements went to once more. */
    private val pushed = mutableListOf<String>()
    private val controllers = mutableListOf<ActivityController<ModAlarmActivity>>()

    private val low = AlertType.LOW.id
    private val high = AlertType.HIGH.id

    /** The phone time the alarms of a test begin: a second ago. */
    private var t0 = 0L

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app.getSystemService(android.app.KeyguardManager::class.java)).setKeyguardLocked(true)
        OngoingAlertTest.resetAlertState()
        PhoneAlarm.resetForTest()
        SnoozeButton.resetForTest()
        ModAlarmActivity.contentHook = null
        ModAlarmScreen.resetForTest()
        AlarmScreens.resetForTest()
        AlarmScreens.register(app)
        AlarmActivityAccess.register(ModAlarmScreen)
        Notify.unitlabel = "mmol/L"
        started.clear()
        ShadowVibrator.reset()
        vibrator().setHasVibrator(true)
        realReply = PhoneAlarm.reply
        realAct = PhoneAlarm.act
        PhoneAlarm.reply = { _, nodeId, data ->
            assertEquals("phone", nodeId)
            replies += AlarmRelayMessages.decodeGot(data)!!
        }
        PhoneAlarm.act = { _, data -> acts += AlarmRelayMessages.decodeAct(data)!! }
        realPush = PhoneAlarm.pushAcks
        PhoneAlarm.pushAcks = { pushed += it }
        t0 = System.currentTimeMillis() - 1_000L
    }

    @After
    fun tearDown() {
        PhoneAlarm.reply = realReply
        PhoneAlarm.act = realAct
        PhoneAlarm.pushAcks = realPush
        controllers.forEach { runCatching { it.pause().stop().destroy() } }
        PhoneAlarm.resetForTest()
        SnoozeButton.resetForTest()
        AlarmScreens.resetForTest()
        OngoingAlertTest.resetAlertState()
    }

    // ------------------------------------------------------------------ helpers

    private fun alarm(
        kind: Int = low, id: Long = t0, ringAt: Long = id, sentAt: Long = ringAt, test: Boolean = false,
        custom: Boolean = false, quiet: Boolean = false, snooze: Int = 25, value: String = "3,4", text: String = "Low 3,4",
    ) = Alarm(kind, id, ringAt, sentAt, test, custom, quiet, snooze, -2f, value, text)

    private fun fromPhone(message: AlarmRelayMessages.Message) {
        assertTrue(PhoneAlarm.onMessage(app, AlarmRelayMessages.encode(message), "phone"))
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    private fun vibrator(): ShadowVibrator = shadowOf(app.getSystemService(Vibrator::class.java))

    private fun notifications(): NotificationManager = app.getSystemService(NotificationManager::class.java)

    private fun notification(): android.app.Notification? = shadowOf(notifications()).getNotification(PhoneAlarm.NOTIFICATION_ID)

    private fun acknowledgements(): Map<String, *> = app.getSharedPreferences("wear_alert_ack", 0).all

    private fun assertVibrates(why: String = "") {
        assertTrue("vibrates $why", vibrator().isVibrating)
        assertTrue(why, PhoneAlarm.buzz.on)
    }

    private fun assertSilent(why: String = "") {
        assertFalse("silent $why", vibrator().isVibrating)
        assertFalse(why, PhoneAlarm.buzz.on)
    }

    private fun assertOver(why: String = "") {
        assertSilent(why)
        assertNull(why, PhoneAlarm.rules.current)
        assertNull("notification $why", notification())
        assertTrue("screens $why", controllers.all { it.get().isFinishing })
    }

    /** The alarm screen last started comes up. */
    private fun openScreen(): ModAlarmActivity {
        val controller = Robolectric.buildActivity(ModAlarmActivity::class.java, started.last()).create().start().resume()
        controllers += controller
        return controller.get()
    }

    private fun screen(activity: ModAlarmActivity): AlarmScreenLayout =
        activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as AlarmScreenLayout

    /** Upstream's `/alertack` from the phone. */
    private fun acknowledgedOnThePhone(kind: Int, snoozed: Boolean = true, at: Long = System.currentTimeMillis(), forMs: Long = 900_000L) {
        WearAlertSync.onMessage(WearAlertAcknowledgement(kind, snoozed, at, at + forMs).encode())
        idle()
    }

    // ------------------------------------------------------------------ an alarm begins

    @Test
    fun anAlarmVibratesShowsItsScreenAndIsAnswered() {
        fromPhone(alarm())
        assertVibrates()
        assertEquals(VibrationAttributes.USAGE_ALARM,
            (vibrator().vibrationAttributesFromLastVibration as VibrationAttributes).usage)
        assertEquals(AlarmPattern.CYCLE_MS, vibrator().pattern.sum())
        assertEquals(AlarmPattern.build(low, AlarmPattern.CYCLE_MS).timings.toList(), vibrator().pattern.toList())
        assertEquals(listOf(Got(AlarmRelayMessages.WHAT_ALARM, t0, t0)), replies)
        val screen = started.single()
        assertEquals(ModAlarmActivity::class.java.name, screen.component?.className)
        assertEquals(low, screen.getIntExtra(AlarmActivity.EXTRA_ALERT_TYPE_ID, -1))
        assertEquals("3,4", screen.getStringExtra(AlarmActivity.EXTRA_GLUCOSE_VAL))
        assertEquals(t0, screen.getLongExtra(PhoneAlarm.EXTRA_ID, 0L))
        assertFalse(screen.hasExtra(Notify.EXTRA_CUSTOM_ALERT_ID))
        // the second way: upstream's receiver by an exact alarm
        assertEquals(1, shadowOf(app.getSystemService(android.app.AlarmManager::class.java)).scheduledAlarms.size)
        assertTrue(ShadowPowerManager.getLatestWakeLock().isHeld)
        assertTrue(PhoneAlarm.ringsHere(low))
        assertFalse(PhoneAlarm.ringsHere(high))
    }

    @Test
    fun theScreenSaysTheAlarm() {
        fromPhone(alarm(kind = high, value = "14,2", text = "High 14,2", snooze = 40))
        val activity = openScreen()
        assertFalse(activity.isFinishing)
        assertEquals(app.getString(R.string.alert_high), screen(activity).ui.label)
        // a custom alert: its own name, not the kind's
        fromPhone(alarm(kind = high, id = t0 + 1, custom = true, text = "Dawn 9.8"))
        val custom = openScreen()
        assertEquals("Dawn 9.8", screen(custom).ui.label)
    }

    @Test
    fun aBadMessageIsNoAlarm() {
        for (data in listOf(null, ByteArray(0), byteArrayOf(1, 1, 0), byteArrayOf(9, 9, 9, 9))) {
            assertFalse(PhoneAlarm.onMessage(app, data, "phone"))
        }
        idle()
        assertSilent()
        assertTrue(started.isEmpty())
        assertTrue(replies.isEmpty())
    }

    @Test
    fun everyKindVibrates() {
        for ((i, type) in AlertType.settingsEntries.withIndex()) {
            fromPhone(alarm(kind = type.id, id = t0 + i))
            assertVibrates(type.name)
            fromPhone(End(type.id, t0 + i))
            assertOver(type.name)
        }
    }

    // ------------------------------------------------------------------ how long

    @Test
    fun itVibratesForFiveMinutes() {
        fromPhone(alarm())
        openScreen()
        for (minute in 1..4) {
            pass(60)
            assertVibrates("minute $minute")
        }
        pass(59)
        assertVibrates("4:59")
        pass(2)
        assertSilent("5:01")
        // the screen with its buttons stays, the processor may sleep
        assertEquals(t0, PhoneAlarm.rules.current?.id)
        assertFalse(controllers.single().get().isFinishing)
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
        assertFalse(PhoneAlarm.ringsHere(low))
        pass(600)
        assertSilent()
    }

    @Test
    fun aRepeatOnThePhoneStartsTheFiveMinutesAnew() {
        fromPhone(alarm())
        pass(240)
        fromPhone(alarm(ringAt = t0 + 240_000L))
        assertEquals(Got(AlarmRelayMessages.WHAT_ALARM, t0, t0 + 240_000L), replies.last())
        pass(299)
        assertVibrates("8:59")
        pass(2)
        assertSilent("9:01")
        // and after the vibration was over
        fromPhone(alarm(ringAt = t0 + 900_000L))
        assertVibrates("15:00")
        assertTrue(ShadowPowerManager.getLatestWakeLock().isHeld)
        pass(301)
        assertSilent("20:01")
    }

    @Test
    fun theSameMessageTwiceIsOneRing() {
        fromPhone(alarm())
        openScreen()
        pass(240)
        // the phone did not hear "got it"
        fromPhone(alarm(sentAt = t0 + 240_000L))
        assertEquals(2, replies.size)
        assertEquals(1, started.size)
        pass(59)
        assertVibrates("4:59")
        pass(2)
        assertSilent("5:01")
        fromPhone(alarm(sentAt = t0 + 301_000L))
        assertSilent("a late copy")
    }

    @Test
    fun anAlarmThatRangLongAgoIsNone() {
        fromPhone(alarm(sentAt = t0 + 31 * 60_000L))
        assertSilent()
        assertNull(PhoneAlarm.rules.current)
        assertTrue(started.isEmpty())
        // half an hour is the limit
        fromPhone(alarm(sentAt = t0 + 30 * 60_000L))
        assertVibrates()
    }

    @Test
    fun theAlarmToldAgainUnderANewNumberVibratesAgain() {
        fromPhone(alarm())
        val first = openScreen()
        pass(359)
        assertSilent("a minute of silence")
        assertFalse(first.isFinishing)
        val id = t0 + 360_000L
        fromPhone(alarm(id = id, sentAt = id + 100L))
        assertVibrates("6:00")
        assertTrue("the older screen goes", first.isFinishing)
        assertEquals(id, started.last().getLongExtra(PhoneAlarm.EXTRA_ID, 0L))
        val second = openScreen()
        // the older one stops only now: the newer one is still known to be up
        controllers.first().pause().stop()
        assertTrue(alarmUiVisible())
        pass(299)
        assertVibrates("10:59")
        assertNull("no notification beside the screen", notification())
        controllers.first().destroy()
        pass(2)
        assertSilent("11:01")
        assertFalse(second.isFinishing)
        fromPhone(End(low, id))
        assertTrue(second.isFinishing)
    }

    @Test
    fun aMessageDuringTheVibrationLeavesItsWakeLockAlone() {
        fromPhone(alarm())
        val buzzing = lock("buzzLock")!!
        val message = lock("messageLock")!!
        assertTrue(buzzing !== message)
        assertEquals("JugglucoNGmod:phonealarm", shadowOf(buzzing).tag)
        assertEquals("JugglucoNGmod:phonealarmmsg", shadowOf(message).tag)
        assertTrue(message.isHeld)
        openScreen()
        // the same message again
        fromPhone(alarm(sentAt = t0 + 100L))
        pass(60)
        assertFalse("a message has 10 seconds", message.isHeld)
        for (minute in 2..4) {
            pass(60)
            assertTrue("minute $minute", buzzing.isHeld)
        }
        pass(62)
        assertFalse("the vibration is over", buzzing.isHeld)
    }

    @Test
    fun aSilentAlarmKeepsNoVibrationLock() {
        fromPhone(alarm())
        assertTrue(lock("buzzLock")!!.isHeld)
        fromPhone(alarm(ringAt = t0 + 10_000L, quiet = true))
        assertFalse(lock("buzzLock")!!.isHeld)
    }

    private fun lock(name: String): android.os.PowerManager.WakeLock? =
        PhoneAlarm::class.java.getDeclaredField(name).apply { isAccessible = true }.get(PhoneAlarm) as android.os.PowerManager.WakeLock?

    /** Upstream's private "alarm window is showing". */
    private fun alarmUiVisible(): Boolean =
        Notify::class.java.getDeclaredField("alarmUiVisible").apply { isAccessible = true }.getBoolean(null)

    // ------------------------------------------------------------------ the end from the phone

    @Test
    fun thePhonesEndSilencesItAndClosesTheScreen() {
        fromPhone(alarm())
        openScreen()
        pass(7)
        fromPhone(End(low, t0))
        assertOver()
        assertEquals(Got(AlarmRelayMessages.WHAT_END, t0, 0L), replies.last())
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
        assertTrue(shadowOf(app.getSystemService(android.app.AlarmManager::class.java)).scheduledAlarms.isEmpty())
        // only the watch's side is over: nothing is acknowledged
        assertTrue(acknowledgements().isEmpty())
        assertTrue(acts.isEmpty())
    }

    @Test
    fun thePhonesEndTakesTheNotificationAway() {
        fromPhone(alarm())
        pass(3)
        assertNotNull(notification())
        fromPhone(End(low, t0))
        assertOver()
    }

    @Test
    fun thePhonesNoAlarmEndsIt() {
        fromPhone(alarm())
        openScreen()
        val answers = replies.size
        fromPhone(None(high, t0 + 1))
        assertOver()
        assertEquals("not answered", answers, replies.size)
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
        // not over for good: the phone sends it after all
        fromPhone(alarm(sentAt = t0 + 2))
        assertVibrates("sent again")
    }

    @Test
    fun aNoAlarmSentBeforeTheAlarmIsIgnored() {
        fromPhone(alarm(sentAt = t0 + 500L))
        for (sentAt in listOf(0L, t0, t0 + 500L)) {
            fromPhone(None(low, sentAt))
            assertVibrates("$sentAt")
        }
        // a ring since then counts as well
        fromPhone(alarm(ringAt = t0 + 60_000L, sentAt = t0 + 60_100L))
        fromPhone(None(low, t0 + 60_000L))
        assertVibrates("a ring")
        fromPhone(None(low, t0 + 60_200L))
        assertOver()
        // and without an alarm nothing happens
        fromPhone(None(low, t0 + 70_000L))
        assertOver()
    }

    @Test
    fun anAcknowledgementOnThePhoneSilencesIt() {
        fromPhone(alarm())
        openScreen()
        acknowledgedOnThePhone(low)
        assertOver()
        assertTrue(acts.isEmpty())
    }

    @Test
    fun aDismissalOnThePhoneSilencesItToo() {
        fromPhone(alarm(kind = high))
        acknowledgedOnThePhone(high, snoozed = false, forMs = 300_000L)
        assertOver()
    }

    @Test
    fun anAcknowledgementOfAnotherAlarmDoesNot() {
        fromPhone(alarm())
        acknowledgedOnThePhone(high)
        assertVibrates("another kind")
        // a cleared snooze is no acknowledgement
        val at = System.currentTimeMillis()
        acknowledgedOnThePhone(low, snoozed = false, at = at, forMs = 0L)
        assertVibrates("a cancellation")
    }

    @Test
    fun anAcknowledgementBeforeTheAlarmIsNotItsOwn() {
        acknowledgedOnThePhone(low, at = t0 - 20 * 60_000L, forMs = 15 * 60_000L)
        fromPhone(alarm())
        assertVibrates()
    }

    @Test
    fun anAlarmLateBehindItsAcknowledgementIsSilent() {
        acknowledgedOnThePhone(low)
        fromPhone(alarm())
        assertSilent()
        assertTrue(started.isEmpty())
        // and answered: the phone need not send it again
        assertEquals(1, replies.size)
    }

    @Test
    fun anAcknowledgementDoesNotSilenceATestOrACustomAlarm() {
        fromPhone(alarm(test = true))
        acknowledgedOnThePhone(low)
        assertVibrates("a test")
        fromPhone(alarm(id = t0 + 1, custom = true))
        assertVibrates("a custom alert")
        fromPhone(End(low, t0 + 1))
        assertOver()
    }

    @Test
    fun anAcknowledgementThePhoneMayHaveMissedGoesToItAgain() {
        // stopped here out of the phone's reach; the phone alarms on
        AlertActions.handle(low, null, 15)
        val id = System.currentTimeMillis() + 20_000L
        fromPhone(alarm(id = id))
        assertEquals(listOf("phone"), pushed)
        assertVibrates("as before: it is the phone's to stop")
        fromPhone(End(low, id))
        // silent here, and told all the same
        fromPhone(alarm(id = t0))
        assertSilent()
        assertEquals(2, pushed.size)
        // neither a kind that was not stopped, nor a test and a custom alarm
        fromPhone(alarm(kind = high, id = id + 1))
        fromPhone(alarm(id = id + 2, test = true))
        fromPhone(alarm(id = id + 3, custom = true))
        assertEquals(2, pushed.size)
    }

    @Test
    fun anAcknowledgementThatIsOverDoesNotGoAgain() {
        acknowledgedOnThePhone(low, at = t0 - 20 * 60_000L, forMs = 15 * 60_000L)
        fromPhone(alarm())
        assertTrue(pushed.isEmpty())
    }

    @Test
    fun aFailureToRepeatTheAcknowledgementIsNoFailureOfTheAlarm() {
        PhoneAlarm.pushAcks = { throw IllegalStateException("made-up") }
        AlertActions.handle(low, null, 15)
        fromPhone(alarm(id = System.currentTimeMillis() + 20_000L))
        assertVibrates()
    }

    // ------------------------------------------------------------------ the order of messages

    @Test
    fun anAlarmBehindItsEndIsSilent() {
        fromPhone(End(low, t0))
        fromPhone(alarm())
        assertSilent("the end came first")
        assertEquals(2, replies.size)
        fromPhone(alarm(ringAt = t0 + 60_000L))
        assertSilent("nor a repeat of it")
        assertTrue(started.isEmpty())
        // the next alarm rings
        fromPhone(alarm(id = t0 + 1))
        assertVibrates()
    }

    @Test
    fun anAlarmThatIsOverNeverRingsAgain() {
        fromPhone(alarm())
        fromPhone(End(low, t0))
        for (ringAt in listOf(t0, t0 + 60_000L)) {
            fromPhone(alarm(ringAt = ringAt))
            assertOver("$ringAt")
        }
    }

    @Test
    fun theEndOfALaterNumberEndsTheAlarmHere() {
        // the phone told it again under a new number, and that message was lost
        fromPhone(alarm())
        openScreen()
        val later = t0 + 360_000L
        fromPhone(End(low, later))
        assertOver()
        for (id in listOf(t0, later)) {
            fromPhone(alarm(id = id, ringAt = later + 60_000L))
            assertSilent("$id")
        }
        // an hour later it is nothing of this alarm's (the phone's clock jumped)
        fromPhone(alarm(id = later + 1))
        fromPhone(End(low, later + 1 + 60 * 60_000L))
        assertVibrates()
    }

    @Test
    fun anOlderAlarmDoesNotTakeTheNewersPlace() {
        fromPhone(alarm(kind = high, id = t0 + 500L))
        fromPhone(alarm(kind = low, id = t0))
        assertEquals(high, PhoneAlarm.rules.current?.kind)
        assertEquals(1, started.size)
        // nor does its end end it
        fromPhone(End(low, t0))
        assertVibrates()
        assertEquals(high, PhoneAlarm.rules.current?.kind)
    }

    @Test
    fun aNewerAlarmTakesTheOldersPlace() {
        fromPhone(alarm(kind = high))
        val old = openScreen()
        fromPhone(alarm(kind = low, id = t0 + 500L))
        assertVibrates()
        assertTrue(old.isFinishing)
        assertEquals(low, started.last().getIntExtra(AlarmActivity.EXTRA_ALERT_TYPE_ID, -1))
        assertEquals("its own pattern", AlarmPattern.build(low, AlarmPattern.CYCLE_MS).timings.toList(), vibrator().pattern.toList())
        // the older one does not come back
        fromPhone(alarm(kind = high, ringAt = t0 + 60_000L))
        assertEquals(low, PhoneAlarm.rules.current?.kind)
    }

    @Test
    fun aRestartOfTheProcessDoesNotVibrateAgain() {
        fromPhone(alarm())
        pass(301)
        PhoneAlarm.resetForTest() // what a new process knows: its file
        fromPhone(alarm(sentAt = t0 + 310_000L))
        assertSilent("the same ring")
        fromPhone(alarm(ringAt = t0 + 320_000L))
        assertVibrates("a new ring")
        fromPhone(End(low, t0))
        PhoneAlarm.resetForTest()
        fromPhone(alarm(ringAt = t0 + 320_000L, sentAt = t0 + 330_000L))
        assertSilent("over")
    }

    // ------------------------------------------------------------------ the buttons

    @Test
    fun snoozeOnTheScreenIsUpstreamsOwn() {
        fromPhone(alarm(snooze = 25))
        val activity = openScreen()
        screen(activity).snoozeButton.performClick()
        assertOver()
        assertTrue(SnoozeManager.isSnoozed(AlertType.LOW))
        assertTrue(WearAlertSync.isSuppressed(low))
        val acks = acknowledgements()
        assertEquals(25 * 60_000L, acks["until_$low"] as Long - acks["at_$low"] as Long)
        assertEquals(true, acks["snoozed_$low"])
        assertTrue("upstream's /alertack says it", acts.isEmpty())
        idle()
        assertOver()
    }

    @Test
    fun dismissOnTheScreenIsUpstreamsOwn() {
        fromPhone(alarm(kind = high))
        val activity = openScreen()
        screen(activity).dismissButton.performClick()
        assertOver()
        assertFalse(SnoozeManager.isSnoozed(AlertType.HIGH))
        assertTrue(WearAlertSync.isSuppressed(high))
        assertEquals(false, acknowledgements()["snoozed_$high"])
        assertTrue(acts.isEmpty())
    }

    /** Build 52: the phone's test shows its sample, as a test started on the watch - not the live reading beside "Low". */
    @Test
    @Config(shadows = [LiveReading::class])
    fun aTestOfThePhoneShowsItsOwnNumberAndArrow() {
        fromPhone(alarm(test = true))
        val shown = AlarmContent.build(app, started.last()).ui
        assertEquals("3,4", shown.value)
        assertEquals(-2f, shown.rate, 0f)
    }

    /** An alarm that is no test keeps the live reading: it may be fresher than the phone's text (a custom alert too). */
    @Test
    @Config(shadows = [LiveReading::class])
    fun anAlarmThatIsNoTestShowsTheLiveReading() {
        fromPhone(alarm())
        assertEquals("6.2", AlarmContent.build(app, started.last()).ui.value)
        assertEquals(0f, AlarmContent.build(app, started.last()).ui.rate, 0f)
        fromPhone(End(low, t0))
        fromPhone(alarm(id = t0 + 500, custom = true))
        assertEquals("6.2", AlarmContent.build(app, started.last()).ui.value)
    }

    @Test
    fun theButtonsOfATestAcknowledgeNothingButTellThePhone() {
        fromPhone(alarm(test = true, snooze = 25))
        val activity = openScreen()
        assertFalse(activity.isFinishing)
        screen(activity).snoozeButton.performClick()
        assertOver()
        assertEquals(listOf(Act(t0, AlarmRelayMessages.ACTION_SNOOZE, 25)), acts)
        assertTrue(acknowledgements().isEmpty())
        assertFalse(SnoozeManager.isSnoozed(AlertType.LOW))
        assertFalse(AlertStateTracker.isDismissed(AlertType.LOW))
        assertFalse(WearAlertSync.isSuppressed(low))
    }

    @Test
    fun theButtonsOfACustomAlarmAcknowledgeNothingButTellThePhone() {
        fromPhone(alarm(custom = true, snooze = 15))
        val activity = openScreen()
        screen(activity).dismissButton.performClick()
        assertOver()
        assertEquals(listOf(Act(t0, AlarmRelayMessages.ACTION_DISMISS, 15)), acts)
        assertTrue(acknowledgements().isEmpty())
        assertFalse(WearAlertSync.isSuppressed(low))
    }

    @Test
    fun theWordToThePhoneIsRepeatedUntilItSaysOver() {
        fromPhone(alarm(test = true))
        assertTrue(PhoneAlarm.act(app, t0, AlarmRelayMessages.ACTION_DISMISS))
        pass(4)
        assertEquals(2, acts.size)
        pass(5)
        assertEquals(3, acts.size)
        pass(60)
        assertEquals(3, acts.size)
        fromPhone(alarm(id = t0 + 1, test = true))
        PhoneAlarm.act(app, t0 + 1, AlarmRelayMessages.ACTION_DISMISS)
        fromPhone(End(low, t0 + 1))
        pass(60)
        assertEquals(4, acts.size)
    }

    @Test
    fun anAlarmStoppedHereNeverRingsAgain() {
        fromPhone(alarm(test = true))
        PhoneAlarm.act(app, t0, AlarmRelayMessages.ACTION_DISMISS)
        fromPhone(alarm(test = true, ringAt = t0 + 30_000L))
        assertSilent("a test")
        fromPhone(alarm(id = t0 + 1))
        PhoneAlarm.act(app, t0 + 1, AlarmRelayMessages.ACTION_SNOOZE)
        fromPhone(alarm(id = t0 + 1, ringAt = t0 + 30_000L))
        assertSilent("an ordinary one")
    }

    @Test
    fun theButtonOfAnAlarmThatRangOverHalfAnHourAgoOnlyCloses() {
        // the phone is gone since: an acknowledgement now would silence the next alarm
        fromPhone(alarm())
        val activity = openScreen()
        pass(31 * 60)
        assertFalse(activity.isFinishing)
        screen(activity).snoozeButton.performClick()
        assertOver()
        assertTrue(acknowledgements().isEmpty())
        assertFalse(SnoozeManager.isSnoozed(AlertType.LOW))
        // a test the same: no word to the phone
        fromPhone(alarm(id = t0 + 1, test = true))
        pass(31 * 60)
        assertFalse(PhoneAlarm.act(app, t0 + 1, AlarmRelayMessages.ACTION_DISMISS))
        assertNull(PhoneAlarm.rules.current)
        assertTrue(acts.isEmpty())
        // half an hour exactly still counts
        fromPhone(alarm(id = t0 + 2))
        pass(30 * 60)
        assertTrue(PhoneAlarm.act(app, t0 + 2, AlarmRelayMessages.ACTION_SNOOZE))
        assertTrue(SnoozeManager.isSnoozed(AlertType.LOW))
    }

    @Test
    fun aLateButtonDoesNothing() {
        fromPhone(alarm())
        fromPhone(End(low, t0))
        assertFalse(PhoneAlarm.act(app, t0, AlarmRelayMessages.ACTION_SNOOZE))
        fromPhone(alarm(id = t0 + 1))
        assertFalse(PhoneAlarm.act(app, t0, AlarmRelayMessages.ACTION_SNOOZE))
        assertVibrates()
        assertTrue(acknowledgements().isEmpty())
        assertTrue(acts.isEmpty())
    }

    @Test
    fun theHardwareButtonSnoozesIt() {
        val sent = mutableListOf<Long>()
        fromPhone(alarm(snooze = 25))
        openScreen()
        val kind = SnoozeButton.press(app, System.currentTimeMillis(), 10_000L) { _, at, _ -> sent += at }
        assertEquals(low, kind)
        assertFalse(PhoneAlarm.buzz.on)
        assertNull(PhoneAlarm.rules.current)
        assertTrue(controllers.single().get().isFinishing)
        // one short buzz: "done"
        assertEquals(SnoozeButton.BUZZ_MS, vibrator().milliseconds)
        assertTrue(SnoozeManager.isSnoozed(AlertType.LOW))
        assertEquals("the phone is asked as well", 1, sent.size)
    }

    @Test
    fun theHardwareButtonStopsATestWithoutSnoozingTheRealAlarm() {
        fromPhone(alarm(test = true))
        assertEquals(low, SnoozeButton.press(app, System.currentTimeMillis(), 10_000L) { _, _, _ -> })
        assertNull(PhoneAlarm.rules.current)
        assertEquals(AlarmRelayMessages.ACTION_SNOOZE, acts.single().action)
        assertFalse(SnoozeManager.isSnoozed(AlertType.LOW))
        assertTrue(acknowledgements().isEmpty())
    }

    @Test
    fun aFailureOfThePhonesAlarmLeavesTheWatchsOwnToTheHardwareButton() {
        fromPhone(alarm(kind = high, test = true))
        OngoingAlertTest.alertGoingOn(AlertType.LOW)
        PhoneAlarm.act = { _, _ -> throw IllegalStateException("made-up") }
        assertEquals(low, SnoozeButton.press(app, System.currentTimeMillis(), 10_000L) { _, _, _ -> })
        assertTrue(SnoozeManager.isSnoozed(AlertType.LOW))
    }

    @Test
    fun theHardwareButtonSnoozesInTheMinuteOfSilenceToo() {
        fromPhone(alarm())
        pass(419)
        assertSilent("6:59")
        assertEquals(low, SnoozeButton.press(app, System.currentTimeMillis(), 10_000L) { _, _, _ -> })
        assertTrue(SnoozeManager.isSnoozed(AlertType.LOW))
        assertNull(PhoneAlarm.rules.current)
    }

    @Test
    fun theHardwareButtonLeavesAnAlarmThatVibratedOutToThePhone() {
        fromPhone(alarm())
        pass(421)
        assertNull(SnoozeButton.press(app, System.currentTimeMillis(), 10_000L) { _, _, _ -> })
        assertFalse(SnoozeManager.isSnoozed(AlertType.LOW))
        assertTrue(acknowledgements().isEmpty())
        // and without an alarm nothing
        fromPhone(End(low, t0))
        assertNull(SnoozeButton.press(app, System.currentTimeMillis(), 40_000L) { _, _, _ -> })
    }

    // ------------------------------------------------------------------ quiet

    @Test
    fun thePhonesQuietWindowShowsTheScreenWithoutVibration() {
        fromPhone(alarm(quiet = true))
        assertSilent()
        assertEquals(1, started.size)
        openScreen()
        pass(30)
        assertSilent()
        // the window is over on the phone: a ring
        fromPhone(alarm(ringAt = t0 + 30_000L))
        assertVibrates()
        fromPhone(alarm(ringAt = t0 + 60_000L, quiet = true))
        assertSilent()
    }

    private fun keepsScreenOn(activity: ModAlarmActivity): Boolean =
        activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0

    @Test
    fun theScreenOfASilentAlarmMayGoDarkAfterAMinute() {
        fromPhone(alarm(quiet = true))
        val activity = openScreen()
        pass(59)
        assertTrue(keepsScreenOn(activity))
        pass(2)
        assertFalse(keepsScreenOn(activity))
        assertFalse(activity.isFinishing)
    }

    @Test
    fun theScreenOfAnAlarmThatVibratesAgainStaysOn() {
        fromPhone(alarm(quiet = true))
        val activity = openScreen()
        pass(30)
        fromPhone(alarm(ringAt = t0 + 30_000L))
        pass(45)
        assertVibrates()
        assertTrue(keepsScreenOn(activity))
    }

    private fun doNotDisturb(kind: Int, mayDisturb: Boolean) {
        shadowOf(notifications()).setNotificationPolicyAccessGranted(true)
        notifications().setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
        AlertRepository.applyOverrideDndFromPhone(AlertType.fromId(kind)!!, mayDisturb)
        app.getSharedPreferences("tk.glucodata.alerts", 0).edit().putBoolean("alert_${kind}_dnd", mayDisturb).commit()
    }

    @Test
    fun doNotDisturbOnTheWatchTakesTheVibrationAway() {
        val kind = AlertType.FALLING_FAST.id
        doNotDisturb(kind, mayDisturb = false)
        fromPhone(alarm(kind = kind))
        assertFalse(vibrator().isVibrating)
        assertEquals("the screen comes", 1, started.size)
        pass(25)
        assertFalse(vibrator().isVibrating)
        // switched off meanwhile: the next pattern is felt
        notifications().setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        pass(10)
        assertVibrates()
    }

    @Test
    fun anAlertThatMayDisturbVibratesAllTheSame() {
        val kind = AlertType.RISING_FAST.id
        doNotDisturb(kind, mayDisturb = true)
        fromPhone(alarm(kind = kind))
        assertVibrates()
    }

    @Test
    fun aCustomAlarmVibratesAllTheSame() {
        val kind = AlertType.HIGH.id
        doNotDisturb(kind, mayDisturb = false)
        fromPhone(alarm(kind = kind, custom = true))
        assertVibrates()
    }

    // ------------------------------------------------------------------ the notification

    @Test
    fun withoutTheScreenThereIsANotificationWithTheTwoButtons() {
        fromPhone(alarm())
        assertNull(notification())
        pass(2)
        val n = notification()
        assertNotNull(n)
        n!!
        assertNotNull(n.fullScreenIntent)
        assertEquals(listOf(app.getString(R.string.snooze), app.getString(R.string.notification_dismiss_action_dismiss)),
            n.actions.map { it.title.toString() })
        // silent: the vibration is ours, the sound never comes on the watch
        val channel = notifications().getNotificationChannel(PhoneAlarm.CHANNEL)
        assertNull(channel.sound)
        assertFalse(channel.shouldVibrate())
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
        // the second button
        val button = shadowOf(n.actions[1].actionIntent).savedIntent
        assertEquals(PhoneAlarmReceiver::class.java.name, button.component?.className)
        PhoneAlarmReceiver().onReceive(app, button)
        idle()
        assertOver()
        assertFalse(SnoozeManager.isSnoozed(AlertType.LOW))
        assertTrue(WearAlertSync.isSuppressed(low))
    }

    @Test
    fun theNotificationsSnoozeSnoozes() {
        fromPhone(alarm())
        pass(2)
        PhoneAlarmReceiver().onReceive(app, shadowOf(notification()!!.actions[0].actionIntent).savedIntent)
        idle()
        assertOver()
        assertTrue(SnoozeManager.isSnoozed(AlertType.LOW))
    }

    @Test
    fun withTheScreenThereIsNoNotification() {
        fromPhone(alarm())
        openScreen()
        pass(60)
        assertNull(notification())
        assertTrue("the queued screen is not needed",
            shadowOf(app.getSystemService(android.app.AlarmManager::class.java)).scheduledAlarms.isEmpty())
    }

    @Test
    fun theScreenGoneTheNotificationComesSoThereIsAlwaysAButton() {
        fromPhone(alarm())
        openScreen()
        pass(20)
        assertNull(notification())
        controllers.single().pause().stop()
        pass(10)
        assertVibrates()
        assertNotNull(notification())
        // the screen back: no notification
        notifications().cancel(PhoneAlarm.NOTIFICATION_ID)
        pass(10)
        assertNotNull("swiped away it comes again", notification())
    }

    @Test
    fun aSilentAlarmHasItsButtonsToo() {
        fromPhone(alarm(quiet = true))
        pass(2)
        assertNotNull(notification())
    }

    @Test
    fun theScreenOfAnAlarmThatIsOverDoesNotStay() {
        fromPhone(alarm())
        fromPhone(End(low, t0))
        // their receiver's launch on its way
        val activity = Robolectric.buildActivity(ModAlarmActivity::class.java, started.last()).create().get()
        assertTrue(activity.isFinishing)
    }

    // ------------------------------------------------------------------ the watch's own alarm

    @Test
    fun theWatchsOwnAlarmOfTheKindGivesWay() {
        OngoingAlertTest.alertGoingOn(AlertType.LOW)
        fromPhone(alarm())
        assertTrue("retry:$low" in OngoingAlertTest.AlarmSink.calls)
        assertTrue("remote-stop:false" in OngoingAlertTest.AlarmSink.calls)
        assertTrue("notification" in OngoingAlertTest.AlarmSink.calls)
        assertVibrates()
        assertTrue("not acknowledged", acknowledgements().isEmpty())
    }

    @Test
    fun theWatchsOwnAlarmOfAnotherKindIsLeftAlone() {
        OngoingAlertTest.alertGoingOn(AlertType.LOW)
        fromPhone(alarm(kind = high))
        assertTrue(OngoingAlertTest.AlarmSink.calls.isEmpty())
        assertVibrates()
    }

    @Test
    fun upstreamsOwnActionOnTheWatchSilencesIt() {
        // their notification's button, their screen: the same acknowledgement
        fromPhone(alarm())
        AlertActions.handle(low, null, 15)
        idle()
        assertOver()
    }
}
