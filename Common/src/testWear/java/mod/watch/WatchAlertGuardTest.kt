package mod.watch

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implements
import tk.glucodata.Applic
import tk.glucodata.Log
import tk.glucodata.Natives
import tk.glucodata.WearAlertConfigSync
import tk.glucodata.alerts.AlertDefaults
import tk.glucodata.alerts.AlertRepository
import tk.glucodata.alerts.AlertType
import tk.glucodata.mod.watch.ModWatchMessages
import tk.glucodata.mod.watch.ModWatchMessages.AlertExtra
import tk.glucodata.mod.watch.ModWearListener
import tk.glucodata.mod.watch.PhoneBatteryStore
import tk.glucodata.mod.watch.WatchAlertGuard

/**
 * JugglucoNGmod, watch block (parts 7h, 7b): the watch's own alarm never sounds and always vibrates, whatever the phone
 * has; how strong, and without a pause between its repeats, as on the phone - against upstream's own way of the phone's
 * alert settings to the watch (`/alertconfig`, [WearAlertConfigSync]), the only one since build 52. Made-up values.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = WatchAlertGuardTest.TestApplication::class, shadows = [WatchAlertGuardTest.NativeSink::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class WatchAlertGuardTest {

    class TestApplication : Applic() {
        override fun onCreate() {}
    }

    @Implements(value = Natives::class, callThroughByDefault = false)
    class NativeSink

    private lateinit var context: Context

    private val alerts get() = context.getSharedPreferences(WatchAlertGuard.ALERT_PREFS, Context.MODE_PRIVATE)

    private val low = "alert_${AlertType.LOW.id}_"

    private var savedUnit = 0

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<TestApplication>()
        Applic.app = app
        context = app
        savedUnit = Applic.unit
        Applic.unit = 1
        Log.doLog = false
        alerts.edit().clear().commit()
        context.getSharedPreferences(PhoneBatteryStore.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        WatchAlertGuard.resetForTests(context)
    }

    @After
    fun tearDown() {
        Applic.unit = savedUnit
        WatchAlertGuard.resetForTests(context)
        alerts.edit().clear().commit()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun tick(): Boolean {
        val now = System.currentTimeMillis()
        val tick = ModWatchMessages.Tick(80, false, now, ModWatchMessages.REASON_IOB)
        return ModWearListener.handle(context, ModWatchMessages.PATH_TICK, ModWatchMessages.encodeTick(tick), now)
    }

    /** The phone's settings as upstream's app sends them: the sound on, the vibration off. */
    private fun phonePacket(seconds: Int): ByteArray = WearAlertConfigSync.encode(
        WearAlertConfigSync.Snapshot(sourceIsMmol = true, configs = AlertType.settingsEntries.map {
            AlertDefaults.defaultConfig(it, isMmol = true)
                .copy(enabled = true, soundEnabled = true, vibrationEnabled = false, alarmDurationSeconds = seconds)
        }),
    )

    @Test
    fun atStartEveryAlertIsPutRightEvenOneNeverWritten() {
        WatchAlertGuard.guard(context)
        assertTrue(WatchAlertGuard.isGuarding())
        for (type in AlertType.settingsEntries) {
            assertFalse(alerts.getBoolean("alert_${type.id}_sound", true))
            assertTrue(alerts.getBoolean("alert_${type.id}_vibration", false))
        }
        // an alert's on/off is never written
        assertFalse(alerts.contains(low + "enabled"))
        // a second start registers nothing twice; nothing left to turn back
        WatchAlertGuard.guard(context)
        assertEquals(0, WatchAlertGuard.enforce(context, null))
    }

    @Test
    fun thePhonesSettingsLandByUpstreamsPacketWithoutTheSound() {
        WatchAlertGuard.guard(context)
        assertTrue("their reader took the packet", WearAlertConfigSync.onState(phonePacket(40)))
        idle()
        for (type in AlertType.settingsEntries) {
            assertFalse(type.name, alerts.getBoolean("alert_${type.id}_sound", true))
            assertTrue(type.name, alerts.getBoolean("alert_${type.id}_vibration", false))
            // the rest as the phone has it
            assertEquals(type.name, 40, alerts.getInt("alert_${type.id}_alarmDur", 0))
            assertTrue(type.name, alerts.getBoolean("alert_${type.id}_enabled", false))
        }
        assertEquals(40, AlertRepository.loadConfig(AlertType.LOW).alarmDurationSeconds)
    }

    @Test
    fun aWriteOfTheSoundIsTurnedBackWhoeverWroteIt() {
        WatchAlertGuard.guard(context)
        alerts.edit().putBoolean(low + "sound", true).putBoolean(low + "vibration", false).putInt(low + "alarmDur", 40).commit()
        idle()
        assertFalse(alerts.getBoolean(low + "sound", true))
        assertTrue(alerts.getBoolean(low + "vibration", false))
        assertEquals(40, alerts.getInt(low + "alarmDur", 0))
        // a removed key counts as "sound on" (their default): written off again
        alerts.edit().remove(low + "sound").commit()
        idle()
        assertTrue(alerts.contains(low + "sound"))
        assertFalse(alerts.getBoolean(low + "sound", true))
        // the whole file cleared: every alert again
        alerts.edit().clear().commit()
        idle()
        for (type in AlertType.settingsEntries) assertFalse(alerts.getBoolean("alert_${type.id}_sound", true))
        assertFalse(WatchAlertGuard.isGuardedKey(low + "alarmDur"))
    }

    @Test
    fun justBeforeAnAlarmItsKeysArePutRightAtOnce() {
        WatchAlertGuard.take(context, mapOf(AlertType.LOW.id to AlertExtra("STRONG", 0), AlertType.HIGH.id to AlertExtra("SOFT", 0)))
        alerts.edit().clear().putBoolean(low + "sound", true).putBoolean(low + "vibration", false)
            .putString(low + "haptic", "SOFT").putInt(low + "retryInt", 5).commit()
        assertEquals(4, WatchAlertGuard.enforceFor(context, AlertType.LOW.id))
        assertEquals("STRONG", alerts.getString(low + "haptic", null))
        assertEquals(0, alerts.getInt(low + "retryInt", -1))
        assertFalse(alerts.getBoolean(low + "sound", true))
        assertTrue(alerts.getBoolean(low + "vibration", false))
        assertTrue("no other alert", alerts.all.keys.all { it.startsWith(low) })
    }

    @Test
    fun aStartThatFailedIsMadeGoodByTheNextTick() {
        var broken = true
        val failing = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                if (broken) throw IllegalStateException("made up") else super.getSharedPreferences(name, mode)
        }
        WatchAlertGuard.guard(failing)
        assertFalse(WatchAlertGuard.isGuarding())
        broken = false
        // the phone's settings came in the meantime, with the sound
        assertTrue(WearAlertConfigSync.onState(phonePacket(20)))
        idle()
        assertTrue(alerts.getBoolean(low + "sound", false))
        assertTrue(tick())
        assertTrue(WatchAlertGuard.isGuarding())
        for (type in AlertType.settingsEntries) {
            assertFalse(alerts.getBoolean("alert_${type.id}_sound", true))
            assertTrue(alerts.getBoolean("alert_${type.id}_vibration", false))
        }
    }

    /** The phone's word on [byKind], as its message brings it. */
    private fun phoneSays(byKind: Map<Int, AlertExtra>): Boolean =
        ModWearListener.handle(context, ModWatchMessages.PATH_ALERT_EXTRAS, ModWatchMessages.encodeAlertExtras(byKind))

    /** On a watch that has nothing yet their reader writes its defaults over what came before their packet. */
    @Test
    fun theVibrationIsAsStrongAsOnThePhoneInWhateverOrderTheTwoMessagesCome() {
        val everyOne = AlertType.settingsEntries.associate { it.id to AlertExtra(if (it.id % 2 == 0) "ESCALATING" else "SOFT", 5) }
        fun strengths() = AlertType.settingsEntries.associate { it.id to AlertExtra(AlertRepository.loadConfig(it).hapticProfile.name, 5) }
        WatchAlertGuard.guard(context)
        assertTrue(phoneSays(everyOne))
        assertTrue(WearAlertConfigSync.onState(phonePacket(40)))
        idle()
        assertEquals(everyOne, strengths())
        // the other way round
        alerts.edit().clear().commit()
        idle()
        assertTrue(WearAlertConfigSync.onState(phonePacket(40)))
        assertTrue(phoneSays(everyOne))
        idle()
        assertEquals(everyOne, strengths())
        // a write of an older strength is turned back; the same word again writes nothing; a broken message neither
        alerts.edit().putString(low + "haptic", "STEADY").commit()
        idle()
        assertEquals("ESCALATING", alerts.getString(low + "haptic", null))
        assertEquals(0, WatchAlertGuard.take(context, everyOne))
        val before = alerts.all
        assertFalse(ModWearListener.handle(context, ModWatchMessages.PATH_ALERT_EXTRAS, ByteArray(0)))
        assertEquals(before, alerts.all)
    }

    /** Critics of 28.12: they answer every question of the watch with a packet in which their reader makes 5 out of 0. */
    @Test
    fun aRepeatWithoutAPauseStaysOneAfterEveryPacketOfTheirs() {
        fun packet(minutes: Int) = WearAlertConfigSync.encode(WearAlertConfigSync.Snapshot(sourceIsMmol = true, configs = listOf(
            AlertDefaults.defaultConfig(AlertType.LOW, isMmol = true).copy(enabled = true, retryEnabled = true, retryIntervalMinutes = minutes))))
        fun repeat() = AlertRepository.loadConfig(AlertType.LOW).retryIntervalMinutes
        WatchAlertGuard.guard(context)
        // ours: their packet with 1 in place of the 0, then the word
        assertTrue(WearAlertConfigSync.onState(packet(1)))
        assertTrue(phoneSays(mapOf(AlertType.LOW.id to AlertExtra("STRONG", 0))))
        idle()
        assertEquals(0, repeat())
        // theirs, to the watch's question. Why ours: their reader; red once it takes the 0
        assertEquals(5, WearAlertConfigSync.decode(packet(0))!!.configs.single().retryIntervalMinutes)
        assertTrue(WearAlertConfigSync.onState(packet(0)))
        idle()
        assertEquals(0, repeat())
        // the phone has a pause now: with our word it is that one here, and a later one of theirs stays
        assertTrue(WearAlertConfigSync.onState(packet(3)))
        assertTrue(phoneSays(mapOf(AlertType.LOW.id to AlertExtra("STRONG", 3))))
        idle()
        assertEquals(3, repeat())
        assertTrue(WearAlertConfigSync.onState(packet(10)))
        idle()
        assertEquals(10, repeat())
    }

    @Test
    fun withoutThePhonesWordStrengthAndRepeatAreLeftAlone() {
        WatchAlertGuard.guard(context)
        alerts.edit().putString(low + "haptic", "SOFT").putInt(low + "retryInt", 0).commit()
        idle()
        assertEquals("SOFT", alerts.getString(low + "haptic", null))
        assertEquals(0, alerts.getInt(low + "retryInt", -1))
        assertFalse(alerts.contains("alert_${AlertType.HIGH.id}_haptic"))
        assertFalse(alerts.contains("alert_${AlertType.HIGH.id}_retryInt"))
    }

    /** A phone app of ours before build 52 still sends its own packet: not read, nothing changes. */
    @Test
    fun theOldPacketOfAnEarlierPhoneAppIsNotRead() {
        assertFalse(ModWearListener.handle(context, "/mod/alerts", byteArrayOf(1, 0)))
        assertTrue(alerts.all.isEmpty())
    }

    /** Contract: the keys the guard watches are the ones their alert file and their alarm sound use. */
    @Test
    fun theGuardWatchesUpstreamsKeys() {
        val repository = source("alerts/AlertRepository.kt")
        assertTrue(repository.contains("PREFS_NAME = \"${WatchAlertGuard.ALERT_PREFS}\""))
        for (key in listOf("sound", "vibration", "haptic", "retryInt")) {
            assertTrue(key, repository.contains("\"alert_${'$'}{type.id}_$key\""))
            assertTrue(key, WatchAlertGuard.isGuardedKey(low + key))
        }
        val notify = source("Notify.java")
        assertTrue(notify.contains("prefs.getString(\"alert_\" + kind + \"_haptic\""))
        assertTrue(notify.contains("p.getBoolean(\"alert_\" + kind + \"_sound\""))
        assertTrue(notify.contains("p.getBoolean(\"alert_\" + kind + \"_vibration\""))
    }

    private fun source(path: String): String =
        listOf(File("src/main/java/tk/glucodata/$path"), File("Common/src/main/java/tk/glucodata/$path")).first { it.isFile }.readText()
}
