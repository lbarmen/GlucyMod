package mod.watch

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.Duration
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import tk.glucodata.AlertDeliveryPolicy
import tk.glucodata.Notify
import tk.glucodata.WearAlertAcknowledgement
import tk.glucodata.WearAlertSync
import tk.glucodata.alerts.AlertActions
import tk.glucodata.alerts.AlertConfig
import tk.glucodata.alerts.AlertStateTracker
import tk.glucodata.alerts.AlertType
import tk.glucodata.alerts.QuietWindow
import tk.glucodata.alerts.SnoozeManager
import tk.glucodata.mod.watch.AlarmRelay
import tk.glucodata.mod.watch.AlarmRelayMessages
import tk.glucodata.mod.watch.AlarmRelayMessages.Act
import tk.glucodata.mod.watch.AlarmRelayMessages.Alarm
import tk.glucodata.mod.watch.AlarmRelayMessages.Ask
import tk.glucodata.mod.watch.AlarmRelayMessages.End
import tk.glucodata.mod.watch.AlarmRelayMessages.Got
import tk.glucodata.mod.watch.AlarmRelayMessages.None
import tk.glucodata.mod.watch.AlarmRelayReceiver
import tk.glucodata.mod.watch.AlarmRelayState
import tk.glucodata.mod.watch.OngoingAlert
import tk.glucodata.ui.AlarmActivity
import tk.glucodata.ui.AlarmActivityAccess
import tk.glucodata.ui.MobileAlarmActivityHost

/**
 * JugglucoNGmod, alarms together (build 43): the phone's alarms to the watch ([AlarmRelay]) against upstream's real
 * alert state - tracker, acknowledgements, "current alert", alarm window registry. Notify's sound side and the natives
 * are the sinks of [OngoingAlertTest]; the Data Layer is a recorder. Made-up values.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OngoingAlertTest.TestApplication::class,
    shadows = [OngoingAlertTest.AlarmSink::class, OngoingAlertTest.NativeSink::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class AlarmRelayTest {

    /** Our look at the alarm window's intent fails. */
    @Implements(value = AlarmRelay::class, isInAndroidSdk = false)
    class BrokenRelay {
        @Implementation fun onWindow(@Suppress("UNUSED_PARAMETER") intent: Intent): Unit = throw IllegalStateException("made-up")
    }

    private data class Sent(val message: AlarmRelayMessages.Message, val nodeId: String?)

    private lateinit var app: Context
    private val sent: MutableList<Sent> = Collections.synchronizedList(mutableListOf())

    private val low = AlertType.LOW.id
    private val high = AlertType.HIGH.id
    private val minute = 60_000L

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        OngoingAlertTest.resetAlertState()
        AlarmActivityAccess.register(MobileAlarmActivityHost)
        AlarmRelay.resetForTest(app)
        AlarmRelay.transport = { _, data, nodeId -> sent += Sent(AlarmRelayMessages.decode(data)!!, nodeId) }
        // a reading a minute ago: the phone knows, so it may say "no alarm" (fix B, 25.12)
        AlarmRelay.lastReadingAt = { now() - minute }
        AlarmRelay.claim(app)
    }

    @After
    fun tearDown() {
        OngoingAlertTest.resetAlertState()
        AlarmRelay.resetForTest(null)
    }

    // ------------------------------------------------------------------ helpers

    private fun now() = System.currentTimeMillis()

    private val worker: ExecutorService = AlarmRelay::class.java.getDeclaredField("worker").apply { isAccessible = true }
        .get(AlarmRelay) as ExecutorService

    /** The main thread and our sending one have done what they had to. */
    private fun settle() {
        shadowOf(Looper.getMainLooper()).idle()
        worker.submit { }.get(5, TimeUnit.SECONDS)
    }

    /** What went to the watch since the last call. */
    private fun sentNow(): List<Sent> {
        settle()
        return synchronized(sent) { sent.toList().also { sent.clear() } }
    }

    private fun messages(): List<AlarmRelayMessages.Message> = sentNow().map { it.message }

    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    /** Upstream's `Notify.buildAlarmActivityIntent` (its extras: PhoneLeadsContractTest). */
    private fun window(
        type: AlertType, at: Long = now(), custom: String? = null, value: String = "3,4", text: String = "Low 3,4",
    ): Intent = AlarmActivityAccess.newIntent(app)!!
        .putExtra("EXTRA_GLUCOSE_VAL", value)
        .putExtra("EXTRA_ALARM_TYPE", "ALARM")
        .putExtra("EXTRA_ALARM_MESSAGE", text)
        .putExtra("EXTRA_ALERT_TYPE_ID", type.id)
        .putExtra(WearAlertSync.EXTRA_PRESENTED_AT_MS, at)
        .putExtra("EXTRA_RATE", -2f)
        .also { if (custom != null) it.putExtra(Notify.EXTRA_CUSTOM_ALERT_ID, custom) }

    /** An ordinary alarm with its window. */
    private fun alarm(type: AlertType, at: Long = now()): Alarm {
        OngoingAlertTest.alertGoingOn(type)
        window(type, at)
        return messages().last() as Alarm
    }

    /** A test alarm of [type] with its window, started as upstream's test button does. */
    private fun testAlarm(type: AlertType, at: Long = now()): Alarm {
        AlertStateTracker.allowNextTriggerForTest(type)
        assertTrue(AlertStateTracker.shouldTrigger(type, AlertConfig(type)))
        OngoingAlertTest.presented = type.id
        window(type, at)
        return messages().last() as Alarm
    }

    private fun fromWatch(act: Act) = AlarmRelay.onMessage(AlarmRelayMessages.PATH_ACT, AlarmRelayMessages.encodeAct(act), "w")

    private fun look(): List<AlarmRelayMessages.Message> {
        AlarmRelay.look()
        return messages()
    }

    private fun acknowledgements(): Map<String, *> = app.getSharedPreferences("wear_alert_ack", 0).all

    private fun wakes() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
        .filter { shadowOf(it.operation).savedIntent.component?.className == AlarmRelayReceiver::class.java.name }

    private fun source(path: String): String =
        listOf(File(path), File("Common/$path")).first { it.isFile }.readText()

    // ------------------------------------------------------------------ the beginning

    @Test
    fun theWindowOfAnAlarmIsToldOnce() {
        val at = now()
        val m = alarm(AlertType.LOW, at)
        assertEquals(low, m.kind)
        assertEquals(at, m.id)
        assertEquals(at, m.ringAtMs)
        assertTrue(m.sentAtMs >= at)
        assertEquals("3,4", m.value)
        assertEquals("Low 3,4", m.text)
        assertEquals(-2f, m.rate)
        assertTrue(m.ordinary)
        assertFalse(m.quiet)
        assertEquals(AlertActions.defaultSnoozeMinutes(low, null), m.snoozeMinutes)
        // the window's backup, the notification, the looks: nothing more
        window(AlertType.LOW, at)
        window(AlertType.LOW, at + 100L)
        assertEquals(emptyList<Any>(), messages())
        assertEquals(emptyList<Any>(), look())
    }

    @Test
    fun itGoesToEveryWatchAtOnce() {
        OngoingAlertTest.alertGoingOn(AlertType.HIGH)
        window(AlertType.HIGH)
        assertEquals(listOf(null), sentNow().map { it.nodeId })
    }

    @Test
    fun anAlarmWithoutAWindowIsFoundByALook() {
        OngoingAlertTest.alertGoingOn(AlertType.HIGH)
        val m = look().single() as Alarm
        assertEquals(high, m.kind)
        assertTrue(m.ordinary)
        assertEquals(emptyList<Any>(), look())
    }

    @Test
    fun noAlarmTellsNothing() {
        assertEquals(emptyList<Any>(), look())
        // a mark left by an alarm that is over
        OngoingAlertTest.alertGoingOn(AlertType.LOW)
        AlertStateTracker.resetState(AlertType.LOW)
        assertEquals(emptyList<Any>(), look())
        assertNull(AlarmRelay.state.going)
        assertTrue(wakes().isEmpty())
    }

    @Test
    fun aWindowLateBehindTheAcknowledgementBeginsNothing() {
        OngoingAlertTest.alertGoingOn(AlertType.LOW)
        val before = now() - 5_000L
        AlertActions.handle(low, null, 15)
        // the queued launch of it, from upstream's receiver
        window(AlertType.LOW, before)
        assertEquals(emptyList<Any>(), messages())
        assertNull(AlarmRelay.state.going)
    }

    @Test
    fun aWindowOfAKindWeDoNotKnowBeginsNothing() {
        AlarmActivityAccess.newIntent(app) // no extras at all
        window(AlertType.AMOUNT)
        assertEquals(emptyList<Any>(), messages())
    }

    @Test
    fun aRepeatOnThePhoneIsToldAsARing() {
        val at = now() - minute
        val first = alarm(AlertType.LOW, at)
        window(AlertType.LOW, at + 30_000L, value = "3,1")
        val again = messages().single() as Alarm
        assertEquals(first.id, again.id)
        assertEquals(at + 30_000L, again.ringAtMs)
        assertEquals("3,1", again.value)
    }

    @Test
    fun aCustomAlarmIsNoOrdinaryOne() {
        OngoingAlertTest.soundOf(high)
        window(AlertType.HIGH, custom = "made-up", text = "Dawn")
        val m = messages().single() as Alarm
        assertTrue(m.custom)
        assertFalse(m.test)
        assertEquals("Dawn", m.text)
        assertTrue("not told again", wakes().isEmpty())
        // it lasts as long as it sounds
        OngoingAlertTest.NativeSink.soundOn = false
        AlarmRelay.state.onRing(AlarmRelayState.Ring(high, "made-up", false, now() - minute)) // (no change: the same one)
        assertFalse(AlarmRelay.state.going!!.ordinary)
    }

    @Test
    fun aTestAlarmIsMarkedAsOne() {
        val m = testAlarm(AlertType.LOW)
        assertTrue(m.test)
        assertFalse(m.custom)
        assertFalse(m.ordinary)
        assertEquals("goes on", emptyList<Any>(), look())
    }

    // ------------------------------------------------------------------ the end

    @Test
    fun aSnoozeOnThePhoneIsToldAtOnce() {
        AlarmRelay.start(app)
        val m = alarm(AlertType.LOW)
        AlertActions.handle(low, null, 15)
        assertEquals(listOf(End(low, m.id)), messages())
        assertNull(AlarmRelay.state.going)
        assertEquals(emptyList<Any>(), look())
    }

    @Test
    fun aDismissalFromTheWatchIsToldToo() {
        AlarmRelay.start(app)
        val m = alarm(AlertType.HIGH)
        val at = now()
        WearAlertSync.onMessage(WearAlertAcknowledgement(high, false, at, at + 300_000L).encode())
        assertEquals(End(high, m.id), messages().last())
    }

    @Test
    fun anAcknowledgementOfAnotherKindEndsNothing() {
        AlarmRelay.start(app)
        alarm(AlertType.LOW)
        val at = now()
        WearAlertSync.onMessage(WearAlertAcknowledgement(high, true, at, at + 300_000L).encode())
        assertEquals(emptyList<Any>(), messages())
        assertNotNull(AlarmRelay.state.going)
    }

    @Test
    fun theReasonGoneEndsIt() {
        val m = alarm(AlertType.LOW)
        AlertStateTracker.resetState(AlertType.LOW)
        assertEquals(listOf(End(low, m.id)), look())
        assertEquals("its mark is still there", low, OngoingAlertTest.presented)
        assertEquals(emptyList<Any>(), look())
    }

    @Test
    fun anAlertSnoozedAheadOfTimeEndsOnTheWatchToo() {
        val m = alarm(AlertType.LOW)
        SnoozeManager.preemptiveSnooze(snoozeLow = true, snoozeHigh = false, durationMinutes = 30)
        assertTrue("upstream's alert itself goes on", OngoingAlert.isGoingOn(AlertType.LOW))
        assertEquals(listOf(End(low, m.id)), look())
        for (n in 1..3) assertEquals(emptyList<Any>(), look())
        // not even when nothing is remembered of it
        AlarmRelay.state.resetForTest()
        assertEquals(emptyList<Any>(), look())
        assertNull(AlarmRelay.state.going)
        // another alert is not its business
        assertEquals(high, alarm(AlertType.HIGH).kind)
    }

    @Test
    fun aTestSwitchedOffOnThePhoneEndsWithinSeconds() {
        // rung 4 minutes ago: an ordinary alarm is no longer looked at every 5 seconds
        val m = testAlarm(AlertType.LOW, now() - 4 * minute)
        AlarmRelay.onMessage(AlarmRelayMessages.PATH_GOT,
            AlarmRelayMessages.encodeGot(Got(AlarmRelayMessages.WHAT_ALARM, m.id, m.ringAtMs)), "w")
        pass(20)
        sentNow()
        OngoingAlertTest.presented = -1
        pass(5)
        assertEquals(listOf(End(low, m.id)), messages())
        alarm(AlertType.HIGH, now() - 4 * minute)
        pass(20)
        AlertStateTracker.resetState(AlertType.HIGH)
        sentNow()
        pass(10)
        assertTrue(messages().none { it is End })
    }

    @Test
    fun theSameAlarmNextTimeIsANewNumber() {
        val first = alarm(AlertType.LOW)
        AlertStateTracker.resetState(AlertType.LOW)
        look()
        val second = alarm(AlertType.LOW)
        assertTrue(second.id > first.id)
    }

    // ------------------------------------------------------------------ the sends

    @Test
    fun anAlarmGoesAgainUntilTheWatchGotIt() {
        val m = alarm(AlertType.LOW)
        pass(2)
        assertEquals(emptyList<Any>(), messages())
        pass(1)
        val again = messages().single() as Alarm
        assertEquals(m.id, again.id)
        assertEquals(m.ringAtMs, again.ringAtMs)
        assertTrue("stamped anew", again.sentAtMs > m.sentAtMs)
        pass(6)
        assertEquals(1, messages().size)
        // an answer about something else
        AlarmRelay.onMessage(AlarmRelayMessages.PATH_GOT,
            AlarmRelayMessages.encodeGot(Got(AlarmRelayMessages.WHAT_ALARM, m.id + 1, m.ringAtMs)), "w")
        pass(12)
        assertEquals(1, messages().size)
        assertTrue(AlarmRelay.onMessage(AlarmRelayMessages.PATH_GOT,
            AlarmRelayMessages.encodeGot(Got(AlarmRelayMessages.WHAT_ALARM, m.id, m.ringAtMs)), "w"))
        settle()
        pass(120)
        assertEquals(emptyList<Any>(), messages())
    }

    @Test
    fun anEndGoesAgainThreeTimes() {
        val m = alarm(AlertType.LOW)
        AlertStateTracker.resetState(AlertType.LOW)
        look()
        pass(300)
        assertEquals(List(3) { End(low, m.id) }, messages())
    }

    /** The last end was [ms] ago. */
    private fun endedAgo(ms: Long) = AlarmRelayState::class.java.getDeclaredField("endedAtMs").apply { isAccessible = true }
        .setLong(AlarmRelay.state, now() - ms)

    @Test
    fun anEndTheWatchDidNotHearGoesAtEveryLookForHalfAnHour() {
        val m = alarm(AlertType.LOW)
        AlertStateTracker.resetState(AlertType.LOW)
        look()
        pass(60)
        sentNow()
        for (n in 1..3) assertEquals(listOf(End(low, m.id)), look())
        endedAgo(29 * minute)
        assertEquals(listOf(End(low, m.id)), look())
        endedAgo(31 * minute)
        assertEquals(emptyList<Any>(), look())
        // heard
        endedAgo(minute)
        assertEquals(1, look().size)
        AlarmRelay.onMessage(AlarmRelayMessages.PATH_GOT,
            AlarmRelayMessages.encodeGot(Got(AlarmRelayMessages.WHAT_END, m.id, 0L)), "w")
        settle()
        assertEquals(emptyList<Any>(), look())
    }

    @Test
    fun aWatchThatCameBackIsToldTheEndItDidNotHear() {
        val m = alarm(AlertType.LOW)
        AlertStateTracker.resetState(AlertType.LOW)
        look()
        pass(60)
        sentNow()
        AlarmRelay.onWatchAppeared()
        assertEquals(listOf(End(low, m.id)), messages())
        // and by the clock again
        pass(3)
        assertEquals(listOf(End(low, m.id)), messages())
        endedAgo(31 * minute)
        AlarmRelay.onWatchAppeared()
        assertEquals(emptyList<Any>(), messages())
        endedAgo(minute)
        AlarmRelay.onMessage(AlarmRelayMessages.PATH_GOT,
            AlarmRelayMessages.encodeGot(Got(AlarmRelayMessages.WHAT_END, m.id, 0L)), "w")
        settle()
        AlarmRelay.onWatchAppeared()
        assertEquals(emptyList<Any>(), messages())
    }

    @Test
    fun aWatchThatCameBackIsToldAnAlarmGoingOn() {
        AlarmRelay.onWatchAppeared()
        assertEquals(emptyList<Any>(), messages())
        val m = alarm(AlertType.LOW)
        AlarmRelay.onWatchAppeared()
        assertEquals(m.id, (messages().single() as Alarm).id)
        // not one that rang long ago
        AlertStateTracker.resetState(AlertType.LOW)
        look()
        OngoingAlertTest.alertGoingOn(AlertType.HIGH)
        AlarmRelay.state.onRing(AlarmRelayState.Ring(high, null, false, now() - 31 * minute))
        AlarmRelay.onWatchAppeared()
        assertEquals(emptyList<Any>(), messages())
    }

    @Test
    fun aFailingTransportIsNoFailureOfTheAlarm() {
        AlarmRelay.transport = { _, _, _ -> throw IllegalStateException("made-up") }
        OngoingAlertTest.alertGoingOn(AlertType.LOW)
        val intent = window(AlertType.LOW)
        settle()
        assertEquals(AlarmActivity::class.java.name, intent.component?.className)
        assertNotNull(AlarmRelay.state.going)
    }

    // ------------------------------------------------------------------ the watch told again every 6 minutes

    @Test
    fun anAlarmStillGoingOnIsToldAgainUnderANewNumber() {
        val at = now() - AlarmRelayState.RECALL_MS + 2_000L
        val first = alarm(AlertType.LOW, at)
        assertEquals("not before", emptyList<Any>(), look())
        Thread.sleep(2_100L)
        val again = look().single() as Alarm
        assertTrue(again.id >= first.id + AlarmRelayState.RECALL_MS)
        assertEquals(again.id, again.ringAtMs)
        assertEquals("3,4", again.value)
        assertEquals(emptyList<Any>(), look())
        // and its end is the new number's
        AlertStateTracker.resetState(AlertType.LOW)
        assertEquals(listOf(End(low, again.id)), look())
    }

    @Test
    fun ourAlarmClockTellsItAgain() {
        val before = SystemClock.elapsedRealtime()
        alarm(AlertType.LOW, now() - 7 * minute)
        val wake = wakes().single()
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, wake.type)
        assertEquals(before + AlarmRelayState.RECALL_MS + 500L, wake.triggerAtTime)
        val intent = shadowOf(wake.operation).savedIntent
        assertEquals(AlarmRelayReceiver::class.java.name, intent.component?.className)
        AlarmRelayReceiver().onReceive(app, intent)
        assertTrue(messages().single() is Alarm)
        assertEquals("set anew", 1, wakes().size)
        assertTrue(org.robolectric.shadows.ShadowPowerManager.getLatestWakeLock().isHeld)
    }

    @Test
    fun ourAlarmClockIsSetAgainWhenTheQuietWindowTookTheVibration() {
        try {
            QuietWindow.startFor(app, 60 * minute, AlertDeliveryPolicy.QUIET_NOTIFICATION_ONLY)
            val m = alarm(AlertType.HIGH, now() - 7 * minute)
            assertTrue(m.quiet)
            pass(120)
            val before = SystemClock.elapsedRealtime()
            sentNow()
            AlarmRelayReceiver().onReceive(app, Intent())
            assertTrue("no vibration, no word", messages().none { (it as Alarm).id != m.id })
            assertEquals(before + AlarmRelayState.RECALL_MS + 500L, wakes().single().triggerAtTime)
        } finally {
            QuietWindow.end(app)
        }
    }

    @Test
    fun ourAlarmClockStopsForAKindUpstreamNeverEnds() {
        OngoingAlertTest.alertGoingOn(AlertType.RISING_FAST)
        AlarmRelay.state.onRing(AlarmRelayState.Ring(AlertType.RISING_FAST.id, null, false, now() - 31 * minute))
        AlarmRelayReceiver().onReceive(app, Intent())
        assertEquals(emptyList<Any>(), messages())
        assertNotNull(AlarmRelay.state.going)
        assertTrue(wakes().isEmpty())
    }

    @Test
    fun theEndTakesTheAlarmClockAway() {
        AlarmRelay.start(app)
        alarm(AlertType.LOW)
        assertEquals(1, wakes().size)
        AlertActions.handle(low, null, 15)
        settle()
        assertTrue(wakes().isEmpty())
        // one that comes all the same (or in a new process) does nothing
        sentNow()
        AlarmRelayReceiver().onReceive(app, Intent())
        AlarmRelay.resetForTest(null)
        AlarmRelayReceiver().onReceive(app, Intent())
        assertEquals(emptyList<Any>(), messages())
    }

    @Test
    fun theAlarmClocksReceiverIsDeclaredAndClosed() {
        val manifest = source("src/mobileMod/AndroidManifest.xml")
        val receiver = Regex("""<receiver\s+android:name="tk\.glucodata\.mod\.watch\.AlarmRelayReceiver"[\s\S]*?/>""").find(manifest)
        assertNotNull(receiver)
        assertTrue(receiver!!.value.contains("android:exported=\"false\""))
    }

    @Test
    fun aTestIsToldAgainForHalfAnHourOnly() {
        testAlarm(AlertType.LOW, now() - 7 * minute)
        assertTrue((look().single() as Alarm).test)
        // it began 31 minutes ago, whatever number it has now
        AlarmRelay.state.resetForTest()
        sentNow()
        AlarmRelay.state.onRing(AlarmRelayState.Ring(low, null, true, now() - 31 * minute))
        assertTrue(AlarmRelay.state.onRecall(now()))
        assertTrue(look().single() is End)
    }

    // ------------------------------------------------------------------ an alarm behind a signal loss

    /** The end of the last alarm was longer ago than the wait for the one behind it. */
    private fun waitOver() = AlarmRelayState::class.java.getDeclaredField("endedAtMs").apply { isAccessible = true }
        .setLong(AlarmRelay.state, now() - AlarmRelayState.RESUME_MS)

    private fun lowBehindALoss(): Alarm {
        AlarmRelay.start(app)
        val first = alarm(AlertType.LOW)
        OngoingAlertTest.presented = AlertType.LOSS.id
        window(AlertType.LOSS)
        assertEquals(AlertType.LOSS.id, (messages().last() as Alarm).kind)
        AlertActions.handle(AlertType.LOSS.id, null, 15)
        assertTrue(messages().last() is End)
        assertEquals("not at once", emptyList<Any>(), look())
        waitOver()
        return first
    }

    @Test
    fun theAlarmBehindASignalLossGoesOnAfterIt() {
        val first = lowBehindALoss()
        val again = look().single() as Alarm
        assertEquals(low, again.kind)
        assertTrue(again.id > first.id)
        assertEquals("3,4", again.value)
        // upstream shows it no more, its episode is alive: it goes on
        assertEquals(-1, OngoingAlertTest.presented)
        assertEquals(emptyList<Any>(), look())
        assertEquals(1, wakes().size)
        // to its acknowledgement
        val at = now()
        WearAlertSync.onMessage(WearAlertAcknowledgement(low, true, at, at + 300_000L).encode())
        assertEquals(End(low, again.id), messages().last())
    }

    @Test
    fun theAlarmBehindASignalLossEndsWithItsEpisode() {
        lowBehindALoss()
        val again = look().single() as Alarm
        AlertStateTracker.resetState(AlertType.LOW)
        assertEquals(listOf(End(low, again.id)), look())
    }

    @Test
    fun anAlarmStoppedBehindASignalLossStaysStopped() {
        lowBehindALoss()
        AlertActions.handle(low, null, 15)
        waitOver()
        assertEquals(emptyList<Any>(), look())
        assertNull(AlarmRelay.state.displaced)
    }

    @Test
    fun anAlarmWhoseReasonWentBehindASignalLossIsForgotten() {
        lowBehindALoss()
        AlertStateTracker.resetState(AlertType.LOW)
        assertEquals(emptyList<Any>(), look())
        assertNull(AlarmRelay.state.displaced)
    }

    // ------------------------------------------------------------------ the watch's question

    private fun ask(kind: Int, node: String = "w1"): Sent {
        assertTrue(AlarmRelay.onMessage(AlarmRelayMessages.PATH_ASK, AlarmRelayMessages.encodeAsk(Ask(kind)), node))
        return sentNow().last()
    }

    @Test
    fun withoutAnAlarmTheAnswerIsNoneToTheOneWhoAsked() {
        val before = now()
        val answer = ask(AlertType.PRE_LOW.id)
        val none = answer.message as None
        assertEquals(AlertType.PRE_LOW.id, none.kind)
        assertTrue(none.sentAtMs >= before)
        assertEquals("w1", answer.nodeId)
    }

    /** Fix B (25.12): without a fresh reading here the phone cannot know - no answer, the watch rings by itself. */
    @Test
    fun withoutAFreshReadingThePhoneDoesNotSayNoAlarm() {
        for (at in listOf(0L, now() - 6 * minute, now() + 2 * minute)) {
            AlarmRelay.lastReadingAt = { at }
            assertTrue(AlarmRelay.onMessage(AlarmRelayMessages.PATH_ASK, AlarmRelayMessages.encodeAsk(Ask(low)), "w1"))
            assertEquals(emptyList<Any>(), messages())
        }
        // a kind on pause here (our alert pause, upstream's snooze) is "no alarm" whatever the reading's age
        AlarmRelay.lastReadingAt = { 0L }
        SnoozeManager.preemptiveSnooze(snoozeLow = true, snoozeHigh = false, durationMinutes = 30)
        assertEquals(low, (ask(low).message as None).kind)
        AlertStateTracker.resetState(AlertType.LOW)
        SnoozeManager.clearSnooze(AlertType.LOW)
        // an alarm going on is still told whatever the reading's age
        val m = alarm(AlertType.LOW)
        assertEquals(m.id, (ask(AlertType.PRE_LOW.id).message as Alarm).id)
        // the limit is upstream's own "current reading" (5.5 min), a minute of clock slack ahead
        val t = 1_800_000_000_000L
        assertTrue(AlarmRelay.answersNoAlarm(t - tk.glucodata.Notify.glucosetimeout, t))
        assertFalse(AlarmRelay.answersNoAlarm(t - tk.glucodata.Notify.glucosetimeout - 1, t))
        assertTrue(AlarmRelay.answersNoAlarm(t + minute, t))
        assertFalse(AlarmRelay.answersNoAlarm(t + minute + 1, t))
        assertFalse(AlarmRelay.answersNoAlarm(0L, t))
    }

    @Test
    fun withAnAlarmTheAnswerIsTheAlarmWhateverKindWasAsked() {
        val m = alarm(AlertType.LOW)
        val answer = ask(AlertType.PRE_LOW.id, "w2")
        assertEquals("w2", answer.nodeId)
        assertEquals(m.id, (answer.message as Alarm).id)
        assertTrue(answer.message.sentAtMs > m.sentAtMs)
        // later than it every "none"
        AlertStateTracker.resetState(AlertType.LOW)
        assertTrue((ask(low).message as None).sentAtMs > answer.message.sentAtMs)
    }

    @Test
    fun theQuestionFindsAnAlarmNobodyToldAboutYet() {
        OngoingAlertTest.alertGoingOn(AlertType.HIGH)
        assertEquals(high, (ask(high).message as Alarm).kind)
    }

    @Test
    fun pathsThatAreNotOursAreLeftToOthers() {
        assertFalse(AlarmRelay.onMessage("/mod/snooze", ByteArray(3), "w"))
        // ours, but broken: taken and ignored
        for (path in listOf(AlarmRelayMessages.PATH_ASK, AlarmRelayMessages.PATH_GOT, AlarmRelayMessages.PATH_ACT)) {
            assertTrue(AlarmRelay.onMessage(path, byteArrayOf(7), "w"))
            assertTrue(AlarmRelay.onMessage(path, null, "w"))
        }
        assertEquals(emptyList<Any>(), messages())
    }

    // ------------------------------------------------------------------ the watch's buttons

    @Test
    fun theWatchStopsATestWithoutAcknowledgingTheRealAlert() {
        val m = testAlarm(AlertType.LOW)
        fromWatch(Act(m.id, AlarmRelayMessages.ACTION_SNOOZE, 25))
        assertEquals(listOf(End(low, m.id)), messages())
        assertTrue("stop" in OngoingAlertTest.AlarmSink.calls)
        assertTrue("notification" in OngoingAlertTest.AlarmSink.calls)
        assertTrue(acknowledgements().isEmpty())
        assertFalse(SnoozeManager.isSnoozed(AlertType.LOW))
        assertFalse(WearAlertSync.isSuppressed(low))
        assertFalse(AlertStateTracker.isManualTestActive(AlertType.LOW))
    }

    @Test
    fun theWatchMayAnswerTheNumberBefore() {
        val first = testAlarm(AlertType.LOW, now() - 7 * minute)
        val again = look().single() as Alarm
        assertTrue(again.id > first.id)
        fromWatch(Act(first.id - 1, AlarmRelayMessages.ACTION_DISMISS, 15))
        fromWatch(Act(again.id + 1, AlarmRelayMessages.ACTION_DISMISS, 15))
        assertEquals(emptyList<Any>(), messages())
        fromWatch(Act(first.id, AlarmRelayMessages.ACTION_DISMISS, 15))
        assertEquals(listOf(End(low, again.id)), messages())
    }

    @Test
    fun theWatchsWordAboutAnOrdinaryAlarmIsIgnored() {
        val m = alarm(AlertType.LOW)
        fromWatch(Act(m.id, AlarmRelayMessages.ACTION_SNOOZE, 25))
        assertEquals(emptyList<Any>(), messages())
        assertTrue(OngoingAlertTest.AlarmSink.calls.isEmpty())
        assertTrue(acknowledgements().isEmpty())
        assertNotNull(AlarmRelay.state.going)
    }

    @Test
    fun aLateWordOfTheWatchIsIgnored() {
        val m = testAlarm(AlertType.LOW)
        fromWatch(Act(m.id, AlarmRelayMessages.ACTION_SNOOZE, 25))
        sentNow()
        OngoingAlertTest.AlarmSink.calls.clear()
        // repeated, with a real alarm of the kind by now
        alarm(AlertType.LOW)
        fromWatch(Act(m.id, AlarmRelayMessages.ACTION_SNOOZE, 25))
        assertEquals(emptyList<Any>(), messages())
        assertTrue(acknowledgements().isEmpty())
        assertTrue(OngoingAlertTest.AlarmSink.calls.isEmpty())
    }

    // ------------------------------------------------------------------ upstream's alarm window is never harmed

    private fun hostInTheSlot(): Any? =
        AlarmActivityAccess::class.java.getDeclaredField("host").apply { isAccessible = true }.get(AlarmActivityAccess)

    @Test
    fun ourEntryGivesTheirOwnWindow() {
        assertSame(AlarmRelay.Host, hostInTheSlot())
        val ours = AlarmActivityAccess.newIntent(app)!!
        val theirs = MobileAlarmActivityHost.newAlarmActivityIntent(app)
        assertTrue(ours.filterEquals(theirs))
        assertEquals(theirs.flags, ours.flags)
        assertEquals(AlarmActivity::class.java.name, ours.component?.className)
    }

    @Test
    @Config(shadows = [BrokenRelay::class])
    fun ourFailureLeavesTheirWindowAsItIs() {
        val intent = AlarmRelay.Host.newAlarmActivityIntent(app)
        assertEquals(AlarmActivity::class.java.name, intent.component?.className)
        settle()
    }

    @Test
    fun anIntentWeCannotReadIsNoFailure() {
        OngoingAlertTest.alertGoingOn(AlertType.LOW)
        val intent = AlarmActivityAccess.newIntent(app)!!
        intent.putExtra("EXTRA_ALERT_TYPE_ID", "not a number").putExtra("EXTRA_RATE", "nor this")
        settle()
        assertEquals(emptyList<Any>(), messages())
    }

    @Test
    fun pushedOutOurEntryComesBackAtALook() {
        // their late start registers theirs again
        AlarmActivityAccess.register(MobileAlarmActivityHost)
        look()
        assertSame(AlarmRelay.Host, hostInTheSlot())
        assertEquals(emptyList<Any>(), messages())
        look()
        assertSame(AlarmRelay.Host, hostInTheSlot())
    }

    @Test
    fun aWatchThatDoesNotSayItTakesAlarmsIsToldAllTheSame() {
        // the Data Layer itself is not run here: the rule as it stands
        val relay = source("src/mobile/java/tk/glucodata/mod/watch/AlarmRelay.kt")
        val send = relay.substringAfter("private fun sendToWatches(").substringBefore("private fun reachable(")
        assertTrue(Regex("""reachable\(context, AlarmRelayMessages\.CAPABILITY_ALARM\)\.ifEmpty \{\s*reachable\(context, ModWatchMessages\.CAPABILITY_WATCH\)""")
            .containsMatchIn(send))
    }
}
