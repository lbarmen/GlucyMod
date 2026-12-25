package mod.notify

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import tk.glucodata.R
import tk.glucodata.mod.carelink.CareLinkNotifier
import tk.glucodata.mod.carelink.PumpSourceSwitch
import tk.glucodata.mod.notify.ModTopNotify
import tk.glucodata.mod.pumpbt.PumpBtWatchdog
import tk.glucodata.mod.pumpbt.PumpBtWatchdogActions
import tk.glucodata.mod.pumpbt.ble.PumpLinkHealth

/**
 * Notifications kept at the top (build 48): the person's choice on the old channel goes over to the new one, the pump's
 * two channels, the silent lift every 10 minutes (what it keeps, what it leaves alone) and who calls it. Made-up times.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ModTopNotifyTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    private val now = 1_800_000_000_000L
    private val min = 60_000L
    private val pump = 1_947_002
    private val old = "mod_old_test"

    private fun shown(id: Int): Notification? = nm.activeNotifications.firstOrNull { it.id == id }?.notification

    private fun channel(silent: Boolean = false, id: String = ModTopNotify.PUMP) =
        assertTrue(ModTopNotify.ensureChannel(app, id, "Pump", "text", silentByDefault = silent, oldId = old, deleteOld = true))

    private fun post(id: Int, channel: String, atMs: Long, sinceMs: Long? = null, untilMs: Long? = null) {
        val b = NotificationCompat.Builder(app, channel)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("title $id")
            .setContentText("text $id")
            .addAction(0, "Later", PendingIntent.getBroadcast(app, id, Intent("made.up"), PendingIntent.FLAG_IMMUTABLE))
        nm.notify(id, ModTopNotify.onTop(app, b, channel, id, atMs, sinceMs, untilMs).build())
    }

    @Before
    fun setUp() {
        shadowOf(nm).setNotificationsEnabled(true)
        nm.cancelAll()
    }

    @After
    fun tearDown() {
        nm.cancelAll()
        PumpSourceSwitch.override = null
        PumpBtWatchdog.resetForTest()
    }

    // ---------- channels ----------

    @Test
    fun theChoiceOnTheOldChannelIsTakenOver() {
        assertEquals(ModTopNotify.Taken(off = false, silent = false), ModTopNotify.taken(null, silentByDefault = false))
        assertEquals(ModTopNotify.Taken(off = false, silent = true), ModTopNotify.taken(null, silentByDefault = true))
        assertTrue(ModTopNotify.taken(NotificationManager.IMPORTANCE_NONE, silentByDefault = false).off)
        assertEquals(ModTopNotify.Taken(off = false, silent = true), ModTopNotify.taken(NotificationManager.IMPORTANCE_LOW, false))
        assertEquals(ModTopNotify.Taken(off = false, silent = true), ModTopNotify.taken(NotificationManager.IMPORTANCE_MIN, false))
        assertEquals(ModTopNotify.Taken(off = false, silent = false), ModTopNotify.taken(NotificationManager.IMPORTANCE_DEFAULT, false))
        assertEquals(ModTopNotify.Taken(off = false, silent = false), ModTopNotify.taken(NotificationManager.IMPORTANCE_HIGH, false))
    }

    @Test
    fun withoutAnOldChannelItIsHighWithSoundOrSilent() {
        channel()
        val ch = nm.getNotificationChannel(ModTopNotify.PUMP)!!
        assertEquals(NotificationManager.IMPORTANCE_HIGH, ch.importance)
        assertNotNull(ch.sound)
        channel(silent = true, id = ModTopNotify.NOTICES)
        val quiet = nm.getNotificationChannel(ModTopNotify.NOTICES)!!
        assertEquals(NotificationManager.IMPORTANCE_HIGH, quiet.importance)
        assertNull(quiet.sound)
        assertFalse(quiet.shouldVibrate())
    }

    @Test
    fun turnedOffStaysOffAndTheOldOneGoes() {
        nm.createNotificationChannel(NotificationChannel(old, "Old", NotificationManager.IMPORTANCE_NONE))
        channel()
        assertTrue(ModTopNotify.off(app, ModTopNotify.PUMP))
        assertNull(nm.getNotificationChannel(old))
        assertFalse("not made", ModTopNotify.off(app, ModTopNotify.CALIBRATION))
    }

    @Test
    fun madeSilentStaysSilent() {
        nm.createNotificationChannel(NotificationChannel(old, "Old", NotificationManager.IMPORTANCE_LOW))
        channel()
        val ch = nm.getNotificationChannel(ModTopNotify.PUMP)!!
        assertEquals(NotificationManager.IMPORTANCE_HIGH, ch.importance)
        assertNull(ch.sound)
        assertFalse(ch.shouldVibrate())
        // and nothing on it pops up or sounds
        post(pump, ModTopNotify.PUMP, now)
        assertEquals(Notification.GROUP_ALERT_SUMMARY, shown(pump)!!.groupAlertBehavior)
    }

    @Test
    fun anOwnSoundAndVibrationAreCopied() {
        val sound = Uri.parse("content://media/internal/audio/media/7")
        val pattern = longArrayOf(0, 200, 100, 200)
        nm.createNotificationChannel(
            NotificationChannel(old, "Old", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(sound, null)
                vibrationPattern = pattern
            },
        )
        channel()
        val ch = nm.getNotificationChannel(ModTopNotify.PUMP)!!
        assertEquals(sound, ch.sound)
        assertTrue(ch.shouldVibrate())
        assertArrayEquals(pattern, ch.vibrationPattern)
        // it sounds: not posted silent
        post(pump, ModTopNotify.PUMP, now)
        assertEquals(Notification.GROUP_ALERT_ALL, shown(pump)!!.groupAlertBehavior)
    }

    @Test
    fun thePumpsOldChannelStaysForTheServiceMessagesUnderItsNewName() {
        nm.createNotificationChannel(NotificationChannel(CareLinkNotifier.OTHER_CHANNEL, "Pump", NotificationManager.IMPORTANCE_DEFAULT))
        CareLinkNotifier.ensureChannel(app)
        assertEquals("Pump", nm.getNotificationChannel(CareLinkNotifier.CHANNEL).name.toString())
        assertEquals("Pump: other", nm.getNotificationChannel(CareLinkNotifier.OTHER_CHANNEL).name.toString())
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, nm.getNotificationChannel(CareLinkNotifier.OTHER_CHANNEL).importance)
    }

    @Test
    fun withoutAnOldChannelTheOtherOneComesOnlyWhenItIsNeeded() {
        CareLinkNotifier.ensureChannel(app)
        assertNull(nm.getNotificationChannel(CareLinkNotifier.OTHER_CHANNEL))
        assertFalse(CareLinkNotifier.otherChannelOff(app))
    }

    @Test
    fun theServiceChannelTurnedOffLaterDoesNotTurnTheImportantOneOff() {
        // the service message comes first: the important channel is made before it, and so takes nothing over from it
        CareLinkNotifier.ensureOtherChannel(app)
        nm.createNotificationChannel(
            NotificationChannel(CareLinkNotifier.OTHER_CHANNEL, "Pump: other", NotificationManager.IMPORTANCE_NONE)
                .apply { description = app.getString(R.string.mod_carelink_other_channel_description) },
        )
        assertTrue(CareLinkNotifier.otherChannelOff(app))
        CareLinkNotifier.ensureChannel(app)
        assertFalse(CareLinkNotifier.channelOff(app))
    }

    @Test
    fun rightAfterTheUpdateThePumpChannelIsOffWhenItsOldOneWas() {
        nm.createNotificationChannel(NotificationChannel(CareLinkNotifier.OTHER_CHANNEL, "Pump", NotificationManager.IMPORTANCE_NONE))
        assertTrue("before the new one is made", CareLinkNotifier.channelOff(app))
        CareLinkNotifier.ensureChannel(app)
        assertTrue(CareLinkNotifier.channelOff(app))
    }

    // ---------- the lift ----------

    @Test
    fun aHangingOneGetsThePresentTimeEveryTenMinutesSilently() {
        channel()
        post(pump, ModTopNotify.PUMP, now, sinceMs = now - 40 * min)
        val since = shown(pump)!!.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString()
        assertEquals(ModTopNotify.header(app, now, now - 40 * min, null), since)
        ModTopNotify.lift(app, now + 10 * min - 1)
        assertEquals("not yet", now, shown(pump)!!.`when`)
        ModTopNotify.lift(app, now + 10 * min)
        val n = shown(pump)!!
        assertEquals(now + 10 * min, n.`when`)
        // silent, and everything a person sees as it was
        assertEquals(Notification.GROUP_ALERT_SUMMARY, n.groupAlertBehavior)
        assertTrue(n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertFalse(n.extras.getBoolean(Notification.EXTRA_SHOW_WHEN))
        assertEquals(since, n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        assertEquals("title $pump", n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("text $pump", n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(1, n.actions.size)
        assertEquals("mod_top_$pump", n.group)
        assertEquals(ModTopNotify.PUMP, n.channelId)
        assertEquals(1, nm.activeNotifications.size)
    }

    @Test
    fun onceTheDayIsOverTheHeaderNamesIt() {
        val zone = java.time.ZoneId.systemDefault()
        fun at(day: Int, h: Int, m: Int) = java.time.ZonedDateTime.of(2026, 12, day, h, m, 0, 0, zone).toInstant().toEpochMilli()
        fun header(nowMs: Long, sinceMs: Long?, atMs: Long? = null) = ModTopNotify.header(app, nowMs, sinceMs, atMs)
        val clock = ModTopNotify.clock(app, at(24, 14, 5))
        assertEquals("since $clock", header(at(24, 23, 59), at(24, 14, 5)))
        val later = header(at(25, 0, 1), at(24, 14, 5))!!
        assertTrue(later, later.startsWith("since ") && later.contains("24") && later.endsWith(", $clock"))
        // an event whose text names only its hour: nothing today, the day alone later
        assertNull(header(at(24, 23, 59), null, at(24, 14, 5)))
        val day = header(at(25, 0, 1), null, at(24, 14, 5))!!
        assertTrue(day, day.contains("24") && !day.contains(clock))
        assertNull(header(at(25, 0, 1), null, null))
        // told at 14:05, its cause's time not known: no "since"
        fun told(nowMs: Long) = ModTopNotify.header(app, nowMs, null, null, shownMs = at(24, 14, 5))
        assertEquals(clock, told(at(24, 23, 59)))
        assertEquals(later.removePrefix("since "), told(at(25, 0, 1)))
        // and the lift that comes after midnight adds it
        channel()
        post(pump, ModTopNotify.PUMP, at(24, 23, 55), sinceMs = at(24, 14, 5))
        ModTopNotify.lift(app, at(25, 0, 5))
        assertEquals(later, shown(pump)!!.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
    }

    @Test
    fun allAreLiftedTogetherInTheirOrderAndANewOneIsLeftAlone() {
        channel()
        channel(silent = true, id = ModTopNotify.NOTICES)
        val oldest = 1_947_060
        val middle = 1_947_003
        post(oldest, ModTopNotify.NOTICES, now)
        post(middle, ModTopNotify.PUMP, now + 6 * min)
        ModTopNotify.lift(app, now + 10 * min)
        assertEquals("the newer one stays above", now + 10 * min, shown(middle)!!.`when`)
        assertEquals(now + 10 * min - 1, shown(oldest)!!.`when`)
        // one that has just popped up and sounds: untouched, and above the lifted ones
        post(pump, ModTopNotify.PUMP, now + 20 * min - 5_000)
        ModTopNotify.lift(app, now + 20 * min)
        val new = shown(pump)!!
        assertEquals(now + 20 * min - 5_000, new.`when`)
        assertEquals(Notification.GROUP_ALERT_ALL, new.groupAlertBehavior)
        assertEquals(now + 20 * min - 5_001, shown(middle)!!.`when`)
        assertEquals(now + 20 * min - 5_002, shown(oldest)!!.`when`)
    }

    @Test
    fun theClockSetBackLiftsAtOnce() {
        assertFalse(ModTopNotify.liftDue(now, now))
        assertFalse(ModTopNotify.liftDue(now, now + 10 * min - 1))
        assertTrue(ModTopNotify.liftDue(now, now + 10 * min))
        // a little ahead of the clock: not set back, only shown later than the round's time was taken
        assertFalse(ModTopNotify.liftDue(now, now - 1))
        assertFalse(ModTopNotify.liftDue(now, now - 1 * min + 1))
        assertTrue(ModTopNotify.liftDue(now, now - 1 * min))
        assertTrue(ModTopNotify.isNew(now, now - 1 * min + 1))
        assertTrue(ModTopNotify.isNew(now, now + 1 * min - 1))
        assertFalse(ModTopNotify.isNew(now, now - 1 * min))
        assertFalse(ModTopNotify.isNew(now, now + 1 * min))
        channel()
        post(pump, ModTopNotify.PUMP, now)
        ModTopNotify.lift(app, now - 60 * min)
        assertEquals(now - 60 * min, shown(pump)!!.`when`)
    }

    @Test
    fun oneShownInTheMiddleOfARoundIsNotLiftedAtItsEnd() {
        // the pump's watchdog: its time is taken first, "no pump data" is told, then all are lifted with that time
        val old = 1_947_011
        channel()
        post(old, ModTopNotify.PUMP, now - 30 * min)
        post(pump, ModTopNotify.PUMP, now + 40)
        ModTopNotify.lift(app, now)
        val new = shown(pump)!!
        assertEquals(now + 40, new.`when`)
        assertEquals("it still pops up and sounds", Notification.GROUP_ALERT_ALL, new.groupAlertBehavior)
        assertEquals("the old one goes right below it", now + 39, shown(old)!!.`when`)
    }

    @Test
    fun itsOwnEndIsKeptAndOnePastItGoes() {
        val id = 1_947_101
        channel(id = ModTopNotify.CALIBRATION)
        post(id, ModTopNotify.CALIBRATION, now, untilMs = now + 60 * min)
        assertEquals(60 * min, shown(id)!!.timeoutAfter)
        ModTopNotify.lift(app, now + 20 * min)
        assertEquals(40 * min, shown(id)!!.timeoutAfter)
        ModTopNotify.lift(app, now + 50 * min)
        assertEquals("from the first showing, not from the last lift", 10 * min, shown(id)!!.timeoutAfter)
        ModTopNotify.lift(app, now + 60 * min)
        assertNull(shown(id))
    }

    @Test
    fun othersAndServiceMessagesAreLeftAlone() {
        channel()
        CareLinkNotifier.ensureOtherChannel(app)
        post(1_947_013, CareLinkNotifier.OTHER_CHANNEL, now) // ours, a service message
        post(81_431, ModTopNotify.PUMP, now) // not our id
        ModTopNotify.lift(app, now + 30 * min)
        assertEquals(now, shown(1_947_013)!!.`when`)
        assertEquals(now, shown(81_431)!!.`when`)
    }

    @Test
    fun aSwipedOneDoesNotComeBack() {
        channel()
        post(pump, ModTopNotify.PUMP, now)
        nm.cancel(pump)
        ModTopNotify.lift(app, now + 30 * min)
        assertTrue(nm.activeNotifications.isEmpty())
    }

    // ---------- the pump's watchdog round ----------

    private object Quiet : PumpBtWatchdogActions {
        override fun health(): PumpLinkHealth? = null
        override fun cardWaiting() = false
        override fun linkRunning() = true
        override fun startLink(context: Context) {}
        override fun ensureAdvertising(context: Context) {}
        override fun restartAdvertising() {}
        override fun readNow() {}
        override fun reconnect() {}
        override fun checkNoData(context: Context) {}
        override fun remind(context: Context) {}
        override fun bondLostUntold() = false
        override fun recheckBond(context: Context) {}
    }

    @Test
    fun theWatchdogsRoundLiftsWhileThePumpIsOn() {
        PumpBtWatchdog.actions = Quiet
        channel()
        post(pump, ModTopNotify.PUMP, now)
        PumpSourceSwitch.override = { false }
        PumpBtWatchdog.tick(app, now + 15 * min)
        assertEquals("the pump off: no rounds", now, shown(pump)!!.`when`)
        PumpSourceSwitch.override = { true }
        PumpBtWatchdog.tick(app, now + 5 * min)
        assertEquals(now, shown(pump)!!.`when`)
        PumpBtWatchdog.tick(app, now + 15 * min)
        assertEquals(now + 15 * min, shown(pump)!!.`when`)
    }
}
