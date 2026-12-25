package mod.pumpbt

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.provider.Settings
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowAlarmManager
import tk.glucodata.mod.aod.ModAodMarks
import tk.glucodata.mod.carelink.CareLinkClock
import tk.glucodata.mod.carelink.CareLinkNotifier
import tk.glucodata.mod.carelink.PumpSourceSwitch
import tk.glucodata.mod.notify.ModTopNotify
import tk.glucodata.mod.pumpbt.FrontHelper
import tk.glucodata.mod.pumpbt.FrontLook
import tk.glucodata.mod.pumpbt.ModBtHelper
import tk.glucodata.mod.pumpbt.ModBtHelperRules
import tk.glucodata.mod.pumpbt.PumpBtAlert
import tk.glucodata.mod.pumpbt.PumpBtAlertKind
import tk.glucodata.mod.pumpbt.PumpBtFront
import tk.glucodata.mod.pumpbt.PumpBtJournal
import tk.glucodata.mod.pumpbt.PumpBtLinkState
import tk.glucodata.mod.pumpbt.PumpBtNotifier
import tk.glucodata.mod.pumpbt.PumpBtSource
import tk.glucodata.mod.pumpbt.PumpBtStage
import tk.glucodata.mod.pumpbt.PumpBtWindow
import tk.glucodata.mod.pumpbt.PumpFrontCall
import tk.glucodata.mod.pumpbt.PumpFrontCallReceiver
import tk.glucodata.mod.pumpbt.PumpHands
import java.io.File
import java.time.Duration

/**
 * JugglucoNGmod, build 48: the call of the person to another app's Bluetooth server in front of ours - silent while the
 * helper goes first, then a sound every minute on its own alarm, also after a swipe; the buttons; the pause, also through
 * the death of the process; its end by itself. The helper's count of restarts in its file, the pump notifications'
 * channels, the AOD's mark. Made-up times only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PumpFrontCallTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
    private val prefs get() = app.getSharedPreferences("mod_pumpbt_front", Context.MODE_PRIVATE)
    private val dir get() = File(app.noBackupFilesDir, "mod-pumpbt")

    private val sec = 1_000L
    private val min = 60_000L
    private var now = 1_800_000_000_000L
    private var elapsed = 50_000_000L
    private var on = true
    private var present = false
    private var helper = FrontHelper(installed = false)
    private var restarts = 0
    private var begun = 0
    private val troubles = mutableListOf<ModBtHelperRules.Fail>()

    private val ready = FrontHelper(installed = true)
    private val front = PumpBtFront(sinceMs = 1_000L, ourHandle = 161, firstAppHandle = 134)

    @Before
    fun setUp() {
        dir.deleteRecursively()
        PumpBtSource.resetForTest()
        prefs.edit().clear().commit()
        nm.cancelAll()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        PumpBtJournal.init(app)
        PumpBtJournal.clear(null)
        hooks()
    }

    @After
    fun tearDown() {
        PumpBtSource.resetForTest()
        PumpSourceSwitch.override = null
        CareLinkClock.now = { System.currentTimeMillis() }
        shadowOf(Looper.getMainLooper()).idle()
        nm.cancelAll()
        dir.deleteRecursively()
    }

    private fun hooks() {
        PumpSourceSwitch.override = { on }
        CareLinkClock.now = { now }
        PumpFrontCall.elapsed = { elapsed }
        PumpFrontCall.helper = { helper }
        PumpFrontCall.pumpPresent = { present }
        PumpFrontCall.begins = { begun++ }
        PumpFrontCall.tellTrouble = { _, f -> troubles += f }
        PumpFrontCall.restart = {
            restarts++
            helper = helper.copy(restarting = true)
            true
        }
    }

    /** The process dies: only the preferences and the notification stay. */
    private fun processDies() {
        PumpBtSource.resetForTest()
        hooks()
    }

    private fun settle() = PumpFrontCall.awaitForTest()

    private fun publish(f: PumpBtFront?) {
        PumpBtSource.linkPublishedForTest(app, PumpBtLinkState(running = true, stage = PumpBtStage.WAITING, front = f))
        settle()
    }

    private fun check() {
        PumpFrontCall.check(app)
        settle()
    }

    private fun judgedFirst() {
        publish(null)
        PumpFrontCall.judged(app, foreign = false)
        settle()
    }

    private fun pass(ms: Long) {
        now += ms
        elapsed += ms
    }

    /** [ms] later the alarm's round comes. */
    private fun tick(ms: Long = 60 * sec) {
        pass(ms)
        press(PumpFrontCall.ACTION_TICK)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(PumpFrontCall.AFTER_RECHECK_MS))
        settle()
    }

    private fun press(action: String) {
        PumpFrontCallReceiver().onReceive(app, Intent(action))
        settle()
    }

    /** The main thread's delayed messages of [ms] come due (the made-up clocks stand). */
    private fun main(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        settle()
    }

    private val shown: Notification?
        get() = nm.activeNotifications.firstOrNull { it.id == PumpBtNotifier.id(PumpBtAlertKind.FOREIGN_SERVER) }?.notification
    private val title get() = shown?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    private val text get() = shown?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
    private val buttons get() = shown?.actions.orEmpty().map { it.title.toString() }
    private val rings get() = prefs.getInt("rings", 0)

    private fun sounds(n: Notification) =
        n.groupAlertBehavior == Notification.GROUP_ALERT_ALL && n.flags and Notification.FLAG_ONLY_ALERT_ONCE == 0

    private fun lines(part: String) = PumpBtJournal.tail.value.count { part in it }

    @Test
    fun withoutAHelperThePersonIsCalledAtOnceAndEveryMinuteUntilItIsOver() {
        publish(front)
        assertEquals("Pump: turn Bluetooth off and on now", title)
        assertEquals(PumpBtNotifier.URGENT_CHANNEL, shown!!.channelId)
        assertTrue(sounds(shown!!))
        assertEquals("a tap leaves it there", 0, shown!!.flags and Notification.FLAG_AUTO_CANCEL)
        assertTrue(shown!!.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString().startsWith("since "))
        assertEquals(listOf("Bluetooth settings", "Mute 1 h"), buttons)
        assertEquals(Settings.ACTION_BLUETOOTH_SETTINGS, shadowOf(shown!!.actions[0].actionIntent).savedIntent.action)
        assertTrue(PumpFrontCall.calling)
        assertEquals(1, rings)
        // the round's own exact alarm in a minute
        assertEquals(1, alarms.size)
        assertEquals(elapsed + 60 * sec, alarms[0].triggerAtMs)
        assertEquals(ShadowAlarmManager.WINDOW_EXACT, alarms[0].windowLengthMs)

        // other events in between do not sound
        pass(49 * sec)
        check()
        PumpFrontCall.judged(app, foreign = true)
        settle()
        assertEquals(1, rings)
        tick(11 * sec)
        assertEquals(2, rings)
        // swiped away: it comes back with the next round
        nm.cancelAll()
        tick()
        assertEquals(3, rings)
        assertTrue(sounds(shown!!))
        assertEquals("never two alarms", 1, alarms.size)

        // Bluetooth turned off by hand: it goes, the case waits for the next judgement
        publish(null)
        assertNull(shown)
        assertFalse(PumpFrontCall.calling)
        assertTrue(alarms.isEmpty())
        assertEquals(0, lines("the case is over"))
        PumpFrontCall.judged(app, foreign = false)
        settle()
        assertEquals(1, lines("the case is over after 2 min - our services are the first; the call sounded 3 times"))
        // the journal: the reason and the first sound once, not every minute
        assertEquals(1, lines("the case begins"))
        assertEquals(1, lines("calling the person - no Bluetooth helper"))
        assertEquals(1, lines("the first call sounded"))
        assertTrue(alarms.isEmpty())
    }

    @Test
    fun theHelperGoesFirstAndThePersonIsCalledWhenItDidNotHelp() {
        helper = ready
        publish(front)
        assertNull(shown)
        assertFalse(PumpFrontCall.calling)
        assertEquals("the rounds go on in silence", 1, alarms.size)
        // the first restart: Bluetooth off takes the front away for a moment
        helper = ready.copy(restarting = true, tries = 1)
        check()
        publish(null)
        helper = ready.copy(tries = 1)
        publish(front)
        assertNull("not called for a restart that is not the last", shown)
        pass(30 * sec)
        helper = ready.copy(restarting = true, tries = 2)
        publish(null)
        assertNull(shown)
        helper = ready.copy(tries = 2)
        publish(front)
        assertEquals("Pump: restarting Bluetooth did not help", title)
        assertEquals(listOf("Restart Bluetooth", "Mute 1 h"), buttons)
        assertTrue(sounds(shown!!))
        assertEquals(1, lines("the case begins"))
        assertEquals(1, lines("calling the person - the helper's restarts did not help"))

        // the button: silent, "Restarting...", nothing to press; still the person's matter for the AOD
        pass(5 * sec)
        press(PumpFrontCall.ACTION_RESTART)
        assertEquals(1, restarts)
        assertEquals("Pump: restarting Bluetooth…", title)
        assertTrue(buttons.isEmpty())
        assertFalse(sounds(shown!!))
        publish(null)
        assertNotNull(shown)
        assertTrue(PumpFrontCall.calling)
        // it helped: over by itself
        helper = ready
        judgedFirst()
        assertNull(shown)
        assertFalse(PumpFrontCall.calling)
        assertEquals(1, lines("the call sounded 1 times"))
    }

    @Test
    fun aRestartThatDoesNotWorkSendsThePersonToTheSettings() {
        helper = ready.copy(tries = 1, failed = true)
        publish(front)
        assertEquals("Pump: turn Bluetooth off and on now", title)
        assertEquals("Bluetooth settings", buttons[0])
        // a helper that cannot be asked counts as none
        judgedFirst()
        pass(2 * min)
        PumpFrontCall.helper = { throw IllegalStateException("made-up") }
        publish(front)
        assertNotNull(shown)
    }

    @Test
    fun theHelperIsWaitedForFiveMinutesWithoutThePump() {
        helper = ready
        present = true
        publish(front)
        assertEquals("the pump works: the rounds are rare", elapsed + 5 * min, alarms.single().triggerAtMs)
        repeat(3) { tick(5 * min) }
        assertNull("the pump works: the person is not called however long", shown)
        assertEquals("rare after a round too", elapsed + 5 * min, alarms.single().triggerAtMs)
        // it leaves: the five minutes begin once the link has looked again
        present = false
        check()
        PumpFrontCall.judged(app, foreign = true)
        settle()
        assertEquals("and the rounds are every minute again", elapsed + 1 * min, alarms.single().triggerAtMs)
        repeat(4) { tick() }
        assertNull(shown)
        tick()
        assertNotNull(shown)
        assertEquals(1, lines("no restart came for 5 min"))
        assertEquals(listOf("Restart Bluetooth", "Mute 1 h"), buttons)
    }

    @Test
    fun nobodyIsCalledWhileThePumpWorksAndNotForACauseThatHasGone() {
        helper = ready.copy(tries = 2)
        publish(front)
        assertEquals(1, rings)
        // it came all the same, past the other server, and works: the call goes, the case stays
        pass(20 * sec)
        present = true
        check()
        assertNull(shown)
        assertFalse("the AOD's mark goes with it", PumpFrontCall.calling)
        assertTrue(PumpFrontCall.look.value!!.pumpWorks)
        // "Check now" of the insurance page restarts Bluetooth: no card tells to do that by hand
        helper = helper.copy(restarting = true)
        check()
        assertTrue(PumpFrontCall.look.value!!.pumpWorks)
        helper = ready.copy(tries = 2)
        repeat(12) { tick(5 * min) }
        assertEquals(1, rings)
        assertTrue(prefs.contains("since"))

        // it leaves; the other app was stopped meanwhile: the link looks at once, and nobody is called for nothing
        present = false
        check()
        assertNull(shown)
        judgedFirst()
        assertNull(shown)
        assertEquals(1, lines("our services are the first; the call sounded 1 times"))
    }

    @Test
    fun thePumpLeavesAndTheOtherServerIsStillThere() {
        helper = ready.copy(tries = 2)
        present = true
        publish(front)
        assertNull(shown)
        // answered by the link: at once
        present = false
        check()
        assertNull("the link has not looked yet", shown)
        PumpFrontCall.judged(app, foreign = true)
        settle()
        assertEquals(1, rings)
        assertEquals("Pump: restarting Bluetooth did not help", title)

        // not answered: a moment later without it
        present = true
        check()
        assertNull(shown)
        pass(2 * min)
        present = false
        check()
        assertNull(shown)
        pass(PumpFrontCall.AFTER_PUMP_LEFT_MS)
        main(PumpFrontCall.AFTER_PUMP_LEFT_MS)
        assertNotNull(shown)
        assertEquals(2, rings)
    }

    @Test
    fun aCaseBeginsWithoutTheLastOnesCount() {
        publish(front)
        assertEquals(1, begun)
        repeat(3) { tick() }
        assertEquals("once a case", 1, begun)
        // over without the link's word: "call the pump anyway", then the source's switch
        PumpFrontCall.ended(app, "made-up")
        settle()
        check()
        assertEquals(2, begun)
        on = false
        check()
        on = true
        check()
        assertEquals(3, begun)

        // what it does: the count in the helper's file is there no more when the helper is asked
        writeState(JSONObject().put("front_tries", 2).put("front_restart_at", now).put("front_failed", true).put("auto_on", false))
        ModBtHelper.frontBegins(app)
        val h = ModBtHelper.frontHelper(app)
        assertEquals(0, h.tries)
        assertFalse(h.failed)
        assertFalse("the rest of the file stays", JSONObject(stateFile.readText()).getBoolean("auto_on"))
    }

    @Test
    fun aPairingWithAnotherAppsServerInFront() {
        helper = ready
        PumpBtSource.linkPublishedForTest(
            app, PumpBtLinkState(running = true, pairMode = true, stage = PumpBtStage.ADVERTISING_PAIR, front = front),
        )
        settle()
        assertNotNull(shown)
        assertTrue(text, text!!.startsWith("Press “Restart Bluetooth”, then go on with the pairing on the pump"))
        // without the helper the window's own words
        val byHand = PumpBtNotifier.frontTexts(app, FrontLook(pairing = true), null).second
        assertTrue(byHand, byHand.startsWith("Turn Bluetooth off and on first"))
    }

    @Test
    fun aPairingGivenUpIsNoWaitForTheHelper() {
        helper = ready
        PumpBtSource.linkPublishedForTest(
            app, PumpBtLinkState(running = true, pairMode = true, stage = PumpBtStage.ADVERTISING_PAIR, front = front),
        )
        settle()
        repeat(6) { tick() }
        assertEquals(7, rings)
        // given up after six minutes: the helper, which leaves a pairing alone, has its turn now
        publish(front)
        assertNull(shown)
        repeat(4) { tick() }
        assertNull(shown)
        tick()
        assertNotNull(shown)
        assertEquals(1, lines("no restart came for 5 min"))
    }

    @Test
    fun whatWasWrongWithTheHelperIsToldWhenTheCaseIsOver() {
        val gone = FrontHelper(installed = false, trouble = ModBtHelperRules.Fail.HELPER_GONE)
        helper = gone
        publish(front)
        assertEquals(1, rings)
        assertTrue("during the case only what to do", troubles.isEmpty())
        // the helper's file is cleared by the same judgement: what was seen before counts
        helper = ready
        judgedFirst()
        assertEquals(listOf(ModBtHelperRules.Fail.HELPER_GONE), troubles)

        // not when a later restart did work
        pass(2 * min)
        helper = ready.copy(tries = 1, failed = true, trouble = ModBtHelperRules.Fail.NOT_OFF)
        publish(front)
        assertEquals(1, rings)
        helper = ready.copy(tries = 2)
        check()
        judgedFirst()
        // nor when nobody was called: the pump was there all the time
        helper = gone
        present = true
        publish(front)
        judgedFirst()
        // nor when the pump is switched off in the app
        present = false
        pass(2 * min)
        publish(front)
        assertEquals("the pump that left in the last case does not delay this one", 1, rings)
        on = false
        check()
        assertNull(shown)
        assertEquals(1, troubles.size)
    }

    @Test
    fun theNoticeOfWhatWasWrongIsSilent() {
        fun notice() = nm.activeNotifications.firstOrNull { it.id == 1_947_042 }?.notification
        ModBtHelper.troubleNotice(app, ModBtHelperRules.Fail.NOT_OFF)
        waitFor("the notice") { notice() != null }
        val n = notice()!!
        assertEquals("Pairing insurance did not work", n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(CareLinkNotifier.CHANNEL, n.channelId)
        assertFalse(sounds(n))
    }

    @Test
    fun theWindowSaysItIsDoneByItself() {
        assertNull(PumpFrontCall.look.value)
        helper = ready
        publish(front)
        assertTrue(PumpFrontCall.look.value!!.byItself)
        helper = ready.copy(restarting = true, tries = 1)
        check()
        assertTrue("also during the restart", PumpFrontCall.look.value!!.byItself)
        val source = PumpBtSource.state.value.copy(enabled = true)
        assertTrue(PumpBtWindow.frontCard(source, FrontLook(byItself = true)))
        assertFalse("nothing to do while the pump works", PumpBtWindow.frontCard(source, FrontLook(pumpWorks = true)))
        assertFalse("not decided yet", PumpBtWindow.frontCard(source, null))
        assertTrue("the source off: nobody decides", PumpBtWindow.frontCard(source.copy(enabled = false), null))
        helper = ready.copy(tries = 2)
        check()
        assertFalse(PumpFrontCall.look.value!!.byItself)
        judgedFirst()
        assertNull("the next case is decided anew", PumpFrontCall.look.value)
    }

    @Test
    fun thePauseTakesOnlyTheSoundAndOutlivesTheProcess() {
        publish(front)
        pass(10 * sec)
        press(PumpFrontCall.ACTION_PAUSE)
        assertTrue(text, text!!.startsWith("Sound back at ") && text!!.contains("30 seconds"))
        assertEquals("no second pause", listOf("Bluetooth settings"), buttons)
        assertFalse(sounds(shown!!))
        assertTrue("the AOD's mark stays", PumpFrontCall.calling)
        repeat(3) { tick() }
        assertEquals(1, rings)
        // swiped away while paused: it stays away
        nm.cancelAll()
        repeat(3) { tick() }
        assertNull(shown)

        // the process dies: the pause goes on - silent, but there
        processDies()
        publish(front)
        assertTrue(text!!.startsWith("Sound back at "))
        assertFalse(sounds(shown!!))
        assertEquals(1, rings)
        assertEquals("the same case", 1, lines("the case begins"))

        // an hour after the press: with sound again
        tick(54 * min)
        assertEquals(2, rings)
        assertTrue(sounds(shown!!))
        assertFalse(text!!.startsWith("Sound back at "))
        assertEquals(1, lines("the pause is over"))
    }

    @Test
    fun thePauseEndsWithTheCase() {
        publish(front)
        press(PumpFrontCall.ACTION_PAUSE)
        judgedFirst()
        pass(5 * min)
        publish(front)
        assertTrue(sounds(shown!!))
        assertEquals(2, buttons.size)
        // no case: the button of a notification that is just going does nothing
        judgedFirst()
        press(PumpFrontCall.ACTION_PAUSE)
        assertFalse(prefs.contains("pausedUntil"))
    }

    @Test
    fun aCaseThatComesBackAtOnceDoesNotSoundTwiceWithinTheMinute() {
        publish(front)
        assertTrue(sounds(shown!!))
        judgedFirst()
        assertNull(shown)
        pass(10 * sec)
        publish(front.copy(sinceMs = 2_000L))
        assertNotNull(shown)
        assertFalse(sounds(shown!!))
        // nor in a new process
        processDies()
        pass(10 * sec)
        publish(front)
        assertFalse(sounds(shown!!))
        tick()
        assertTrue(sounds(shown!!))
    }

    @Test
    fun itGoesWithTheBondAndWithTheSource() {
        publish(front)
        runBlocking { PumpBtSource.applyBondForTest(app, paired = true, bonded = false) }
        settle()
        assertNull("the lost pairing has its own notification", shown)
        assertFalse(PumpFrontCall.calling)
        runBlocking { PumpBtSource.applyBondForTest(app, paired = true, bonded = true) }
        settle()
        assertNotNull(shown)
        on = false
        check()
        assertNull(shown)
        assertTrue(alarms.isEmpty())
        assertEquals(1, lines("the pump is switched off in the app"))
        // and nothing begins with the source off
        check()
        assertFalse(prefs.contains("since"))
    }

    @Test
    fun aCallOfAProcessThatDiedGoesWhenNothingLiesInFront() {
        publish(front)
        processDies()
        assertNotNull(shown)
        publish(null)
        assertNull(shown)
    }

    @Test
    fun notificationsOffIsNotCountedAsASound() {
        shadowOf(nm).setNotificationsEnabled(false)
        publish(front)
        tick()
        assertEquals(0, rings)
        assertEquals(1, lines("the call was not shown"))
        shadowOf(nm).setNotificationsEnabled(true)
        tick()
        assertEquals(1, rings)
        assertNotNull(shown)
    }

    @Test
    fun withoutTheRightToExactAlarmsTheRoundsAreInexact() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        publish(front)
        assertEquals(1, alarms.size)
        assertEquals(ShadowAlarmManager.WINDOW_HEURISTIC, alarms[0].windowLengthMs)
    }

    @Test
    fun theTextsNameOmronConnectWhenItIsInstalled() {
        val generic = PumpBtNotifier.frontTexts(app, FrontLook(notHelped = true, canRestart = true), null).second
        val omron = PumpBtNotifier.frontTexts(app, FrontLook(notHelped = true, canRestart = true, omron = true), null).second
        assertFalse(generic.contains("OMRON"))
        assertTrue(omron, omron.contains("Settings → Apps → OMRON connect → Force stop"))
        // the button is called what the text calls it
        val first = PumpBtNotifier.frontTexts(app, FrontLook(canRestart = true), null).second
        for (t in listOf(generic, omron, first)) assertTrue(t, t.contains("“Restart Bluetooth”"))
        // what to do comes first: the collapsed notification shows only the beginning
        assertTrue(omron, omron.startsWith("Stop OMRON connect"))
        assertTrue(generic, generic.startsWith("Stop the apps"))
        assertTrue(first, first.startsWith("Press “Restart Bluetooth”."))
        assertFalse("no such button", PumpBtNotifier.frontTexts(app, FrontLook(), null).second.contains("Press"))
        // the sound's line stands between the title and "Otherwise ...": without the button what to do is said again
        val muted = PumpBtNotifier.frontTexts(app, FrontLook(), now + 60 * min).second
        assertTrue(muted, muted.startsWith("Sound back at ") && muted.contains(". Turn Bluetooth off and on. Otherwise the phone may erase"))
        // without a pause no word of the sound; while restarting neither
        assertFalse(generic.contains("Sound"))
        assertFalse(PumpBtNotifier.frontTexts(app, FrontLook(restarting = true), now).second.contains("Sound"))
    }

    @Test
    fun thePumpsNotificationsAreAtTheTopTheAdviceIsNot() {
        fun posted(kind: PumpBtAlertKind) = nm.activeNotifications.first { it.id == PumpBtNotifier.id(kind) }.notification
        for (k in PumpBtAlertKind.values()) PumpBtNotifier.show(app, PumpBtAlert(k, 0x005A))
        for (k in PumpBtAlertKind.values()) {
            val expected = when (k) {
                PumpBtAlertKind.FOREIGN_SERVER -> PumpBtNotifier.URGENT_CHANNEL
                PumpBtAlertKind.FOREIGN_APP -> CareLinkNotifier.OTHER_CHANNEL
                else -> ModTopNotify.PUMP
            }
            assertEquals(k.name, expected, posted(k).channelId)
            assertEquals(k.name, k != PumpBtAlertKind.FOREIGN_APP, posted(k).extras.getCharSequence(Notification.EXTRA_SUB_TEXT) != null)
        }
        // "since" only when it is known when it happened: nobody may take the time of the showing for the bolus's
        val told = posted(PumpBtAlertKind.NO_RESULT_BOLUS).extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString()
        assertEquals(ModTopNotify.clock(app, now), told)
        val at = now - 3 * 60 * min - 7 * min
        PumpBtNotifier.show(app, PumpBtAlert(PumpBtAlertKind.BOND_LOST).apply { atMs = at })
        assertTrue(posted(PumpBtAlertKind.BOND_LOST).extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString().contains(ModTopNotify.clock(app, at)))
        assertEquals("the time does not tell two alerts apart", PumpBtAlert(PumpBtAlertKind.BOND_LOST), PumpBtAlert(PumpBtAlertKind.BOND_LOST).apply { atMs = at })
    }

    // MARK: - The helper's count, in its file (no helper in this test's APK: nothing is really restarted)

    private val stateFile get() = File(dir, "helper.json")

    private fun writeState(o: JSONObject) {
        dir.mkdirs()
        stateFile.writeText(o.toString())
    }

    private fun waitFor(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!check()) {
            if (System.currentTimeMillis() > until) fail("waited in vain: $what")
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    @Test
    fun theHelpersCountIsInItsFileAndGoesWithTheCaseAndAnUpdate() {
        val counted = JSONObject().put("front_tries", 2).put("front_restart_at", now).put("front_failed", true).put("auto_on", true)
        writeState(counted)
        val read = ModBtHelper.frontHelper(app)
        assertEquals(2, read.tries)
        assertTrue(read.failed)
        assertFalse("none in this APK", read.installed)
        // still behind another app's: kept (the "await" mark is taken off after the judgement is read)
        writeState(JSONObject(counted.toString()).put("front_await", true))
        ModBtHelper.frontJudged(app, foreign = true, still = true, pairing = false, pumpPresent = false)
        waitFor("the judgement read") { !JSONObject(stateFile.readText()).has("front_await") }
        assertEquals(2, ModBtHelper.frontHelper(app).tries)
        // our services the first: forgotten
        ModBtHelper.frontJudged(app, foreign = false, still = false, pairing = false, pumpPresent = false)
        waitFor("the count forgotten") { ModBtHelper.frontHelper(app).tries == 0 }
        assertFalse(ModBtHelper.frontHelper(app).failed)
        assertFalse(JSONObject(stateFile.readText()).has("front_restart_at"))
        // an app update: a new case for the helper
        writeState(counted)
        ModBtHelper.appUpdated(app)
        waitFor("the count forgotten after the update") { ModBtHelper.frontHelper(app).tries == 0 }
    }

    @Test
    fun thePersonsRestartIsCountedAndItsFailureKept() {
        writeState(JSONObject().put("front_tries", 1))
        assertTrue(ModBtHelper.restartAsked(app))
        // no helper to bind: the cycle ends at once and tells so
        waitFor("the restart counted and ended") {
            val h = ModBtHelper.frontHelper(app)
            h.tries == 2 && h.failed && !h.restarting
        }
        assertTrue("with its reason", JSONObject(stateFile.readText()).getString("front_failed") in ModBtHelperRules.Fail.entries.map { it.name })
    }

    // MARK: - The AOD's mark

    @Test
    fun theMarkIsAskedFromTheStartOfTheSource() {
        var off = false
        PumpHands.elapsed = { elapsed }
        PumpHands.bluetoothOff = { off }
        PumpHands.start(app)
        PumpHands.start(app)
        fun mark() = ModAodMarks.pumpNeedsHands!!.invoke()
        assertFalse(mark())
        // off: only after a minute and a half, counted from when it was seen
        off = true
        assertFalse(mark())
        pass(89 * sec)
        assertFalse(mark())
        pass(1 * sec)
        assertTrue(mark())
        off = false
        assertFalse(mark())
        off = true
        assertFalse("counted anew", mark())
        off = false
        // the call, also with its sound paused
        publish(front)
        assertTrue(mark())
        press(PumpFrontCall.ACTION_PAUSE)
        assertTrue(mark())
        on = false
        assertFalse(mark())
    }

    @Test
    fun bluetoothOffAtTheStartIsCountedFromTheStart() {
        PumpHands.elapsed = { elapsed }
        PumpHands.bluetoothOff = { true }
        PumpHands.start(app)
        pass(90 * sec)
        assertTrue(ModAodMarks.pumpNeedsHands!!.invoke())
    }
}
