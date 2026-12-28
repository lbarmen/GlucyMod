package mod.watch.alarm

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import mod.watch.OngoingAlertTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowSystemClock
import tk.glucodata.WearAlertAcknowledgement
import tk.glucodata.WearAlertSync
import tk.glucodata.alerts.AlertActions
import tk.glucodata.alerts.AlertConfig
import tk.glucodata.alerts.AlertRuntimeManager
import tk.glucodata.alerts.AlertStateTracker
import tk.glucodata.alerts.AlertType
import tk.glucodata.mod.watch.AlarmRelayMessages
import tk.glucodata.mod.watch.ModWatchMessages
import tk.glucodata.mod.watch.ModWearListener
import tk.glucodata.mod.watch.PhoneBatteryStore
import tk.glucodata.mod.watch.PhoneLeads
import tk.glucodata.mod.watch.alarm.AlarmScreens
import tk.glucodata.mod.watch.alarm.ModAlarmStarter
import tk.glucodata.mod.watch.alarm.PhoneAlarm
import tk.glucodata.mod.watch.alarm.PhoneLead
import tk.glucodata.mod.watch.alarm.PhoneLeadRules
import tk.glucodata.mod.watch.alarm.PhoneLeadRules.Hold

/**
 * JugglucoNGmod, alarms together (build 43): the watch's own alarms wait for the phone's word - the rules
 * ([PhoneLeadRules]) and [PhoneLead] behind upstream's real `isSuppressed` and alert tracker. The question to the
 * phone, the timers and upstream's "look again" are recorded. Made-up times.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OngoingAlertTest.TestApplication::class,
    shadows = [OngoingAlertTest.AlarmSink::class, OngoingAlertTest.NativeSink::class, PhoneLeadTest.RuntimeSink::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class PhoneLeadTest {

    /** Upstream's alert calculation: only what [PhoneLead] asks of it, recorded. */
    @Implements(value = AlertRuntimeManager::class, isInAndroidSdk = false)
    class RuntimeSink {
        companion object {
            val calls = mutableListOf<String>()
        }

        @Implementation fun onAlertSnoozed(type: AlertType) { calls += "again:${type.name}" }
        @Implementation fun ensureMonitoring() { calls += "look" }
    }

    private lateinit var app: Context
    private lateinit var realAsk: (Context, Int) -> Unit
    private lateinit var realSchedule: (Long, () -> Unit) -> Unit
    private lateinit var realLastReading: () -> Long

    /** The kinds the phone was asked about. */
    private val asked = mutableListOf<Int>()

    /** The timers set: their delay and what they do. */
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()

    private val low = AlertType.LOW.id
    private val high = AlertType.HIGH.id

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        OngoingAlertTest.resetAlertState()
        forgetCooldowns()
        PhoneAlarm.resetForTest()
        PhoneBatteryStore.prefs(app).edit().clear().commit()
        RuntimeSink.calls.clear()
        realAsk = PhoneLead.ask
        realSchedule = PhoneLead.schedule
        realLastReading = PhoneLead.lastReadingAt
        // the rule about a dismissed loss stays out of the tests that are not about it
        PhoneLead.lastReadingAt = { PhoneLeadRules.UNKNOWN }
        PhoneLead.ask = { _, kind -> asked += kind }
        PhoneLead.schedule = { delay, task -> timers += delay to task }
        resetRules()
        PhoneLead.start(app)
    }

    @After
    fun tearDown() {
        PhoneLeads.register(null)
        PhoneLead.ask = realAsk
        PhoneLead.schedule = realSchedule
        PhoneLead.lastReadingAt = realLastReading
        resetRules()
        PhoneAlarm.resetForTest()
        forgetCooldowns()
        OngoingAlertTest.resetAlertState()
    }

    /** The questions of the test before. */
    private fun resetRules() {
        for (name in listOf("questions", "released", "series")) {
            (PhoneLeadRules::class.java.getDeclaredField(name).apply { isAccessible = true }
                .get(PhoneLead.rules) as MutableMap<*, *>).clear()
        }
        PhoneLead.rules.restore(0L)
    }

    /** Upstream's pause after a firing outlives their own reset. */
    private fun forgetCooldowns() {
        val field = AlertStateTracker::class.java.getDeclaredField("cooldownUntilTime").apply { isAccessible = true }
        (field.get(AlertStateTracker) as MutableMap<*, *>).clear()
    }

    private fun now() = System.currentTimeMillis()

    private fun phoneLeads() = PhoneLead.onSign(true, now(), null)

    /** The timers set for [delayMs] run (once). */
    private fun run(delayMs: Long) {
        val due = timers.filter { it.first == delayMs }
        timers.removeAll(due)
        due.forEach { it.second() }
    }

    private fun wants(type: AlertType): Boolean = AlertStateTracker.shouldTrigger(type, AlertConfig(type))

    private fun fromPhone(message: AlarmRelayMessages.Message) {
        assertTrue(PhoneAlarm.onMessage(app, AlarmRelayMessages.encode(message), null))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun none(kind: Int) = AlarmRelayMessages.None(kind, now())

    private fun alarm(kind: Int, at: Long = now() - 1_000L) = AlarmRelayMessages.Alarm(
        kind, at, at, at, test = false, custom = false, quiet = true, snoozeMinutes = 15, rate = 0f, value = "3,4", text = "")

    // ------------------------------------------------------------------ the rules

    private val t = 1_800_000_000_000L
    private val minute = 60_000L
    private val rules = PhoneLeadRules()

    private fun holds(kind: Int = low, nowMs: Long = t, elapsedMs: Long = 1_000_000L, ringsHere: Boolean = false) =
        rules.holds(kind, nowMs, elapsedMs, ringsHere)

    private fun ask(hold: Hold): Int = (hold as Hold.Ask).id

    @Test
    fun withoutTheMarkTheWatchAlarmsByItself() {
        assertEquals(Hold.No, holds())
        rules.restore(0L)
        assertEquals(Hold.No, holds())
        assertFalse(rules.leads(t))
    }

    @Test
    fun withTheMarkTheAlarmIsHeldAndThePhoneAskedOnceIn5Minutes() {
        rules.onSign(true, t)
        val first = ask(holds())
        assertTrue(rules.waits(low, first))
        assertEquals(Hold.Yes, holds(elapsedMs = 1_000_000L + 15_000L))
        assertEquals(Hold.Yes, holds(elapsedMs = 1_000_000L + PhoneLeadRules.ASK_GAP_MS - 1))
        // another kind - a question of its own
        val other = ask(holds(kind = high))
        assertTrue(other != first)
        val again = ask(holds(elapsedMs = 1_000_000L + PhoneLeadRules.ASK_GAP_MS))
        assertTrue(again != first)
        assertFalse(rules.waits(low, first))
        assertTrue(rules.waits(low, again))
    }

    @Test
    fun theMarkHolds30Minutes() {
        rules.onSign(true, t)
        assertTrue(rules.leads(t + PhoneLeadRules.LEAD_MS))
        assertFalse(rules.leads(t + PhoneLeadRules.LEAD_MS + 1))
        assertEquals(Hold.No, holds(nowMs = t + 31 * minute))
        assertNotNull(ask(holds(nowMs = t + 30 * minute)))
        // the watch's clock was set back: a little - it holds, more - the mark is from nowhere
        assertTrue(rules.leads(t - PhoneLeadRules.CLOCK_SLACK_MS))
        assertFalse(rules.leads(t - PhoneLeadRules.CLOCK_SLACK_MS - 1))
    }

    @Test
    fun aMessageWithoutTheMarkEndsIt() {
        rules.onSign(true, t)
        ask(holds())
        rules.onSign(false, t + minute)
        assertEquals(Hold.No, holds(nowMs = t + minute))
    }

    @Test
    fun aRestartOfTheWatchsProcessKeepsTheMark() {
        rules.restore(t - 10 * minute)
        ask(holds())
        val old = PhoneLeadRules().also { it.restore(t - 40 * minute) }
        assertEquals(Hold.No, old.holds(low, t, 5_000L, false))
    }

    @Test
    fun noAnswerLetsTheKindGoFor10Minutes() {
        rules.onSign(true, t)
        val id = ask(holds(elapsedMs = 0L))
        assertTrue(rules.onTimeout(low, id, 30_000L))
        assertFalse("told once", rules.onTimeout(low, id, 30_000L))
        assertEquals(Hold.No, holds(elapsedMs = 30_000L))
        assertEquals(Hold.No, holds(elapsedMs = 30_000L + PhoneLeadRules.RELEASE_MS - 1))
        // only that kind
        ask(holds(kind = high, elapsedMs = 31_000L))
        // and then it is asked again
        ask(holds(elapsedMs = 30_000L + PhoneLeadRules.RELEASE_MS))
    }

    @Test
    fun anAnswerInTimeKeepsItHeld() {
        rules.onSign(true, t)
        val id = ask(holds(elapsedMs = 0L))
        rules.onNoAlarm(low)
        assertFalse(rules.waits(low, id))
        assertFalse(rules.waitsForAny())
        assertFalse(rules.onTimeout(low, id, 30_000L))
        assertEquals(Hold.Yes, holds(elapsedMs = 31_000L))
        // after 5 minutes still wanted: asked again
        ask(holds(elapsedMs = PhoneLeadRules.ASK_GAP_MS))
    }

    @Test
    fun theAnswerAboutOneKindIsNotAboutAnother() {
        rules.onSign(true, t)
        val id = ask(holds(elapsedMs = 0L))
        val other = ask(holds(kind = high, elapsedMs = 0L))
        rules.onNoAlarm(high)
        assertTrue(rules.waitsForAny())
        assertFalse(rules.onTimeout(high, other, 30_000L))
        assertTrue(rules.onTimeout(low, id, 30_000L))
    }

    @Test
    fun thePhoneBackHoldsTheKindAgain() {
        rules.onSign(true, t)
        val id = ask(holds(elapsedMs = 0L))
        rules.onTimeout(low, id, 30_000L)
        rules.onNoAlarm(low)
        ask(holds(elapsedMs = 40_000L))
        val second = ask(holds(kind = high, elapsedMs = 40_000L))
        rules.onTimeout(high, second, 70_000L)
        assertEquals(Hold.No, holds(kind = high, elapsedMs = 71_000L))
        rules.onPhoneAlive()
        assertTrue(holds(kind = high, elapsedMs = 72_000L) is Hold.Ask)
        assertEquals(Hold.Yes, holds(elapsedMs = 72_000L)) // low: asked and answered
    }

    @Test
    fun anOldQuestionsTimerDoesNothing() {
        rules.onSign(true, t)
        val old = ask(holds(elapsedMs = 0L))
        rules.onNoAlarm(low)
        val new = ask(holds(elapsedMs = PhoneLeadRules.ASK_GAP_MS))
        assertFalse(rules.onTimeout(low, old, PhoneLeadRules.ASK_GAP_MS + 1))
        assertTrue(rules.waits(low, new))
    }

    @Test
    fun thePhonesAlarmOfTheKindHereNeedsNoQuestion() {
        rules.onSign(true, t)
        assertEquals(Hold.Yes, holds(ringsHere = true))
        assertFalse(rules.waitsForAny())
    }

    @Test
    fun aQuestionThatCouldNotBeAskedIsAskedNextTime() {
        rules.onSign(true, t)
        val id = ask(holds())
        rules.drop(low, id + 1)
        assertEquals(Hold.Yes, holds())
        rules.drop(low, id)
        ask(holds())
    }

    @Test
    fun aClockSinceBootThatStartedAnewAsks() {
        rules.onSign(true, t)
        ask(holds(elapsedMs = 1_000_000L))
        ask(holds(elapsedMs = 5_000L))
    }

    @Test
    fun aDismissalWithinTheSeriesOfOffersHoldsWithoutAQuestion() {
        rules.onSign(true, t)
        val offered = AlertType.MISSED_READING.id
        fun offer(elapsedMs: Long, dismissedAt: Long) = rules.holds(offered, t + elapsedMs, elapsedMs, false, dismissedAt)
        // dismissed before the series: of another one
        val id = ask(offer(0L, dismissedAt = t - 1))
        rules.onTimeout(offered, id, 30_000L)
        assertEquals(Hold.No, offer(45_000L, t - 1))
        // dismissed within it: held, let go or not, and never asked about
        val dismissed = t + 50_000L
        for (step in 4..240) assertEquals("$step", Hold.Yes, offer(step * 15_000L, dismissed).also { rules.onSign(true, t + step * 15_000L) })
        assertFalse(rules.waitsForAny())
        // a pause in the offers as long as the gap: a new one
        val later = 240 * 15_000L + PhoneLeadRules.SERIES_GAP_MS
        rules.onSign(true, t + later)
        ask(offer(later, dismissed))
        // a little shorter: the same one
        assertEquals(Hold.Yes, offer(later + PhoneLeadRules.SERIES_GAP_MS - 1, t + later))
    }

    @Test
    fun aDismissalOfAnotherKindOfAlertIsAskedAboutAsBefore() {
        rules.onSign(true, t)
        for (type in AlertType.settingsEntries.filter { it.id !in PhoneLeadRules.OFFERED_ON }) {
            assertTrue(type.name, rules.holds(type.id, t, 0L, false, t + 1) is Hold.Ask)
        }
        assertEquals(listOf(AlertType.MISSED_READING, AlertType.PERSISTENT_HIGH, AlertType.SENSOR_EXPIRY,
            AlertType.FALLING_FAST, AlertType.RISING_FAST).map { it.id }.toSet(), PhoneLeadRules.OFFERED_ON)
    }

    /** Build 52: a loss dismissed after the last reading is the same silence of the sensor until a reading comes. */
    @Test
    fun aDismissedLossIsHeldUntilAReadingComes() {
        assertEquals(setOf(AlertType.LOSS.id, AlertType.MISSED_READING.id), PhoneLeadRules.NO_READINGS)
        val step = 6 * 60_000L // upstream looks at a loss again every ~6 minutes: each look is a series of its own
        for (kind in PhoneLeadRules.NO_READINGS) {
            val r = PhoneLeadRules()
            val reading = t - 20 * 60_000L
            fun look(n: Int, dismissedAt: Long, readingAt: Long): Hold {
                r.onSign(true, t + n * step)
                return r.holds(kind, t + n * step, n * step, false, dismissedAt, readingAt)
            }
            // not dismissed yet: asked; no answer - let go
            val id = ask(look(0, 0L, reading))
            assertTrue(r.onTimeout(kind, id, PhoneLeadRules.ANSWER_MS))
            // dismissed since that reading: held for hours, let go before or not, and nobody is asked
            for (n in 1..40) assertEquals("$kind $n", Hold.Yes, look(n, t + 60_000L, reading))
            assertFalse(r.waitsForAny())
            // dismissed at the very time of the reading - after it
            assertEquals(Hold.Yes, look(41, t + 60_000L, t + 60_000L))
            // a reading since, whoever read it: another loss, asked about
            ask(look(42, t + 60_000L, t + 60_001L))
            // the time of the last reading unknown: as before
            assertTrue(look(44, t + 60_000L, PhoneLeadRules.UNKNOWN) !is Hold.No)
            ask(look(46, t + 60_000L, PhoneLeadRules.UNKNOWN))
            // a day without data: their code knows no reading any more - the same silence still. Never dismissed: asked
            for (n in 260..264) assertEquals("$kind $n", Hold.Yes, look(n, t + 60_000L, 0L))
            ask(look(266, 0L, 0L))
        }
        // an alert about the glucose itself is asked about whatever was dismissed: the phone may not see what the watch sees
        for (type in AlertType.settingsEntries.filter { it.id !in PhoneLeadRules.NO_READINGS && it.id !in PhoneLeadRules.OFFERED_ON }) {
            val r = PhoneLeadRules().apply { onSign(true, t) }
            assertTrue(type.name, r.holds(type.id, t, 0L, false, t - 1, t - 2) is Hold.Ask)
        }
        // the phone does not lead: the watch alarms by itself
        assertEquals(Hold.No, PhoneLeadRules().holds(AlertType.LOSS.id, t, 0L, false, t - 1, t - 2))
    }

    @Test
    fun withoutTheMarkADismissalHoldsNothing() {
        rules.holds(AlertType.MISSED_READING.id, t, 0L, false)
        assertEquals(Hold.No, rules.holds(AlertType.MISSED_READING.id, t, 1_000L, false, t + 1))
    }

    // ------------------------------------------------------------------ behind upstream's own check

    @Test
    fun anOlderPhoneLeavesTheWatchsAlarmsAlone() {
        assertFalse(WearAlertSync.isSuppressed(low))
        assertTrue(wants(AlertType.LOW))
        assertTrue(timers.isEmpty())
        PhoneLead.onSign(false, now(), null)
        assertFalse(WearAlertSync.isSuppressed(low))
        assertTrue(asked.isEmpty())
    }

    @Test
    fun theWatchsAlarmIsHeldAndThePhoneAsked() {
        phoneLeads()
        assertFalse(wants(AlertType.LOW))
        assertEquals(listOf(0L, 10_000L, 20_000L, PhoneLeadRules.ANSWER_MS), timers.map { it.first })
        assertTrue("not under upstream's locks", asked.isEmpty())
        run(0L)
        assertEquals(listOf(low), asked)
        // delivery asks as well, a loss and the next readings too: one question
        assertTrue(WearAlertSync.isSuppressed(low))
        assertFalse(wants(AlertType.LOW))
        assertEquals(3, timers.size)
        assertFalse(AlertStateTracker.isEpisodeActive(AlertType.LOW))
        assertTrue(RuntimeSink.calls.isEmpty())
    }

    @Test
    fun theQuestionIsRepeatedWhileThereIsNoAnswer() {
        phoneLeads()
        WearAlertSync.isSuppressed(low)
        run(0L); run(10_000L); run(20_000L)
        assertEquals(listOf(low, low, low), asked)
        asked.clear()
        ShadowSystemClock.advanceBy(Duration.ofMinutes(6))
        WearAlertSync.isSuppressed(low)
        run(0L)
        fromPhone(none(low))
        run(10_000L); run(20_000L)
        assertEquals(listOf(low), asked)
    }

    @Test
    fun noAnswerIn30SecondsTheWatchsAlarmComesOnceAndNotAfterItsButton() {
        phoneLeads()
        assertFalse(wants(AlertType.LOW))
        run(0L)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        run(PhoneLeadRules.ANSWER_MS)
        // upstream's episode is to be told, and looked at now
        assertEquals(listOf("again:LOW", "look"), RuntimeSink.calls)
        assertFalse(WearAlertSync.isSuppressed(low))
        // the three questions upstream asks on the way to one alarm
        assertTrue(wants(AlertType.LOW))
        assertFalse(WearAlertSync.isSuppressed(low))
        assertTrue(wants(AlertType.LOW))
        assertTrue(AlertStateTracker.onAlertTriggered(AlertType.LOW))
        // it has fired: no more
        assertFalse(wants(AlertType.LOW))
        // its button on the watch: silent again, and nothing is asked about it
        AlertActions.handle(low, null, 15)
        timers.clear()
        assertTrue(WearAlertSync.isSuppressed(low))
        assertFalse(wants(AlertType.LOW))
        ShadowSystemClock.advanceBy(Duration.ofMinutes(11))
        assertTrue(WearAlertSync.isSuppressed(low))
        assertTrue(timers.isEmpty())
        assertEquals("looked at once", 1, RuntimeSink.calls.count { it == "look" })
    }

    @Test
    fun noAnswerAfterADismissalIsStillSilent() {
        phoneLeads()
        wants(AlertType.HIGH)
        run(0L)
        // dismissed on the phone while the watch waits: upstream's own silence
        AlertActions.handle(high, null, null)
        run(PhoneLeadRules.ANSWER_MS)
        assertTrue(WearAlertSync.isSuppressed(high))
        assertFalse(wants(AlertType.HIGH))
    }

    @Test
    fun noAlarmInAnswerKeepsTheWatchSilent() {
        phoneLeads()
        assertFalse(wants(AlertType.LOW))
        run(0L)
        fromPhone(none(low))
        run(PhoneLeadRules.ANSWER_MS)
        assertTrue(RuntimeSink.calls.isEmpty())
        assertTrue(WearAlertSync.isSuppressed(low))
        assertFalse(wants(AlertType.LOW))
    }

    @Test
    fun theEndOfAnAlarmIsNoAnswer() {
        phoneLeads()
        wants(AlertType.LOW)
        fromPhone(AlarmRelayMessages.End(high, now()))
        run(PhoneLeadRules.ANSWER_MS)
        assertEquals(listOf("again:LOW", "look"), RuntimeSink.calls)
        assertFalse(WearAlertSync.isSuppressed(low))
    }

    @Test
    fun anAlarmOfThePhonesHereIsTheAnswer() {
        phoneLeads()
        wants(AlertType.LOW)
        wants(AlertType.HIGH)
        fromPhone(alarm(high))
        run(PhoneLeadRules.ANSWER_MS)
        assertTrue(RuntimeSink.calls.isEmpty())
        assertTrue(WearAlertSync.isSuppressed(low))
        assertTrue(WearAlertSync.isSuppressed(high))
    }

    @Test
    fun anAlarmOverHereAlreadyIsNoAnswer() {
        val at = now() - 1_000L
        fromPhone(AlarmRelayMessages.End(high, at))
        phoneLeads()
        wants(AlertType.LOW)
        fromPhone(alarm(high, at)) // late on its way
        run(PhoneLeadRules.ANSWER_MS)
        assertEquals(listOf("again:LOW", "look"), RuntimeSink.calls)
    }

    @Test
    fun aDismissalOnThePhoneHoldsAnAlarmOfferedOnAndASnoozeDoesNot() {
        // upstream offers these kinds every 15 s; dismissed on the phone, their silence here lasts only some minutes
        val kind = AlertType.PERSISTENT_HIGH
        phoneLeads()
        assertFalse(wants(kind))
        val acks = app.getSharedPreferences("wear_alert_ack", 0)
        fun acknowledged(snoozed: Boolean, at: Long = now() + 1, until: Long = at + 1) =
            assertTrue(acks.edit().putLong("at_${kind.id}", at).putLong("until_${kind.id}", until)
                .putBoolean("snoozed_${kind.id}", snoozed).commit())
        // the few minutes are over ("until" is past), and so are the 5 between two questions
        acknowledged(snoozed = false)
        Thread.sleep(20L)
        timers.clear()
        pass(8)
        assertTrue(WearAlertSync.isSuppressed(kind.id))
        assertTrue("not asked", timers.isEmpty())
        // a snooze that is over: upstream wants it told again, so it is asked about
        acknowledged(snoozed = true)
        Thread.sleep(20L)
        assertTrue(WearAlertSync.isSuppressed(kind.id))
        assertEquals(4, timers.size)
        // a cancellation is no dismissal
        run(PhoneLeadRules.ANSWER_MS)
        acknowledged(snoozed = false, until = acks.getLong("at_${kind.id}", 0L))
        assertFalse(WearAlertSync.isSuppressed(kind.id))
        // let go as it is: the dismissal holds it all the same
        acknowledged(snoozed = false)
        Thread.sleep(20L)
        assertTrue(WearAlertSync.isSuppressed(kind.id))
        // the series is over: the dismissal was of the one before
        ShadowSystemClock.advanceBy(Duration.ofMinutes(3))
        timers.clear()
        Thread.sleep(20L)
        resetQuestions()
        assertTrue(WearAlertSync.isSuppressed(kind.id))
        assertEquals("asked again", 4, timers.size)
    }

    /** Build 52, behind upstream's own question (`Notify.lossofsignalalarm` asks `isSuppressed`): the owner's case. */
    @Test
    fun aLossDismissedOnThePhoneDoesNotComeBackFromTheWatch() {
        val loss = AlertType.LOSS.id
        val lastReading = now() - 20 * 60_000L
        PhoneLead.lastReadingAt = { lastReading }
        phoneLeads()
        val acks = app.getSharedPreferences("wear_alert_ack", 0)
        fun acknowledged(snoozed: Boolean) {
            val at = now() - 1_000L
            // its five minutes (or the snooze) are over
            assertTrue(acks.edit().putLong("at_$loss", at).putLong("until_$loss", at + 1)
                .putBoolean("snoozed_$loss", snoozed).commit())
        }
        acknowledged(snoozed = false)
        assertTrue(WearAlertSync.isSuppressed(loss))
        assertTrue("the phone is not asked: it would not answer without a fresh reading", timers.isEmpty())
        // the sensor came back and is lost again: the phone is asked, and without an answer the watch alarms
        PhoneLead.lastReadingAt = { now() }
        assertTrue(WearAlertSync.isSuppressed(loss))
        assertEquals(4, timers.size)
        run(PhoneLeadRules.ANSWER_MS)
        assertFalse(WearAlertSync.isSuppressed(loss))
        // a snooze asks to be told again: as before, the watch does it when the phone says nothing
        resetQuestions()
        timers.clear()
        PhoneLead.lastReadingAt = { lastReading }
        acknowledged(snoozed = true)
        assertTrue(WearAlertSync.isSuppressed(loss))
        assertEquals(4, timers.size)
        run(PhoneLeadRules.ANSWER_MS)
        assertFalse(WearAlertSync.isSuppressed(loss))
        // our reading of the time fails: as before
        resetQuestions()
        timers.clear()
        PhoneLead.lastReadingAt = { throw IllegalStateException("made-up") }
        acknowledged(snoozed = false)
        assertTrue(WearAlertSync.isSuppressed(loss))
        assertEquals(4, timers.size)
    }

    @Test
    fun theSilenceOfADismissalIsPartOfTheSeries() {
        // while "until" lasts upstream's own check answers: the series must not break over it
        val kind = AlertType.MISSED_READING
        phoneLeads()
        wants(kind)
        val at = now() + 1
        app.getSharedPreferences("wear_alert_ack", 0).edit().putLong("at_${kind.id}", at)
            .putLong("until_${kind.id}", at + 600).putBoolean("snoozed_${kind.id}", false).commit()
        timers.clear()
        Thread.sleep(20L)
        pass(6)
        assertTrue(timers.isEmpty())
        Thread.sleep(700L) // its time is over
        assertTrue(WearAlertSync.isSuppressed(kind.id))
        assertTrue("not asked", timers.isEmpty())
    }

    /** [minutes] of upstream's offers every 15 s. */
    private fun pass(minutes: Int) {
        val kinds = listOf(AlertType.PERSISTENT_HIGH.id, AlertType.MISSED_READING.id)
        repeat(minutes * 4) {
            ShadowSystemClock.advanceBy(Duration.ofSeconds(15))
            kinds.filter { PhoneLead.rules.known(it) }.forEach { assertTrue(WearAlertSync.isSuppressed(it)) }
        }
    }

    /** A kind this test offered already. */
    private fun PhoneLeadRules.known(kind: Int): Boolean =
        (PhoneLeadRules::class.java.getDeclaredField("series").apply { isAccessible = true }.get(this) as Map<*, *>).containsKey(kind)

    private fun resetQuestions() = listOf("questions", "released").forEach {
        (PhoneLeadRules::class.java.getDeclaredField(it).apply { isAccessible = true }.get(PhoneLead.rules) as MutableMap<*, *>).clear()
    }

    @Test
    fun theLostPhoneComingBackHoldsTheAlarmsAgain() {
        phoneLeads()
        wants(AlertType.LOW)
        run(PhoneLeadRules.ANSWER_MS)
        assertFalse(WearAlertSync.isSuppressed(low))
        timers.clear()
        fromPhone(none(low))
        assertTrue(WearAlertSync.isSuppressed(low))
        assertEquals(4, timers.size) // a new question
    }

    @Test
    fun anAlertSnoozedAlreadyIsNotAskedAbout() {
        phoneLeads()
        AlertActions.handle(low, null, 25)
        assertTrue(WearAlertSync.isSuppressed(low))
        assertFalse(wants(AlertType.LOW))
        assertTrue(timers.isEmpty())
        // silenced by the phone
        val at = now()
        WearAlertSync.onMessage(WearAlertAcknowledgement(high, false, at, at + 300_000L).encode())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(WearAlertSync.isSuppressed(high))
        assertTrue(timers.isEmpty())
    }

    @Test
    fun everyStandardKindIsHeld() {
        phoneLeads()
        for (type in AlertType.settingsEntries) assertTrue(type.name, WearAlertSync.isSuppressed(type.id))
        run(0L)
        assertEquals(AlertType.settingsEntries.map { it.id }, asked)
    }

    @Test
    fun aMissedReadingAlarmLetGoIsNotUpstreamsGlucoseEpisode() {
        // upstream looks at it again by itself; their calls are harmless for it (they ignore the kind)
        phoneLeads()
        WearAlertSync.isSuppressed(AlertType.MISSED_READING.id)
        run(PhoneLeadRules.ANSWER_MS)
        assertFalse(WearAlertSync.isSuppressed(AlertType.MISSED_READING.id))
        assertEquals(listOf("again:MISSED_READING", "look"), RuntimeSink.calls)
    }

    @Test
    fun theProcessStartPutsTheGateInPlaceWithOrWithoutATrialBuild() {
        PhoneLeads.register(null)
        assertTrue(Robolectric.buildContentProvider(ModAlarmStarter::class.java).create().get().onCreate())
        AlarmScreens.resetForTest()
        phoneLeads()
        assertTrue(WearAlertSync.isSuppressed(low))
    }

    // ------------------------------------------------------------------ the mark in the phone's messages

    private fun tick(leads: Boolean, sentAt: Long) = ModWatchMessages.encodeTick(
        ModWatchMessages.Tick(70, false, sentAt, ModWatchMessages.REASON_IOB, null, leads))

    private fun keptMark(): Long = PhoneBatteryStore.prefs(app).getLong("phone_leads_at", -1L)

    @Test
    fun aTickWithTheMarkIsKeptForTheNextProcess() {
        val at = now()
        assertTrue(ModWearListener.handle(app, ModWatchMessages.PATH_TICK, tick(true, at), at))
        assertTrue(PhoneLead.rules.leads(at))
        assertEquals(at, keptMark())
        // a new process: the mark is there before the first message
        PhoneLead.rules.restore(0L)
        PhoneLead.start(app)
        assertTrue(PhoneLead.rules.leads(at + 29 * minute))
        assertTrue(WearAlertSync.isSuppressed(low))
        // the phone went back to an older version
        assertTrue(ModWearListener.handle(app, ModWatchMessages.PATH_TICK, tick(false, at + minute), at + minute))
        assertFalse(PhoneLead.rules.leads(at + minute))
        assertEquals(0L, keptMark())
        assertFalse(WearAlertSync.isSuppressed(high))
    }

    @Test
    fun aForecastWithTheMarkCountsToo() {
        val at = now()
        val bytes = ModWatchMessages.encodeForecast(ModWatchMessages.Forecast(
            ModWatchMessages.FORECAST_OFF, at, true, ModWatchMessages.LANE_AUTO, emptyList(), null, true))
        ModWearListener.handle(app, ModWatchMessages.PATH_FORECAST, bytes, at)
        assertTrue(PhoneLead.rules.leads(at))
    }
}
