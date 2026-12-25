package mod.snooze

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import tk.glucodata.Applic
import tk.glucodata.CustomAlertAccess
import tk.glucodata.Log
import tk.glucodata.Natives
import tk.glucodata.Notify
import tk.glucodata.WearAlertSync
import tk.glucodata.alerts.AlertStateTracker
import tk.glucodata.alerts.AlertType
import tk.glucodata.alerts.CustomAlertConfig
import tk.glucodata.alerts.CustomAlertRepository
import tk.glucodata.alerts.CustomAlertType
import tk.glucodata.alerts.SnoozeManager
import tk.glucodata.logic.CustomAlertManagerController
import tk.glucodata.mod.snooze.ModSnooze
import tk.glucodata.mod.snooze.ModSnoozeNotifier
import tk.glucodata.mod.snooze.ModSnoozeReceiver
import tk.glucodata.mod.snooze.ModSnoozeStarter
import tk.glucodata.mod.snooze.PauseEntry
import tk.glucodata.mod.snooze.PauseGroup
import tk.glucodata.mod.snooze.PausePart
import tk.glucodata.mod.snooze.PauseRecord
import tk.glucodata.mod.snooze.SnoozePolicy

/**
 * JugglucoNGmod, alert pause: [ModSnooze] against upstream's real snooze store, alert actions, watch acknowledgements
 * and custom alert engine. Notify's sound side and the natives are recording sinks. Made-up values.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ModSnoozeTest.TestApplication::class,
    shadows = [ModSnoozeTest.AlarmSink::class, ModSnoozeTest.NativeSink::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ModSnoozeTest {

    class TestApplication : Applic() {
        override fun onCreate() {}
        override fun startActivity(intent: Intent) {}
    }

    /** Notify's sound and notification side; "presented" is the alert shown now (-1 none). */
    @Implements(Notify::class)
    class AlarmSink {
        companion object {
            val calls = mutableListOf<String>()
            var presented = -1
            @JvmStatic @Implementation fun __staticInitializer__() {}
            @JvmStatic @Implementation fun cancelRetrySession(kind: Int, reason: String) { calls += "retry:$kind" }
            @JvmStatic @Implementation fun cancelCurrentRetrySession(reason: String) { calls += "retry:current" }
            @JvmStatic @Implementation fun cancelQueuedAlarmActivityLaunch(kind: Int, custom: String?, reason: String) {}
            @JvmStatic @Implementation fun stopalarm() { calls += "stop" }
            @JvmStatic @Implementation fun stopalarmnotsend(send: Boolean) { calls += "remote-stop:$send" }
            @JvmStatic @Implementation fun cancelAlertNotification() {
                calls += "notification"
                presented = -1
            }
            @JvmStatic @Implementation fun isPresentedStandardAlert(kind: Int) = kind == presented
            @JvmStatic @Implementation fun isCurrentStandardAlert(kind: Int) = kind == presented
            @JvmStatic @Implementation fun resolveAlertKind(fallback: Int) = if (presented >= 0) presented else fallback
        }
    }

    @Implements(value = Natives::class, callThroughByDefault = false)
    class NativeSink

    private lateinit var app: Context
    private val minute = 60_000L

    @Before
    fun setUp() {
        Applic.app = ApplicationProvider.getApplicationContext<TestApplication>()
        app = Applic.app
        Applic.app.getSharedPreferences("wear_alert_ack", 0).edit().clear().commit()
        // SnoozeManager and the custom alert store keep the preferences of the first test application (by lazy):
        // cleared through their own API.
        AlertType.entries.forEach {
            SnoozeManager.clearSnooze(it, recordCancellation = false)
            AlertStateTracker.resetState(it)
            AlertStateTracker.consumeManualTestAction(it)
        }
        CustomAlertRepository.saveAll(emptyList())
        CustomAlertAccess.register(CustomAlertManagerController)
        AlarmSink.calls.clear()
        AlarmSink.presented = -1
        Log.doLog = false
    }

    private fun snoozedUntil(type: AlertType): Long? = SnoozeManager.getSnoozeState(type)?.snoozeUntilMillis
    private fun nm() = app.getSystemService(NotificationManager::class.java)
    private fun note(id: Int): Notification? = shadowOf(nm()).getNotification(id)
    private fun text(n: Notification?) = n?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    private fun endAlarms() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
        .filter { shadowOf(it.operation).savedIntent.action == "tk.glucodata.mod.snooze.END" }

    @Test
    fun pausingHighsSnoozesEveryHighTypeAheadAndNothingElse() {
        val before = System.currentTimeMillis()
        val record = ModSnooze.pause(app, PauseGroup.HIGH, 30)
        val until = record.entry(PausePart.HIGH)!!.untilMs
        assertTrue(until - before in 30 * minute..30 * minute + 5_000)
        for (t in SnoozePolicy.HIGH_TYPES) {
            assertEquals(t.name, until, snoozedUntil(t))
            assertTrue(SnoozeManager.getSnoozeState(t)!!.isPreemptive)
            assertFalse("nothing sounded: the watch is not told", WearAlertSync.isSuppressed(t.id))
        }
        for (t in SnoozePolicy.LOW_TYPES + SnoozePolicy.NEVER_TYPES) assertNull(t.name, snoozedUntil(t))
        assertFalse("nothing sounded, nothing stopped", "stop" in AlarmSink.calls)
        assertEquals(SnoozePolicy.HIGH_TYPES.map { it.id.toString() }.toSet(), record.entry(PausePart.HIGH)!!.items.keys)
        assertTrue(text(note(ModSnoozeNotifier.ID_ONGOING))!!.startsWith("Highs until"))
        assertTrue(note(ModSnoozeNotifier.ID_ONGOING)!!.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(1, endAlarms().size)
        assertEquals(until + 1_000, endAlarms().single().triggerAtTime)
    }

    @Test
    fun pausingAllTakesVeryLowVeryHighAndEnabledCustomAlertsButNeverTheSignalAlerts() {
        val on = CustomAlertConfig(id = "c-on", name = "made-up", type = CustomAlertType.LOW, threshold = 4.2f)
        val off = CustomAlertConfig(id = "c-off", name = "made-up 2", enabled = false)
        CustomAlertRepository.saveAll(listOf(on, off))
        val record = ModSnooze.pause(app, PauseGroup.ALL, 120)
        val until = record.entry(PausePart.LOW)!!.untilMs
        for (t in SnoozePolicy.LOW_TYPES + SnoozePolicy.HIGH_TYPES) assertEquals(t.name, until, snoozedUntil(t))
        for (t in SnoozePolicy.NEVER_TYPES) assertNull(t.name, snoozedUntil(t))
        val stored = CustomAlertRepository.getAll().associateBy { it.id }
        assertTrue(stored.getValue("c-on").snoozedUntil - until in -5_000L..5_000L)
        assertEquals(0L, stored.getValue("c-off").snoozedUntil)
        assertEquals(setOf("c-on"), record.entry(PausePart.CUSTOM)!!.items.keys)
        assertTrue(text(note(ModSnoozeNotifier.ID_ONGOING))!!.startsWith("All glucose alerts until"))

        ModSnooze.resume(app, PausePart.entries)
        for (t in AlertType.entries) assertNull(t.name, snoozedUntil(t))
        assertTrue(CustomAlertRepository.getAll().first { it.id == "c-on" }.snoozedUntil <= System.currentTimeMillis())
        assertTrue(ModSnooze.load(app).isEmpty)
        assertNull("turned on: no pause notification", note(ModSnoozeNotifier.ID_ONGOING))
        assertNull("turned on by hand is not 'pause over'", note(ModSnoozeNotifier.ID_ENDED))
        assertTrue(endAlarms().isEmpty())
    }

    @Test
    fun aSoundingAlarmOfTheGroupStopsTheButtonsWayAndOneOfAnotherGroupGoesOn() {
        AlertStateTracker.onAlertTriggered(AlertType.HIGH)
        AlarmSink.presented = AlertType.HIGH.id

        ModSnooze.pause(app, PauseGroup.LOW, 30)
        assertFalse("a high sounding is not stopped by a pause of the lows", "stop" in AlarmSink.calls)
        assertEquals(AlertType.HIGH.id, AlarmSink.presented)
        assertNull(snoozedUntil(AlertType.HIGH))

        val record = ModSnooze.pause(app, PauseGroup.HIGH, 60)
        assertTrue("stop" in AlarmSink.calls)
        assertEquals(-1, AlarmSink.presented)
        val high = SnoozeManager.getSnoozeState(AlertType.HIGH)!!
        assertFalse("upstream's own button snooze", high.isPreemptive)
        assertTrue("the watch is told", WearAlertSync.isSuppressed(AlertType.HIGH.id))
        assertEquals(high.snoozeUntilMillis, record.entry(PausePart.HIGH)!!.items[AlertType.HIGH.id.toString()])
        assertTrue(SnoozeManager.getSnoozeState(AlertType.VERY_HIGH)!!.isPreemptive)
        // the check keeps it ours: the end we recorded is the one upstream holds
        assertEquals(record, ModSnooze.reconcile(app, "test"))

        ModSnooze.resume(app, listOf(PausePart.HIGH))
        assertNull(snoozedUntil(AlertType.HIGH))
        assertFalse("the watch learns the snooze is off", WearAlertSync.isSuppressed(AlertType.HIGH.id))
        assertNotNull("the lows stay", snoozedUntil(AlertType.LOW))
    }

    /** Upstream's button path also leaves the watch's acknowledgement, which silences the type by itself (critic). */
    @Test
    fun aShorterPauseOverASoundingAlarmsPauseLeavesNoLongerSilence() {
        AlertStateTracker.onAlertTriggered(AlertType.LOW)
        AlarmSink.presented = AlertType.LOW.id
        ModSnooze.pause(app, PauseGroup.LOW, 120)
        assertTrue(WearAlertSync.isSuppressed(AlertType.LOW.id))
        ModSnooze.pause(app, PauseGroup.LOW, 30)
        assertFalse("the 2 h acknowledgement is gone, the watch is told", WearAlertSync.isSuppressed(AlertType.LOW.id))
        assertTrue(snoozedUntil(AlertType.LOW)!! - System.currentTimeMillis() <= 30 * minute)
    }

    @Test
    fun aCustomAlertSwitchedOffAndOnDuringThePauseIsStillTurnedOn() {
        CustomAlertRepository.saveAll(listOf(CustomAlertConfig(id = "c-on", name = "made-up")))
        ModSnooze.pause(app, PauseGroup.ALL, 60)
        CustomAlertRepository.update(CustomAlertRepository.getAll().single().copy(enabled = false))
        assertEquals(setOf("c-on"), ModSnooze.reconcile(app, "test").entry(PausePart.CUSTOM)!!.items.keys)
        CustomAlertRepository.update(CustomAlertRepository.getAll().single().copy(enabled = true))
        ModSnooze.resume(app, PausePart.entries)
        assertTrue(CustomAlertRepository.getAll().single().snoozedUntil <= System.currentTimeMillis())
    }

    /** Upstream's alert settings screen writes its old copy of the custom alerts back whole (critic). */
    @Test
    fun aCustomAlertWrittenBackWithTheOldEndIsTakenOffAgain() {
        CustomAlertRepository.saveAll(listOf(CustomAlertConfig(id = "c-on", name = "made-up")))
        ModSnooze.pause(app, PauseGroup.ALL, 60)
        val old = CustomAlertRepository.getAll().single().snoozedUntil
        ModSnooze.resume(app, PausePart.entries)
        CustomAlertRepository.update(CustomAlertRepository.getAll().single().copy(snoozedUntil = old))
        ModSnooze.reconcile(app, "row")
        assertTrue(CustomAlertRepository.getAll().single().snoozedUntil <= System.currentTimeMillis())
        assertTrue(ModSnooze.load(app).isEmpty)
    }

    /** The same for a shorter second press: the former end written back is taken off (critic, second round). */
    @Test
    fun aCustomAlertWrittenBackWithTheEndOfALongerPressIsShortenedAgain() {
        CustomAlertRepository.saveAll(listOf(CustomAlertConfig(id = "c-on", name = "made-up")))
        ModSnooze.pause(app, PauseGroup.ALL, 240)
        val old = CustomAlertRepository.getAll().single().snoozedUntil
        ModSnooze.pause(app, PauseGroup.ALL, 30)
        CustomAlertRepository.update(CustomAlertRepository.getAll().single().copy(snoozedUntil = old))
        ModSnooze.reconcile(app, "row")
        assertTrue(CustomAlertRepository.getAll().single().snoozedUntil < old)
    }

    @Test
    fun aSecondPressReplacesTheEndEvenAShorterOne() {
        ModSnooze.pause(app, PauseGroup.LOW, 240)
        val record = ModSnooze.pause(app, PauseGroup.LOW, 10)
        val until = record.entry(PausePart.LOW)!!.untilMs
        assertTrue(until - System.currentTimeMillis() <= 10 * minute)
        for (t in SnoozePolicy.LOW_TYPES) assertEquals(until, snoozedUntil(t))
        assertEquals(1, record.entries.size)
        assertEquals(1, endAlarms().size)
    }

    @Test
    fun turningOnOneGroupLeavesTheOther() {
        ModSnooze.pause(app, PauseGroup.LOW, 30)
        ModSnooze.pause(app, PauseGroup.HIGH, 90)
        val record = ModSnooze.resume(app, listOf(PausePart.LOW))
        for (t in SnoozePolicy.LOW_TYPES) assertNull(snoozedUntil(t))
        for (t in SnoozePolicy.HIGH_TYPES) assertNotNull(snoozedUntil(t))
        assertEquals(listOf(PausePart.HIGH), record.entries.map { it.part })
        assertTrue(text(note(ModSnoozeNotifier.ID_ONGOING))!!.startsWith("Highs until"))
    }

    @Test
    fun whatUpstreamClearsOrReplacesIsNotOursAnyMore() {
        ModSnooze.pause(app, PauseGroup.HIGH, 60)
        // upstream's preemptive snooze puts four of the five highs on its own end; rising fast stays ours
        SnoozeManager.preemptiveSnooze(snoozeLow = false, snoozeHigh = true, durationMinutes = 15)
        val theirs = snoozedUntil(AlertType.HIGH)
        val record = ModSnooze.reconcile(app, "test")
        assertEquals(setOf(AlertType.RISING_FAST.id.toString()), record.entry(PausePart.HIGH)!!.items.keys)
        ModSnooze.resume(app, listOf(PausePart.HIGH))
        assertNull(snoozedUntil(AlertType.RISING_FAST))
        assertEquals("upstream's own snooze stays", theirs, snoozedUntil(AlertType.HIGH))

        ModSnooze.pause(app, PauseGroup.LOW, 60)
        SnoozePolicy.LOW_TYPES.forEach { SnoozeManager.clearSnooze(it) } // e.g. the alarm screen, the watch
        assertTrue(ModSnooze.reconcile(app, "test").isEmpty)
        assertNull(note(ModSnoozeNotifier.ID_ONGOING))
        assertNull(note(ModSnoozeNotifier.ID_ENDED))
        assertTrue(endAlarms().isEmpty())
    }

    @Test
    fun theNotificationButtonTurnsEverythingOn() {
        ModSnooze.pause(app, PauseGroup.ALL, 60)
        ModSnoozeReceiver().onReceive(app, Intent("tk.glucodata.mod.snooze.RESUME"))
        for (t in AlertType.entries) assertNull(snoozedUntil(t))
        assertTrue(ModSnooze.load(app).isEmpty)
        assertNull(note(ModSnoozeNotifier.ID_ONGOING))
    }

    private fun writeRecord(record: PauseRecord) {
        app.getSharedPreferences("tk.glucodata.mod.snooze", 0).edit().putString("record", SnoozePolicy.encode(record))
            .commit()
    }

    @Test
    fun theEndIsNotedQuietlyAndGoesAwayItself() {
        val ended = System.currentTimeMillis() - minute
        writeRecord(PauseRecord().with(PauseEntry(PausePart.LOW, ended, mapOf("0" to ended))))
        ModSnoozeReceiver().onReceive(app, Intent("tk.glucodata.mod.snooze.END"))
        val n = note(ModSnoozeNotifier.ID_ENDED)
        assertNotNull(n)
        assertEquals("Alerts are on again", text(n))
        assertEquals(10 * minute, n!!.timeoutAfter)
        assertNull(note(ModSnoozeNotifier.ID_ONGOING))
        assertTrue(ModSnooze.load(app).isEmpty)
        val channel = nm().getNotificationChannel(ModSnoozeNotifier.CHANNEL)!!
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
    }

    @Test
    fun aPauseThatEndedLongAgoIsNotNotedAtStart() {
        val ended = System.currentTimeMillis() - 3 * 60 * minute
        writeRecord(PauseRecord().with(PauseEntry(PausePart.HIGH, ended, mapOf("1" to ended))))
        ModSnoozeStarter().attachInfo(app, null)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(note(ModSnoozeNotifier.ID_ENDED))
        assertTrue(ModSnooze.load(app).isEmpty)
    }

    @Test
    fun afterARestartThePauseIsShownAndItsEndAlarmSetAgain() {
        ModSnooze.pause(app, PauseGroup.LOW, 30)
        // a reboot: no notification, no alarm; the stores are on disk
        nm().cancelAll()
        app.getSystemService(AlarmManager::class.java).let { am ->
            shadowOf(am).scheduledAlarms.toList().forEach { a -> a.operation?.let { am.cancel(it) } }
        }
        ModSnoozeStarter().attachInfo(app, null)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(text(note(ModSnoozeNotifier.ID_ONGOING))!!.startsWith("Lows until"))
        assertEquals(1, endAlarms().size)
    }

    @Test
    fun theWheelValueIsKept() {
        assertEquals(30, ModSnooze.lastMinutes(app))
        ModSnooze.saveLastMinutes(app, 90)
        assertEquals(90, ModSnooze.lastMinutes(app))
        ModSnooze.saveLastMinutes(app, 7)
        assertEquals(10, ModSnooze.lastMinutes(app))
    }

    @Test
    fun theRowReadsThePause() {
        assertEquals("No pause", ModSnooze.rowSubtitle(app))
        ModSnooze.pause(app, PauseGroup.LOW, 30)
        assertTrue(ModSnooze.rowSubtitle(app).startsWith("Lows until"))
    }

    /** The one hook: our row right under upstream's "Alerts and alarms", before "Calibration", outside any `if`. */
    @Test
    fun theSettingsHookIsInPlace() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "src/mobile/java/tk/glucodata/ui/ExpressiveSettingsScreen.kt").exists() }
        val text = File(root, "src/mobile/java/tk/glucodata/ui/ExpressiveSettingsScreen.kt").readText()
        // since their 1.3.4 each row is an item of their list (a row of its own, their gap between rows)
        val hook = "item(key = \"mod_snooze\", contentType = \"settings_row\") { tk.glucodata.mod.snooze.ModSnoozeEntry(rowGapModifier) } // MOD-HOOK:snooze-settings"
        assertEquals(1, text.split(hook).size - 1)
        val at = text.indexOf(hook)
        val alerts = text.indexOf("R.string.glucose_alerts_title")
        val calibration = text.indexOf("R.string.settings_calibration_title")
        assertTrue(alerts in 0 until at)
        assertTrue(at < calibration)
        // at the level of their items of the list, not inside one of them or an `if`: the calibration item's indent
        val lines = text.lines()
        val hookLine = lines.first { hook in it }
        val calibrationItem = lines.first { "item(key = \"everyday_calibration\"" in it }
        assertEquals(calibrationItem.takeWhile { it == ' ' }, hookLine.takeWhile { it == ' ' })
        assertEquals(1, File(root, "../mod/HOOKS.md").readText().split("| snooze-settings |").size - 1)
    }
}
