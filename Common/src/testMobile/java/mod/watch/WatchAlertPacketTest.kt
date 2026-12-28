package mod.watch

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import tk.glucodata.Applic
import tk.glucodata.Log
import tk.glucodata.Natives
import tk.glucodata.WearAlertConfigSync
import tk.glucodata.alerts.AlertConfig
import tk.glucodata.alerts.AlertDefaults
import tk.glucodata.alerts.AlertSoundVolume
import tk.glucodata.alerts.AlertType
import tk.glucodata.mod.watch.ModWatchMessages
import tk.glucodata.mod.watch.ModWatchMessages.AlertExtra
import tk.glucodata.mod.watch.WatchAlertSettings

/**
 * JugglucoNGmod, watch block (build 52): the phone's alert settings go to our watch in upstream's own packet
 * ([WearAlertConfigSync]) - what of it is ours: no sound, the vibration always on, a repeat "constantly" as every
 * minute; and which changes in their alert file send it. Read back with their own reader, the one the watch uses.
 * A red test after merging an upstream release means their packet or their file moved. Made-up values.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = WatchAlertPacketTest.TestApplication::class, shadows = [WatchAlertPacketTest.Levels::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class WatchAlertPacketTest {

    class TestApplication : Applic() {
        override fun onCreate() {}
    }

    /** The native levels and on/off of the phone. */
    @Implements(value = Natives::class, callThroughByDefault = false)
    class Levels {
        companion object {
            @JvmStatic @Implementation fun getunit(): Int = 1
            @JvmStatic @Implementation fun alarmlow(): Float = 4.1f
            @JvmStatic @Implementation fun hasalarmlow(): Boolean = true
            @JvmStatic @Implementation fun alarmhigh(): Float = 11.3f
            @JvmStatic @Implementation fun hasalarmhigh(): Boolean = false
        }
    }

    private lateinit var alerts: android.content.SharedPreferences
    private var savedUnit = 0

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<TestApplication>()
        Applic.app = app
        savedUnit = Applic.unit
        Applic.unit = 1
        Log.doLog = false
        alerts = app.getSharedPreferences(WatchAlertSettings.ALERT_PREFS, Context.MODE_PRIVATE)
        alerts.edit().clear().commit()
    }

    @After
    fun tearDown() {
        Applic.unit = savedUnit
        alerts.edit().clear().commit()
    }

    private fun read(packet: ByteArray?): WearAlertConfigSync.Snapshot = WearAlertConfigSync.decode(packet)!!

    private fun WearAlertConfigSync.Snapshot.of(type: AlertType): AlertConfig = configs.first { it.type == type }

    @Test
    fun theWatchGetsThePhonesSettingsButNoSoundAndAlwaysTheVibration() {
        val high = AlertDefaults.defaultConfig(AlertType.HIGH, isMmol = true).copy(
            enabled = true, threshold = 11.3f, soundEnabled = true, vibrationEnabled = false, alarmDurationSeconds = 40,
            retryEnabled = true, retryIntervalMinutes = 3, retryCount = 0, defaultSnoozeMinutes = 45,
            timeRangeEnabled = true, activeStartHour = 22, activeStartMinute = 5, activeEndHour = 7, activeEndMinute = null,
            overrideDND = true,
        )
        val falling = AlertDefaults.defaultConfig(AlertType.FALLING_FAST, isMmol = true)
            .copy(enabled = true, deltaThreshold = 0.8f, soundEnabled = true, vibrationEnabled = true)
        val phone = WearAlertConfigSync.Snapshot(
            sourceIsMmol = true, configs = listOf(high, falling), sameDirectionSuppressionMinutes = 25,
            acknowledgedHighCoverageEnabled = false,
        )
        val watch = read(WatchAlertSettings.packet(phone))
        assertEquals(
            listOf(high.copy(soundEnabled = false, vibrationEnabled = true), falling.copy(soundEnabled = false)),
            watch.configs,
        )
        assertTrue(watch.sourceIsMmol)
        assertEquals(25, watch.sameDirectionSuppressionMinutes)
        assertFalse(watch.acknowledgedHighCoverageEnabled)
    }

    @Test
    fun aRepeatWithoutAPauseGoesAsEveryMinute() {
        val constantly = AlertDefaults.defaultConfig(AlertType.LOW, isMmol = true)
            .copy(enabled = true, retryEnabled = true, retryIntervalMinutes = 0, retryCount = 0)
        val phone = WearAlertConfigSync.Snapshot(sourceIsMmol = true, configs = listOf(constantly))
        val low = read(WatchAlertSettings.packet(phone)).of(AlertType.LOW)
        assertTrue(low.retryEnabled)
        assertEquals(1, low.retryIntervalMinutes)
        assertEquals(0, low.retryCount) // without limit
        // why: their reader takes 0 for "not sent". Red once it no longer does - then the 0 may go as it is, and nothing
        // of the repeat beside their packet
        assertEquals(5, read(WearAlertConfigSync.encode(phone)).of(AlertType.LOW).retryIntervalMinutes)
    }

    @Test
    fun thePacketHasWhatThePhoneHoldsNow() {
        alerts.edit().putInt("alert_${AlertType.LOW.id}_alarmDur", 33).putInt("alert_${AlertType.LOW.id}_retryInt", 1)
            .putBoolean("alert_${AlertType.LOW.id}_sound", true).commit()
        val first = WatchAlertSettings.packet(WearAlertConfigSync.currentSnapshot())
        val watch = read(first)
        assertEquals(AlertType.settingsEntries.map { it.id }.toSet(), watch.configs.map { it.type.id }.toSet())
        assertEquals(4.1f, watch.of(AlertType.LOW).threshold!!, 0f)
        assertTrue(watch.of(AlertType.LOW).enabled)
        assertEquals(33, watch.of(AlertType.LOW).alarmDurationSeconds)
        assertEquals(1, watch.of(AlertType.LOW).retryIntervalMinutes)
        assertEquals(11.3f, watch.of(AlertType.HIGH).threshold!!, 0f)
        assertFalse(watch.of(AlertType.HIGH).enabled)
        assertTrue(watch.configs.none { it.soundEnabled })
        assertTrue(watch.configs.all { it.vibrationEnabled })
        // nothing changed: the same bytes, so a tick does not send it again; a changed value: others
        assertTrue(first!!.contentEquals(WatchAlertSettings.packet(WearAlertConfigSync.currentSnapshot())))
        alerts.edit().putInt("alert_${AlertType.LOW.id}_alarmDur", 34).commit()
        assertFalse(first.contentEquals(WatchAlertSettings.packet(WearAlertConfigSync.currentSnapshot())))
    }

    @Test
    fun theStrengthAndTheRepeatAsItIsGoBesideTheirPacket() {
        alerts.edit().putString("alert_${AlertType.LOW.id}_haptic", "ESCALATING").putInt("alert_${AlertType.LOW.id}_retryInt", 0)
            .putString("alert_${AlertType.HIGH.id}_haptic", "SOFT").putInt("alert_${AlertType.HIGH.id}_retryInt", 3).commit()
        val snapshot = WearAlertConfigSync.currentSnapshot()
        val extras = ModWatchMessages.decodeAlertExtras(WatchAlertSettings.extras(snapshot))!!
        assertEquals(AlertType.settingsEntries.map { it.id }.toSet(), extras.keys)
        assertEquals(AlertExtra("ESCALATING", 0), extras[AlertType.LOW.id])
        assertEquals(AlertExtra("SOFT", 3), extras[AlertType.HIGH.id])
        // why the strength: their packet leaves it out. Red once it no longer does - then it need not go here
        val packet = WatchAlertSettings.packet(snapshot)!!.toString(Charsets.UTF_8)
        for (name in listOf("haptic", "ESCALATING")) assertFalse(name, packet.contains(name, ignoreCase = true))
    }

    @Test
    fun noAlertReadNothingSent() {
        assertNull(WatchAlertSettings.packet(WearAlertConfigSync.Snapshot(sourceIsMmol = true, configs = emptyList())))
    }

    /** Contract: the file and the keys of upstream our listener goes by. */
    @Test
    fun everySettingOfTheirsSendsThePacketAPauseOfTheAlarmsDoesNot() {
        val repository = source("alerts/AlertRepository.kt")
        assertTrue(repository.contains("PREFS_NAME = \"${WatchAlertSettings.ALERT_PREFS}\""))
        val ofOneAlert = Regex("""private fun key\w+\(type\w*: \w+\) = "([^"]+)"""").findAll(repository).map { it.groupValues[1] }.toList()
        assertTrue("${ofOneAlert.size} keys found", ofOneAlert.size > 30)
        for (key in ofOneAlert + AlertSoundVolume.preferenceKey(AlertType.LOW.id)) assertTrue(key, WatchAlertSettings.triggersSend(key))
        for (key in WatchAlertSettings.COMMON_KEYS) {
            assertTrue(key, repository.contains("const val KEY_") && repository.contains("= \"$key\""))
            assertTrue(key, WatchAlertSettings.triggersSend(key))
        }
        assertTrue(WatchAlertSettings.triggersSend(null))
        // the pause's own keys lie in the same file
        val pause = source("alerts/QuietWindow.kt")
        assertTrue(pause.contains("PREFS_NAME = \"${WatchAlertSettings.ALERT_PREFS}\""))
        val ofAPause = Regex("""const val KEY_\w+ = "([^"]+)"""").findAll(pause).map { it.groupValues[1] }.toList()
        assertTrue("${ofAPause.size} keys found", ofAPause.size > 5)
        for (key in ofAPause) assertFalse(key, WatchAlertSettings.triggersSend(key))
    }

    private fun source(path: String): String =
        listOf(File("src/main/java/tk/glucodata/$path"), File("Common/src/main/java/tk/glucodata/$path")).first { it.isFile }.readText()
}
